// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "usb_parsers_internal.h"

#include <string.h>

#include <algorithm>

namespace usbparsers {

using detail::ButtonBit;
using detail::copyInitPacket;
using detail::countOf;
using detail::InitPacket;
using detail::InitSequence;
using detail::kHighByteShift;
using detail::kTriggerMax;
using gamepad::DeviceState;
using gamepad::XUSB_A;
using gamepad::XUSB_B;
using gamepad::XUSB_BACK;
using gamepad::XUSB_DPAD_DOWN;
using gamepad::XUSB_DPAD_LEFT;
using gamepad::XUSB_DPAD_RIGHT;
using gamepad::XUSB_DPAD_UP;
using gamepad::XUSB_GUIDE;
using gamepad::XUSB_LB;
using gamepad::XUSB_RB;
using gamepad::XUSB_START;
using gamepad::XUSB_THUMB_L;
using gamepad::XUSB_THUMB_R;
using gamepad::XUSB_X;
using gamepad::XUSB_Y;

namespace {

// Xbox 360 wired interrupt-IN report: type byte (0x00 for input), length byte, dpad/menu byte,
// face byte, the two 8-bit triggers, then the sticks.
constexpr size_t kX360ReportMinLen = 14;
constexpr uint8_t kX360InputReportType = 0x00;
constexpr size_t kX360DpadByte = 2;
constexpr size_t kX360FaceByte = 3;
constexpr size_t kX360LeftTriggerByte = 4;
constexpr size_t kX360RightTriggerByte = 5;
constexpr int kX360SticksOffset = 6;
constexpr ButtonBit kX360DpadByteBits[] = {
    {0x01, XUSB_DPAD_UP}, {0x02, XUSB_DPAD_DOWN}, {0x04, XUSB_DPAD_LEFT}, {0x08, XUSB_DPAD_RIGHT},
    {0x10, XUSB_START},   {0x20, XUSB_BACK},      {0x40, XUSB_THUMB_L},   {0x80, XUSB_THUMB_R},
};
constexpr ButtonBit kX360FaceByteBits[] = {
    {0x01, XUSB_LB}, {0x02, XUSB_RB}, {0x04, XUSB_GUIDE}, {0x10, XUSB_A},
    {0x20, XUSB_B},  {0x40, XUSB_X},  {0x80, XUSB_Y},
};

// Xbox One GIP: the main input report 0x20 (face byte, dpad byte, two 10-bit LE triggers, then the
// sticks) and the virtual-key report 0x07 that carries the Guide button in byte 4.
constexpr uint8_t kGipVirtualKeyReport = 0x07;
constexpr size_t kGipVirtualKeyMinLen = 5;
constexpr size_t kGipVirtualKeyStateByte = 4;
constexpr uint8_t kGipVirtualKeyPressedMask = 0x03;
constexpr uint8_t kGipInputReport = 0x20;
constexpr size_t kGipInputMinLen = 18;
constexpr size_t kGipFaceByte = 4;
constexpr size_t kGipDpadByte = 5;
constexpr size_t kGipLeftTriggerOffset = 6;
constexpr size_t kGipRightTriggerOffset = 8;
constexpr int kGipSticksOffset = 10;
constexpr uint16_t kGipTriggerMax = 1023;
constexpr ButtonBit kGipFaceByteBits[] = {
    {0x04, XUSB_START}, {0x08, XUSB_BACK}, {0x10, XUSB_A},
    {0x20, XUSB_B},     {0x40, XUSB_X},    {0x80, XUSB_Y},
};
constexpr ButtonBit kGipDpadByteBits[] = {
    {0x01, XUSB_DPAD_UP}, {0x02, XUSB_DPAD_DOWN}, {0x04, XUSB_DPAD_LEFT}, {0x08, XUSB_DPAD_RIGHT},
    {0x10, XUSB_LB},      {0x20, XUSB_RB},        {0x40, XUSB_THUMB_L},   {0x80, XUSB_THUMB_R},
};

uint8_t gipTriggerToXusb(const uint8_t lo, const uint8_t hi) {
    const uint16_t raw =
        dish_bits::low16(dish_bits::u32(lo) | (dish_bits::u32(hi) << kHighByteShift));
    const uint16_t clamped = std::min(raw, kGipTriggerMax);
    return (uint8_t)((clamped * kTriggerMax) / kGipTriggerMax);
}

// The Guide button is sticky, so it is held in ParserState and replayed over the last main report,
// which is all this frame can publish.
bool applyXboxVirtualKey(const uint8_t* buf, DeviceState& s, ParserState& st) {
    st.xboxGuideHeld = (buf[kGipVirtualKeyStateByte] & kGipVirtualKeyPressedMask) != 0;
    s = st.xboxLastMain;
    if (st.xboxGuideHeld) {
        s.wButtons |= XUSB_GUIDE;
    } else {
        s.wButtons = dish_bits::low16(dish_bits::u32(s.wButtons) & ~dish_bits::u32(XUSB_GUIDE));
    }
    return true;
}

// GIP init packets from Linux xpad. Power-on, LED and auth-done are universal; the S-init is the
// extra set-mode packet the Xbox One S / Elite Series 2 need. Byte 2 carries the sequence number,
// which buildGipInitPacket stamps in.
constexpr uint8_t kGipPowerOn[] = {0x05, 0x20, 0x00, 0x01, 0x00};
constexpr uint8_t kGipSInit[] = {0x05, 0x20, 0x00, 0x0F, 0x06};
constexpr uint8_t kGipLedOn[] = {0x0A, 0x20, 0x00, 0x03, 0x00, 0x01, 0x14};
constexpr uint8_t kGipAuthDone[] = {0x06, 0x20, 0x00, 0x02, 0x01, 0x00};

constexpr InitPacket kGipPowerOnSeq[] = {
    {kGipPowerOn, sizeof(kGipPowerOn)},
    {kGipLedOn, sizeof(kGipLedOn)},
    {kGipAuthDone, sizeof(kGipAuthDone)},
};

constexpr InitPacket kGipSSeq[] = {
    {kGipPowerOn, sizeof(kGipPowerOn)},
    {kGipSInit, sizeof(kGipSInit)},
    {kGipLedOn, sizeof(kGipLedOn)},
    {kGipAuthDone, sizeof(kGipAuthDone)},
};

InitSequence gipSequenceFor(const InitKind init) {
    if (init == InitKind::XBOX_ONE_POWERON) return {kGipPowerOnSeq, countOf(kGipPowerOnSeq)};
    if (init == InitKind::XBOX_ONE_S) return {kGipSSeq, countOf(kGipSSeq)};
    return {nullptr, 0};
}

// Xbox 360 wired: {type, length 0x08, 0, strong, weak, 0, 0, 0}.
constexpr uint8_t kX360RumbleTemplate[] = {0x00, 0x08, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00};
constexpr size_t kX360RumbleStrongByte = 3;
constexpr size_t kX360RumbleWeakByte = 4;

// Xbox 360 wireless receiver: the motor levels wrapped in the xpad360w frame.
constexpr uint8_t kX360WirelessRumbleTemplate[] = {0x00, 0x01, 0x0F, 0xC0, 0x00, 0x00,
                                                   0x00, 0x00, 0x00, 0x00, 0x00, 0x00};
constexpr size_t kX360WirelessRumbleStrongByte = 5;
constexpr size_t kX360WirelessRumbleWeakByte = 6;

// GIP rumble command: the sequence at [2], the motor mask 0x0F at [5] addressing all four motors,
// then the left trigger, right trigger, strong and weak levels, one byte each.
constexpr uint8_t kGipRumbleTemplate[] = {0x09, 0x00, 0x00, 0x09, 0x00, 0x0F, 0x00,
                                          0x00, 0x00, 0x00, 0xFF, 0x00, 0xFF};
constexpr size_t kGipRumbleSeqByte = 2;
constexpr size_t kGipRumbleLeftTriggerByte = 6;
constexpr size_t kGipRumbleRightTriggerByte = 7;
constexpr size_t kGipRumbleStrongByte = 8;
constexpr size_t kGipRumbleWeakByte = 9;
constexpr uint16_t kGipMotorDivisor = 512;

uint8_t gipMotorLevel(const uint16_t wireLevel) { return (uint8_t)(wireLevel / kGipMotorDivisor); }

} // namespace

namespace detail {

bool decodeXInput360(const uint8_t* buf, const size_t len, DeviceState& s) {
    if (len < kX360ReportMinLen) return false;
    if (buf[0] != kX360InputReportType) return false;

    const uint16_t dpadAndMenus = buttonsFromByte(buf[kX360DpadByte], kX360DpadByteBits);
    const uint16_t faceAndBumpers = buttonsFromByte(buf[kX360FaceByte], kX360FaceByteBits);
    s.wButtons = (uint16_t)(dpadAndMenus | faceAndBumpers);
    s.bLT = buf[kX360LeftTriggerByte];
    s.bRT = buf[kX360RightTriggerByte];
    readSticksLe16(buf, kX360SticksOffset, s);
    return true;
}

bool decodeXboxOneGip(const uint8_t* buf, const size_t len, DeviceState& s, ParserState& st) {
    const bool isVirtualKey = len >= kGipVirtualKeyMinLen && buf[0] == kGipVirtualKeyReport;
    if (isVirtualKey) return applyXboxVirtualKey(buf, s, st);
    if (len < kGipInputMinLen) return false;
    if (buf[0] != kGipInputReport) return false;

    const uint16_t faceAndMenus = buttonsFromByte(buf[kGipFaceByte], kGipFaceByteBits);
    const uint16_t dpadBumpersAndSticks = buttonsFromByte(buf[kGipDpadByte], kGipDpadByteBits);
    s.wButtons = (uint16_t)(faceAndMenus | dpadBumpersAndSticks);
    s.bLT = gipTriggerToXusb(buf[kGipLeftTriggerOffset], buf[kGipLeftTriggerOffset + 1]);
    s.bRT = gipTriggerToXusb(buf[kGipRightTriggerOffset], buf[kGipRightTriggerOffset + 1]);
    readSticksLe16(buf, kGipSticksOffset, s);

    st.xboxLastMain = s;
    if (st.xboxGuideHeld) s.wButtons |= XUSB_GUIDE;
    return true;
}

size_t buildX360Rumble(const uint16_t strong, const uint16_t weak, uint8_t* out,
                       const size_t outCap) {
    const size_t n = startFromTemplate(kX360RumbleTemplate, out, outCap);
    if (n == 0) return 0;
    out[kX360RumbleStrongByte] = highByte(strong);
    out[kX360RumbleWeakByte] = highByte(weak);
    return n;
}

size_t buildX360WirelessRumble(const uint16_t strong, const uint16_t weak, uint8_t* out,
                               const size_t outCap) {
    const size_t n = startFromTemplate(kX360WirelessRumbleTemplate, out, outCap);
    if (n == 0) return 0;
    out[kX360WirelessRumbleStrongByte] = highByte(strong);
    out[kX360WirelessRumbleWeakByte] = highByte(weak);
    return n;
}

// One report drives all four GIP motors, so every write carries all four levels.
size_t buildGipRumble(const uint8_t seq, const uint16_t leftTrigger, const uint16_t rightTrigger,
                      const uint16_t strong, const uint16_t weak, uint8_t* out,
                      const size_t outCap) {
    const size_t n = startFromTemplate(kGipRumbleTemplate, out, outCap);
    if (n == 0) return 0;
    out[kGipRumbleSeqByte] = seq;
    out[kGipRumbleLeftTriggerByte] = gipMotorLevel(leftTrigger);
    out[kGipRumbleRightTriggerByte] = gipMotorLevel(rightTrigger);
    out[kGipRumbleStrongByte] = gipMotorLevel(strong);
    out[kGipRumbleWeakByte] = gipMotorLevel(weak);
    return n;
}

} // namespace detail

size_t buildGipInitPacket(const InitKind init, const int index, const uint8_t seq, uint8_t* out,
                          const size_t outCap) {
    const size_t len = copyInitPacket(gipSequenceFor(init), index, out, outCap);
    if (len == 0) return 0;
    out[2] = seq;
    return len;
}

size_t buildGipAck(const uint8_t* report, const size_t len, uint8_t* out, const size_t outCap) {
    constexpr size_t kHeaderBytes = 4;
    constexpr uint8_t kNeedsAckFlags = 0x30;
    if (len < kHeaderBytes || outCap < kGipAckBytes) return 0;
    const bool asksForAnAck = (report[1] & kNeedsAckFlags) == kNeedsAckFlags;
    if (!asksForAnAck) return 0;
    const uint8_t ack[kGipAckBytes] = {0x01,      0x20, report[2], 0x09, 0x00, report[0], 0x20,
                                       report[3], 0x00, 0x00,      0x00, 0x00, 0x00};
    memcpy(out, ack, kGipAckBytes);
    return kGipAckBytes;
}

} // namespace usbparsers
