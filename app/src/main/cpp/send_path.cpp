// SPDX-License-Identifier: LGPL-3.0-or-later

#include "send_path.h"

#include <string.h>
#include <unistd.h>

#include "audio_codec.h"
#include "bits.h"
#include "hotpath_latency.h"
#include "log_port.h"
#include "send_counter.h"

namespace dish_send {

using dish_session::Session;
using dish_session::SessionRef;
using dish_session::TX_BUFFER_BYTES;
using dish_session::TX_MAX_BATCH;
using dish_session::TxFrameMeta;
using dish_session::TxItem;

namespace {

// stage-2: the round-trip clock starts here, on this session's own clock.
void armLatencyPing(Session& s) {
    if (!hotpath::enabled()) return;
    const int64_t now = hotpath::nowMonotonicNs();
    if (!hotpath::shouldArmPing(s.lastPingNs.load(std::memory_order_relaxed), now)) return;
    s.lastPingNs.store(now, std::memory_order_relaxed);
}

// Every ping counts as missed until its ACK clears the counter; enough in a row is a dead link.
void countMissedAck(Session& s, const int intervalMs) {
    const int missMax = HEARTBEAT_DEATH_TIMEOUT_MS / intervalMs;
    const bool isDead = s.missedAcks.fetch_add(1, std::memory_order_relaxed) + 1 >= missMax;
    if (!isDead) return;
    dish_log::error("Missed %d heartbeat ACKs, connection dead", missMax);
    s.connectionAlive.store(false, std::memory_order_relaxed);
}

// Slept in slices so a stop is observed well before the next interval is up.
constexpr int kHeartbeatSliceMs = 50;

void sleepUntilNextHeartbeat(Session& s, const int intervalMs) {
    for (int i = 0; i < intervalMs / kHeartbeatSliceMs; i++) {
        if (!s.heartbeat.running()) break;
        usleep(kHeartbeatSliceMs * 1000);
    }
}

void noteOversize(Session& s, const uint16_t msgType, const size_t size) noexcept {
    if (!s.oversizeLogged.exchange(true, std::memory_order_relaxed)) {
        dish_log::error("send: refusing oversize payload (%u > %u bytes, msgType 0x%04X)",
                        static_cast<unsigned>(size),
                        static_cast<unsigned>(dish_wire::MAX_INNER_PAYLOAD_BYTES),
                        static_cast<unsigned>(msgType));
    }
}

bool pushChunk(Session& s, const uint32_t sessionEpoch, const uint32_t audioEpoch,
               const Framed* datagrams, const size_t count) noexcept {
    const bool observe = s.observeEnabled.load(std::memory_order_relaxed);
    return s.tx->leave([&](TxItem& item) noexcept {
        item.sessionEpoch = sessionEpoch;
        item.audioEpoch = audioEpoch;
        item.count = static_cast<uint8_t>(count);
        uint8_t itemFlags = 0U;
        size_t offset = 0;
        for (size_t i = 0; i < count; ++i) {
            const Framed& d = datagrams[i];
            TxFrameMeta& meta = item.meta[i];
            meta.offset = static_cast<uint16_t>(offset);
            meta.innerLen = d.innerLen;
            meta.msgType = d.msgType;
            meta.controller = d.controller;
            meta.flags = TxFrameMeta::packFlags(static_cast<uint8_t>(d.tally), d.closesStage1);
            memcpy(item.data + offset, d.inner, d.innerLen);
            offset += d.innerLen;
            if (d.closesStage1 && (itemFlags & dish_session::TX_ITEM_HAS_STAGE1) == 0U &&
                hotpath::takePendingStage1(item.stage1DeviceId, item.stage1ReapNs)) {
                itemFlags |= dish_session::TX_ITEM_HAS_STAGE1;
            }
        }
        if (observe) {
            item.enqueuedNs = hotpath::nowMonotonicNs();
            itemFlags |= dish_session::TX_ITEM_HAS_ENQUEUED_NS;
        }
        item.flags = itemFlags;
    });
}

size_t enqueueAndDispatch(const SessionRef& ref, const Framed* datagrams, const size_t count,
                          const uint32_t audioEpoch, const bool deferred) noexcept {
    if (!ref || datagrams == nullptr || count == 0) return 0;
    Session& s = *ref.entry;
    if (!s.open.load(std::memory_order_acquire) || !s.tx) return 0;
    const uint64_t stamp = s.sessionStamp.load(std::memory_order_acquire);
    const uint32_t sessionEpoch = dish_session::sessionStampEpoch(stamp);
    if (dish_session::sessionStampHandle(stamp) != ref.handle || sessionEpoch == 0U) return 0;
    if (s.counter.load(std::memory_order_acquire) > dish_counter::kCounterMaxWire) return 0;

    size_t accepted = 0;
    size_t pos = 0;
    while (pos < count) {
        size_t chunkCount = 0;
        size_t chunkBytes = 0;
        while (pos + chunkCount < count && chunkCount < TX_MAX_BATCH) {
            const Framed& d = datagrams[pos + chunkCount];
            const size_t len = d.innerLen;
            if (len > TX_BUFFER_BYTES) {
                noteOversize(s, d.msgType,
                             len > dish_wire::INNER_HEADER_BYTES
                                 ? len - dish_wire::INNER_HEADER_BYTES
                                 : len);
                return accepted;
            }
            if (chunkCount > 0 && chunkBytes + len > TX_BUFFER_BYTES) break;
            chunkBytes += len;
            chunkCount++;
        }
        if (chunkCount == 0) break;
        if (!pushChunk(s, sessionEpoch, audioEpoch, datagrams + pos, chunkCount)) break;
        if (deferred) {
            s.tx->handOver();
        } else {
            dish_session::sendOnThisThread(s);
        }
        accepted += chunkCount;
        pos += chunkCount;
    }
    return accepted;
}

bool frameChecked(const SessionRef& session, Framed& out, const uint16_t msgType,
                  const uint8_t* payload, const uint16_t payloadLen) noexcept {
    if (payload == nullptr && payloadLen > 0) return false;
    if (!frame(out, msgType, payload, payloadLen)) {
        if (session) noteOversize(*session, msgType, payloadLen);
        return false;
    }
    return true;
}

} // namespace

bool frame(Framed& out, const uint16_t msgType, const uint8_t* payload, const uint16_t payloadLen) {
    // Sized from the contract's datagram ceiling, not from the message set:
    // MSG_MIC_AUDIO carries a whole Opus packet, and the bound has to hold
    // structurally rather than by what today's senders happen to emit.
    if (payload == nullptr && payloadLen > 0) return false;
    if (!dish_wire::innerPayloadFits(payloadLen)) return false;
    dish_bits::storeBe16(out.inner, msgType);
    dish_bits::storeBe16(out.inner + 2, payloadLen);
    if (payloadLen > 0) memcpy(out.inner + 4, payload, payloadLen);
    out.msgType = msgType;
    out.innerLen = static_cast<uint16_t>(dish_wire::INNER_HEADER_BYTES + payloadLen);
    return true;
}

size_t sendFramed(const SessionRef& ref, const Framed* datagrams, const size_t count) {
    return enqueueAndDispatch(ref, datagrams, count, 0U, false);
}

size_t sendFramedDeferred(const SessionRef& ref, const Framed* datagrams, const size_t count) {
    return enqueueAndDispatch(ref, datagrams, count, 0U, true);
}

bool sendEncrypted(const SessionRef& session, const uint16_t msgType, const uint8_t* payload,
                   const uint16_t payloadLen) {
    Framed d;
    if (!frameChecked(session, d, msgType, payload, payloadLen)) return false;
    return sendFramed(session, &d, 1) == 1;
}

bool sendDeferred(const SessionRef& session, const uint16_t msgType, const uint8_t* payload,
                  const uint16_t payloadLen) {
    Framed d;
    if (!frameChecked(session, d, msgType, payload, payloadLen)) return false;
    return sendFramedDeferred(session, &d, 1) == 1;
}

XUSB_REPORT xusbReportOf(const gamepad::DeviceState& s) {
    XUSB_REPORT r{};
    r.wButtons = s.wButtons;
    r.bLeftTrigger = s.bLT;
    r.bRightTrigger = s.bRT;
    r.sThumbLX = s.sLX;
    r.sThumbLY = s.sLY;
    r.sThumbRX = s.sRX;
    r.sThumbRY = s.sRY;
    return r;
}

// The satellite takes the pad state as a wire XUSB report, straight out of the stack: one slot
// byte then the report, then the protocol 4 tail, no allocation on the per-packet path.
void frameGamepadReport(Framed& out, const int32_t protocolVersion, const int controllerIndex,
                        const XUSB_REPORT& report, const uint32_t extButtons) {
    uint8_t payload[dish_wire::GAMEPAD_V4_PAYLOAD_BYTES];
    payload[0] = dish_bits::lowByte(controllerIndex);
    memcpy(payload + 1, &report, sizeof(report));
    const size_t payloadLen = dish_wire::encodeGamepadTail(payload, protocolVersion, extButtons);
    frame(out, dish_wire::MSG_GAMEPAD_DATA, payload, (uint16_t)payloadLen);
    out.tally = Tally::Gamepad;
    out.controller = dish_bits::lowByte(dish_session::controllerSlot(controllerIndex));
}

bool sendGamepadReport(const SessionRef& session, const int controllerIndex,
                       const XUSB_REPORT& report, const uint32_t extButtons) {
    if (!session) return false;
    Framed d;
    frameGamepadReport(d, session->protocolVersion.load(std::memory_order_relaxed), controllerIndex,
                       report, extButtons);
    return sendFramed(session, &d, 1) == 1;
}

void frameMotion(Framed& out, const int controllerIndex, const MotionSample& m) {
    uint8_t payload[dish_wire::MOTION_PAYLOAD_BYTES];
    dish_wire::encodeMotionPayload(payload, dish_bits::lowByte(controllerIndex), m.gyro[0],
                                   m.gyro[1], m.gyro[2], m.accel[0], m.accel[1], m.accel[2],
                                   m.timestampDeltaUs);
    frame(out, dish_wire::MSG_MOTION, payload, sizeof(payload));
    out.tally = Tally::Motion;
    out.controller = dish_bits::lowByte(dish_session::controllerSlot(controllerIndex));
}

void sendMotion(const SessionRef& session, const int controllerIndex, const MotionSample& m) {
    Framed d;
    frameMotion(d, controllerIndex, m);
    sendFramed(session, &d, 1);
}

void sendBattery(const SessionRef& session, const int controllerIndex, const int level,
                 const int status) {
    uint8_t payload[dish_wire::BATTERY_PAYLOAD_BYTES];
    dish_wire::encodeBatteryPayload(payload, dish_bits::lowByte(controllerIndex),
                                    dish_bits::lowByte(level), dish_bits::lowByte(status));
    // Battery updates may arrive from background/IO threads; defer so they never hold the send
    // turn ahead of URGENT_AUDIO input threads (N3).
    sendDeferred(session, dish_wire::MSG_BATTERY, payload, sizeof(payload));
}

void frameTouchpad(Framed& out, const int32_t protocolVersion, const uint8_t idx,
                   const gamepad::TouchpadState& t, const bool rightPressed,
                   const bool middlePressed, const uint32_t eventTimeMs,
                   const int16_t scrollDelta) {
    uint8_t payload[dish_wire::TOUCHPAD_V2_PAYLOAD_BYTES];
    if (protocolVersion >= dish_wire::PROTOCOL_VERSION_TOUCHPAD_V2) {
        dish_wire::encodeTouchpadPayloadV2(payload, idx, t.f0Active, t.f1Active, t.clickDown,
                                           rightPressed, middlePressed, t.f0Id, t.f0X, t.f0Y,
                                           t.f1Id, t.f1X, t.f1Y, eventTimeMs, scrollDelta);
        frame(out, dish_wire::MSG_TOUCHPAD, payload, dish_wire::TOUCHPAD_V2_PAYLOAD_BYTES);
        return;
    }
    dish_wire::encodeTouchpadPayloadV1(payload, idx, t.f0Active, t.f1Active, t.clickDown, t.f0Id,
                                       t.f0X, t.f0Y, t.f1Id, t.f1X, t.f1Y, eventTimeMs);
    frame(out, dish_wire::MSG_TOUCHPAD, payload, dish_wire::TOUCHPAD_V1_PAYLOAD_BYTES);
}

void sendTouchpadFrame(const SessionRef& session, const uint8_t idx,
                       const gamepad::TouchpadState& t, const bool rightPressed,
                       const bool middlePressed, const uint32_t eventTimeMs,
                       const int16_t scrollDelta) {
    if (!session) return;
    Framed d;
    frameTouchpad(d, session->protocolVersion.load(std::memory_order_relaxed), idx, t, rightPressed,
                  middlePressed, eventTimeMs, scrollDelta);
    sendFramed(session, &d, 1);
}

void framePointer(Framed& out, const gamepad::TouchpadState& t, const bool rightPressed,
                  const bool middlePressed, const uint32_t eventTimeMs, const int16_t scrollDelta) {
    uint8_t payload[dish_wire::POINTER_PAYLOAD_BYTES];
    dish_wire::encodePointerPayload(payload, t.f0Active, t.f1Active, t.clickDown, rightPressed,
                                    middlePressed, t.f0Id, t.f0X, t.f0Y, t.f1Id, t.f1X, t.f1Y,
                                    eventTimeMs, scrollDelta);
    frame(out, dish_wire::MSG_POINTER, payload, dish_wire::POINTER_PAYLOAD_BYTES);
}

bool sendPointerFrame(const SessionRef& session, const gamepad::TouchpadState& t,
                      const bool rightPressed, const bool middlePressed, const uint32_t eventTimeMs,
                      const int16_t scrollDelta) {
    if (!session) return false;
    const int32_t version = session->protocolVersion.load(std::memory_order_relaxed);
    if (version < dish_wire::PROTOCOL_VERSION_SESSION_POINTER) return false;
    Framed d;
    framePointer(d, t, rightPressed, middlePressed, eventTimeMs, scrollDelta);
    return sendFramed(session, &d, 1) == 1;
}

bool sendPointerV7Frame(const SessionRef& session, const gamepad::TouchpadState& t,
                        const bool rightPressed, const bool middlePressed,
                        const uint32_t eventTimeMs, const int16_t scrollV, const int16_t scrollH,
                        const uint32_t eventTimeUs) {
    if (!session) return false;
    const int32_t version = session->protocolVersion.load(std::memory_order_relaxed);
    if (version < dish_wire::PROTOCOL_VERSION_SESSION_POINTER) return false;
    if (version < dish_wire::PROTOCOL_VERSION_V7) {
        return sendPointerFrame(session, t, rightPressed, middlePressed, eventTimeMs, scrollV);
    }
    uint8_t payload[dish_wire::POINTER_V7_PAYLOAD_BYTES];
    dish_wire::encodePointerPayloadV7(payload, t.f0Active, t.f1Active, t.clickDown, rightPressed,
                                      middlePressed, t.f0Id, t.f0X, t.f0Y, t.f1Id, t.f1X, t.f1Y,
                                      eventTimeMs, scrollV, scrollH, eventTimeUs);
    return sendEncrypted(session, dish_wire::MSG_POINTER, payload, sizeof(payload));
}

static bool supportsProtocol7(const SessionRef& session) {
    return session && session->protocolVersion.load(std::memory_order_relaxed) >=
                          dish_wire::PROTOCOL_VERSION_V7;
}

bool sendKeyboard(const SessionRef& session, const uint16_t hidUsage, const uint8_t flags,
                  const uint8_t modifiers, const uint16_t seq, const uint32_t eventTimeUs) {
    if (!supportsProtocol7(session)) return false;
    uint8_t payload[dish_wire::KEYBOARD_PAYLOAD_BYTES];
    dish_wire::encodeKeyboardPayload(payload, hidUsage, flags, modifiers, seq, eventTimeUs);
    return sendEncrypted(session, dish_wire::MSG_KEYBOARD, payload, sizeof(payload));
}

bool sendText(const SessionRef& session, const uint16_t seq, const uint8_t* utf8,
              const size_t utf8Len) {
    if (!supportsProtocol7(session)) return false;
    uint8_t payload[dish_wire::TEXT_HEADER_BYTES + dish_wire::TEXT_MAX_UTF8_BYTES];
    const size_t n = dish_wire::encodeTextPayload(payload, seq, utf8, utf8Len);
    if (n == 0) return false;
    return sendEncrypted(session, dish_wire::MSG_TEXT, payload, static_cast<uint16_t>(n));
}

bool sendPointerAbs(const SessionRef& session, const uint16_t normX, const uint16_t normY,
                    const uint8_t buttons, const uint8_t flags, const int16_t wheelV,
                    const int16_t wheelH, const uint16_t seq, const uint32_t eventTimeUs) {
    if (!supportsProtocol7(session)) return false;
    uint8_t payload[dish_wire::POINTER_ABS_PAYLOAD_BYTES];
    dish_wire::encodePointerAbsPayload(payload, normX, normY, buttons, flags, wheelV, wheelH, seq,
                                       eventTimeUs);
    return sendEncrypted(session, dish_wire::MSG_POINTER_ABS, payload, sizeof(payload));
}

bool sendPointerRel(const SessionRef& session, const int16_t dx, const int16_t dy,
                    const uint8_t buttons, const uint8_t flags, const int16_t wheelV,
                    const int16_t wheelH, const uint32_t eventTimeUs) {
    if (!supportsProtocol7(session)) return false;
    uint8_t payload[dish_wire::POINTER_REL_PAYLOAD_BYTES];
    dish_wire::encodePointerRelPayload(payload, dx, dy, buttons, flags, wheelV, wheelH,
                                       eventTimeUs);
    return sendEncrypted(session, dish_wire::MSG_POINTER_REL, payload, sizeof(payload));
}

bool sendTouch(const SessionRef& session, const uint8_t flags,
               const dish_wire::TouchContactWire* contacts, const size_t count) {
    if (!supportsProtocol7(session)) return false;
    uint8_t payload[dish_wire::TOUCH_HEADER_BYTES +
                    dish_wire::TOUCH_MAX_CONTACTS * dish_wire::TOUCH_CONTACT_BYTES];
    const size_t n = dish_wire::encodeTouchPayload(payload, flags, contacts, count);
    if (n == 0) return false;
    return sendEncrypted(session, dish_wire::MSG_TOUCH, payload, static_cast<uint16_t>(n));
}

bool sendPen(const SessionRef& session, const uint8_t eventType, const uint8_t toolAndBtns,
             const uint16_t normX, const uint16_t normY, const uint16_t pressure,
             const int16_t tiltXDeg, const int16_t tiltYDeg, const uint16_t rotationDeg,
             const uint32_t eventTimeUs) {
    if (!supportsProtocol7(session)) return false;
    uint8_t payload[dish_wire::PEN_PAYLOAD_BYTES];
    dish_wire::encodePenPayload(payload, eventType, toolAndBtns, normX, normY, pressure, tiltXDeg,
                                tiltYDeg, rotationDeg, eventTimeUs);
    return sendEncrypted(session, dish_wire::MSG_PEN, payload, sizeof(payload));
}

bool sendClipboard(const SessionRef& session, const uint32_t transferId, const uint16_t chunkIdx,
                   const uint16_t chunkTotal, const uint8_t flags, const uint8_t mimeType,
                   const uint8_t* chunk, const size_t chunkLen) {
    if (!supportsProtocol7(session)) return false;
    uint8_t payload[dish_wire::CLIPBOARD_HEADER_BYTES + dish_wire::CLIPBOARD_MAX_CHUNK_BYTES];
    const size_t n = dish_wire::encodeClipboardPayload(payload, transferId, chunkIdx, chunkTotal,
                                                       flags, mimeType, chunk, chunkLen);
    if (n == 0) return false;
    return sendEncrypted(session, dish_wire::MSG_CLIPBOARD, payload, static_cast<uint16_t>(n));
}

bool sendSessionMode(const SessionRef& session, const dish_wire::SessionModePayload& mode) {
    if (!supportsProtocol7(session)) return false;
    uint8_t payload[dish_wire::SESSION_MODE_PAYLOAD_BYTES];
    dish_wire::encodeSessionModePayload(payload, mode);
    return sendEncrypted(session, dish_wire::MSG_SESSION_MODE, payload, sizeof(payload));
}

namespace {

class MicSlotGuard {
  public:
    explicit MicSlotGuard(std::atomic<bool>& flag) noexcept
        : flag_(flag), owned_(!flag.exchange(true, std::memory_order_acq_rel)) {}
    ~MicSlotGuard() {
        if (owned_) flag_.store(false, std::memory_order_release);
    }
    MicSlotGuard(const MicSlotGuard&) = delete;
    MicSlotGuard& operator=(const MicSlotGuard&) = delete;
    bool owned() const noexcept { return owned_; }

  private:
    std::atomic<bool>& flag_;
    bool owned_ = false;
};

} // namespace

// MicCapture threads access SessionAudio::mic[] with a wait-free per-slot try-claim: steady state
// has a single Recorder thread per route (zero locks, zero contention), and an overlapping frame
// during a headset plug/unplug route handoff drops cleanly instead of racing on libopus state.
bool sendMicFrame(const SessionRef& session, const uint8_t idx, const int16_t* pcm) {
    if (!session) return false;
    Session& s = *session;
    if (s.audioHandle.load(std::memory_order_acquire) != session.handle || !s.audioStorage) {
        return false;
    }
    const uint32_t epoch = s.audioEpoch.load(std::memory_order_acquire);
    dish_session::MicAudioSlot& slot = s.audioStorage->mic[dish_session::controllerSlot(idx)];
    const MicSlotGuard guard(slot.inUse);
    if (!guard.owned()) return false;
    if (slot.epoch != epoch) {
        slot.seq = 0;
        if (slot.encoder) slot.encoder->reset();
        slot.epoch = epoch;
    }
    if (!slot.encoder) {
        slot.encoder = dish_audio::OpusStreamEncoder::create(dish_audio::Stream::Mic);
        if (!slot.encoder) {
            dish_log::error("mic audio: no Opus encoder for ctrl %u", (unsigned)idx);
            return false;
        }
    }
    uint8_t payload[dish_wire::AUDIO_WIRE_HEADER_BYTES + dish_wire::AUDIO_WIRE_MAX_OPUS_BYTES];
    const size_t opusBytes = slot.encoder->encode(pcm, dish_audio::AUDIO_FRAME_SAMPLES,
                                                  payload + dish_wire::AUDIO_WIRE_HEADER_BYTES,
                                                  dish_wire::AUDIO_WIRE_MAX_OPUS_BYTES);
    if (opusBytes == 0) return false;
    if (s.audioHandle.load(std::memory_order_acquire) != session.handle) return false;
    if (epoch == 0U || s.audioEpoch.load(std::memory_order_acquire) != epoch) return false;
    const uint16_t seq = slot.seq++; // u16, wraps by design (contract §Controller audio)
    dish_wire::encodeAudioFrameHeader(payload, idx, seq);
    const auto payloadLen = static_cast<uint16_t>(dish_wire::AUDIO_WIRE_HEADER_BYTES + opusBytes);
    Framed d;
    if (!frameChecked(session, d, dish_wire::MSG_MIC_AUDIO, payload, payloadLen)) return false;
    return enqueueAndDispatch(session, &d, 1, epoch, false) == 1;
}

bool sendHeartbeat(const SessionRef& session) {
    if (!session) return false;
    const dish_session::ScreenEpoch screen = dish_session::screenEpochOf(*session);
    const bool namesTheEpoch =
        screen.granted && session->protocolVersion.load(std::memory_order_relaxed) >=
                              dish_wire::PROTOCOL_VERSION_SCREEN;
    // Defer heartbeats to the URGENT_AUDIO overflow sender thread so nice-0 / background callers
    // never hold the send turn across sendto() ahead of RT input threads (N3).
    if (!namesTheEpoch) return sendDeferred(session, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0);
    uint8_t payload[dish_wire::SCREEN_EPOCH_PAYLOAD_BYTES];
    dish_wire::encodeScreenEpochPayload(payload, screen.epoch);
    return sendDeferred(session, dish_wire::MSG_HEARTBEAT_PING, payload, sizeof(payload));
}

// A heartbeat started for a session that closed before it began ends at its next ping instead of
// pinging for whichever session takes the entry next.
void runHeartbeat(const SessionRef& session, const std::atomic<int>& intervalMs) {
    Session& s = *session;
    while (s.heartbeat.running() && dish_session::readMaterial(s).handle == session.handle) {
        // Stamp ping timing and missed-ack count BEFORE sending so a fast or synchronous ACK
        // pairs with this ping and clears missedAcks cleanly (X-20).
        const int interval = intervalMs.load(std::memory_order_relaxed);
        s.rtt.pings.fetch_add(1, std::memory_order_relaxed);
        armLatencyPing(s);
        countMissedAck(s, interval);
        sendHeartbeat(session);

        sleepUntilNextHeartbeat(s, interval);
    }
}

} // namespace dish_send
