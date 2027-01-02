// SPDX-License-Identifier: LGPL-3.0-or-later

#include "session_table.h"

#include <gtest/gtest.h>
#include <sodium.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <memory>
#include <new>
#include <thread>
#include <vector>

#include "send_path.h"
#include "wire_encoders.h"

namespace {

constexpr uint8_t kToken[4] = {9, 8, 7, 6};
constexpr int kSatellitePort = 9;
constexpr auto kHeartbeatSlice = std::chrono::milliseconds(10);

struct Key {
    uint8_t bytes[32];
};

Key keyOf(const uint8_t first) {
    Key key{};
    for (int i = 0; i < 32; i++) key.bytes[i] = (uint8_t)(first + i);
    return key;
}

class SodiumReady : public ::testing::Test {
  protected:
    static void SetUpTestSuite() { ASSERT_GE(sodium_init(), 0); }
};

using SessionTable = SodiumReady;

} // namespace

TEST_F(SessionTable, OpensSessionsUnderRisingHandlesAndFindsThem) {
    dish_session::SessionTable table;
    const int first = table.open("127.0.0.1", kSatellitePort);
    const int second = table.open("127.0.0.1", kSatellitePort);
    ASSERT_GT(first, 0);
    EXPECT_GT(second, first);
    const dish_session::SessionRef s = table.find(first);
    ASSERT_TRUE(s);
    const dish_session::Material m = dish_session::readMaterial(*s);
    EXPECT_EQ(m.handle, first);
    EXPECT_GE(m.sock, 0);
    EXPECT_EQ(m.dest.sin_port, htons(kSatellitePort));
    EXPECT_NE(table.find(second).entry, s.entry);
    EXPECT_TRUE(table.stillOpen(s));
}

TEST_F(SessionTable, RefusesAnAddressThatIsNotAnIpv4Literal) {
    dish_session::SessionTable table;
    EXPECT_EQ(table.open("::1", kSatellitePort), -1);
    EXPECT_EQ(table.open("satellite.local", kSatellitePort), -1);
    EXPECT_FALSE(table.find(1));
}

TEST_F(SessionTable, ClosingASessionRetiresItForEveryoneStillHoldingIt) {
    dish_session::SessionTable table;
    const int handle = table.open("127.0.0.1", kSatellitePort);
    const dish_session::SessionRef held = table.find(handle);
    const uint32_t epochBefore = held->audioEpoch.load();
    held->heartbeat.start([held] {
        while (held->heartbeat.running()) std::this_thread::sleep_for(kHeartbeatSlice);
    });
    table.close(handle);
    EXPECT_FALSE(table.find(handle));
    EXPECT_FALSE(table.stillOpen(held));
    const dish_session::Material m = dish_session::readMaterial(*held);
    EXPECT_EQ(m.handle, 0);
    EXPECT_EQ(m.sock, -1);
    EXPECT_EQ(held->audioHandle.load(), 0);
    EXPECT_GT(held->audioEpoch.load(), epochBefore);
    EXPECT_FALSE(held->heartbeat.running());
    EXPECT_FALSE(dish_send::sendEncrypted(held, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
    table.close(handle);
}

TEST_F(SessionTable, NewConnectionParamsRestartTheCountersTheGuardAndTheAudio) {
    dish_session::SessionTable table;
    const int handle = table.open("127.0.0.1", kSatellitePort);
    const dish_session::SessionRef s = table.find(handle);
    s->counter.store(77);
    s->lastRxCounter.store(55);
    s->missedAcks.store(3);
    s->connectionAlive.store(false);
    s->heartbeatAck.store(dish_session::packHeartbeatAck(true, 2, 5, 6));
    s->closeReason.store(2);
    const uint32_t epochBefore = s->audioEpoch.load();

    const Key key = keyOf(0x30);
    dish_session::setConnectionParams(s, kToken, key.bytes, 2);

    const dish_session::Material m = dish_session::readMaterial(*s);
    EXPECT_EQ(memcmp(m.token, kToken, 4), 0);
    EXPECT_EQ(memcmp(m.key, key.bytes, 32), 0);
    EXPECT_EQ(m.handle, handle);
    EXPECT_EQ(s->counter.load(), 1u);
    EXPECT_EQ(s->lastRxCounter.load(), 0u);
    EXPECT_EQ(s->missedAcks.load(), 0);
    EXPECT_TRUE(s->connectionAlive.load());
    const uint64_t packed = s->heartbeatAck.load();
    EXPECT_EQ(packed, 0u);
    EXPECT_EQ(dish_session::heartbeatAckServerEpoch(packed), -1);
    EXPECT_EQ(dish_session::heartbeatAckActiveBitmap(packed), -1);
    EXPECT_EQ(dish_session::heartbeatAckVigemAvailable(packed), -1);
    EXPECT_EQ(dish_session::heartbeatAckActiveControllers(packed), -1);
    EXPECT_EQ(s->closeReason.load(), -1);
    EXPECT_EQ(s->protocolVersion.load(), 2);
    EXPECT_GT(s->audioEpoch.load(), epochBefore);
}

TEST_F(SessionTable, ParamsForAClosedSessionChangeNothing) {
    dish_session::SessionTable table;
    const int handle = table.open("127.0.0.1", kSatellitePort);
    const dish_session::SessionRef stale = table.find(handle);
    table.close(handle);
    const Key key = keyOf(0x40);
    dish_session::setConnectionParams(stale, kToken, key.bytes, 2);
    const dish_session::Material m = dish_session::readMaterial(*stale);
    EXPECT_EQ(m.handle, 0);
    EXPECT_NE(memcmp(m.key, key.bytes, 32), 0);
}

TEST_F(SessionTable, ClearingTheRttWindowsReachesEverySession) {
    dish_session::SessionTable table;
    const int a = table.open("127.0.0.1", kSatellitePort);
    const int b = table.open("127.0.0.1", kSatellitePort);
    hotpath::setEnabled(true);
    hotpath::addRttSample(&table.find(a)->rtt, 1000, 2000);
    hotpath::addRttSample(&table.find(b)->rtt, 1000, 2000);
    hotpath::setEnabled(false);
    ASSERT_EQ(table.find(a)->rtt.sampleCount(), 1u);
    table.clearRtt();
    EXPECT_EQ(table.find(a)->rtt.sampleCount(), 0u);
    EXPECT_EQ(table.find(b)->rtt.sampleCount(), 0u);
}

TEST_F(SessionTable, AFullTableRefusesTheNextSessionUntilOneCloses) {
    dish_session::SessionTable table;
    std::vector<int> handles;
    for (size_t i = 0; i < dish_session::MAX_SESSIONS; i++) {
        handles.push_back(table.open("127.0.0.1", kSatellitePort));
        ASSERT_GT(handles.back(), 0);
    }
    EXPECT_EQ(table.open("127.0.0.1", kSatellitePort), -1);
    const dish_session::SessionRef closing = table.find(handles[3]);
    table.close(handles[3]);
    const int next = table.open("127.0.0.1", kSatellitePort);
    ASSERT_GT(next, handles.back());
    EXPECT_EQ(table.find(next).entry, closing.entry);
    EXPECT_FALSE(table.find(handles[3]));
    EXPECT_FALSE(table.stillOpen(closing));
}

// A session in an entry an earlier one used starts from nothing the earlier one left behind.
TEST_F(SessionTable, ASessionInAReusedEntryStartsFresh) {
    dish_session::SessionTable table;
    const int first = table.open("127.0.0.1", kSatellitePort);
    const dish_session::SessionRef old = table.find(first);
    old->counter.store(900);
    old->missedAcks.store(4);
    old->connectionAlive.store(false);
    old->closeReason.store(1);
    old->sentByCtrl[2].store(11);
    old->sentByKind[dish_tally::SENT_BATTERY].store(5);
    old->receivedByKind[dish_tally::RECEIVED_RUMBLE].store(6);
    old->protocolVersion.store(3);
    const uint32_t oldEpoch = old->audioEpoch.load();
    table.close(first);
    const int second = table.open("127.0.0.1", kSatellitePort);
    const dish_session::SessionRef s = table.find(second);
    ASSERT_EQ(s.entry, old.entry);
    EXPECT_EQ(s->counter.load(), 1u);
    EXPECT_EQ(s->missedAcks.load(), 0);
    EXPECT_TRUE(s->connectionAlive.load());
    EXPECT_EQ(s->closeReason.load(), -1);
    EXPECT_EQ(s->sentByCtrl[2].load(), 0u);
    EXPECT_EQ(s->sentByKind[dish_tally::SENT_BATTERY].load(), 0u);
    EXPECT_EQ(s->receivedByKind[dish_tally::RECEIVED_RUMBLE].load(), 0u);
    EXPECT_EQ(s->protocolVersion.load(), 1);
    EXPECT_EQ(s->audioHandle.load(), second);
    EXPECT_GT(s->audioEpoch.load(), oldEpoch);
}

TEST_F(SessionTable, TheScreenGrantAndItsEpochEndWithTheSessionsKeys) {
    dish_session::SessionTable table;
    const int handle = table.open("127.0.0.1", kSatellitePort);
    const dish_session::SessionRef s = table.find(handle);
    ASSERT_TRUE(s);
    EXPECT_FALSE(dish_session::screenEpochOf(*s).granted);
    dish_session::setScreenEpoch(s, true, 0xFFFFFFFFu);
    EXPECT_TRUE(dish_session::screenEpochOf(*s).granted);
    EXPECT_EQ(dish_session::screenEpochOf(*s).epoch, 0xFFFFFFFFu);

    const uint8_t token[4] = {1, 2, 3, 4};
    const uint8_t key[32] = {};
    dish_session::setConnectionParams(s, token, key, dish_wire::PROTOCOL_VERSION_SCREEN);
    EXPECT_FALSE(dish_session::screenEpochOf(*s).granted);
    EXPECT_EQ(dish_session::screenEpochOf(*s).epoch, 0u);

    dish_session::setScreenEpoch(s, true, 5U);
    table.close(handle);
    const int next = table.open("127.0.0.1", kSatellitePort);
    EXPECT_FALSE(dish_session::screenEpochOf(*table.find(next)).granted);
    dish_session::setScreenEpoch(s, true, 6U);
    EXPECT_FALSE(dish_session::screenEpochOf(*table.find(next)).granted)
        << "a reference to the closed session changes nothing";
}

TEST_F(SessionTable, ConcurrentBackToBackControlBarriersCompleteStrictlyBeforeReturn) {
    dish_session::SessionTable table;
    const int handle = table.open("127.0.0.1", kSatellitePort);
    const dish_session::SessionRef s = table.find(handle);
    ASSERT_TRUE(s);
    const uint8_t token[4] = {1, 2, 3, 4};
    uint8_t key[32] = {};
    for (uint8_t i = 0; i < 32; ++i) key[i] = i;
    dish_session::setConnectionParams(s, token, key, dish_wire::PROTOCOL_VERSION_SCREEN);

    std::atomic<bool> stopData{false};
    std::thread producer([&] {
        while (!stopData.load(std::memory_order_relaxed)) { dish_send::sendHeartbeat(s); }
    });

    // Back-to-back observer install -> data -> uninstall -> immediate context destruction exercises
    // both the Dekker wakeup handshake and the while(!done()) surplus-token guard under TSan.
    for (int round = 0; round < 60; ++round) {
        auto ctx = std::make_unique<std::atomic<int>>(0);
        auto* rawCtx = ctx.get();
        s->setObserver(dish_session::SendObserver{
            [](void* c, uint16_t, uint8_t, uint8_t, uint8_t, bool, bool, int64_t, int64_t) {
                static_cast<std::atomic<int>*>(c)->fetch_add(1, std::memory_order_relaxed);
            },
            rawCtx,
        });
        dish_send::sendHeartbeat(s);
        s->flushTx();
        s->setObserver(dish_session::SendObserver{});
        // Clearing must be strictly completed on the sender thread before ctx is freed.
        ctx.reset();

        key[0] = static_cast<uint8_t>(round);
        dish_session::setConnectionParams(s, token, key, dish_wire::PROTOCOL_VERSION_SCREEN);
    }

    stopData.store(true, std::memory_order_relaxed);
    producer.join();
    table.close(handle);
}

TEST_F(SessionTable, ConcurrentMicRouteHandoffIsRaceFreeOnSameSlot) {
    dish_session::SessionTable table;
    const int handle = table.open("127.0.0.1", kSatellitePort);
    const dish_session::SessionRef s = table.find(handle);
    ASSERT_TRUE(s);
    const uint8_t token[4] = {9, 8, 7, 6};
    const uint8_t key[32] = {1};
    dish_session::setConnectionParams(s, token, key, dish_wire::PROTOCOL_VERSION_SCREEN);

    int16_t pcm[dish_audio::AUDIO_FRAME_SAMPLES] = {};
    for (size_t i = 0; i < dish_audio::AUDIO_FRAME_SAMPLES; ++i) {
        pcm[i] = static_cast<int16_t>((i * 19) & 0x0FFF);
    }
    std::atomic<int> sent{0};
    auto worker = [&] {
        for (int i = 0; i < 60; ++i) {
            if (dish_send::sendMicFrame(s, 0, pcm)) sent.fetch_add(1, std::memory_order_relaxed);
        }
    };
    std::thread t1(worker);
    std::thread t2(worker);
    t1.join();
    t2.join();
    EXPECT_GT(sent.load(), 0);
    table.close(handle);
}

TEST_F(SessionTable, DestroyingASessionWipesItsKeyBytesFromMemory) {
    alignas(dish_session::Session) unsigned char storage[sizeof(dish_session::Session)]{};
    auto* s = new (storage) dish_session::Session();
    uint8_t secret[32];
    for (size_t i = 0; i < sizeof(secret); ++i) secret[i] = static_cast<uint8_t>(0xB1U + i);
    memcpy(s->senderMaterial.key, secret, sizeof(secret));

    const unsigned char* const found =
        std::search(storage, storage + sizeof(storage), secret, secret + sizeof(secret));
    ASSERT_NE(found, storage + sizeof(storage));
    const size_t keyOffset = static_cast<size_t>(found - storage);

    s->~Session();
    bool allZero = true;
    for (size_t i = 0; i < sizeof(secret); ++i) {
        if (storage[keyOffset + i] != 0U) allZero = false;
    }
    EXPECT_TRUE(allZero);
}
