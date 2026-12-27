// SPDX-License-Identifier: LGPL-3.0-or-later

#pragma once

#include <cstddef>
#include <cstdint>

#include "bits.h"

namespace dish_wire {

// Datagram ceilings (satellite docs/contract.md §Packet format). One Ethernet
// MTU in either direction, so a full audio frame crosses a LAN without
// fragmenting (a fragmented Opus packet would be an all-or-nothing loss
// anyway). What the crypto framing leaves behind is the ceiling every sender
// has to stay under; satellite pins the same number as MAX_INNER_PAYLOAD_BYTES
// and truncates anything larger on read, which then fails the AEAD.
inline constexpr size_t MAX_DATAGRAM_BYTES = 1500;
inline constexpr size_t OUTER_HEADER_BYTES = 8; // token(4 BE) + counter(4 BE)
inline constexpr size_t INNER_HEADER_BYTES = 4; // msgType(2 BE) + msgLen(2 BE)
inline constexpr size_t AEAD_TAG_BYTES = 16;    // ChaCha20-Poly1305-IETF
inline constexpr size_t MAX_INNER_PAYLOAD_BYTES =
    MAX_DATAGRAM_BYTES - OUTER_HEADER_BYTES - INNER_HEADER_BYTES - AEAD_TAG_BYTES;

// The send path's own guard, factored out so the ceiling is testable without a
// socket: everything but audio sits under 30 bytes, so this exists to absorb a
// VBR spike rather than to be approached.
inline constexpr bool innerPayloadFits(const size_t payloadLen) {
    return payloadLen <= MAX_INNER_PAYLOAD_BYTES;
}

// Topology mutation is REST-only (satellite docs/contract.md): the native
// layer carries streams + the two authenticated notifications, nothing else.
inline constexpr uint16_t MSG_GAMEPAD_DATA = 0x0001;
inline constexpr uint16_t MSG_HEARTBEAT_PING = 0x0002;
inline constexpr uint16_t MSG_HEARTBEAT_ACK = 0x0003;
inline constexpr uint16_t MSG_RUMBLE = 0x0009;
inline constexpr uint16_t MSG_MOTION = 0x000A;
inline constexpr uint16_t MSG_BATTERY = 0x000B;
inline constexpr uint16_t MSG_TOUCHPAD = 0x000C;
inline constexpr uint16_t MSG_LIGHTBAR = 0x000D;
inline constexpr uint16_t MSG_SESSION_CLOSE = 0x000F;
inline constexpr uint16_t MSG_TRIGGER_EFFECTS = 0x0010;
inline constexpr uint16_t MSG_PLAYER_LEDS = 0x0011;
// Controller audio: the emulated pad's OWN endpoints, never the host's game
// audio. The two stream messages share one payload shape (below);
// MSG_MIC_LED is the mute lamp the game asked for, coalesced like MSG_LIGHTBAR.
inline constexpr uint16_t MSG_MIC_AUDIO = 0x0012;
inline constexpr uint16_t MSG_SPEAKER_AUDIO = 0x0013;
inline constexpr uint16_t MSG_MIC_LED = 0x0014;
// Protocol 3: the DualSense's haptic lanes, the speaker stream's exact shape.
inline constexpr uint16_t MSG_HAPTIC_AUDIO = 0x0015;
// Protocol 5: session-scoped pointer (no ctrlIdx byte; works with 0 bound pads)
// and UIPI pointer-refused notification (1-byte state: 1 = refused, 0 = cleared).
inline constexpr uint16_t MSG_POINTER = 0x0016;
inline constexpr uint16_t MSG_POINTER_REFUSED = 0x0017;
// Protocol 6: the PC's screen epoch moved, to a session that holds the `screen` grant.
inline constexpr uint16_t MSG_SCREEN_STATE = 0x0018;
// Protocol 7: desktop/game mode input and sync messages (0x0018 stays MSG_SCREEN_STATE).
inline constexpr uint16_t MSG_KEYBOARD = 0x0019;
inline constexpr uint16_t MSG_TEXT = 0x001A;
inline constexpr uint16_t MSG_POINTER_ABS = 0x001B;
inline constexpr uint16_t MSG_POINTER_REL = 0x001C;
inline constexpr uint16_t MSG_TOUCH = 0x001D;
inline constexpr uint16_t MSG_PEN = 0x001E;
inline constexpr uint16_t MSG_CLIPBOARD = 0x001F;
inline constexpr uint16_t MSG_SESSION_MODE = 0x0020;

// Nonce direction byte: the two directions of one session key never share a
// nonce (contract §Crypto).
inline constexpr uint8_t CRYPTO_DIR_CLIENT_TO_SERVER = 0x00;
inline constexpr uint8_t CRYPTO_DIR_SERVER_TO_CLIENT = 0x01;

// Protocol 2 carries the pointer frame (mouse buttons and wheel) in MSG_TOUCHPAD.
inline constexpr int32_t PROTOCOL_VERSION_TOUCHPAD_V2 = 2;
// Protocol 4 carries the extended-buttons word behind the report in MSG_GAMEPAD_DATA.
inline constexpr int32_t PROTOCOL_VERSION_EXTENDED_BUTTONS = 4;
// Protocol 5 adds session-scoped MSG_POINTER (0x0016) and MSG_POINTER_REFUSED (0x0017).
inline constexpr int32_t PROTOCOL_VERSION_SESSION_POINTER = 5;
// Protocol 6 adds MSG_SCREEN_STATE (0x0018) and the screen epoch in the heartbeat of a session
// that holds the `screen` grant. Every other heartbeat stays empty.
inline constexpr int32_t PROTOCOL_VERSION_SCREEN = 6;
// Protocol 7 extends MSG_POINTER (0x0016) to 24 bytes (scrollH + eventTimeUs) and adds
// 0x0019..0x0020.
inline constexpr int32_t PROTOCOL_VERSION_V7 = 7;

// Inner payload sizes (satellite docs/contract.md §Messages): the encoders below take arrays of
// exactly these lengths, the send path sizes its buffers from them, and the receive arms match
// msgLen against them.
// MSG_GAMEPAD_DATA 0x0001 inner: ctrlIdx then the 12-byte XUSB report, and from protocol 4 the
// extended-buttons word (u32 LE) behind them (satellite docs/contract.md §Extended buttons).
inline constexpr size_t GAMEPAD_PAYLOAD_BYTES = 13;
inline constexpr size_t GAMEPAD_V4_PAYLOAD_BYTES = 17;
inline constexpr size_t MOTION_PAYLOAD_BYTES = 17;
inline constexpr size_t BATTERY_PAYLOAD_BYTES = 3;
inline constexpr size_t TOUCHPAD_V1_PAYLOAD_BYTES = 16;
inline constexpr size_t TOUCHPAD_V2_PAYLOAD_BYTES = 19;
inline constexpr size_t POINTER_PAYLOAD_BYTES = 18;
inline constexpr size_t POINTER_V7_PAYLOAD_BYTES = 24;
inline constexpr size_t POINTER_REFUSED_PAYLOAD_BYTES = 1;
// Both MSG_SCREEN_STATE's payload and a granted session's MSG_HEARTBEAT_PING payload.
inline constexpr size_t SCREEN_EPOCH_PAYLOAD_BYTES = 4;
inline constexpr size_t KEYBOARD_PAYLOAD_BYTES = 10;
inline constexpr size_t TEXT_HEADER_BYTES = 4;
inline constexpr size_t TEXT_MAX_UTF8_BYTES = 256;
inline constexpr size_t POINTER_ABS_PAYLOAD_BYTES = 16;
inline constexpr size_t POINTER_REL_PAYLOAD_BYTES = 14;
inline constexpr size_t TOUCH_HEADER_BYTES = 4;
inline constexpr size_t TOUCH_CONTACT_BYTES = 14;
inline constexpr size_t TOUCH_MAX_CONTACTS = 10;
inline constexpr size_t PEN_PAYLOAD_BYTES = 18;
inline constexpr size_t CLIPBOARD_HEADER_BYTES = 10;
inline constexpr size_t CLIPBOARD_MAX_CHUNK_BYTES = 1400;
inline constexpr size_t SESSION_MODE_PAYLOAD_BYTES = 8;
inline constexpr size_t LIGHTBAR_PAYLOAD_BYTES = 4;
inline constexpr size_t PLAYER_LEDS_PAYLOAD_BYTES = 2;
// MSG_RUMBLE 0x0009 inner, 7B: ctrlIdx, strong u16 BE, weak u16 BE, durationMs u16 BE.
inline constexpr size_t RUMBLE_PAYLOAD_BYTES = 7;
// MSG_HEARTBEAT_ACK's optional tail: backendAvailable u8, totalActive u8, epoch u16 BE,
// active-controller bitmap u16 BE.
inline constexpr size_t HEARTBEAT_ACK_ENRICHED_BYTES = 6;

inline void putLE16(uint8_t* dst, const uint16_t v) { dish_bits::storeLe16(dst, v); }

inline void putLE32(uint8_t* dst, const uint32_t v) { dish_bits::storeLe32(dst, v); }

// The extended-buttons word, in SDL's names (satellite docs/contract.md §Extended buttons). The
// bits above the known ones are reserved: a sender writes them as 0.
inline constexpr uint32_t EXT_BUTTON_RIGHT_PADDLE1 = 0x0001;
inline constexpr uint32_t EXT_BUTTON_LEFT_PADDLE1 = 0x0002;
inline constexpr uint32_t EXT_BUTTON_RIGHT_PADDLE2 = 0x0004;
inline constexpr uint32_t EXT_BUTTON_LEFT_PADDLE2 = 0x0008;
inline constexpr uint32_t EXT_BUTTON_MISC1 = 0x0010;
inline constexpr uint32_t EXT_BUTTON_LEFT_PAD_CLICK = 0x0020;
inline constexpr uint32_t EXT_BUTTON_RIGHT_PAD_CLICK = 0x0040;
inline constexpr uint32_t EXT_BUTTON_LEFT_TRIGGER_CLICK = 0x0080;
inline constexpr uint32_t EXT_BUTTON_RIGHT_TRIGGER_CLICK = 0x0100;
inline constexpr uint32_t EXT_BUTTON_LEFT_STICK_TOUCH = 0x0200;
inline constexpr uint32_t EXT_BUTTON_RIGHT_STICK_TOUCH = 0x0400;
inline constexpr uint32_t EXT_BUTTON_LEFT_GRIP_TOUCH = 0x0800;
inline constexpr uint32_t EXT_BUTTON_RIGHT_GRIP_TOUCH = 0x1000;
inline constexpr uint32_t EXT_BUTTONS_KNOWN_MASK = 0x1FFF;

// Writes the protocol 4 tail behind a 13-byte gamepad payload and answers the payload's length
// for the settled version.
inline size_t encodeGamepadTail(uint8_t out[GAMEPAD_V4_PAYLOAD_BYTES],
                                const int32_t protocolVersion, const uint32_t extButtons) {
    if (protocolVersion < PROTOCOL_VERSION_EXTENDED_BUTTONS) return GAMEPAD_PAYLOAD_BYTES;
    putLE32(out + GAMEPAD_PAYLOAD_BYTES, extButtons & EXT_BUTTONS_KNOWN_MASK);
    return GAMEPAD_V4_PAYLOAD_BYTES;
}

// MSG_MOTION 0x000A inner, 17B: ctrlIdx, gyro xyz i16 LE, accel xyz i16 LE, tsΔus u32 LE.
inline void encodeMotionPayload(uint8_t out[MOTION_PAYLOAD_BYTES], const uint8_t ctrlIdx,
                                const int16_t gx, const int16_t gy, const int16_t gz,
                                const int16_t ax, const int16_t ay, const int16_t az,
                                const uint32_t timestampDeltaUs) {
    out[0] = ctrlIdx;
    putLE16(out + 1, static_cast<uint16_t>(gx));
    putLE16(out + 3, static_cast<uint16_t>(gy));
    putLE16(out + 5, static_cast<uint16_t>(gz));
    putLE16(out + 7, static_cast<uint16_t>(ax));
    putLE16(out + 9, static_cast<uint16_t>(ay));
    putLE16(out + 11, static_cast<uint16_t>(az));
    putLE32(out + 13, timestampDeltaUs);
}

// MSG_BATTERY 0x000B inner, 3B: ctrlIdx, level u8 (0..100 or 0xFF unknown), status u8.
inline void encodeBatteryPayload(uint8_t out[BATTERY_PAYLOAD_BYTES], const uint8_t ctrlIdx,
                                 const uint8_t level, const uint8_t status) {
    out[0] = ctrlIdx;
    out[1] = level;
    out[2] = status;
}

// The touchpad finger flags, shared by both protocol versions, and the button bits. Bit 2 is
// the one click in v1 and the middle button in v2.
inline constexpr uint8_t TOUCHPAD_FLAG_F0 = 0x01;
inline constexpr uint8_t TOUCHPAD_FLAG_F1 = 0x02;
inline constexpr uint8_t TOUCHPAD_V1_FLAG_BUTTON = 0x04;
inline constexpr uint8_t TOUCHPAD_BUTTON_LEFT = 0x01;
inline constexpr uint8_t TOUCHPAD_BUTTON_RIGHT = 0x02;
inline constexpr uint8_t TOUCHPAD_BUTTON_MIDDLE = 0x04;

// MSG_TOUCHPAD 0x000C inner, protocol v1, 16B: ctrlIdx, flags(f0|f1|btn), f0Id, f0xy i16 LE,
// f1Id, f1xy i16 LE, eventTimeMs u32 LE. Sent to protocolVersion-1 satellites only; the
// mouse buttons and the wheel do not exist in this frame.
inline void encodeTouchpadPayloadV1(uint8_t out[TOUCHPAD_V1_PAYLOAD_BYTES], const uint8_t ctrlIdx,
                                    const bool f0Active, const bool f1Active,
                                    const bool buttonPressed, const uint8_t f0Id, const int16_t f0x,
                                    const int16_t f0y, const uint8_t f1Id, const int16_t f1x,
                                    const int16_t f1y, const uint32_t eventTimeMs) {
    out[0] = ctrlIdx;
    uint8_t flags = 0;
    if (f0Active) flags |= TOUCHPAD_FLAG_F0;
    if (f1Active) flags |= TOUCHPAD_FLAG_F1;
    if (buttonPressed) flags |= TOUCHPAD_V1_FLAG_BUTTON;
    out[1] = flags;
    out[2] = f0Id;
    putLE16(out + 3, static_cast<uint16_t>(f0x));
    putLE16(out + 5, static_cast<uint16_t>(f0y));
    out[7] = f1Id;
    putLE16(out + 8, static_cast<uint16_t>(f1x));
    putLE16(out + 10, static_cast<uint16_t>(f1y));
    putLE32(out + 12, eventTimeMs);
}

// MSG_POINTER 0x0016 inner, protocol v5, 18B: identical byte layout to MSG_TOUCHPAD v2
// after ctrlIdx — fingerFlags(f0|f1), buttons(left|right|middle), f0Id, f0xy i16 LE,
// f1Id, f1xy i16 LE, eventTimeMs u32 LE, scrollV i16 LE. Session-scoped (no ctrlIdx).
inline void encodePointerPayload(uint8_t out[POINTER_PAYLOAD_BYTES], const bool f0Active,
                                 const bool f1Active, const bool leftPressed,
                                 const bool rightPressed, const bool middlePressed,
                                 const uint8_t f0Id, const int16_t f0x, const int16_t f0y,
                                 const uint8_t f1Id, const int16_t f1x, const int16_t f1y,
                                 const uint32_t eventTimeMs, const int16_t scrollV) {
    uint8_t fingers = 0;
    if (f0Active) fingers |= TOUCHPAD_FLAG_F0;
    if (f1Active) fingers |= TOUCHPAD_FLAG_F1;
    out[0] = fingers;
    uint8_t buttons = 0;
    if (leftPressed) buttons |= TOUCHPAD_BUTTON_LEFT;
    if (rightPressed) buttons |= TOUCHPAD_BUTTON_RIGHT;
    if (middlePressed) buttons |= TOUCHPAD_BUTTON_MIDDLE;
    out[1] = buttons;
    out[2] = f0Id;
    putLE16(out + 3, static_cast<uint16_t>(f0x));
    putLE16(out + 5, static_cast<uint16_t>(f0y));
    out[7] = f1Id;
    putLE16(out + 8, static_cast<uint16_t>(f1x));
    putLE16(out + 10, static_cast<uint16_t>(f1y));
    putLE32(out + 12, eventTimeMs);
    putLE16(out + 16, static_cast<uint16_t>(scrollV));
}

// MSG_TOUCHPAD 0x000C inner, protocol v2, 19B: ctrlIdx followed by the exact 18B pointer
// payload above.
inline void encodeTouchpadPayloadV2(uint8_t out[TOUCHPAD_V2_PAYLOAD_BYTES], const uint8_t ctrlIdx,
                                    const bool f0Active, const bool f1Active,
                                    const bool leftPressed, const bool rightPressed,
                                    const bool middlePressed, const uint8_t f0Id, const int16_t f0x,
                                    const int16_t f0y, const uint8_t f1Id, const int16_t f1x,
                                    const int16_t f1y, const uint32_t eventTimeMs,
                                    const int16_t scrollV) {
    out[0] = ctrlIdx;
    encodePointerPayload(out + 1, f0Active, f1Active, leftPressed, rightPressed, middlePressed,
                         f0Id, f0x, f0y, f1Id, f1x, f1y, eventTimeMs, scrollV);
}

// MSG_TRIGGER_EFFECTS 0x0010 inner, 23B: ctrlIdx, then the two blocks this names: left (11B
// mode+params) and right (11B). The blocks are raw DualSense output-report fields, replayed
// verbatim into a captured physical DualSense.
inline constexpr int TRIGGER_EFFECTS_PAYLOAD_BYTES = 22;

// MSG_PLAYER_LEDS 0x0011 inner, 2B: ctrlIdx, ledMask (bit 0 = leftmost LED).
struct PlayerLedsPayload {
    uint8_t ctrlIdx;
    uint8_t ledMask;
};

inline PlayerLedsPayload decodePlayerLedsPayload(const uint8_t in[PLAYER_LEDS_PAYLOAD_BYTES]) {
    return PlayerLedsPayload{in[0], in[1]};
}

// MSG_LIGHTBAR 0x000D inner, 4B: ctrlIdx, R, G, B.
struct LightbarPayload {
    uint8_t ctrlIdx;
    uint8_t r;
    uint8_t g;
    uint8_t b;
};

inline LightbarPayload decodeLightbarPayload(const uint8_t in[LIGHTBAR_PAYLOAD_BYTES]) {
    return LightbarPayload{in[0], in[1], in[2], in[3]};
}

// MSG_MIC_AUDIO 0x0012 (up) and MSG_SPEAKER_AUDIO 0x0013 (down) inner:
// ctrlIdx(1) + seq(u16 BE) + exactly one 20 ms Opus packet. Opus packets are
// self-delimiting, so the message length IS the packet length. `seq` wraps and
// buys exactly two things: which frames never arrived (conceal them) and which
// arrived too late to matter (drop them). See audio_jitter.h.
inline constexpr size_t AUDIO_WIRE_HEADER_BYTES = 3;
// Header plus at least one Opus byte. A 1-byte packet is legal (a DTX silence
// frame); a header with nothing behind it is malformed.
inline constexpr size_t AUDIO_WIRE_MIN_PAYLOAD_BYTES = AUDIO_WIRE_HEADER_BYTES + 1;
// Largest Opus packet one datagram can carry. Two orders of magnitude above a
// real 20 ms packet (~80 bytes mic, ~240 speaker); it is a bound, not a target.
inline constexpr size_t AUDIO_WIRE_MAX_OPUS_BYTES =
    MAX_INNER_PAYLOAD_BYTES - AUDIO_WIRE_HEADER_BYTES;

struct AudioFrameHeader {
    uint8_t ctrlIdx;
    uint16_t seq;
};

// Big-endian, unlike the motion/touchpad payloads above: those mirror XUSB
// struct layouts, this one mirrors satellite's own encodeAudioFrameHeader
// (core/types.h). Explicit shifts keep it host-byte-order-independent. `in`
// must have AUDIO_WIRE_HEADER_BYTES readable; callers guard on that first.
inline void encodeAudioFrameHeader(uint8_t* out, const uint8_t ctrlIdx, const uint16_t seq) {
    out[0] = ctrlIdx;
    dish_bits::storeBe16(out + 1, seq);
}

inline AudioFrameHeader decodeAudioFrameHeader(const uint8_t* in) {
    AudioFrameHeader h;
    h.ctrlIdx = in[0];
    h.seq = dish_bits::loadBe16(in + 1);
    return h;
}

// MSG_MIC_LED 0x0014 inner, 2B: ctrlIdx, state. Pulse is the DualSense's own
// breathing pattern, which the pad renders itself; the host only forwards which
// mode the game asked for. Anything else is malformed and dropped rather than
// guessed at (satellite clamps at its decoder too, so an unknown state can only
// come from a host speaking something we do not).
inline constexpr uint8_t MIC_LED_STATE_OFF = 0;
inline constexpr uint8_t MIC_LED_STATE_ON = 1;
inline constexpr uint8_t MIC_LED_STATE_PULSE = 2;
inline constexpr uint8_t MIC_LED_STATE_COUNT = 3;
inline constexpr size_t MIC_LED_PAYLOAD_BYTES = 2;

struct MicLedPayload {
    uint8_t ctrlIdx;
    uint8_t state;
};

inline MicLedPayload decodeMicLedPayload(const uint8_t in[MIC_LED_PAYLOAD_BYTES]) {
    return MicLedPayload{in[0], in[1]};
}

inline bool micLedStateValid(const uint8_t state) { return state < MIC_LED_STATE_COUNT; }

// MSG_POINTER_REFUSED 0x0017 inner, protocol v5, 1B: 1 = UIPI refused active, 0 = cleared.
inline constexpr uint8_t POINTER_REFUSED_CLEARED = 0;
inline constexpr uint8_t POINTER_REFUSED_ACTIVE = 1;
inline constexpr uint8_t POINTER_REFUSED_STATE_COUNT = 2;

struct PointerRefusedPayload {
    uint8_t state;
};

inline PointerRefusedPayload
decodePointerRefusedPayload(const uint8_t in[POINTER_REFUSED_PAYLOAD_BYTES]) {
    return PointerRefusedPayload{in[0]};
}

inline bool pointerRefusedStateValid(const uint8_t state) {
    return state < POINTER_REFUSED_STATE_COUNT;
}

inline void encodeScreenEpochPayload(uint8_t out[SCREEN_EPOCH_PAYLOAD_BYTES],
                                     const uint32_t epoch) {
    dish_bits::storeBe32(out, epoch);
}

inline uint32_t decodeScreenEpochPayload(const uint8_t in[SCREEN_EPOCH_PAYLOAD_BYTES]) {
    return dish_bits::loadBe32(in);
}

// Protocol 7 extended MSG_POINTER (0x0016, 24B): appends scrollH (i16 LE) and eventTimeUs (u32 LE).
inline void encodePointerPayloadV7(uint8_t out[POINTER_V7_PAYLOAD_BYTES], const bool f0Active,
                                   const bool f1Active, const bool leftPressed,
                                   const bool rightPressed, const bool middlePressed,
                                   const uint8_t f0Id, const int16_t f0x, const int16_t f0y,
                                   const uint8_t f1Id, const int16_t f1x, const int16_t f1y,
                                   const uint32_t eventTimeMs, const int16_t scrollV,
                                   const int16_t scrollH, const uint32_t eventTimeUs) {
    encodePointerPayload(out, f0Active, f1Active, leftPressed, rightPressed, middlePressed, f0Id,
                         f0x, f0y, f1Id, f1x, f1y, eventTimeMs, scrollV);
    putLE16(out + 18, static_cast<uint16_t>(scrollH));
    putLE32(out + 20, eventTimeUs);
}

inline constexpr uint8_t KEYBOARD_FLAG_DOWN = 0x01;
inline constexpr uint8_t KEYBOARD_FLAG_AUTO_REPEAT = 0x02;
inline constexpr uint8_t KEYBOARD_FLAG_RELEASE_ALL = 0x04;

// MSG_KEYBOARD (0x0019, 10B): hidUsage(u16 LE), flags(u8), modifiers(u8), seq(u16 LE),
// eventTimeUs(u32 LE).
inline void encodeKeyboardPayload(uint8_t out[KEYBOARD_PAYLOAD_BYTES], const uint16_t hidUsage,
                                  const uint8_t flags, const uint8_t modifiers, const uint16_t seq,
                                  const uint32_t eventTimeUs) {
    putLE16(out, hidUsage);
    out[2] = flags;
    out[3] = modifiers;
    putLE16(out + 4, seq);
    putLE32(out + 6, eventTimeUs);
}

// MSG_TEXT (0x001A, 4 + N B, 1 <= N <= 256): seq(u16 LE), utf8Len(u16 LE), utf8[N].
inline size_t encodeTextPayload(uint8_t* out, const uint16_t seq, const uint8_t* utf8,
                                const size_t utf8Len) {
    if (utf8 == nullptr || utf8Len == 0 || utf8Len > TEXT_MAX_UTF8_BYTES) return 0;
    putLE16(out, seq);
    putLE16(out + 2, static_cast<uint16_t>(utf8Len));
    for (size_t i = 0; i < utf8Len; ++i) out[TEXT_HEADER_BYTES + i] = utf8[i];
    return TEXT_HEADER_BYTES + utf8Len;
}

// MSG_POINTER_ABS (0x001B, 16B): normX/Y(u16 LE), buttons(u8), flags(u8), wheelV/H(i16 LE), seq(u16
// LE), eventTimeUs(u32 LE).
inline void encodePointerAbsPayload(uint8_t out[POINTER_ABS_PAYLOAD_BYTES], const uint16_t normX,
                                    const uint16_t normY, const uint8_t buttons,
                                    const uint8_t flags, const int16_t wheelV, const int16_t wheelH,
                                    const uint16_t seq, const uint32_t eventTimeUs) {
    putLE16(out, normX);
    putLE16(out + 2, normY);
    out[4] = buttons;
    out[5] = flags;
    putLE16(out + 6, static_cast<uint16_t>(wheelV));
    putLE16(out + 8, static_cast<uint16_t>(wheelH));
    putLE16(out + 10, seq);
    putLE32(out + 12, eventTimeUs);
}

// MSG_POINTER_REL (0x001C, 14B): dx/dy(i16 LE), buttons(u8), flags(u8), wheelV/H(i16 LE),
// eventTimeUs(u32 LE).
inline void encodePointerRelPayload(uint8_t out[POINTER_REL_PAYLOAD_BYTES], const int16_t dx,
                                    const int16_t dy, const uint8_t buttons, const uint8_t flags,
                                    const int16_t wheelV, const int16_t wheelH,
                                    const uint32_t eventTimeUs) {
    putLE16(out, static_cast<uint16_t>(dx));
    putLE16(out + 2, static_cast<uint16_t>(dy));
    out[4] = buttons;
    out[5] = flags;
    putLE16(out + 6, static_cast<uint16_t>(wheelV));
    putLE16(out + 8, static_cast<uint16_t>(wheelH));
    putLE32(out + 10, eventTimeUs);
}

struct TouchContactWire {
    uint32_t pointerId = 0;
    uint8_t eventType = 0;
    uint8_t rotationDeg = 0xFF;
    uint16_t normX = 0;
    uint16_t normY = 0;
    uint16_t pressure = 0;
    uint16_t contactRadius = 0;
};

// MSG_TOUCH (0x001D, 4 + 14 * N B, 1 <= N <= 10).
inline size_t encodeTouchPayload(uint8_t* out, const uint8_t flags,
                                 const TouchContactWire* contacts, const size_t count) {
    if (contacts == nullptr || count == 0 || count > TOUCH_MAX_CONTACTS) return 0;
    out[0] = static_cast<uint8_t>(count);
    out[1] = flags;
    putLE16(out + 2, 0);
    size_t at = TOUCH_HEADER_BYTES;
    for (size_t i = 0; i < count; ++i) {
        putLE32(out + at, contacts[i].pointerId);
        out[at + 4] = contacts[i].eventType;
        out[at + 5] = contacts[i].rotationDeg;
        putLE16(out + at + 6, contacts[i].normX);
        putLE16(out + at + 8, contacts[i].normY);
        putLE16(out + at + 10, contacts[i].pressure);
        putLE16(out + at + 12, contacts[i].contactRadius);
        at += TOUCH_CONTACT_BYTES;
    }
    return at;
}

// MSG_PEN (0x001E, 18B).
inline void encodePenPayload(uint8_t out[PEN_PAYLOAD_BYTES], const uint8_t eventType,
                             const uint8_t toolAndBtns, const uint16_t normX, const uint16_t normY,
                             const uint16_t pressure, const int16_t tiltXDeg,
                             const int16_t tiltYDeg, const uint16_t rotationDeg,
                             const uint32_t eventTimeUs) {
    out[0] = eventType;
    out[1] = toolAndBtns;
    putLE16(out + 2, normX);
    putLE16(out + 4, normY);
    putLE16(out + 6, pressure);
    putLE16(out + 8, static_cast<uint16_t>(tiltXDeg));
    putLE16(out + 10, static_cast<uint16_t>(tiltYDeg));
    putLE16(out + 12, rotationDeg);
    putLE32(out + 14, eventTimeUs);
}

// MSG_CLIPBOARD (0x001F, 10 + N B, 0 <= N <= 1400).
inline size_t encodeClipboardPayload(uint8_t* out, const uint32_t transferId,
                                     const uint16_t chunkIdx, const uint16_t chunkTotal,
                                     const uint8_t flags, const uint8_t mimeType,
                                     const uint8_t* chunk, const size_t chunkLen) {
    if (chunkLen > CLIPBOARD_MAX_CHUNK_BYTES) return 0;
    dish_bits::storeBe32(out, transferId);
    dish_bits::storeBe16(out + 4, chunkIdx);
    dish_bits::storeBe16(out + 6, chunkTotal);
    out[8] = flags;
    out[9] = mimeType;
    for (size_t i = 0; i < chunkLen; ++i) out[CLIPBOARD_HEADER_BYTES + i] = chunk[i];
    return CLIPBOARD_HEADER_BYTES + chunkLen;
}

inline constexpr uint8_t SESSION_MODE_DESKTOP = 0;
inline constexpr uint8_t SESSION_MODE_GAME = 1;

struct SessionModePayload {
    uint8_t mode = SESSION_MODE_DESKTOP;
    uint8_t reason = 0;
    uint16_t flags = 0;
    uint32_t screenEpoch = 0;
};

// MSG_SESSION_MODE (0x0020, 8B): mode(u8), reason(u8), flags(u16 BE), screenEpoch(u32 BE).
inline void encodeSessionModePayload(uint8_t out[SESSION_MODE_PAYLOAD_BYTES],
                                     const SessionModePayload& m) {
    out[0] = m.mode;
    out[1] = m.reason;
    dish_bits::storeBe16(out + 2, m.flags);
    dish_bits::storeBe32(out + 4, m.screenEpoch);
}

inline SessionModePayload decodeSessionModePayload(const uint8_t in[SESSION_MODE_PAYLOAD_BYTES]) {
    SessionModePayload m;
    m.mode = in[0];
    m.reason = in[1];
    m.flags = dish_bits::loadBe16(in + 2);
    m.screenEpoch = dish_bits::loadBe32(in + 4);
    return m;
}

} // namespace dish_wire
