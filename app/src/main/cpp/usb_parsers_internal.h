// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <string.h>

#include <algorithm>
#include <cstddef>
#include <cstdint>

#include "bits.h"
#include "gamepad_input.h"
#include "usb_parsers.h"

namespace usbparsers::detail {

inline constexpr int64_t kAxisMax = 32767;
inline constexpr int64_t kAxisMin = -32768;
inline constexpr uint8_t kTriggerMax = 255;
inline constexpr int32_t kU8AxisCenter = 128;
// 255 * 257 = 65535: an 8-bit axis stretched over the whole 16-bit range.
inline constexpr int32_t kU8ToI16 = 257;
inline constexpr int32_t kWireAxisSpan = 65535;
inline constexpr uint32_t kHighByteShift = 8;
inline constexpr uint32_t kNibbleShift = 4;
inline constexpr uint32_t kLowNibbleMask = 0x0F;
inline constexpr unsigned kPercentFull = 100;

inline int16_t clampI16(const int64_t v) { return (int16_t)std::clamp(v, kAxisMin, kAxisMax); }

inline uint8_t highByte(const uint16_t v) { return dish_bits::byteOf(dish_bits::u32(v), 1U); }

inline int16_t rdLe16(const uint8_t* b, const int off) {
    return dish_bits::asInt16(dish_bits::loadLe16(b + off));
}

inline uint32_t rdLe24(const uint8_t* b) { return dish_bits::loadLe24(b); }

inline uint32_t rdLe32(const uint8_t* b) { return dish_bits::loadLe32(b); }

// Two 12-bit values packed little-endian into three bytes: the first is [0] plus the low nibble of
// [1], the second the high nibble of [1] plus [2].
inline void unpackTwo12Bit(const uint8_t* p, uint16_t& first, uint16_t& second) {
    first = dish_bits::low16(dish_bits::u32(p[0]) |
                             ((dish_bits::u32(p[1]) & kLowNibbleMask) << kHighByteShift));
    second = dish_bits::low16((dish_bits::u32(p[1]) >> kNibbleShift) |
                              (dish_bits::u32(p[2]) << kNibbleShift));
}

inline int16_t scaleU8Centered(const uint8_t v, const bool invert) {
    const int32_t centered = (int32_t)v - kU8AxisCenter;
    const int32_t oriented = invert ? -centered : centered;
    return clampI16((int64_t)oriented * kU8ToI16);
}

// Four uint8 stick bytes with 128 = center, in the order LX LY RX RY; the Y axes are down-positive
// and so inverted to XUSB's up-positive convention.
inline void decodeU8Sticks(const uint8_t* sticks, gamepad::DeviceState& s) {
    s.sLX = scaleU8Centered(sticks[0], false);
    s.sLY = scaleU8Centered(sticks[1], true);
    s.sRX = scaleU8Centered(sticks[2], false);
    s.sRY = scaleU8Centered(sticks[3], true);
}

inline uint16_t setDpadFromHat(const uint16_t buttons, const uint8_t hat) {
    const uint16_t withoutDpad =
        dish_bits::low16(dish_bits::u32(buttons) & ~dish_bits::u32(gamepad::XUSB_DPAD_MASK));
    const int direction = static_cast<int>(dish_bits::u32(hat) & kLowNibbleMask);
    return (uint16_t)(withoutDpad | gamepad::hatDirectionBits(direction));
}

// One bit of a report's button byte and the XUSB bit it drives.
struct ButtonBit {
    uint8_t mask;
    uint16_t xusb;
};

template <size_t N>
inline uint16_t buttonsFromByte(const uint8_t byte, const ButtonBit (&bits)[N]) {
    uint16_t buttons = 0;
    for (const ButtonBit& bit : bits) {
        const bool isDown = (byte & bit.mask) != 0;
        if (isDown) buttons |= bit.xusb;
    }
    return buttons;
}

// Both Xbox reports and Steam Triton lay the four stick axes out as little-endian int16 in the
// order LX LY RX RY; only the base offset moves.
inline void readSticksLe16(const uint8_t* buf, const int base, gamepad::DeviceState& s) {
    s.sLX = rdLe16(buf, base);
    s.sLY = rdLe16(buf, base + 2);
    s.sRX = rdLe16(buf, base + 4);
    s.sRY = rdLe16(buf, base + 6);
}

inline void setBattery(gamepad::DeviceState& s, const uint8_t level, const uint8_t status) {
    s.batteryLevel = level;
    s.batteryStatus = status;
}

inline void setBatteryUnknown(gamepad::DeviceState& s) {
    setBattery(s, PAD_BATTERY_LEVEL_UNKNOWN, PAD_BATTERY_STATUS_UNKNOWN);
}

struct InitPacket {
    const uint8_t* data;
    size_t len;
};

// A device's init packets in the order they must be sent. An empty one means the device has no
// sequence for that stage.
struct InitSequence {
    const InitPacket* packets;
    int count;
};

template <size_t N> constexpr int countOf(const InitPacket (&)[N]) { return (int)N; }

// Copies one packet into out; zero when it does not fit.
inline size_t copyPacket(const InitPacket& packet, uint8_t* out, const size_t outCap) {
    if (packet.len > outCap) return 0;
    memcpy(out, packet.data, packet.len);
    return packet.len;
}

// Copies the index-th packet of a sequence into out. Zero means there is no such packet, or it
// does not fit, which is how callers learn the sequence has ended.
inline size_t copyInitPacket(const InitSequence& sequence, const int index, uint8_t* out,
                             const size_t outCap) {
    if (index < 0 || index >= sequence.count) return 0;
    return copyPacket(sequence.packets[index], out, outCap);
}

// Copies a fixed report template into out; 0 when it does not fit.
template <size_t N>
inline size_t startFromTemplate(const uint8_t (&tmpl)[N], uint8_t* out, const size_t outCap) {
    if (outCap < N) return 0;
    memcpy(out, tmpl, N);
    return N;
}

// Zeroes a report of `len` bytes and stamps its id; 0 when it does not fit.
inline size_t startZeroedReport(const uint8_t reportId, const size_t len, uint8_t* out,
                                const size_t outCap) {
    if (outCap < len) return 0;
    memset(out, 0, len);
    out[0] = reportId;
    return len;
}

inline bool rumbleIsRunning(const FeedbackState& st) { return st.strong != 0 || st.weak != 0; }

// Per-family internal entry points dispatched from usb_parsers.cpp.
bool decodeXInput360(const uint8_t* buf, size_t len, gamepad::DeviceState& s);
bool decodeXboxOneGip(const uint8_t* buf, size_t len, gamepad::DeviceState& s, ParserState& st);
size_t buildX360Rumble(uint16_t strong, uint16_t weak, uint8_t* out, size_t outCap);
size_t buildX360WirelessRumble(uint16_t strong, uint16_t weak, uint8_t* out, size_t outCap);
size_t buildGipRumble(uint8_t seq, uint16_t leftTrigger, uint16_t rightTrigger, uint16_t strong,
                      uint16_t weak, uint8_t* out, size_t outCap);

bool decodeDualShock4(const uint8_t* buf, size_t len, gamepad::DeviceState& s,
                      const PsImuCalib* calib);
bool decodeDualSense(const uint8_t* buf, size_t len, gamepad::DeviceState& s, ParserState* sticks);
size_t buildDs4Rumble(uint16_t strong, uint16_t weak, uint8_t* out, size_t outCap);
size_t buildDs5Rumble(const FeedbackState& st, uint8_t* out, size_t outCap);
size_t buildDs4Lightbar(uint8_t r, uint8_t g, uint8_t b, uint8_t* out, size_t outCap);
size_t buildDs5Lightbar(FeedbackState& st, uint8_t r, uint8_t g, uint8_t b, uint8_t* out,
                        size_t outCap);
size_t buildDs5PlayerLeds(const FeedbackState& st, uint8_t ledMask, uint8_t* out, size_t outCap);

bool decodeSwitchProUsb(const uint8_t* buf, size_t len, gamepad::DeviceState& s,
                        ParserState& sticks);
bool decodeSwitchN64Usb(const uint8_t* buf, size_t len, gamepad::DeviceState& s,
                        ParserState& sticks);
size_t buildSwitchRumble(uint16_t strong, uint16_t weak, uint8_t seq, uint8_t* out, size_t outCap);
size_t buildSwitchPlayerLeds(uint8_t ledMask, uint8_t seq, uint8_t* out, size_t outCap);
const char* switchStartStepName(SwitchStartStep step);
unsigned switchStartWriteTimeoutMs(SwitchStartStep step);

bool decodeSteamController(const uint8_t* buf, size_t len, gamepad::DeviceState& s,
                           ParserState& st);
bool decodeSteamControllerBle(const uint8_t* buf, size_t len, gamepad::DeviceState& s,
                              ParserState& st);
bool decodeSteamTriton(const uint8_t* buf, size_t len, gamepad::DeviceState& s, ParserState& st);
bool decodeTritonBattery(const uint8_t* buf, size_t len, gamepad::DeviceState& s);
WirelessEvent steamWirelessEvent(const uint8_t* buf, size_t len);
WirelessEvent tritonWirelessEvent(const uint8_t* buf, size_t len);
size_t buildTritonRumble(uint16_t strong, uint16_t weak, uint8_t* out, size_t outCap);

bool decodeStadia(const uint8_t* buf, size_t len, gamepad::DeviceState& s);

} // namespace usbparsers::detail
