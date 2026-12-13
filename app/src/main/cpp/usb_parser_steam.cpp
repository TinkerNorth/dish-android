// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "usb_parsers_internal.h"
#include "wire_encoders.h"

#include <string.h>

#include <algorithm>

namespace usbparsers {

using detail::clampI16;
using detail::copyInitPacket;
using detail::countOf;
using detail::highByte;
using detail::InitPacket;
using detail::InitSequence;
using detail::kAxisMax;
using detail::kPercentFull;
using detail::kTriggerMax;
using detail::rdLe16;
using detail::rdLe24;
using detail::rdLe32;
using detail::rumbleIsRunning;
using detail::startZeroedReport;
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

// Steam Controller state packet, layout from SDL's src/joystick/hidapi/steam headers (zlib,
// Copyright (C) Valve Corporation; see THIRD_PARTY.md). Buttons occupy the low 24 bits of a 64-bit
// field whose bytes 3 and 4 are the analog triggers.
constexpr uint32_t kSteamRightTriggerClick = 0x000001;
constexpr uint32_t kSteamLeftTriggerClick = 0x000002;
constexpr uint32_t kSteamRightBumper = 0x000004;
constexpr uint32_t kSteamLeftBumper = 0x000008;
constexpr uint32_t kSteamNorth = 0x000010;
constexpr uint32_t kSteamEast = 0x000020;
constexpr uint32_t kSteamWest = 0x000040;
constexpr uint32_t kSteamSouth = 0x000080;
constexpr uint32_t kSteamDpadUp = 0x000100;
constexpr uint32_t kSteamDpadRight = 0x000200;
constexpr uint32_t kSteamDpadLeft = 0x000400;
constexpr uint32_t kSteamDpadDown = 0x000800;
constexpr uint32_t kSteamMenu = 0x001000;
constexpr uint32_t kSteamGuide = 0x002000;
constexpr uint32_t kSteamEscape = 0x004000;
constexpr uint32_t kSteamBackLeft = 0x008000;
constexpr uint32_t kSteamBackRight = 0x010000;
constexpr uint32_t kSteamLeftPadClicked = 0x020000;
constexpr uint32_t kSteamRightPadClicked = 0x040000;
constexpr uint32_t kSteamLeftPadFinger = 0x080000;
constexpr uint32_t kSteamRightPadFinger = 0x100000;
constexpr uint32_t kSteamStickButton = 0x400000;
constexpr uint32_t kSteamLeftPadAndStick = 0x800000;

// Packet framing per the Linux hid-steam driver: {version u16 LE, type, payload length, payload}.
constexpr size_t kSteamStateLen = 48;
constexpr uint8_t kSteamVersionLo = 0x01;
constexpr uint8_t kSteamVersionHi = 0x00;
constexpr uint8_t kSteamStateType = 0x01;
constexpr uint8_t kSteamWirelessType = 0x03;
constexpr size_t kSteamWirelessEventLen = 5;
constexpr uint8_t kSteamWirelessMinPayloadLen = 0x01;
constexpr uint8_t kSteamWirelessDisconnect = 0x01;
constexpr uint8_t kSteamWirelessConnect = 0x02;
constexpr uint8_t kSteamWirelessPaired = 0x03;
constexpr size_t kSteamButtonsOffset = 8;
constexpr size_t kSteamLeftTriggerByte = 11;
constexpr size_t kSteamRightTriggerByte = 12;
constexpr int kSteamLeftAxesOffset = 16;
constexpr int kSteamRightPadOffset = 20;
constexpr int kSteamAccelOffset = 28;
constexpr int kSteamGyroOffset = 34;
constexpr int32_t kSteamTriggerMaxAnalog = 26000;
// The 8-bit trigger byte replicated into the 15-bit scale SDL reads the pad at.
constexpr uint32_t kSteamTriggerWidenShift = 7;
constexpr int64_t kQ16One = 65536;
// 15 degrees in Q16; the pads sit rotated on the shell and SDL applies the same correction.
constexpr int64_t kSteamPadCos = 63303;
constexpr int64_t kSteamPadSin = 16962;
// Steam reports gyro over +-2000 deg/s and accel over +-2g against the wire's +-2000 deg/s and
// +-4 g, so gyro passes through at 32767/32768 and accel halves.
constexpr int64_t kSteamGyroDivisor = 32768;
constexpr int64_t kSteamAccelDivisor = 65536;

bool isSteamPacket(const uint8_t* buf, const uint8_t type) {
    const bool isTheVersion = buf[0] == kSteamVersionLo && buf[1] == kSteamVersionHi;
    return isTheVersion && buf[2] == type;
}

uint8_t steamTriggerToWire(const uint8_t raw) {
    const int32_t widened =
        dish_bits::asInt32((dish_bits::u32(raw) << kSteamTriggerWidenShift) | dish_bits::u32(raw));
    const int32_t clamped = std::min(widened, kSteamTriggerMaxAnalog);
    return (uint8_t)((clamped * kTriggerMax) / kSteamTriggerMaxAnalog);
}

// SDL adds a further +1000 to each axis while a finger is down. That is harmless for a touch
// surface but would park a stick off centre, so it is deliberately not carried over. SDL rotates
// the right pad by the shell angle and the left pad by its negative.
void steamRotatePad(const int32_t x, const int32_t y, int16_t& outX, int16_t& outY) {
    outX = clampI16((kSteamPadCos * x - kSteamPadSin * y) / kQ16One);
    outY = clampI16((kSteamPadSin * x + kSteamPadCos * y) / kQ16One);
}

void steamRotateLeftPad(const int32_t x, const int32_t y, int16_t& outX, int16_t& outY) {
    outX = clampI16((kSteamPadCos * x + kSteamPadSin * y) / kQ16One);
    outY = clampI16((kSteamPadCos * y - kSteamPadSin * x) / kQ16One);
}

int16_t steamGyroToWire(const int32_t raw) {
    return clampI16((int64_t)raw * kAxisMax / kSteamGyroDivisor);
}

int16_t steamAccelToWire(const int32_t raw) {
    return clampI16((int64_t)raw * kAxisMax / kSteamAccelDivisor);
}

uint16_t decodeSteamButtons(const uint32_t btn) {
    uint16_t buttons = 0;
    if (dish_bits::anyBit(btn, kSteamSouth)) buttons |= XUSB_A;
    if (dish_bits::anyBit(btn, kSteamEast)) buttons |= XUSB_B;
    if (dish_bits::anyBit(btn, kSteamWest)) buttons |= XUSB_X;
    if (dish_bits::anyBit(btn, kSteamNorth)) buttons |= XUSB_Y;
    if (dish_bits::anyBit(btn, kSteamLeftBumper)) buttons |= XUSB_LB;
    if (dish_bits::anyBit(btn, kSteamRightBumper)) buttons |= XUSB_RB;
    if (dish_bits::anyBit(btn, kSteamMenu)) buttons |= XUSB_BACK;
    if (dish_bits::anyBit(btn, kSteamEscape)) buttons |= XUSB_START;
    if (dish_bits::anyBit(btn, kSteamGuide)) buttons |= XUSB_GUIDE;
    if (dish_bits::anyBit(btn, kSteamDpadUp)) buttons |= XUSB_DPAD_UP;
    if (dish_bits::anyBit(btn, kSteamDpadDown)) buttons |= XUSB_DPAD_DOWN;
    if (dish_bits::anyBit(btn, kSteamDpadLeft)) buttons |= XUSB_DPAD_LEFT;
    if (dish_bits::anyBit(btn, kSteamDpadRight)) buttons |= XUSB_DPAD_RIGHT;
    return buttons;
}

// The extras in SDL's names: the grips are its two paddles and the full-pull trigger bits its
// trigger clicks. The pad clicks are the trackpad router's.
uint32_t steamExtendedButtons(const uint32_t btn) {
    uint32_t word = 0;
    if (dish_bits::anyBit(btn, kSteamBackLeft)) word |= dish_wire::EXT_BUTTON_LEFT_PADDLE1;
    if (dish_bits::anyBit(btn, kSteamBackRight)) word |= dish_wire::EXT_BUTTON_RIGHT_PADDLE1;
    if (dish_bits::anyBit(btn, kSteamLeftTriggerClick)) {
        word |= dish_wire::EXT_BUTTON_LEFT_TRIGGER_CLICK;
    }
    if (dish_bits::anyBit(btn, kSteamRightTriggerClick)) {
        word |= dish_wire::EXT_BUTTON_RIGHT_TRIGGER_CLICK;
    }
    return word;
}

struct SteamPadAxes {
    int16_t leftX = 0;
    int16_t leftY = 0;
    int16_t rightX = 0;
    int16_t rightY = 0;
};

// The two pads as the router takes them. A left-pad click with no finger on the pad is the
// stick's (trackSteamLeftStick), so it is not the pad's here.
gamepad::SteamPads steamPadsFrom(const SteamPadAxes& axes, const uint32_t btn) {
    gamepad::SteamPads pads;
    pads.left.active = (btn & kSteamLeftPadFinger) != 0;
    if (pads.left.active) steamRotateLeftPad(axes.leftX, axes.leftY, pads.left.x, pads.left.y);
    pads.left.click = pads.left.active && (btn & kSteamLeftPadClicked) != 0;
    pads.right.active = (btn & kSteamRightPadFinger) != 0;
    if (pads.right.active) steamRotatePad(axes.rightX, axes.rightY, pads.right.x, pads.right.y);
    pads.right.click = (btn & kSteamRightPadClicked) != 0;
    return pads;
}

gamepad::SteamPads steamPads(const uint8_t* buf, const uint32_t btn) {
    const SteamPadAxes axes{
        rdLe16(buf, kSteamLeftAxesOffset), rdLe16(buf, kSteamLeftAxesOffset + 2),
        rdLe16(buf, kSteamRightPadOffset), rdLe16(buf, kSteamRightPadOffset + 2)};
    return steamPadsFrom(axes, btn);
}

// One pair of axes carries either the stick or the left pad. The finger-down bit says which; the
// interleave bit means pad frames alternate with stick frames worth holding on to.
void trackSteamLeftStick(const uint8_t* buf, const uint32_t btn, ParserState& st,
                         uint16_t& buttons) {
    const bool padOnLeft = (btn & kSteamLeftPadFinger) != 0;
    const bool interleaved = (btn & kSteamLeftPadAndStick) != 0;
    if (!padOnLeft) {
        st.steamStickX = rdLe16(buf, kSteamLeftAxesOffset);
        st.steamStickY = rdLe16(buf, kSteamLeftAxesOffset + 2);
        const bool clickIsTheStick = !interleaved && (btn & kSteamLeftPadClicked) != 0;
        if (clickIsTheStick) buttons |= XUSB_THUMB_L;
    } else if (!interleaved) {
        st.steamStickX = 0;
        st.steamStickY = 0;
    }
    if (dish_bits::anyBit(btn, kSteamStickButton)) buttons |= XUSB_THUMB_L;
}

void publishSteamMotion(const SteamImu& imu, DeviceState& s) {
    const int16_t ax = imu.accel[0];
    const int16_t ay = imu.accel[1];
    const int16_t az = imu.accel[2];
    const int16_t gx = imu.gyro[0];
    const int16_t gy = imu.gyro[1];
    const int16_t gz = imu.gyro[2];
    const uint32_t imuBits =
        dish_bits::u32(dish_bits::asUint16(ax)) | dish_bits::u32(dish_bits::asUint16(ay)) |
        dish_bits::u32(dish_bits::asUint16(az)) | dish_bits::u32(dish_bits::asUint16(gx)) |
        dish_bits::u32(dish_bits::asUint16(gy)) | dish_bits::u32(dish_bits::asUint16(gz));
    const bool imuIsAlive = imuBits != 0U;
    if (!imuIsAlive) return;

    s.gyroX = steamGyroToWire(gx);
    s.gyroY = steamGyroToWire(gz);
    s.gyroZ = steamGyroToWire(gy);
    s.accelX = steamAccelToWire(ax);
    s.accelY = steamAccelToWire(az);
    s.accelZ = steamAccelToWire(-(int32_t)ay);
    s.motionValid = true;
}

void readSteamTriple(const uint8_t* b, int16_t (&out)[3]) {
    for (int axis = 0; axis < 3; axis++) out[axis] = rdLe16(b, 2 * axis);
}

void decodeSteamMotion(const uint8_t* buf, DeviceState& s) {
    SteamImu imu;
    readSteamTriple(buf + kSteamAccelOffset, imu.accel);
    readSteamTriple(buf + kSteamGyroOffset, imu.gyro);
    publishSteamMotion(imu, s);
}

// The Steam Controller (2015) on Bluetooth LE, from SDL's SDL_hidapi_steam.c (zlib, Copyright (C)
// Valve Corporation and Sam Lantinga; see THIRD_PARTY.md). A notification is one segment behind
// the report number SDL's Android bridge puts in front: a header (data, the last, the segment
// number) and 18 payload bytes. The packet the segments make is a type nibble and an option mask
// naming the chunks that follow, in the order UpdateBLESteamControllerState reads them.
constexpr uint8_t kSteamBleReportNumber = 0x03;
constexpr size_t kSteamBleSegmentHeaderByte = 1;
constexpr size_t kSteamBleSegmentPayloadOffset = 2;
constexpr size_t kSteamBleSegmentLen = kSteamBleSegmentPayloadOffset + STEAM_BLE_SEGMENT_PAYLOAD;
constexpr uint8_t kSteamBleSegmentData = 0x80;
constexpr uint8_t kSteamBleSegmentLast = 0x40;
constexpr uint8_t kSteamBleSegmentNumberMask = 0x07;
constexpr uint8_t kSteamBleTypeMask = 0x0F;
constexpr uint8_t kSteamBleStateType = 4;
constexpr uint32_t kSteamBleMaskLowNibble = 0xF0;
constexpr size_t kSteamBleChunksOffset = 2;
constexpr uint32_t kSteamBleButtonChunk = 0x0010;
constexpr uint32_t kSteamBleTriggerChunk = 0x0020;
constexpr uint32_t kSteamBleHighButtonChunk = 0x0040;
constexpr uint32_t kSteamBleStickChunk = 0x0080;
constexpr uint32_t kSteamBleLeftPadChunk = 0x0100;
constexpr uint32_t kSteamBleRightPadChunk = 0x0200;
constexpr uint32_t kSteamBleAccelChunk = 0x0400;
constexpr uint32_t kSteamBleGyroChunk = 0x0800;
constexpr uint32_t kSteamBleQuatChunk = 0x1000;
constexpr size_t kSteamBleButtonBytes = 3;
constexpr size_t kSteamBleTriggerBytes = 2;
constexpr size_t kSteamBlePairBytes = 4;
constexpr size_t kSteamBleTripleBytes = 6;
constexpr size_t kSteamBleQuatBytes = 8;

void restartSteamBleAssembly(SteamBleAssembly& a) {
    memset(a.packet, 0, sizeof(a.packet));
    a.nextSegment = 0;
}

// SDL keeps a segment whose number is the one it expects, and starts over on any other, keeping
// the segment only when it is a packet's first.
bool keepsSteamBleSegment(const int number, SteamBleAssembly& a) {
    if (number == a.nextSegment) return true;
    restartSteamBleAssembly(a);
    return number == 0;
}

// SDL's WriteSegmentToSteamControllerPacketAssembler on its BLE path: the packet's length once its
// last segment is in; 0 before then, and for a segment it drops.
size_t assembleSteamBleSegment(const uint8_t* seg, const size_t len, SteamBleAssembly& a) {
    const bool isThePadsReport = len > 0 && seg[0] == kSteamBleReportNumber;
    if (!isThePadsReport) return 0;
    if (len != kSteamBleSegmentLen) {
        restartSteamBleAssembly(a);
        return 0;
    }
    const uint8_t header = seg[kSteamBleSegmentHeaderByte];
    const bool carriesData = (header & kSteamBleSegmentData) != 0;
    if (!carriesData) return 0;
    const int number = header & kSteamBleSegmentNumberMask;
    if (!keepsSteamBleSegment(number, a)) return 0;
    memcpy(a.packet + (size_t)number * STEAM_BLE_SEGMENT_PAYLOAD,
           seg + kSteamBleSegmentPayloadOffset, STEAM_BLE_SEGMENT_PAYLOAD);
    const bool isTheLast = (header & kSteamBleSegmentLast) != 0;
    if (!isTheLast) {
        a.nextSegment++;
        return 0;
    }
    a.nextSegment = 0;
    return (size_t)(number + 1) * STEAM_BLE_SEGMENT_PAYLOAD;
}

// One packet's chunks, read front to back; a chunk past the packet's end overruns it.
struct SteamBleChunks {
    const uint8_t* packet;
    size_t len;
    uint32_t mask;
    size_t at = kSteamBleChunksOffset;
    bool overrun = false;
};

// Whether the mask names the chunk and the packet holds it; a named chunk past the end overruns.
bool holdsSteamBleChunk(SteamBleChunks& c, const uint32_t chunk, const size_t bytes) {
    const bool named = (c.mask & chunk) != 0;
    if (!named) return false;
    const bool fits = c.at + bytes <= c.len;
    if (!fits) c.overrun = true;
    return fits;
}

// The next chunk, or null when the mask does not name it or the packet ends first.
const uint8_t* takeSteamBleChunk(SteamBleChunks& c, const uint32_t chunk, const size_t bytes) {
    if (!holdsSteamBleChunk(c, chunk, bytes)) return nullptr;
    const uint8_t* const start = c.packet + c.at;
    c.at += bytes;
    return start;
}

void readSteamBlePair(SteamBleChunks& c, const uint32_t chunk, int16_t& x, int16_t& y) {
    const uint8_t* const b = takeSteamBleChunk(c, chunk, kSteamBlePairBytes);
    if (b == nullptr) return;
    x = rdLe16(b, 0);
    y = rdLe16(b, 2);
}

void readSteamBleTriple(SteamBleChunks& c, const uint32_t chunk, int16_t (&out)[3]) {
    const uint8_t* const b = takeSteamBleChunk(c, chunk, kSteamBleTripleBytes);
    if (b != nullptr) readSteamTriple(b, out);
}

void readSteamBleButtons(SteamBleChunks& c, SteamBleHeld& held) {
    const uint8_t* const b = takeSteamBleChunk(c, kSteamBleButtonChunk, kSteamBleButtonBytes);
    if (b != nullptr) held.buttons = rdLe24(b);
}

void readSteamBleTriggers(SteamBleChunks& c, SteamBleHeld& held) {
    const uint8_t* const b = takeSteamBleChunk(c, kSteamBleTriggerChunk, kSteamBleTriggerBytes);
    if (b == nullptr) return;
    held.leftTrigger = b[0];
    held.rightTrigger = b[1];
}

// SDL keeps the high button bytes and the orientation quaternion but reads neither; they are
// stepped over so the chunks after them land where they are.
void stepOverSteamBleChunk(SteamBleChunks& c, const uint32_t chunk, const size_t bytes) {
    if (holdsSteamBleChunk(c, chunk, bytes)) c.at += bytes;
}

// What a packet's chunks say over the held state, kept only when the packet holds every chunk it
// names.
bool readSteamBleChunks(const uint8_t* packet, const size_t len, SteamBleHeld& held) {
    const uint32_t mask =
        (dish_bits::u32(packet[0]) & kSteamBleMaskLowNibble) | (dish_bits::u32(packet[1]) << 8U);
    SteamBleChunks c{packet, len, mask};
    SteamBleHeld next = held;
    readSteamBleButtons(c, next);
    readSteamBleTriggers(c, next);
    stepOverSteamBleChunk(c, kSteamBleHighButtonChunk, kSteamBleButtonBytes);
    readSteamBlePair(c, kSteamBleStickChunk, next.stickX, next.stickY);
    readSteamBlePair(c, kSteamBleLeftPadChunk, next.leftPadX, next.leftPadY);
    readSteamBlePair(c, kSteamBleRightPadChunk, next.rightPadX, next.rightPadY);
    readSteamBleTriple(c, kSteamBleAccelChunk, next.imu.accel);
    readSteamBleTriple(c, kSteamBleGyroChunk, next.imu.gyro);
    stepOverSteamBleChunk(c, kSteamBleQuatChunk, kSteamBleQuatBytes);
    if (c.overrun) return false;
    held = next;
    return true;
}

// The held state through the wired pad's mappings; on this transport the stick and the left pad
// are chunks of their own, so the stick's click is only ever its own bit.
void publishSteamBleHeld(const SteamBleHeld& held, DeviceState& s, ParserState& st) {
    uint16_t buttons = decodeSteamButtons(held.buttons);
    if (dish_bits::anyBit(held.buttons, kSteamStickButton)) buttons |= XUSB_THUMB_L;
    s.wButtons = buttons;
    s.extButtons = steamExtendedButtons(held.buttons);
    s.bLT = steamTriggerToWire(held.leftTrigger);
    s.bRT = steamTriggerToWire(held.rightTrigger);
    s.sLX = held.stickX;
    s.sLY = held.stickY;
    const SteamPadAxes axes{held.leftPadX, held.leftPadY, held.rightPadX, held.rightPadY};
    gamepad::routeSteamTrackpads(st.trackpadPick, gamepad::SteamModel::CONTROLLER_2015,
                                 steamPadsFrom(axes, held.buttons), st.padScroll, s);
    publishSteamMotion(held.imu, s);
}

// Steam Controller (2026) reports, layouts from SDL's src/joystick/hidapi/steam headers and its
// SDL_hidapi_steam_triton.c (zlib, Copyright (C) Valve Corporation and Sam Lantinga; see
// THIRD_PARTY.md): a report id, then a packed struct. The three state reports share everything
// SDL's HandleGenericState reads, and the timestamp one moves only the trackpads and the IMU's own
// tick, a u32 at 30 that it shortens to a u16 at 32, so the six IMU words sit at the same offsets
// in all three.
constexpr uint8_t kTritonStateReport = 0x42;
constexpr uint8_t kTritonBatteryReport = 0x43;
constexpr uint8_t kTritonStateBleReport = 0x45;
constexpr uint8_t kTritonWirelessXReport = 0x46;
constexpr uint8_t kTritonStateTimestampReport = 0x47;
constexpr uint8_t kTritonWirelessReport = 0x79;
constexpr size_t kTritonStateLen = 46;
constexpr size_t kTritonButtonsOffset = 2;
constexpr int kTritonLeftTriggerOffset = 6;
constexpr int kTritonRightTriggerOffset = 8;
constexpr int kTritonSticksOffset = 10;
// The pads: left x y, pressure, right x y, pressure, from 18 on the plain reports and from 20 on
// the timestamp report, which puts a u16 pad timestamp first.
constexpr int kTritonPadsOffset = 18;
constexpr int kTritonTimestampPadsOffset = 20;
constexpr int kTritonRightPadWithinPads = 6;
constexpr int kTritonImuTickOffset = 30;
constexpr int kTritonTimestampImuTickOffset = 32;
constexpr int kTritonAccelOffset = 34;
constexpr int kTritonGyroOffset = 40;
// SDL reads a trigger as 0..32767.
constexpr int32_t kTritonTriggerMax = 32767;

// SDL's TritonButtons bits. The first set maps onto the XUSB word; QAM, the four back paddles,
// the trackpad and trigger clicks and the capacitive touches ride the extended-buttons word.
constexpr uint32_t kTritonA = 0x00000001;
constexpr uint32_t kTritonB = 0x00000002;
constexpr uint32_t kTritonX = 0x00000004;
constexpr uint32_t kTritonY = 0x00000008;
constexpr uint32_t kTritonR3 = 0x00000020;
constexpr uint32_t kTritonView = 0x00000040;
constexpr uint32_t kTritonR = 0x00000200;
constexpr uint32_t kTritonDpadDown = 0x00000400;
constexpr uint32_t kTritonDpadRight = 0x00000800;
constexpr uint32_t kTritonDpadLeft = 0x00001000;
constexpr uint32_t kTritonDpadUp = 0x00002000;
constexpr uint32_t kTritonMenu = 0x00004000;
constexpr uint32_t kTritonL3 = 0x00008000;
constexpr uint32_t kTritonSteam = 0x00010000;
constexpr uint32_t kTritonL = 0x00080000;
constexpr uint32_t kTritonQam = 0x00000010;
constexpr uint32_t kTritonR4 = 0x00000080;
constexpr uint32_t kTritonR5 = 0x00000100;
constexpr uint32_t kTritonL4 = 0x00020000;
constexpr uint32_t kTritonL5 = 0x00040000;
constexpr uint32_t kTritonRightStickTouch = 0x00100000;
constexpr uint32_t kTritonRightPadTouch = 0x00200000;
constexpr uint32_t kTritonRightPadClick = 0x00400000;
constexpr uint32_t kTritonRightTriggerClick = 0x00800000;
constexpr uint32_t kTritonLeftStickTouch = 0x01000000;
constexpr uint32_t kTritonLeftPadTouch = 0x02000000;
constexpr uint32_t kTritonLeftPadClick = 0x04000000;
constexpr uint32_t kTritonLeftTriggerClick = 0x08000000;
constexpr uint32_t kTritonRightGripTouch = 0x10000000;
constexpr uint32_t kTritonLeftGripTouch = 0x20000000;

struct WideButtonBit {
    uint32_t mask;
    uint16_t xusb;
};
constexpr WideButtonBit kTritonButtonBits[] = {
    {kTritonA, XUSB_A},
    {kTritonB, XUSB_B},
    {kTritonX, XUSB_X},
    {kTritonY, XUSB_Y},
    {kTritonL, XUSB_LB},
    {kTritonR, XUSB_RB},
    {kTritonMenu, XUSB_BACK},
    {kTritonView, XUSB_START},
    {kTritonSteam, XUSB_GUIDE},
    {kTritonL3, XUSB_THUMB_L},
    {kTritonR3, XUSB_THUMB_R},
    {kTritonDpadUp, XUSB_DPAD_UP},
    {kTritonDpadDown, XUSB_DPAD_DOWN},
    {kTritonDpadLeft, XUSB_DPAD_LEFT},
    {kTritonDpadRight, XUSB_DPAD_RIGHT},
};

uint16_t tritonButtons(const uint32_t bits) {
    uint16_t buttons = 0;
    for (const WideButtonBit& bit : kTritonButtonBits) {
        const bool isDown = (bits & bit.mask) != 0;
        if (isDown) buttons |= bit.xusb;
    }
    return buttons;
}

struct ExtendedButtonBit {
    uint32_t mask;
    uint32_t ext;
};
// SDL's names: QAM is misc1, R4/L4/R5/L5 are paddle 1-4, the trigger clicks misc3 and misc4,
// and the stick and grip touches the capsense inputs. The pad clicks are the trackpad router's.
constexpr ExtendedButtonBit kTritonExtendedBits[] = {
    {kTritonQam, dish_wire::EXT_BUTTON_MISC1},
    {kTritonR4, dish_wire::EXT_BUTTON_RIGHT_PADDLE1},
    {kTritonL4, dish_wire::EXT_BUTTON_LEFT_PADDLE1},
    {kTritonR5, dish_wire::EXT_BUTTON_RIGHT_PADDLE2},
    {kTritonL5, dish_wire::EXT_BUTTON_LEFT_PADDLE2},
    {kTritonLeftTriggerClick, dish_wire::EXT_BUTTON_LEFT_TRIGGER_CLICK},
    {kTritonRightTriggerClick, dish_wire::EXT_BUTTON_RIGHT_TRIGGER_CLICK},
    {kTritonLeftStickTouch, dish_wire::EXT_BUTTON_LEFT_STICK_TOUCH},
    {kTritonRightStickTouch, dish_wire::EXT_BUTTON_RIGHT_STICK_TOUCH},
    {kTritonLeftGripTouch, dish_wire::EXT_BUTTON_LEFT_GRIP_TOUCH},
    {kTritonRightGripTouch, dish_wire::EXT_BUTTON_RIGHT_GRIP_TOUCH},
};

uint32_t tritonExtendedButtons(const uint32_t bits) {
    uint32_t word = 0;
    for (const ExtendedButtonBit& bit : kTritonExtendedBits) {
        const bool isDown = (bits & bit.mask) != 0;
        if (isDown) word |= bit.ext;
    }
    return word;
}

gamepad::PadSample tritonPad(const uint8_t* buf, const int offset, const bool touched,
                             const bool clicked) {
    gamepad::PadSample pad;
    pad.active = touched;
    if (touched) {
        pad.x = rdLe16(buf, offset);
        pad.y = rdLe16(buf, offset + 2);
    }
    pad.click = clicked;
    return pad;
}

gamepad::SteamPads tritonPads(const uint8_t* buf, const uint32_t bits) {
    const bool isTheTimestampReport = buf[0] == kTritonStateTimestampReport;
    const int offset = isTheTimestampReport ? kTritonTimestampPadsOffset : kTritonPadsOffset;
    gamepad::SteamPads pads;
    pads.left = tritonPad(buf, offset, (bits & kTritonLeftPadTouch) != 0,
                          (bits & kTritonLeftPadClick) != 0);
    pads.right = tritonPad(buf, offset + kTritonRightPadWithinPads,
                           (bits & kTritonRightPadTouch) != 0, (bits & kTritonRightPadClick) != 0);
    return pads;
}

uint8_t tritonTriggerToWire(const int16_t raw) {
    const int32_t onTheThrow = std::clamp<int32_t>(raw, 0, kTritonTriggerMax);
    return (uint8_t)((onTheThrow * kTriggerMax) / kTritonTriggerMax);
}

// SDL's sensor block: gyro (x, z, -y) and accel (x, z, -y), on the 2015 pad's full scales.
void decodeTritonMotion(const uint8_t* buf, DeviceState& s) {
    const int16_t ax = rdLe16(buf, kTritonAccelOffset);
    const int16_t ay = rdLe16(buf, kTritonAccelOffset + 2);
    const int16_t az = rdLe16(buf, kTritonAccelOffset + 4);
    const int16_t gx = rdLe16(buf, kTritonGyroOffset);
    const int16_t gy = rdLe16(buf, kTritonGyroOffset + 2);
    const int16_t gz = rdLe16(buf, kTritonGyroOffset + 4);
    s.gyroX = steamGyroToWire(gx);
    s.gyroY = steamGyroToWire(gz);
    s.gyroZ = steamGyroToWire(-(int32_t)gy);
    s.accelX = steamAccelToWire(ax);
    s.accelY = steamAccelToWire(az);
    s.accelZ = steamAccelToWire(-(int32_t)ay);
    s.motionValid = true;
}

uint32_t tritonImuTick(const uint8_t* buf) {
    const bool isTheTimestampReport = buf[0] == kTritonStateTimestampReport;
    if (isTheTimestampReport) return (uint16_t)rdLe16(buf, kTritonTimestampImuTickOffset);
    return rdLe32(buf + kTritonImuTickOffset);
}

void publishTritonMotionOnANewTick(const uint8_t* buf, DeviceState& s, ParserState& st) {
    const uint32_t tick = tritonImuTick(buf);
    const bool isTheSampleAlreadyPublished = tick == st.tritonImuTick;
    if (isTheSampleAlreadyPublished) return;
    decodeTritonMotion(buf, s);
    st.tritonImuTick = tick;
}

bool isTritonStateReport(const uint8_t reportId) {
    const bool isPlain = reportId == kTritonStateReport || reportId == kTritonStateBleReport;
    return isPlain || reportId == kTritonStateTimestampReport;
}

// SDL's TritonBatteryStatus_t after the id, fourteen bytes: the charge state, the level in percent
// and six u16 readings this port does not use. Reset and source-validate are not readings, and SDL
// reports them as an unknown state beside the percent.
constexpr size_t kTritonBatteryLen = 15;
constexpr size_t kTritonChargeStateByte = 1;
constexpr size_t kTritonBatteryLevelByte = 2;
constexpr uint8_t kTritonChargeDischarging = 1;
constexpr uint8_t kTritonChargeCharging = 2;
constexpr uint8_t kTritonChargeDone = 4;

uint8_t tritonBatteryStatus(const uint8_t chargeState) {
    switch (chargeState) {
    case kTritonChargeDischarging:
        return PAD_BATTERY_STATUS_DISCHARGING;
    case kTritonChargeCharging:
        return PAD_BATTERY_STATUS_CHARGING;
    case kTritonChargeDone:
        return PAD_BATTERY_STATUS_FULL;
    default:
        return PAD_BATTERY_STATUS_UNKNOWN;
    }
}

uint8_t tritonBatteryLevel(const uint8_t percent) {
    const bool isAPercent = (unsigned)percent <= kPercentFull;
    return isAPercent ? percent : PAD_BATTERY_LEVEL_UNKNOWN;
}

// SDL's TritonWirelessStatus_t: one state byte after either wireless report id.
constexpr size_t kTritonWirelessLen = 2;
constexpr size_t kTritonWirelessStateByte = 1;
constexpr uint8_t kTritonWirelessDisconnect = 1;
constexpr uint8_t kTritonWirelessConnect = 2;

// SDL's HIDAPI_DriverSteam_InitDevice and hid-steam's steam_get_conn_status:
// ID_DONGLE_GET_WIRELESS_STATE in the {message id, payload length} framing, with no payload.
constexpr uint8_t kSteamReceiverStateRequest[] = {0xB4, 0x00};

// Steam Controller framing is {message id, payload length, payload}. The message ids and the
// choice of the shortest working sequence follow the Linux hid-steam driver.
constexpr uint8_t kSteamClearMappings[] = {0x81, 0x00};

// Left and right trackpad mode = none (which kills mouse emulation), IMU mode = raw accel | raw
// gyro.
constexpr uint8_t kSteamQuietSettings[] = {0x87, 0x09, 0x07, 0x07, 0x00, 0x08,
                                           0x07, 0x00, 0x30, 0x18, 0x00};

constexpr uint8_t kSteamDefaultMappings[] = {0x85, 0x00};
constexpr uint8_t kSteamDefaultSettings[] = {0x8E, 0x00};

// Loading the defaults does not by itself hand the right pad back as a mouse: SDL follows it with
// an explicit right trackpad mode = absolute mouse, and leaving that out is the one way this
// teardown could still return a pad its owner cannot use.
constexpr uint8_t kSteamRestoreMouse[] = {0x87, 0x03, 0x08, 0x00, 0x00};

constexpr InitPacket kSteamQuietSeq[] = {
    {kSteamClearMappings, sizeof(kSteamClearMappings)},
    {kSteamQuietSettings, sizeof(kSteamQuietSettings)},
};

constexpr InitPacket kSteamRestoreSeq[] = {
    {kSteamDefaultMappings, sizeof(kSteamDefaultMappings)},
    {kSteamDefaultSettings, sizeof(kSteamDefaultSettings)},
    {kSteamRestoreMouse, sizeof(kSteamRestoreMouse)},
};

InitSequence steamSequenceFor(const SteamConfig stage) {
    const bool quiet = stage == SteamConfig::QUIET;
    if (quiet) return {kSteamQuietSeq, countOf(kSteamQuietSeq)};
    return {kSteamRestoreSeq, countOf(kSteamRestoreSeq)};
}

// Steam Controller (2026) output report 0x80, SDL's MsgHapticRumble: type and intensity zero, then
// each side's u16 LE speed beside a zero gain, low frequency on the left as the strong motor is.
constexpr uint8_t kTritonRumbleReportId = 0x80;
constexpr size_t kTritonRumbleReportLen = 10;
constexpr size_t kTritonRumbleLeftSpeedByte = 4;
constexpr size_t kTritonRumbleRightSpeedByte = 7;
constexpr uint16_t kLowByteMask = 0x00FF;

void writeLe16(uint8_t* out, const uint16_t v) {
    out[0] = (uint8_t)(v & kLowByteMask);
    out[1] = highByte(v);
}

// SDL's settings message (ID_SET_SETTINGS_VALUES) after the report id: the message id, the payload
// length, then a setting number and its u16 LE value.
constexpr uint8_t kTritonSetSettingsValues = 0x87;
constexpr uint8_t kTritonOneSettingBytes = 3;
constexpr size_t kTritonSettingsMessageByte = 1;
constexpr size_t kTritonSettingsLengthByte = 2;
constexpr size_t kTritonSettingNumberByte = 3;
constexpr size_t kTritonSettingValueByte = 4;
constexpr uint8_t kTritonSettingLizardMode = 9;
constexpr uint16_t kTritonLizardModeOff = 0;
constexpr uint8_t kTritonSettingImuMode = 48;
constexpr uint16_t kTritonImuRawAccelAndGyro = 0x0018;

struct SettingValue {
    uint8_t number;
    uint16_t value;
};

SettingValue tritonSettingValue(const TritonSetting setting) {
    switch (setting) {
    case TritonSetting::LIZARD_OFF:
        return {kTritonSettingLizardMode, kTritonLizardModeOff};
    case TritonSetting::RAW_IMU:
        return {kTritonSettingImuMode, kTritonImuRawAccelAndGyro};
    }
    return {kTritonSettingLizardMode, kTritonLizardModeOff};
}

constexpr int64_t kTritonSettingsRefreshMs = 3000;
constexpr int64_t kTritonRumbleRefreshMs = 40;

bool refreshIsDue(const int64_t sentMs, const int64_t intervalMs, const int64_t nowMs) {
    if (sentMs == NEVER_SENT_MS) return true;
    return nowMs - sentMs >= intervalMs;
}

int64_t msUntilRefresh(const int64_t sentMs, const int64_t intervalMs, const int64_t nowMs) {
    if (sentMs == NEVER_SENT_MS) return 0;
    return std::max<int64_t>(0, sentMs + intervalMs - nowMs);
}

// SDL's Android bridge (HIDDeviceBLESteamController.writeReport) writes a report without its first
// byte, the report id or number, and without its last.
constexpr size_t kSdlBleTrimmedBytes = 2;

bool asSdlBleWrite(const uint8_t target, const uint8_t* report, const size_t len, BleWrite& out) {
    const bool isLongEnough = len >= kSdlBleTrimmedBytes;
    if (!isLongEnough || len - kSdlBleTrimmedBytes > sizeof(out.bytes)) return false;
    out.target = target;
    out.len = len - kSdlBleTrimmedBytes;
    memcpy(out.bytes, report + 1, out.len);
    return true;
}

// SDL's SetFeatureReport on Bluetooth LE sends a feature report that fits one segment as that
// segment: the report number, the header of a packet's first and last data segment, the payload.
// The bridge's trim drops the payload's 18th byte, so one longer than 17 does not go.
constexpr uint8_t kSteamBleOnlySegment = kSteamBleSegmentData | kSteamBleSegmentLast;
constexpr size_t kSteamBleFeatureMaxBytes = STEAM_BLE_SEGMENT_PAYLOAD - 1;

bool steamBleFeatureWrite(const InitPacket& payload, BleWrite& out) {
    if (payload.len > kSteamBleFeatureMaxBytes) return false;
    uint8_t segment[kSteamBleSegmentLen] = {};
    segment[0] = kSteamBleReportNumber;
    segment[kSteamBleSegmentHeaderByte] = kSteamBleOnlySegment;
    memcpy(segment + kSteamBleSegmentPayloadOffset, payload.data, payload.len);
    return asSdlBleWrite(BLE_FEATURE_TARGET, segment, sizeof(segment), out);
}

// SDL's ResetSteamController feature reports, then the sensor enable SetSensorsEnabled sends:
// clear the button mappings, load the defaults, then wireless packet version 2, both trackpads
// off and no smoothed mouse, then raw accel and gyro. Its attributes query is left out: its one
// answer, the connection interval, is SDL's sensor rate.
constexpr uint8_t kSteamBleQuietSettings[] = {0x87, 0x0C, 0x31, 0x02, 0x00, 0x07, 0x07,
                                              0x00, 0x08, 0x07, 0x00, 0x18, 0x00, 0x00};
constexpr uint8_t kSteamBleImuOn[] = {0x87, 0x03, 0x30, 0x18, 0x00};

constexpr InitPacket kSteamBleQuietSeq[] = {
    {kSteamClearMappings, sizeof(kSteamClearMappings)},
    {kSteamDefaultSettings, sizeof(kSteamDefaultSettings)},
    {kSteamBleQuietSettings, sizeof(kSteamBleQuietSettings)},
    {kSteamBleImuOn, sizeof(kSteamBleImuOn)},
};

InitSequence steamBleSequenceFor(const SteamConfig stage) {
    const bool quiet = stage == SteamConfig::QUIET;
    if (quiet) return {kSteamBleQuietSeq, countOf(kSteamBleQuietSeq)};
    return steamSequenceFor(SteamConfig::RESTORE);
}

bool steam2015BleConfigWrite(const SteamConfig stage, const int index, BleWrite& out) {
    const InitSequence sequence = steamBleSequenceFor(stage);
    const bool exists = index >= 0 && index < sequence.count;
    return exists && steamBleFeatureWrite(sequence.packets[index], out);
}

bool tritonSettingsWrite(const TritonSetting setting, BleWrite& out) {
    uint8_t report[TRITON_SETTINGS_REPORT_BYTES];
    const size_t n = buildTritonSettingsReport(setting, report, sizeof(report));
    return asSdlBleWrite(BLE_FEATURE_TARGET, report, n, out);
}

// The 2026 pad's watchdog hands it back, so there is nothing to restore.
constexpr TritonSetting kTritonQuietSettings[] = {TritonSetting::LIZARD_OFF,
                                                  TritonSetting::RAW_IMU};

template <size_t N> constexpr int countOf(const TritonSetting (&)[N]) { return (int)N; }

bool tritonBleConfigWrite(const SteamConfig stage, const int index, BleWrite& out) {
    const bool quiet = stage == SteamConfig::QUIET;
    const bool exists = index >= 0 && index < countOf(kTritonQuietSettings);
    return quiet && exists && tritonSettingsWrite(kTritonQuietSettings[index], out);
}

bool isRefreshed(const Parser p, const FeedbackState& st) {
    return p == Parser::STEAM_TRITON && !st.controllerAway;
}

} // namespace

namespace detail {

bool decodeSteamController(const uint8_t* buf, const size_t len, DeviceState& s, ParserState& st) {
    if (len < kSteamStateLen) return false;
    if (!isSteamPacket(buf, kSteamStateType)) return false;

    const uint32_t btn = rdLe24(buf + kSteamButtonsOffset);

    uint16_t buttons = decodeSteamButtons(btn);
    s.bLT = steamTriggerToWire(buf[kSteamLeftTriggerByte]);
    s.bRT = steamTriggerToWire(buf[kSteamRightTriggerByte]);

    trackSteamLeftStick(buf, btn, st, buttons);
    s.wButtons = buttons;
    s.extButtons = steamExtendedButtons(btn);
    s.sLX = st.steamStickX;
    s.sLY = st.steamStickY;

    gamepad::routeSteamTrackpads(st.trackpadPick, gamepad::SteamModel::CONTROLLER_2015,
                                 steamPads(buf, btn), st.padScroll, s);
    decodeSteamMotion(buf, s);
    return true;
}

bool decodeSteamControllerBle(const uint8_t* buf, const size_t len, DeviceState& s,
                              ParserState& st) {
    const size_t packetLen = assembleSteamBleSegment(buf, len, st.steamBleAssembly);
    if (packetLen == 0) return false;
    const uint8_t* const packet = st.steamBleAssembly.packet;
    const bool isState = (packet[0] & kSteamBleTypeMask) == kSteamBleStateType;
    if (!isState) return false;
    if (!readSteamBleChunks(packet, packetLen, st.steamBleHeld)) return false;
    publishSteamBleHeld(st.steamBleHeld, s, st);
    return true;
}

// Both Y axes are up-positive, as the wire's are (SDL negates them into its own down-positive
// convention), so the sticks pass straight through.
bool decodeSteamTriton(const uint8_t* buf, const size_t len, DeviceState& s, ParserState& st) {
    if (len < kTritonStateLen) return false;
    if (!isTritonStateReport(buf[0])) return false;

    const uint32_t bits = rdLe32(buf + kTritonButtonsOffset);
    s.wButtons = tritonButtons(bits);
    s.extButtons = tritonExtendedButtons(bits);
    s.bLT = tritonTriggerToWire(rdLe16(buf, kTritonLeftTriggerOffset));
    s.bRT = tritonTriggerToWire(rdLe16(buf, kTritonRightTriggerOffset));
    readSticksLe16(buf, kTritonSticksOffset, s);
    gamepad::routeSteamTrackpads(st.trackpadPick, gamepad::SteamModel::CONTROLLER_2026,
                                 tritonPads(buf, bits), st.padScroll, s);
    publishTritonMotionOnANewTick(buf, s, st);
    return true;
}

bool decodeTritonBattery(const uint8_t* buf, const size_t len, DeviceState& s) {
    if (len < kTritonBatteryLen) return false;
    if (buf[0] != kTritonBatteryReport) return false;
    s.batteryValid = true;
    s.batteryLevel = tritonBatteryLevel(buf[kTritonBatteryLevelByte]);
    s.batteryStatus = tritonBatteryStatus(buf[kTritonChargeStateByte]);
    return true;
}

// Event framing follows the Linux hid-steam driver (steam_raw_event, ID_CONTROLLER_WIRELESS); the
// payload length floor and the newly-paired value follow SDL's HIDAPI_DriverSteam_UpdateDevice,
// which reads the first payload byte of any payload and takes a pairing as a connect.
WirelessEvent steamWirelessEvent(const uint8_t* buf, const size_t len) {
    if (len < kSteamWirelessEventLen) return WirelessEvent::NONE;
    if (!isSteamPacket(buf, kSteamWirelessType)) return WirelessEvent::NONE;
    if (buf[3] < kSteamWirelessMinPayloadLen) return WirelessEvent::NONE;
    switch (buf[4]) {
    case kSteamWirelessDisconnect:
        return WirelessEvent::DISCONNECT;
    case kSteamWirelessConnect:
    case kSteamWirelessPaired:
        return WirelessEvent::CONNECT;
    default:
        return WirelessEvent::NONE;
    }
}

WirelessEvent tritonWirelessEvent(const uint8_t* buf, const size_t len) {
    if (len < kTritonWirelessLen) return WirelessEvent::NONE;
    const bool isWirelessStatus =
        buf[0] == kTritonWirelessReport || buf[0] == kTritonWirelessXReport;
    if (!isWirelessStatus) return WirelessEvent::NONE;
    switch (buf[kTritonWirelessStateByte]) {
    case kTritonWirelessDisconnect:
        return WirelessEvent::DISCONNECT;
    case kTritonWirelessConnect:
        return WirelessEvent::CONNECT;
    default:
        return WirelessEvent::NONE;
    }
}

size_t buildTritonRumble(const uint16_t strong, const uint16_t weak, uint8_t* out,
                         const size_t outCap) {
    const size_t n = startZeroedReport(kTritonRumbleReportId, kTritonRumbleReportLen, out, outCap);
    if (n == 0) return 0;
    writeLe16(&out[kTritonRumbleLeftSpeedByte], strong);
    writeLe16(&out[kTritonRumbleRightSpeedByte], weak);
    return n;
}

} // namespace detail

size_t buildReceiverStateRequest(const Parser p, uint8_t* out, const size_t outCap) {
    if (p != Parser::STEAM_CONTROLLER) return 0;
    if (outCap < sizeof(kSteamReceiverStateRequest)) return 0;
    memcpy(out, kSteamReceiverStateRequest, sizeof(kSteamReceiverStateRequest));
    return sizeof(kSteamReceiverStateRequest);
}

size_t buildSteamConfigPacket(const SteamConfig stage, const int index, uint8_t* out,
                              const size_t outCap) {
    return copyInitPacket(steamSequenceFor(stage), index, out, outCap);
}

size_t buildTritonSettingsReport(const TritonSetting setting, uint8_t* out, const size_t outCap) {
    const size_t n =
        startZeroedReport(TRITON_SETTINGS_REPORT_ID, TRITON_SETTINGS_REPORT_BYTES, out, outCap);
    if (n == 0) return 0;
    const SettingValue setTo = tritonSettingValue(setting);
    out[kTritonSettingsMessageByte] = kTritonSetSettingsValues;
    out[kTritonSettingsLengthByte] = kTritonOneSettingBytes;
    out[kTritonSettingNumberByte] = setTo.number;
    writeLe16(&out[kTritonSettingValueByte], setTo.value);
    return n;
}

size_t bleInputReport(const uint8_t reportId, const uint8_t* value, const size_t len, uint8_t* out,
                      const size_t outCap) {
    const size_t n = len + 1;
    if (n > outCap) return 0;
    out[0] = reportId;
    memcpy(out + 1, value, len);
    return n;
}

bool buildSteamBleConfigWrite(const Parser p, const SteamConfig stage, const int index,
                              BleWrite& out) {
    if (p == Parser::STEAM_CONTROLLER_BLE) return steam2015BleConfigWrite(stage, index, out);
    if (p == Parser::STEAM_TRITON) return tritonBleConfigWrite(stage, index, out);
    return false;
}

bool buildSteamBleSettingsRefresh(const Parser p, BleWrite& out) {
    if (p != Parser::STEAM_TRITON) return false;
    return tritonSettingsWrite(TritonSetting::LIZARD_OFF, out);
}

bool buildSteamBleRumbleWrite(const Parser p, FeedbackState& st, BleWrite& out) {
    uint8_t report[kTritonRumbleReportLen];
    const size_t n = buildMergedRumbleReport(p, st, 0, report, sizeof(report));
    if (n == 0) return false;
    return asSdlBleWrite(report[0], report, n, out);
}

RefreshDue refreshDue(const Parser p, const FeedbackState& st, const int64_t nowMs) {
    if (!isRefreshed(p, st)) return {};
    RefreshDue due;
    due.settings = refreshIsDue(st.settingsSentMs, kTritonSettingsRefreshMs, nowMs);
    const bool rumbleNeedsAnother = refreshIsDue(st.rumbleSentMs, kTritonRumbleRefreshMs, nowMs);
    due.rumble = rumbleIsRunning(st) && rumbleNeedsAnother;
    return due;
}

uint32_t nextRefreshInMs(const Parser p, const FeedbackState& st, const int64_t nowMs) {
    if (!isRefreshed(p, st)) return NO_REFRESH;
    const int64_t settingsIn = msUntilRefresh(st.settingsSentMs, kTritonSettingsRefreshMs, nowMs);
    if (!rumbleIsRunning(st)) return (uint32_t)settingsIn;
    const int64_t rumbleIn = msUntilRefresh(st.rumbleSentMs, kTritonRumbleRefreshMs, nowMs);
    return (uint32_t)std::min(settingsIn, rumbleIn);
}

} // namespace usbparsers
