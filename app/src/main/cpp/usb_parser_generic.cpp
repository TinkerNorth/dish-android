// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "usb_parsers_internal.h"

namespace usbparsers {

using detail::ButtonBit;
using detail::buttonsFromByte;
using detail::decodeU8Sticks;
using detail::kLowNibbleMask;
using detail::kTriggerMax;
using detail::setDpadFromHat;
using gamepad::DeviceState;
using gamepad::XUSB_A;
using gamepad::XUSB_B;
using gamepad::XUSB_BACK;
using gamepad::XUSB_LB;
using gamepad::XUSB_RB;
using gamepad::XUSB_START;
using gamepad::XUSB_THUMB_L;
using gamepad::XUSB_THUMB_R;
using gamepad::XUSB_X;
using gamepad::XUSB_Y;

namespace {

// Stadia report 0x03: four centred uint8 sticks, two 8-bit triggers, a hat byte, then the face and
// system button bytes.
constexpr uint8_t kStadiaInputReport = 0x03;
constexpr size_t kStadiaMinLen = 11;
constexpr size_t kStadiaSticksOffset = 1;
constexpr size_t kStadiaLeftTriggerByte = 5;
constexpr size_t kStadiaRightTriggerByte = 6;
constexpr size_t kStadiaHatByte = 7;
constexpr size_t kStadiaFaceByte = 8;
constexpr size_t kStadiaSystemByte = 9;
constexpr ButtonBit kStadiaFaceByteBits[] = {
    {0x40, XUSB_A}, {0x20, XUSB_B},  {0x10, XUSB_X},
    {0x08, XUSB_Y}, {0x04, XUSB_LB}, {0x02, XUSB_RB},
};
constexpr ButtonBit kStadiaSystemByteBits[] = {
    {0x80, XUSB_START},
    {0x40, XUSB_BACK},
    {0x20, XUSB_THUMB_L},
    {0x10, XUSB_THUMB_R},
};

uint16_t decodeStadiaButtons(const uint8_t faceByte, const uint8_t systemByte, const uint8_t hat) {
    const uint16_t face = buttonsFromByte(faceByte, kStadiaFaceByteBits);
    const uint16_t system = buttonsFromByte(systemByte, kStadiaSystemByteBits);
    return setDpadFromHat((uint16_t)(face | system), (uint8_t)(hat & kLowNibbleMask));
}

// The fixed-offset guess for a HID gamepad whose descriptor did not parse: four centred uint8
// sticks, a byte of hat nibble plus face buttons, and a byte of the rest with the triggers as its
// top two bits. Anything shorter is not gamepad-shaped and is dropped rather than published as
// noise.
constexpr size_t kGenericHidMinReportLen = 7;
constexpr size_t kHidButtonsLoByte = 4;
constexpr size_t kHidButtonsHiByte = 5;
constexpr uint8_t kHidLeftTriggerBit = 0x40;
constexpr uint8_t kHidRightTriggerBit = 0x80;
constexpr ButtonBit kHidButtonsLoBits[] = {
    {0x10, XUSB_A},
    {0x20, XUSB_B},
    {0x40, XUSB_X},
    {0x80, XUSB_Y},
};
constexpr ButtonBit kHidButtonsHiBits[] = {
    {0x01, XUSB_LB},    {0x02, XUSB_RB},      {0x04, XUSB_BACK},
    {0x08, XUSB_START}, {0x10, XUSB_THUMB_L}, {0x20, XUSB_THUMB_R},
};

uint16_t decodeGenericHidButtons(const uint8_t btnLo, const uint8_t btnHi) {
    const uint16_t face = buttonsFromByte(btnLo, kHidButtonsLoBits);
    const uint16_t rest = buttonsFromByte(btnHi, kHidButtonsHiBits);
    return setDpadFromHat((uint16_t)(face | rest), (uint8_t)(btnLo & kLowNibbleMask));
}

} // namespace

namespace detail {

bool decodeStadia(const uint8_t* buf, const size_t len, DeviceState& s) {
    if (len < kStadiaMinLen) return false;
    if (buf[0] != kStadiaInputReport) return false;
    decodeU8Sticks(buf + kStadiaSticksOffset, s);
    s.bLT = buf[kStadiaLeftTriggerByte];
    s.bRT = buf[kStadiaRightTriggerByte];
    s.wButtons =
        decodeStadiaButtons(buf[kStadiaFaceByte], buf[kStadiaSystemByte], buf[kStadiaHatByte]);
    return true;
}

} // namespace detail

bool decodeGenericHidGamepad(const uint8_t* buf, const size_t len, DeviceState& s) {
    if (len < kGenericHidMinReportLen) return false;
    decodeU8Sticks(buf, s);
    const uint8_t btnLo = buf[kHidButtonsLoByte];
    const uint8_t btnHi = buf[kHidButtonsHiByte];
    s.wButtons = decodeGenericHidButtons(btnLo, btnHi);
    s.bLT = dish_bits::anyBit(btnHi, kHidLeftTriggerBit) ? kTriggerMax : 0;
    s.bRT = dish_bits::anyBit(btnHi, kHidRightTriggerBit) ? kTriggerMax : 0;
    return true;
}

} // namespace usbparsers
