// SPDX-License-Identifier: LGPL-3.0-or-later

#include "send_path.h"
#include "message_tally.h"
#include "send_counter.h"
#include "vector_session.h"
#include "wire_encoders.h"
#include "wire_vectors.h"

#include <gtest/gtest.h>
#include <sodium.h>

#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <utility>
#include <vector>

#include "fake_satellite.h"
#include "hotpath_latency.h"

using vector_session::Bytes;
using vector_session::bytesOf;
using vector_session::counterOf;

namespace {

class SodiumReady : public ::testing::Test {
  protected:
    static void SetUpTestSuite() { ASSERT_GE(sodium_init(), 0); }
};

// What the satellite reads out of a client datagram (contract §Crypto): the header's token and
// counter, the nonce direction 0 with the counter in its last four bytes, the token as the AAD.
// Empty when the datagram does not open under the vectors' session key.
Bytes openAsTheSatellite(const Bytes& datagram) {
    const vector_session::Key key = vector_session::vectorKey();
    uint8_t nonce[12] = {};
    nonce[0] = 0x00;
    memcpy(nonce + 8, datagram.data() + 4, 4);
    Bytes inner(datagram.size());
    unsigned long long innerLen = 0;
    const int opened = crypto_aead_chacha20poly1305_ietf_decrypt(
        inner.data(), &innerLen, nullptr, datagram.data() + dish_wire::OUTER_HEADER_BYTES,
        datagram.size() - dish_wire::OUTER_HEADER_BYTES, datagram.data(), 4, nonce, key.bytes);
    if (opened != 0) return Bytes();
    inner.resize((size_t)innerLen);
    return inner;
}

struct Pinned {
    const char* name;
    Bytes sealed;
    Bytes inner;
};

std::vector<Pinned> everyPinnedDatagram() {
    using namespace wire_vectors;
    return {
        {"usb gamepad", bytesOf(kUsbGamepad), bytesOf(kUsbGamepadInner)},
        {"usb motion", bytesOf(kUsbMotion), bytesOf(kUsbMotionInner)},
        {"usb touchpad v1", bytesOf(kUsbTouchpadV1), bytesOf(kUsbTouchpadV1Inner)},
        {"usb touchpad v2", bytesOf(kUsbTouchpadV2), bytesOf(kUsbTouchpadV2Inner)},
        {"framework gamepad", bytesOf(kFrameworkGamepad), bytesOf(kFrameworkGamepadInner)},
        {"heartbeat ping", bytesOf(kHeartbeatPing), bytesOf(kHeartbeatPingInner)},
        {"battery", bytesOf(kBattery), bytesOf(kBatteryInner)},
        {"sensor motion", bytesOf(kSensorMotion), bytesOf(kSensorMotionInner)},
        {"captured touchpad v2", bytesOf(kCapturedTouchpadV2), bytesOf(kCapturedTouchpadV2Inner)},
        {"screen gamepad", bytesOf(kScreenGamepad), bytesOf(kScreenGamepadInner)},
        {"mic audio", bytesOf(kMicAudio), bytesOf(kMicAudioInner)},
    };
}

} // namespace

using PinnedDatagrams = SodiumReady;

TEST_F(PinnedDatagrams, EachOpensAsTheSatelliteReadsItToTheInnerMessageItCarries) {
    for (const Pinned& pinned : everyPinnedDatagram()) {
        EXPECT_EQ(openAsTheSatellite(pinned.sealed), pinned.inner) << pinned.name;
    }
}

TEST_F(PinnedDatagrams, EachIsTheHeaderTheInnerMessageAndOneTag) {
    for (const Pinned& pinned : everyPinnedDatagram()) {
        EXPECT_EQ(pinned.sealed.size(),
                  dish_wire::OUTER_HEADER_BYTES + pinned.inner.size() + dish_wire::AEAD_TAG_BYTES)
            << pinned.name;
        EXPECT_EQ(Bytes(pinned.sealed.begin(), pinned.sealed.begin() + 4),
                  bytesOf(wire_vectors::kToken))
            << pinned.name;
    }
}

TEST_F(PinnedDatagrams, CarryTheSessionCountersInTheOrderTheyWereSent) {
    const std::vector<Pinned> pinned = everyPinnedDatagram();
    for (size_t i = 0; i < pinned.size(); i++) {
        EXPECT_EQ(counterOf(pinned[i].sealed), wire_vectors::kFirstCounter + i) << pinned[i].name;
    }
}

TEST_F(PinnedDatagrams, TheLastWireCounterStillOpens) {
    const Bytes ping = bytesOf(wire_vectors::kLastCounterPing);
    EXPECT_EQ(counterOf(ping), wire_vectors::kLastCounter);
    EXPECT_EQ(openAsTheSatellite(ping), bytesOf(wire_vectors::kHeartbeatPingInner));
}

TEST_F(PinnedDatagrams, ADatagramWithOneFlippedBitDoesNotOpen) {
    Bytes tampered = bytesOf(wire_vectors::kUsbGamepad);
    tampered[dish_wire::OUTER_HEADER_BYTES] ^= 0x01;
    EXPECT_TRUE(openAsTheSatellite(tampered).empty());
}

namespace {

class SendPath : public vector_session::VectorSession {
  protected:
    // Starts the counter at the pinned datagram's own.
    void counterAt(const Bytes& pinned) { session->counter.store(counterOf(pinned)); }
};

// One 50 ms sleep slice between pings.
constexpr int kFastHeartbeatMs = 50;
constexpr auto kWaitLimit = std::chrono::seconds(5);
constexpr auto kBlockedSenderWait = std::chrono::milliseconds(200);
constexpr int kConcurrentSenders = 4;
constexpr int kDatagramsPerSender = 2000;
constexpr int kReceiveTimeoutMs = 5000;
constexpr int kReKeySenders = 3;
constexpr int kTornReads = 200000;

Bytes openWith(const uint8_t key[32], const Bytes& datagram) {
    uint8_t nonce[12] = {};
    memcpy(nonce + 8, datagram.data() + 4, 4);
    Bytes inner(datagram.size());
    unsigned long long innerLen = 0;
    const int opened = crypto_aead_chacha20poly1305_ietf_decrypt(
        inner.data(), &innerLen, nullptr, datagram.data() + dish_wire::OUTER_HEADER_BYTES,
        datagram.size() - dish_wire::OUTER_HEADER_BYTES, datagram.data(), 4, nonce, key);
    if (opened != 0) return Bytes();
    inner.resize((size_t)innerLen);
    return inner;
}

} // namespace

TEST_F(SendPath, AHeartbeatPingIsThePinnedBytes) {
    counterAt(bytesOf(wire_vectors::kHeartbeatPing));
    EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    EXPECT_EQ(sentBytes(), std::vector<Bytes>{bytesOf(wire_vectors::kHeartbeatPing)});
}

TEST_F(SendPath, BatteryIsThePinnedBytes) {
    counterAt(bytesOf(wire_vectors::kBattery));
    dish_send::sendBattery(session, 2, 87, 1);
    EXPECT_EQ(sentBytes(), std::vector<Bytes>{bytesOf(wire_vectors::kBattery)});
}

TEST_F(SendPath, SensorMotionIsThePinnedBytesAndIsCountedForItsController) {
    counterAt(bytesOf(wire_vectors::kSensorMotion));
    const dish_send::MotionSample sample{{-1, 2, -3}, {4096, -8192, 16384}, 4000};
    dish_send::sendMotion(session, 4, sample);
    EXPECT_EQ(sentBytes(), std::vector<Bytes>{bytesOf(wire_vectors::kSensorMotion)});
    EXPECT_EQ(session->motionByCtrl[4].load(), 1u);
}

TEST_F(SendPath, ACapturedTouchpadFrameIsThePinnedBytes) {
    counterAt(bytesOf(wire_vectors::kCapturedTouchpadV2));
    session->protocolVersion.store(2);
    gamepad::TouchpadState t;
    t.f0Active = true;
    t.clickDown = true;
    t.f0Id = (uint8_t)(300 & 0xFF);
    t.f0X = 111;
    t.f0Y = -222;
    dish_send::sendTouchpadFrame(session, 6, t, true, true, 0x3456789Au, -120);
    EXPECT_EQ(sentBytes(), std::vector<Bytes>{bytesOf(wire_vectors::kCapturedTouchpadV2)});
}

TEST_F(SendPath, AnOnScreenPadReportIsThePinnedBytesAndIsCountedForItsController) {
    counterAt(bytesOf(wire_vectors::kScreenGamepad));
    dish_send::XUSB_REPORT report{};
    report.wButtons = 0xF00F;
    report.bLeftTrigger = 255;
    report.bRightTrigger = 1;
    report.sThumbLX = 32767;
    report.sThumbLY = -32768;
    report.sThumbRX = 0;
    report.sThumbRY = -1;
    EXPECT_TRUE(dish_send::sendGamepadReport(session, 0, report, 0));
    EXPECT_EQ(sentBytes(), std::vector<Bytes>{bytesOf(wire_vectors::kScreenGamepad)});
    EXPECT_EQ(session->sentByCtrl[0].load(), 1u);
}

TEST_F(SendPath, AMicFrameIsFramedAsThePinnedBytes) {
    counterAt(bytesOf(wire_vectors::kMicAudio));
    uint8_t payload[dish_wire::AUDIO_WIRE_HEADER_BYTES + 5];
    dish_wire::encodeAudioFrameHeader(payload, 2, 0xFFFE);
    const uint8_t opus[5] = {0xFC, 0xFF, 0xFE, 0x01, 0x02};
    memcpy(payload + dish_wire::AUDIO_WIRE_HEADER_BYTES, opus, sizeof(opus));
    dish_send::sendEncrypted(session, dish_wire::MSG_MIC_AUDIO, payload, sizeof(payload));
    EXPECT_EQ(sentBytes(), std::vector<Bytes>{bytesOf(wire_vectors::kMicAudio)});
}

TEST_F(SendPath, TheHeartbeatThreadSendsThePinnedPingAndCountsItMissedUntilAcked) {
    counterAt(bytesOf(wire_vectors::kHeartbeatPing));
    const std::atomic<int> intervalMs{kFastHeartbeatMs};
    const dish_session::SessionRef s = session;
    s->heartbeat.start([s, &intervalMs] { dish_send::runHeartbeat(s, intervalMs); });
    const auto deadline = std::chrono::steady_clock::now() + kWaitLimit;
    std::vector<Bytes> sent;
    while (sent.empty() && std::chrono::steady_clock::now() < deadline) {
        for (Bytes& bytes : sentBytes()) sent.push_back(std::move(bytes));
        std::this_thread::yield();
    }
    s->heartbeat.stop();
    ASSERT_FALSE(sent.empty());
    EXPECT_EQ(sent.front(), bytesOf(wire_vectors::kHeartbeatPing));
    EXPECT_GE(s->rtt.pings.load(), 1u);
    EXPECT_GE(s->missedAcks.load(), 1);
}

TEST_F(SendPath, AHeartbeatWithoutTheScreenGrantIsThePinnedPingAtEveryProtocol) {
    for (int32_t version = 1; version <= dish_wire::PROTOCOL_VERSION_SCREEN; version++) {
        counterAt(bytesOf(wire_vectors::kHeartbeatPing));
        session->protocolVersion.store(version);
        EXPECT_TRUE(dish_send::sendHeartbeat(session));
        EXPECT_EQ(sentBytes(), std::vector<Bytes>{bytesOf(wire_vectors::kHeartbeatPing)})
            << "protocol " << version;
    }
}

TEST_F(SendPath, AHeartbeatWithTheScreenGrantCarriesTheEpochLastRead) {
    session->protocolVersion.store(dish_wire::PROTOCOL_VERSION_SCREEN);
    dish_session::setScreenEpoch(session, true, 0U);
    EXPECT_TRUE(dish_send::sendHeartbeat(session));
    dish_session::setScreenEpoch(session, true, 0x89ABCDEFu);
    EXPECT_TRUE(dish_send::sendHeartbeat(session));
    const std::vector<Bytes> sent = sentBytes();
    ASSERT_EQ(sent.size(), 2u);
    EXPECT_EQ(openAsTheSatellite(sent[0]), (Bytes{0x00, 0x02, 0x00, 0x04, 0, 0, 0, 0}));
    EXPECT_EQ(openAsTheSatellite(sent[1]), (Bytes{0x00, 0x02, 0x00, 0x04, 0x89, 0xAB, 0xCD, 0xEF}));
}

TEST_F(SendPath, AGrantBelowProtocolSixChangesNoByte) {
    counterAt(bytesOf(wire_vectors::kHeartbeatPing));
    session->protocolVersion.store(dish_wire::PROTOCOL_VERSION_SESSION_POINTER);
    dish_session::setScreenEpoch(session, true, 41U);
    EXPECT_TRUE(dish_send::sendHeartbeat(session));
    EXPECT_EQ(sentBytes(), std::vector<Bytes>{bytesOf(wire_vectors::kHeartbeatPing)});
}

TEST_F(SendPath, AHeartbeatWhoseSessionClosedEndsInsteadOfPingingTheNextOne) {
    const dish_session::SessionRef s = session;
    const std::atomic<int> intervalMs{kFastHeartbeatMs};
    table.close(handle);
    std::atomic<bool> ended{false};
    std::thread heartbeat([&] {
        s->heartbeat.start([] {});
        dish_send::runHeartbeat(s, intervalMs);
        ended = true;
    });
    heartbeat.join();
    s->heartbeat.stop();
    EXPECT_TRUE(ended.load());
    EXPECT_TRUE(sentBytes().empty());
}

TEST_F(SendPath, AMicFrameIsOneOpusPacketBehindItsControllerAndSequence) {
    const int16_t silence[dish_audio::AUDIO_FRAME_SAMPLES] = {};
    ASSERT_TRUE(dish_send::sendMicFrame(session, 2, silence));
    ASSERT_TRUE(dish_send::sendMicFrame(session, 2, silence));
    const std::vector<Bytes> sent = sentBytes();
    ASSERT_EQ(sent.size(), 2u);
    for (uint16_t seq = 0; seq < 2; seq++) {
        const Bytes inner = openAsTheSatellite(sent[seq]);
        ASSERT_GT(inner.size(), dish_wire::INNER_HEADER_BYTES + dish_wire::AUDIO_WIRE_HEADER_BYTES);
        EXPECT_EQ(inner[0] << 8 | inner[1], dish_wire::MSG_MIC_AUDIO);
        EXPECT_EQ((size_t)(inner[2] << 8 | inner[3]), inner.size() - dish_wire::INNER_HEADER_BYTES);
        const dish_wire::AudioFrameHeader h = dish_wire::decodeAudioFrameHeader(inner.data() + 4);
        EXPECT_EQ(h.ctrlIdx, 2);
        EXPECT_EQ(h.seq, seq);
    }
}

TEST_F(SendPath, ASendRefusedForBufferSpaceIsASoftDropThatSpendsItsCounter) {
    for (const int bufferFull : {EAGAIN, EWOULDBLOCK}) {
        const uint64_t before = session->counter.load();
        port.refuseWith(bufferFull);
        EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
        session->flushTx();
        port.refuseWith(0);
        EXPECT_TRUE(sentBytes().empty());
        EXPECT_EQ(session->sendErrors.load(), 0u);
        EXPECT_EQ(session->counter.load(), before + 1);
    }
    const uint64_t next = session->counter.load();
    EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    const std::vector<Bytes> sent = sentBytes();
    ASSERT_EQ(sent.size(), 1u);
    EXPECT_EQ(counterOf(sent[0]), next);
}

TEST_F(SendPath, AnyOtherSendErrorFailsAndSpendsItsCounter) {
    const uint64_t before = session->counter.load();
    port.refuseWith(EIO);
    EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    session->flushTx();
    port.refuseWith(0);
    EXPECT_EQ(session->sendErrors.load(), 1u);
    EXPECT_EQ(session->counter.load(), before + 1);
    EXPECT_TRUE(sentBytes().empty());
}

TEST_F(SendPath, AnExhaustedCounterGoesSilentWithoutBlocking) {
    session->counter.store(wire_vectors::kLastCounter);
    EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    EXPECT_EQ(sentBytes(), std::vector<Bytes>{bytesOf(wire_vectors::kLastCounterPing)});
    for (int i = 0; i < 3; i++) {
        EXPECT_FALSE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
        EXPECT_TRUE(sentBytes().empty());
        EXPECT_EQ(dish_counter::sendCounterView(session->counter), 0xFFFFFFFFu);
    }
}

TEST_F(SendPath, AClosedSessionSendsNothingAndDrawsNoCounter) {
    const dish_session::SessionRef held = session;
    table.close(handle);
    const uint64_t before = held->counter.load();
    EXPECT_FALSE(dish_send::sendEncrypted(held, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    EXPECT_EQ(held->counter.load(), before);
    EXPECT_TRUE(sentBytes().empty());
}

TEST_F(SendPath, APayloadPastTheContractCeilingDrawsNoCounter) {
    const uint64_t before = session->counter.load();
    const std::vector<uint8_t> payload(dish_wire::MAX_INNER_PAYLOAD_BYTES + 1);
    EXPECT_FALSE(dish_send::sendEncrypted(session, dish_wire::MSG_MIC_AUDIO, payload.data(),
                                          (uint16_t)payload.size()));
    EXPECT_EQ(session->counter.load(), before);
    EXPECT_TRUE(sentBytes().empty());
}

TEST_F(SendPath, AFullCeilingPayloadIsExactlyOneDatagramCeiling) {
    const std::vector<uint8_t> payload(dish_wire::MAX_INNER_PAYLOAD_BYTES, 0x5A);
    EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_MIC_AUDIO, payload.data(),
                                         (uint16_t)payload.size()));
    const std::vector<Bytes> sent = sentBytes();
    ASSERT_EQ(sent.size(), 1u);
    EXPECT_EQ(sent[0].size(), dish_wire::MAX_DATAGRAM_BYTES);
}

TEST_F(SendPath, AnEmptyBatchSendsNothing) {
    EXPECT_EQ(dish_send::sendFramed(session, nullptr, 0), 0u);
    EXPECT_EQ(dish_send::sendFramed(dish_session::SessionRef{}, nullptr, 1), 0u);
    EXPECT_TRUE(sentBytes().empty());
}

TEST_F(SendPath, ABatchGoesOutUnderConsecutiveCountersInTheOrderItWasFramed) {
    dish_send::Framed batch[3];
    dish_send::frameGamepadReport(batch[0], 1, 1, dish_send::XUSB_REPORT{}, 0);
    dish_send::frameMotion(batch[1], 1, dish_send::MotionSample{{1, 2, 3}, {4, 5, 6}, 7});
    ASSERT_TRUE(dish_send::frame(batch[2], dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    const uint64_t first = session->counter.load();
    EXPECT_EQ(dish_send::sendFramed(session, batch, 3), 3u);
    const std::vector<Bytes> sent = sentBytes();
    ASSERT_EQ(sent.size(), 3u);
    const uint16_t types[3] = {dish_wire::MSG_GAMEPAD_DATA, dish_wire::MSG_MOTION,
                               dish_wire::MSG_HEARTBEAT_PING};
    for (size_t i = 0; i < 3; i++) {
        EXPECT_EQ(counterOf(sent[i]), first + i);
        const Bytes inner = openAsTheSatellite(sent[i]);
        ASSERT_GE(inner.size(), 2u);
        EXPECT_EQ(inner[0] << 8 | inner[1], types[i]);
    }
    EXPECT_EQ(session->sentByCtrl[1].load(), 1u);
    EXPECT_EQ(session->motionByCtrl[1].load(), 1u);
}

TEST_F(SendPath, ASecondSenderDoesNotBlockBehindAStalledSendAndCountersStayOrdered) {
    recording::HeldPort held;
    held.attachTo(*session);
    held.holdNext();
    std::thread first([this] {
        EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    });
    ASSERT_TRUE(held.waitUntilHolding());
    const uint64_t afterFirst = session->counter.load();
    // Second producer leaves its datagram in the TurnQueue ring and returns immediately without
    // waiting for the held sendto() to finish; the holder sends it before giving up the turn.
    EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    EXPECT_EQ(session->counter.load(), afterFirst);
    held.letGo();
    first.join();
    session->flushTx();
    const std::vector<Bytes> sent = held.taken();
    ASSERT_EQ(sent.size(), 2u);
    EXPECT_EQ(counterOf(sent[1]), counterOf(sent[0]) + 1);
}

TEST_F(SendPath, ConcurrentSendersReachTheWireInTheOrderTheirCountersWereDrawn) {
    std::atomic<size_t> accepted{0};
    std::vector<std::thread> senders;
    for (int i = 0; i < kConcurrentSenders; i++) {
        senders.emplace_back([this, &accepted] {
            const uint8_t payload[dish_wire::GAMEPAD_PAYLOAD_BYTES] = {};
            for (int n = 0; n < kDatagramsPerSender; n++) {
                if (dish_send::sendEncrypted(session, dish_wire::MSG_GAMEPAD_DATA, payload,
                                             sizeof(payload))) {
                    accepted.fetch_add(1, std::memory_order_relaxed);
                }
            }
        });
    }
    for (std::thread& sender : senders) sender.join();
    session->flushTx();
    const std::vector<recording::Sent> sent = port.taken();
    ASSERT_GT(sent.size(), 0u);
    ASSERT_EQ(sent.size(), accepted.load());
    EXPECT_EQ(sent.size() + session->txDropped(),
              static_cast<size_t>(kConcurrentSenders * kDatagramsPerSender));
    std::set<std::thread::id> threads;
    for (size_t i = 0; i < sent.size(); i++) {
        threads.insert(sent[i].thread);
        ASSERT_EQ(counterOf(sent[i].bytes), wire_vectors::kFirstCounter + i) << "at " << i;
    }
    // Calling producer threads seal and send directly rather than handing everything to 1 worker.
    EXPECT_GE(threads.size(), 2u);
}

// Closing waits for the send in flight, which completes, and every send after it is refused.
TEST_F(SendPath, ClosingASessionLetsTheSendInFlightFinishThenRefusesTheNext) {
    recording::HeldPort held;
    held.attachTo(*session);
    held.holdNext();
    const dish_session::SessionRef s = session;
    std::thread sender([s] {
        EXPECT_TRUE(dish_send::sendEncrypted(s, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    });
    ASSERT_TRUE(held.waitUntilHolding());
    std::atomic<bool> closed{false};
    std::thread closer([this, &closed] {
        table.close(handle);
        closed = true;
    });
    std::this_thread::sleep_for(kBlockedSenderWait);
    EXPECT_FALSE(closed.load());
    held.letGo();
    sender.join();
    closer.join();
    EXPECT_EQ(held.taken().size(), 1u);
    EXPECT_FALSE(dish_send::sendEncrypted(s, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    EXPECT_TRUE(held.taken().empty());
}

// Senders stream while the session is re-keyed: every datagram opens under exactly one of the two
// keys, the old key's all reach the wire before the new key's first, and the new key's counters
// start over at 1. So no counter the new key restarts is ever sealed under the old one.
TEST_F(SendPath, AReKeyMidStreamNeverSealsARestartedCounterUnderTheOldKey) {
    const vector_session::Key oldKey = vector_session::vectorKey();
    vector_session::Key newKey{};
    for (int i = 0; i < 32; i++) newKey.bytes[i] = (uint8_t)(0xE0 + i);
    std::atomic<bool> stop{false};
    std::vector<std::thread> senders;
    for (int i = 0; i < kReKeySenders; i++) {
        senders.emplace_back([this, &stop] {
            const uint8_t payload[dish_wire::GAMEPAD_PAYLOAD_BYTES] = {};
            while (!stop.load()) {
                dish_send::sendEncrypted(session, dish_wire::MSG_GAMEPAD_DATA, payload,
                                         sizeof(payload));
            }
        });
    }
    std::this_thread::sleep_for(kBlockedSenderWait);
    dish_session::setConnectionParams(session, wire_vectors::kToken, newKey.bytes, 1);
    std::this_thread::sleep_for(kBlockedSenderWait);
    stop = true;
    for (std::thread& sender : senders) sender.join();

    const std::vector<Bytes> sent = sentBytes();
    size_t oldCount = 0;
    size_t newCount = 0;
    uint32_t lastOld = 0;
    uint32_t lastNew = 0;
    for (const Bytes& datagram : sent) {
        const bool opensOld = !openWith(oldKey.bytes, datagram).empty();
        const bool opensNew = !openWith(newKey.bytes, datagram).empty();
        ASSERT_NE(opensOld, opensNew) << "a datagram must open under exactly one key";
        const uint32_t counter = counterOf(datagram);
        if (opensOld) {
            ASSERT_EQ(newCount, 0u) << "an old-key datagram after a new-key one";
            ASSERT_GT(counter, lastOld);
            lastOld = counter;
            oldCount++;
            continue;
        }
        ASSERT_EQ(counter, newCount == 0 ? 1u : lastNew + 1);
        lastNew = counter;
        newCount++;
    }
    EXPECT_GT(oldCount, 0u);
    EXPECT_GT(newCount, 0u);
}

// The receive thread reads the material without the gate: under a cold path that keeps
// re-keying, every read is one whole (token, key) pair, never half of one and half of the other.
TEST_F(SendPath, AMaterialReadRacingAReKeyIsNeverTorn) {
    const uint8_t tokenA[4] = {0xA1, 0xA2, 0xA3, 0xA4};
    const uint8_t tokenB[4] = {0xB1, 0xB2, 0xB3, 0xB4};
    uint8_t keyA[32];
    uint8_t keyB[32];
    memset(keyA, 0xAA, sizeof(keyA));
    memset(keyB, 0xBB, sizeof(keyB));
    std::atomic<bool> stop{false};
    std::thread rekeyer([&] {
        for (bool a = true; !stop.load(); a = !a) {
            dish_session::setConnectionParams(session, a ? tokenA : tokenB, a ? keyA : keyB, 1);
        }
    });
    size_t torn = 0;
    for (int i = 0; i < kTornReads; i++) {
        const dish_session::Material m = dish_session::readMaterial(*session);
        const bool isA = memcmp(m.token, tokenA, 4) == 0 && memcmp(m.key, keyA, 32) == 0;
        const bool isB = memcmp(m.token, tokenB, 4) == 0 && memcmp(m.key, keyB, 32) == 0;
        const bool isFirst = memcmp(m.token, wire_vectors::kToken, 4) == 0;
        if (!isA && !isB && !isFirst) torn++;
    }
    stop = true;
    rekeyer.join();
    EXPECT_EQ(torn, 0u);
}

TEST_F(SendPath, TheSocketPortPutsThePinnedBytesOnTheWire) {
    fake_satellite::Peer satellite;
    const int toSatellite = table.open("127.0.0.1", satellite.port());
    const dish_session::SessionRef s = table.find(toSatellite);
    const vector_session::Key key = vector_session::vectorKey();
    dish_session::setConnectionParams(s, wire_vectors::kToken, key.bytes, 1);
    s->counter.store(counterOf(bytesOf(wire_vectors::kHeartbeatPing)));
    EXPECT_TRUE(dish_send::sendEncrypted(s, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    EXPECT_EQ(satellite.receive(kReceiveTimeoutMs), bytesOf(wire_vectors::kHeartbeatPing));
    table.close(toSatellite);
}

namespace {

dish_send::XUSB_REPORT pinnedScreenReport() {
    dish_send::XUSB_REPORT report{};
    report.wButtons = 0xF00F;
    report.bLeftTrigger = 255;
    report.bRightTrigger = 1;
    report.sThumbLX = 32767;
    report.sThumbLY = -32768;
    report.sThumbRX = 0;
    report.sThumbRY = -1;
    return report;
}

// The pinned inner message with the protocol 4 tail: msgLen 17 and the word behind the report.
Bytes pinnedScreenInnerWithTail(const uint32_t extButtons) {
    Bytes expected = bytesOf(wire_vectors::kScreenGamepadInner);
    expected[3] = 0x11;
    expected.push_back((uint8_t)extButtons);
    expected.push_back((uint8_t)(extButtons >> 8));
    expected.push_back((uint8_t)(extButtons >> 16));
    expected.push_back((uint8_t)(extButtons >> 24));
    return expected;
}

} // namespace

TEST_F(SendPath, AReportOnAProtocol4SessionCarriesTheExtendedButtonsWordBehindTheReport) {
    session->protocolVersion.store(4);
    EXPECT_TRUE(dish_send::sendGamepadReport(session, 0, pinnedScreenReport(), 0x00001003u));
    const std::vector<Bytes> sent = sentBytes();
    ASSERT_EQ(sent.size(), 1u);
    EXPECT_EQ(openAsTheSatellite(sent[0]), pinnedScreenInnerWithTail(0x00001003u));
    EXPECT_EQ(session->sentByCtrl[0].load(), 1u);
}

TEST_F(SendPath, AReportOnASessionBeforeProtocol4IsThePinnedThirteenByteFrameWhateverTheWord) {
    for (int32_t version = 1; version < 4; version++) {
        session->protocolVersion.store(version);
        counterAt(bytesOf(wire_vectors::kScreenGamepad));
        EXPECT_TRUE(dish_send::sendGamepadReport(session, 0, pinnedScreenReport(), 0x00001FFFu));
        EXPECT_EQ(sentBytes(), std::vector<Bytes>{bytesOf(wire_vectors::kScreenGamepad)})
            << "protocol " << version;
    }
}

TEST_F(SendPath, EachStreamIsCountedUnderItsKindAndAPingUnderNone) {
    EXPECT_TRUE(dish_send::sendGamepadReport(session, 0, pinnedScreenReport(), 0));
    dish_send::sendMotion(session, 1, dish_send::MotionSample{{0, 0, 0}, {0, 0, 0}, 0});
    dish_send::sendBattery(session, 1, 50, 0);
    dish_send::sendTouchpadFrame(session, 1, gamepad::TouchpadState{}, false, false, 0, 0);
    EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    session->flushTx();
    EXPECT_EQ(session->sentByKind[dish_tally::SENT_INPUT].load(), 1u);
    EXPECT_EQ(session->sentByKind[dish_tally::SENT_MOTION].load(), 1u);
    EXPECT_EQ(session->sentByKind[dish_tally::SENT_BATTERY].load(), 1u);
    EXPECT_EQ(session->sentByKind[dish_tally::SENT_POINTER].load(), 1u);
    EXPECT_EQ(session->sentByKind[dish_tally::SENT_MIC].load(), 0u);
}

TEST_F(SendPath, AReportForASessionTheTableDoesNotKnowGoesNowhere) {
    EXPECT_FALSE(dish_send::sendGamepadReport(table.find(handle + 1), 0, pinnedScreenReport(), 1));
    EXPECT_TRUE(sentBytes().empty());
}

TEST_F(SendPath, Protocol5PointerSendsSessionScopedEighteenByteFrameWithoutBoundPads) {
    session->protocolVersion.store(5);
    gamepad::TouchpadState t;
    t.f0Active = true;
    t.clickDown = true;
    t.f0Id = 44;
    t.f0X = 111;
    t.f0Y = -222;
    EXPECT_TRUE(dish_send::sendPointerFrame(session, t, true, false, 0x3456789Au, -120));
    const std::vector<Bytes> sent = sentBytes();
    ASSERT_EQ(sent.size(), 1u);
    const Bytes inner = openAsTheSatellite(sent[0]);
    ASSERT_EQ(inner.size(), dish_wire::INNER_HEADER_BYTES + dish_wire::POINTER_PAYLOAD_BYTES);
    EXPECT_EQ(dish_bits::loadBe16(inner.data()), dish_wire::MSG_POINTER);
    EXPECT_EQ(dish_bits::loadBe16(inner.data() + 2), dish_wire::POINTER_PAYLOAD_BYTES);
    EXPECT_EQ(inner[4], dish_wire::TOUCHPAD_FLAG_F0);
    EXPECT_EQ(inner[5], dish_wire::TOUCHPAD_BUTTON_LEFT | dish_wire::TOUCHPAD_BUTTON_RIGHT);
    EXPECT_EQ(inner[6], 44);
    EXPECT_EQ(session->sentByKind[dish_tally::SENT_POINTER].load(), 1u);
}

TEST_F(SendPath, PointerFrameDoesNotSendBeforeProtocol5) {
    for (int32_t version = 1; version < 5; version++) {
        session->protocolVersion.store(version);
        EXPECT_FALSE(
            dish_send::sendPointerFrame(session, gamepad::TouchpadState{}, false, false, 1000u, 0))
            << "protocol " << version;
    }
    EXPECT_TRUE(sentBytes().empty());
}

TEST_F(SendPath, IdleDirectSendLeavesOnCallingThreadBeforeReturn) {
    EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    const std::vector<recording::Sent> sent = port.taken();
    ASSERT_EQ(sent.size(), 1u);
    EXPECT_EQ(sent[0].thread, std::this_thread::get_id());
}

TEST_F(SendPath, OverflowPastBoundHandsRemainderToSenderThreadAndCountsBatchDatagrams) {
    struct BurstContext {
        dish_session::SessionRef session;
        std::mutex mtx;
        std::vector<std::thread::id> threads;
        bool burstTriggered = false;
        bool sendThreeDatagramBatches = false;
        size_t totalToQueue = 0;
    };
    const auto runCase = [&](const bool threeDatagramBatches, const size_t batchesToQueue,
                             const size_t expectedOnCaller, const size_t expectedTotalDatagrams) {
        BurstContext ctx;
        ctx.session = session;
        ctx.sendThreeDatagramBatches = threeDatagramBatches;
        ctx.totalToQueue = batchesToQueue;
        session->setPort(dish_net::DatagramPort{
            [](void* raw, int, const uint8_t*, const size_t len, const sockaddr_in&) -> ssize_t {
                auto* c = static_cast<BurstContext*>(raw);
                bool trigger = false;
                {
                    std::lock_guard<std::mutex> lock(c->mtx);
                    c->threads.push_back(std::this_thread::get_id());
                    if (!c->burstTriggered) {
                        c->burstTriggered = true;
                        trigger = true;
                    }
                }
                if (trigger) {
                    for (size_t i = 0; i < c->totalToQueue; ++i) {
                        if (c->sendThreeDatagramBatches) {
                            dish_send::Framed batch[3];
                            dish_send::frameGamepadReport(batch[0], 4, 0, dish_send::XUSB_REPORT{},
                                                          0);
                            dish_send::frameMotion(
                                batch[1], 0, dish_send::MotionSample{{1, 2, 3}, {4, 5, 6}, 7});
                            dish_send::frame(batch[2], dish_wire::MSG_HEARTBEAT_PING, nullptr, 0);
                            EXPECT_EQ(dish_send::sendFramed(c->session, batch, 3), 3u);
                        } else {
                            EXPECT_TRUE(dish_send::sendEncrypted(
                                c->session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
                        }
                    }
                }
                return static_cast<ssize_t>(len);
            },
            &ctx,
        });

        const auto callerId = std::this_thread::get_id();
        if (threeDatagramBatches) {
            dish_send::Framed first[3];
            dish_send::frameGamepadReport(first[0], 4, 0, dish_send::XUSB_REPORT{}, 0);
            dish_send::frameMotion(first[1], 0, dish_send::MotionSample{{1, 2, 3}, {4, 5, 6}, 7});
            ASSERT_TRUE(dish_send::frame(first[2], dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
            EXPECT_EQ(dish_send::sendFramed(session, first, 3), 3u);
        } else {
            EXPECT_TRUE(
                dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
        }

        // Wait for the overflow sender thread to finish draining without calling flushTx().
        const auto deadline = std::chrono::steady_clock::now() + kWaitLimit;
        for (;;) {
            {
                std::lock_guard<std::mutex> lock(ctx.mtx);
                if (ctx.threads.size() >= expectedTotalDatagrams) break;
            }
            ASSERT_LT(std::chrono::steady_clock::now(), deadline);
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        }

        std::lock_guard<std::mutex> lock(ctx.mtx);
        ASSERT_EQ(ctx.threads.size(), expectedTotalDatagrams);
        size_t byCaller = 0;
        size_t bySender = 0;
        for (const std::thread::id id : ctx.threads) {
            if (id == callerId) {
                ++byCaller;
            } else {
                ++bySender;
            }
        }
        EXPECT_EQ(byCaller, expectedOnCaller);
        EXPECT_EQ(bySender, expectedTotalDatagrams - expectedOnCaller);
        port.attachTo(*session);
    };

    // Single-datagram entries: caller sends kMostPerCall (8), overflow sender drains the rest.
    constexpr size_t kMost = dish_session::SessionTxQueue::kMostPerCall;
    runCase(false, kMost * 2, kMost, 1 + kMost * 2);

    // 3-datagram DualSense batches: 3 batches = 9 datagrams >= kMostPerCall (8), so caller stops
    // after 3 batches (9 datagrams) instead of 8 batches (24 datagrams) (Review 36 Q9).
    runCase(true, 5, 9, 18);
}

TEST_F(SendPath, UnkeyedSessionRefusesSendsAndTransmitsNothingUnderZeroKey) {
    dish_session::SessionTable localTable;
    const int unkeyedHandle = localTable.open("127.0.0.1", 9);
    ASSERT_GT(unkeyedHandle, 0);
    const dish_session::SessionRef unkeyed = localTable.find(unkeyedHandle);
    recording::Port localPort;
    localPort.attachTo(*unkeyed);

    EXPECT_EQ(unkeyed->currentSessionEpoch(), 0u);
    EXPECT_FALSE(dish_send::sendEncrypted(unkeyed, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    EXPECT_FALSE(dish_send::sendDeferred(unkeyed, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    dish_send::Framed framed;
    ASSERT_TRUE(dish_send::frame(framed, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    EXPECT_EQ(dish_send::sendFramed(unkeyed, &framed, 1), 0u);

    // Defense in depth: even a synthetic non-zero epoch item injected directly into the ring before
    // the first setConnectionParams() must be dropped in sealAndSendItem().
    ASSERT_TRUE(unkeyed->tx->leave([](dish_session::TxItem& item) noexcept {
        item.sessionEpoch = 1U;
        item.audioEpoch = 0U;
        item.count = 1;
        item.flags = 0;
        item.meta[0] = dish_session::TxFrameMeta{0, 4, dish_wire::MSG_HEARTBEAT_PING, 0, 0};
        item.data[0] = 0x00;
        item.data[1] = 0x02;
        item.data[2] = 0x00;
        item.data[3] = 0x00;
    }));
    unkeyed->flushTx();
    EXPECT_TRUE(localPort.taken().empty());
    EXPECT_EQ(unkeyed->counter.load(), 1u);

    const vector_session::Key key = vector_session::vectorKey();
    dish_session::setConnectionParams(unkeyed, wire_vectors::kToken, key.bytes, 1);
    EXPECT_NE(unkeyed->currentSessionEpoch(), 0u);
    EXPECT_TRUE(dish_send::sendEncrypted(unkeyed, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    EXPECT_EQ(localPort.taken().size(), 1u);
    localTable.close(unkeyedHandle);
}

TEST_F(SendPath, PreCloseStragglersAndResidualItemsAcrossReopenTransmitNothing) {
    const uint32_t staleEpoch = session->currentSessionEpoch();
    ASSERT_NE(staleEpoch, 0u);
    dish_session::Session* const slotPtr = session.entry;
    table.close(handle);

    // Simulate >kMostPerCall pre-close stragglers landing in the ring after close() returned.
    constexpr size_t kStale = dish_session::SessionTxQueue::kMostPerCall * 3;
    for (size_t i = 0; i < kStale; ++i) {
        ASSERT_TRUE(slotPtr->tx->leave([staleEpoch](dish_session::TxItem& item) noexcept {
            item.sessionEpoch = staleEpoch;
            item.audioEpoch = 0U;
            item.count = 1;
            item.flags = 0;
            item.meta[0] = dish_session::TxFrameMeta{0, 4, dish_wire::MSG_HEARTBEAT_PING, 0, 0};
            item.data[0] = 0x00;
            item.data[1] = 0x02;
            item.data[2] = 0x00;
            item.data[3] = 0x00;
        }));
    }

    // Re-open the reused slot and key it: residual ring items must be discarded in open()'s
    // alone(), and any late straggler carrying the old sessionEpoch must also be dropped in
    // sealAndSendItem.
    handle = table.open("127.0.0.1", 9);
    ASSERT_GT(handle, 0);
    session = table.find(handle);
    ASSERT_EQ(session.entry, slotPtr);
    port.attachTo(*session);
    const vector_session::Key key = vector_session::vectorKey();
    dish_session::setConnectionParams(session, wire_vectors::kToken, key.bytes, 1);
    EXPECT_NE(session->currentSessionEpoch(), staleEpoch);
    EXPECT_TRUE(sentBytes().empty());

    ASSERT_TRUE(session->tx->leave([staleEpoch](dish_session::TxItem& item) noexcept {
        item.sessionEpoch = staleEpoch;
        item.audioEpoch = 0U;
        item.count = 1;
        item.flags = 0;
        item.meta[0] = dish_session::TxFrameMeta{0, 4, dish_wire::MSG_HEARTBEAT_PING, 0, 0};
    }));
    session->flushTx();
    EXPECT_TRUE(port.taken().empty());
    EXPECT_EQ(session->counter.load(), 1u);

    EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    const std::vector<Bytes> sent = sentBytes();
    ASSERT_EQ(sent.size(), 1u);
    EXPECT_EQ(counterOf(sent[0]), 1u);
}

TEST_F(SendPath, RepeatedOpenCloseCyclesAfterBurstsDrainHandoverTokens) {
    const vector_session::Key key = vector_session::vectorKey();
    for (int cycle = 0; cycle < 5; ++cycle) {
        for (size_t i = 0; i < dish_session::SessionTxQueue::kMostPerCall * 3; ++i) {
            EXPECT_TRUE(
                dish_send::sendDeferred(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
        }
        dish_session::Session* const slotPtr = session.entry;
        table.close(handle);
        EXPECT_FALSE(slotPtr->tx->tryConsumeHandOver());

        handle = table.open("127.0.0.1", 9);
        ASSERT_GT(handle, 0);
        session = table.find(handle);
        port.attachTo(*session);
        dish_session::setConnectionParams(session, wire_vectors::kToken, key.bytes, 1);
    }
}

TEST_F(SendPath, SendDeferredHeartbeatAndBatteryRunOnOverflowSenderThread) {
    const auto callerId = std::this_thread::get_id();
    ASSERT_TRUE(dish_send::sendHeartbeat(session));
    dish_send::sendBattery(session, 1, 75, 1);

    // Wait for the URGENT_AUDIO overflow sender thread to deliver both without calling flushTx().
    const auto deadline = std::chrono::steady_clock::now() + kWaitLimit;
    std::vector<recording::Sent> collected;
    while (collected.size() < 2 && std::chrono::steady_clock::now() < deadline) {
        for (recording::Sent& s : port.taken()) collected.push_back(std::move(s));
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    ASSERT_EQ(collected.size(), 2u);
    EXPECT_NE(collected[0].thread, callerId);
    EXPECT_NE(collected[1].thread, callerId);
    EXPECT_EQ(counterOf(collected[1].bytes), counterOf(collected[0].bytes) + 1);

    // Under contention, sendDeferred() returns immediately and preserves counter order.
    recording::HeldPort held;
    held.attachTo(*session);
    held.holdNext();
    std::thread holder([this] {
        EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    });
    ASSERT_TRUE(held.waitUntilHolding());
    EXPECT_TRUE(dish_send::sendDeferred(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    held.letGo();
    holder.join();
    session->flushTx();
    const std::vector<Bytes> sent = held.taken();
    ASSERT_EQ(sent.size(), 2u);
    EXPECT_EQ(counterOf(sent[1]), counterOf(sent[0]) + 1);
}

TEST_F(SendPath, OversizePayloadLatchesLogFlagAndRekeyResetsIt) {
    EXPECT_FALSE(session->oversizeLogged.load());
    const std::vector<uint8_t> huge(dish_wire::MAX_INNER_PAYLOAD_BYTES + 1, 0xAB);
    EXPECT_FALSE(dish_send::sendEncrypted(session, dish_wire::MSG_MIC_AUDIO, huge.data(),
                                          static_cast<uint16_t>(huge.size())));
    EXPECT_TRUE(session->oversizeLogged.load());
    EXPECT_FALSE(dish_send::sendEncrypted(session, dish_wire::MSG_MIC_AUDIO, nullptr, 4));
    EXPECT_TRUE(sentBytes().empty());

    const vector_session::Key key = vector_session::vectorKey();
    dish_session::setConnectionParams(session, wire_vectors::kToken, key.bytes, 1);
    EXPECT_FALSE(session->oversizeLogged.load());
}

// X-20: heartbeat timestamps lastPingNs and increments missedAcks BEFORE sending the ping so a
// fast or synchronous ACK pairs with the ping and clears missedAcks to 0 instead of racing it.
TEST_F(SendPath, HeartbeatStampsPingAndMissedAckBeforeSendingForSynchronousAck) {
    struct SyncAckContext {
        dish_session::SessionRef session;
        vector_session::Key key;
        recording::Feedback sink;
        std::atomic<int> acked{0};
    };
    SyncAckContext ctx{session, vector_session::vectorKey(), {}, {0}};
    session->setPort(dish_net::DatagramPort{
        [](void* raw, int, const uint8_t*, const size_t len, const sockaddr_in&) -> ssize_t {
            auto* c = static_cast<SyncAckContext*>(raw);
            const uint32_t seq = static_cast<uint32_t>(c->acked.fetch_add(1) + 1);
            const Bytes ack = fake_satellite::sealToClient(
                wire_vectors::kToken, c->key.bytes, seq, dish_wire::MSG_HEARTBEAT_ACK, nullptr, 0);
            dish_receive::handleDatagram(c->session, ack.data(), ack.size(), c->sink);
            return static_cast<ssize_t>(len);
        },
        &ctx,
    });

    hotpath::setEnabled(true);
    hotpath::clearRtt(session->rtt);
    const std::atomic<int> intervalMs{kFastHeartbeatMs};
    const dish_session::SessionRef s = session;
    s->heartbeat.start([s, &intervalMs] { dish_send::runHeartbeat(s, intervalMs); });
    const auto deadline = std::chrono::steady_clock::now() + kWaitLimit;
    while (ctx.acked.load() == 0 && std::chrono::steady_clock::now() < deadline) {
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    s->heartbeat.stop();
    s->flushTx();
    hotpath::setEnabled(false);

    ASSERT_GE(ctx.acked.load(), 1);
    EXPECT_GE(s->rtt.sampleCount(), 1u);
    EXPECT_GE(s->rtt.acks.load(), 1u);
    EXPECT_EQ(s->missedAcks.load(), 0);
    port.attachTo(*session);
}

// Review 36 Q9: queued MSG_MIC_AUDIO frames carry the audioEpoch they were encoded under and drop
// cleanly if audioEpoch advances before sealAndSendItem() runs.
TEST_F(SendPath, StaleMicFrameAcrossAudioEpochChangeDropsWithoutSpendingCounter) {
    // Pre-warm Opus encoder so the contended sendMicFrame does not allocate.
    const int16_t silence[dish_audio::AUDIO_FRAME_SAMPLES] = {};
    ASSERT_TRUE(dish_send::sendMicFrame(session, 2, silence));
    ASSERT_EQ(sentBytes().size(), 1u);

    recording::HeldPort held;
    held.attachTo(*session);
    held.holdNext();
    std::thread holder([this] {
        EXPECT_TRUE(dish_send::sendEncrypted(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    });
    ASSERT_TRUE(held.waitUntilHolding());
    const uint64_t counterAfterHolder = session->counter.load();

    // Queue a mic frame stamped with the current audioEpoch while the turn is held, then advance
    // audioEpoch before the holder drains the queued mic frame.
    ASSERT_TRUE(dish_send::sendMicFrame(session, 2, silence));
    session->audioEpoch.fetch_add(1, std::memory_order_release);

    held.letGo();
    holder.join();
    session->flushTx();

    const std::vector<Bytes> sent = held.taken();
    ASSERT_EQ(sent.size(), 1u);
    EXPECT_EQ(session->counter.load(), counterAfterHolder);
}

TEST_F(SendPath, ClosingSessionWipesKeyBytesFromMemory) {
    dish_session::SessionTable localTable;
    const int h = localTable.open("127.0.0.1", 9);
    ASSERT_GT(h, 0);
    const dish_session::SessionRef s = localTable.find(h);
    uint8_t secret[32];
    for (size_t i = 0; i < sizeof(secret); ++i) secret[i] = static_cast<uint8_t>(0xA1U + i);
    dish_session::setConnectionParams(s, wire_vectors::kToken, secret, 1);

    EXPECT_EQ(memcmp(s->senderMaterial.key, secret, sizeof(secret)), 0);
    localTable.close(h);

    bool allZero = true;
    for (const uint8_t b : s->senderMaterial.key) {
        if (b != 0U) allZero = false;
    }
    EXPECT_TRUE(allZero);
    const dish_session::Material cleared = dish_session::readMaterial(*s);
    for (const uint8_t b : cleared.key) EXPECT_EQ(b, 0U);
}
