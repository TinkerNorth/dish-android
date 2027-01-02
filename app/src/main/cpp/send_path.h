// SPDX-License-Identifier: LGPL-3.0-or-later

#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>

#include "gamepad_input.h"
#include "session_table.h"
#include "wire_encoders.h"

// Every datagram a session sends: framed on the sender's stack, then, holding the session's send
// gate, given the session's next counter, sealed and put on the wire through its DatagramPort.
namespace dish_send {

#pragma pack(push, 1)
struct XUSB_REPORT {
    uint16_t wButtons;
    uint8_t bLeftTrigger;
    uint8_t bRightTrigger;
    int16_t sThumbLX;
    int16_t sThumbLY;
    int16_t sThumbRX;
    int16_t sThumbRY;
};
#pragma pack(pop)
static_assert(sizeof(XUSB_REPORT) == 12, "XUSB_REPORT must be 12 bytes");
static_assert(1 + sizeof(XUSB_REPORT) == dish_wire::GAMEPAD_PAYLOAD_BYTES,
              "MSG_GAMEPAD_DATA is one slot byte then the wire XUSB report");

// Steady-state cadence is contractual (satellite docs/contract.md: 2000 ms). Probe
// mode densifies RTT sampling only while the diagnostics latency panel is open; the
// death window stays ~10 s wall clock because the miss threshold scales with it.
inline constexpr int HEARTBEAT_INTERVAL_DEFAULT_MS = 2000;
inline constexpr int HEARTBEAT_INTERVAL_PROBE_MS = 250;
inline constexpr int HEARTBEAT_DEATH_TIMEOUT_MS = 10000;

// Which per-controller tally a datagram counts toward once it reaches its session.
enum class Tally : uint8_t { None, Gamepad, Motion };

// One datagram's plaintext, framed and waiting for its counter.
struct Framed {
    uint16_t msgType = 0;
    uint16_t innerLen = 0;
    Tally tally = Tally::None;
    uint8_t controller = 0;
    // A pad's published report: the stage-1 bench window closes when it leaves sendto.
    bool closesStage1 = false;
    uint8_t inner[dish_wire::INNER_HEADER_BYTES + dish_wire::MAX_INNER_PAYLOAD_BYTES];
};

// Frames one datagram's plaintext into out; false for a payload past the contract's ceiling.
bool frame(Framed& out, uint16_t msgType, const uint8_t* payload, uint16_t payloadLen);

// Leaves the framed datagrams in the session's lock-free TurnQueue ring and takes the send turn
// directly on the calling thread (bounded to SessionTxQueue::kMostPerCall wire datagrams, handing
// any remainder to the overflow sender thread). Non-blocking when another thread holds the turn.
// Answers how many datagrams were accepted (0 if the session is closed, unkeyed, counter-exhausted,
// oversize, or the ring is full).
size_t sendFramed(const dish_session::SessionRef& ref, const Framed* datagrams, size_t count);

// Same refusal rules as sendFramed(), but hands the datagrams directly to the URGENT_AUDIO sender
// thread without taking the turn on the calling thread: for cold / low-priority callers
// (heartbeat, battery) that must never hold the turn across sendto() ahead of RT input threads.
size_t sendFramedDeferred(const dish_session::SessionRef& ref, const Framed* datagrams,
                          size_t count);

bool sendEncrypted(const dish_session::SessionRef& session, uint16_t msgType,
                   const uint8_t* payload, uint16_t payloadLen);

bool sendDeferred(const dish_session::SessionRef& session, uint16_t msgType, const uint8_t* payload,
                  uint16_t payloadLen);

XUSB_REPORT xusbReportOf(const gamepad::DeviceState& s);

// Frames a MSG_GAMEPAD_DATA for one controller: its slot byte, then the wire XUSB report, then on
// a session settled at protocol 4 the extended-buttons word.
void frameGamepadReport(Framed& out, int32_t protocolVersion, int controllerIndex,
                        const XUSB_REPORT& report, uint32_t extButtons);

// True when the report left for the session.
bool sendGamepadReport(const dish_session::SessionRef& session, int controllerIndex,
                       const XUSB_REPORT& report, uint32_t extButtons);

struct MotionSample {
    int16_t gyro[3];
    int16_t accel[3];
    uint32_t timestampDeltaUs;
};

void frameMotion(Framed& out, int controllerIndex, const MotionSample& m);

void sendMotion(const dish_session::SessionRef& session, int controllerIndex,
                const MotionSample& m);

void sendBattery(const dish_session::SessionRef& session, int controllerIndex, int level,
                 int status);

// Protocol 2 widened the payload with the mouse buttons and the wheel; a protocol 1 satellite
// still gets the 16-byte form, which has neither.
void frameTouchpad(Framed& out, int32_t protocolVersion, uint8_t idx,
                   const gamepad::TouchpadState& t, bool rightPressed, bool middlePressed,
                   uint32_t eventTimeMs, int16_t scrollDelta);

void sendTouchpadFrame(const dish_session::SessionRef& session, uint8_t idx,
                       const gamepad::TouchpadState& t, bool rightPressed, bool middlePressed,
                       uint32_t eventTimeMs, int16_t scrollDelta);

// Protocol 5: session-scoped pointer (MSG_POINTER 0x0016, 18B, no ctrlIdx). Works with 0 bound
// pads; returns false without sending on protocol < 5 or a closed session.
void framePointer(Framed& out, const gamepad::TouchpadState& t, bool rightPressed,
                  bool middlePressed, uint32_t eventTimeMs, int16_t scrollDelta);

bool sendPointerFrame(const dish_session::SessionRef& session, const gamepad::TouchpadState& t,
                      bool rightPressed, bool middlePressed, uint32_t eventTimeMs,
                      int16_t scrollDelta);

// Protocol 7: extended 24B MSG_POINTER (scrollH + eventTimeUs) on v7, falling back to 18B on v5/v6.
bool sendPointerV7Frame(const dish_session::SessionRef& session, const gamepad::TouchpadState& t,
                        bool rightPressed, bool middlePressed, uint32_t eventTimeMs,
                        int16_t scrollV, int16_t scrollH, uint32_t eventTimeUs);

// Protocol 7 desktop/game input messages (0x0019..0x0020); no-op returning false on protocol < 7.
bool sendKeyboard(const dish_session::SessionRef& session, uint16_t hidUsage, uint8_t flags,
                  uint8_t modifiers, uint16_t seq, uint32_t eventTimeUs);
bool sendText(const dish_session::SessionRef& session, uint16_t seq, const uint8_t* utf8,
              size_t utf8Len);
bool sendPointerAbs(const dish_session::SessionRef& session, uint16_t normX, uint16_t normY,
                    uint8_t buttons, uint8_t flags, int16_t wheelV, int16_t wheelH, uint16_t seq,
                    uint32_t eventTimeUs);
bool sendPointerRel(const dish_session::SessionRef& session, int16_t dx, int16_t dy,
                    uint8_t buttons, uint8_t flags, int16_t wheelV, int16_t wheelH,
                    uint32_t eventTimeUs);
bool sendTouch(const dish_session::SessionRef& session, uint8_t flags,
               const dish_wire::TouchContactWire* contacts, size_t count);
bool sendPen(const dish_session::SessionRef& session, uint8_t eventType, uint8_t toolAndBtns,
             uint16_t normX, uint16_t normY, uint16_t pressure, int16_t tiltXDeg, int16_t tiltYDeg,
             uint16_t rotationDeg, uint32_t eventTimeUs);
bool sendClipboard(const dish_session::SessionRef& session, uint32_t transferId, uint16_t chunkIdx,
                   uint16_t chunkTotal, uint8_t flags, uint8_t mimeType, const uint8_t* chunk,
                   size_t chunkLen);
bool sendSessionMode(const dish_session::SessionRef& session,
                     const dish_wire::SessionModePayload& mode);

// One 20 ms mono window (dish_audio::AUDIO_FRAME_SAMPLES samples) encoded and sent as
// MSG_MIC_AUDIO; false when nothing left the device.
bool sendMicFrame(const dish_session::SessionRef& session, uint8_t idx, const int16_t* pcm);

// One MSG_HEARTBEAT_PING: empty, unless the session settled at protocol 6 and holds the `screen`
// grant; then it names the screen epoch the client last read.
bool sendHeartbeat(const dish_session::SessionRef& session);

// The heartbeat thread's body: a ping per interval until the session's heartbeat stops.
void runHeartbeat(const dish_session::SessionRef& session, const std::atomic<int>& intervalMs);

} // namespace dish_send
