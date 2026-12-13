// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "usb_parsers_internal.h"
#include "wire_encoders.h"

#include <algorithm>

namespace usbparsers {

using detail::ButtonBit;
using detail::buttonsFromByte;
using detail::clampI16;
using detail::copyPacket;
using detail::highByte;
using detail::InitPacket;
using detail::kAxisMax;
using detail::rdLe16;
using detail::unpackTwo12Bit;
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

// A 12-bit Switch stick value centred near 2048. The push and pull sides of each axis are
// auto-ranged independently because a Pro Controller's throw is usually asymmetric, and the raw
// deadzone absorbs the per-unit resting offset (no factory calibration is read) that the auto-range
// would otherwise amplify into drift.
constexpr int32_t kSwitchStickRawCenter = 2048;
constexpr int32_t kSwitchStickRawDeadzone = 320;
constexpr int32_t kSwitchStickPositiveRail = 32767;
constexpr int32_t kSwitchStickNegativeRail = 32768;

// Stretches a deflection past the deadzone to the rail against the largest deflection this side has
// seen, learning a longer throw on the way.
int32_t stretchToRail(const int32_t adj, int32_t& reach, const int32_t rail) {
    if (adj > reach) reach = adj;
    return (adj * rail) / reach;
}

int16_t scaleSwitchStickAuto(const uint16_t raw12, AxisAutoRange& axis) {
    const int32_t centered = (int32_t)raw12 - kSwitchStickRawCenter;
    const int32_t mag = centered >= 0 ? centered : -centered;
    const bool isAtRest = mag <= kSwitchStickRawDeadzone;
    if (isAtRest) return 0;
    const int32_t adj = mag - kSwitchStickRawDeadzone;
    const bool isPushed = centered >= 0;
    if (isPushed) return (int16_t)stretchToRail(adj, axis.posReach, kSwitchStickPositiveRail);
    return (int16_t)(-stretchToRail(adj, axis.negReach, kSwitchStickNegativeRail));
}

// Switch Pro IMU default scaling (no factory calibration yet). SDL uses gyro = raw / 14.2842 deg/s
// and accel = raw / 4096 g; against the wire's full scales the combined integer factors are
// 32767/28568 (gyro) and 32767/16384 (accel).
constexpr int64_t kSwitchGyroDivisor = 28568;
constexpr int64_t kSwitchAccelDivisor = 16384;

int16_t switchGyroToWire(const int16_t raw) {
    return clampI16((int64_t)raw * kAxisMax / kSwitchGyroDivisor);
}

int16_t switchAccelToWire(const int16_t raw) {
    return clampI16((int64_t)raw * kAxisMax / kSwitchAccelDivisor);
}

// Switch Pro standard full input report 0x30 over USB: the battery byte, three button bytes
// (right/shared/left) with ZL/ZR as digital bits, two packed 12-bit sticks, then up to three IMU
// frames. The XUSB mapping matches by physical position rather than label, the same convention
// used for DualShock 4: Switch A (right face) -> XUSB_B, Switch B (bottom) -> XUSB_A, Switch X
// (top) -> XUSB_Y, Switch Y (left) -> XUSB_X. This is what PC games and ViGEm expect.
constexpr uint8_t kSwitchInputReport = 0x30;
constexpr size_t kSwitchInputMinLen = 12;
constexpr size_t kSwitchBatteryByte = 2;
constexpr size_t kSwitchRightByte = 3;
constexpr size_t kSwitchSharedByte = 4;
constexpr size_t kSwitchLeftByte = 5;
constexpr uint8_t kSwitchZrBit = 0x80;
constexpr uint8_t kSwitchZlBit = 0x80;
constexpr size_t kSwitchLeftStickOffset = 6;
constexpr size_t kSwitchRightStickOffset = 9;
constexpr ButtonBit kSwitchRightByteBits[] = {
    {0x01, XUSB_X}, {0x02, XUSB_Y}, {0x04, XUSB_A}, {0x08, XUSB_B}, {0x40, XUSB_RB},
};
constexpr ButtonBit kSwitchSharedByteBits[] = {
    {0x01, XUSB_BACK},
    {0x02, XUSB_START},
    {0x04, XUSB_THUMB_R},
    {0x08, XUSB_THUMB_L},
};
// SDL's SWITCH_SHARE, the Capture button, which its gamepad layer reads as misc1.
constexpr uint8_t kSwitchCaptureBit = 0x20;
constexpr ButtonBit kSwitchLeftByteBits[] = {
    {0x01, XUSB_DPAD_DOWN}, {0x02, XUSB_DPAD_UP}, {0x04, XUSB_DPAD_RIGHT},
    {0x08, XUSB_DPAD_LEFT}, {0x40, XUSB_LB},
};

uint16_t decodeSwitchProButtons(const uint8_t right, const uint8_t shared, const uint8_t left) {
    const uint16_t rightSide = buttonsFromByte(right, kSwitchRightByteBits);
    const uint16_t middle = buttonsFromByte(shared, kSwitchSharedByteBits);
    const uint16_t leftSide = buttonsFromByte(left, kSwitchLeftByteBits);
    return dish_bits::low16(dish_bits::u32(rightSide) | dish_bits::u32(middle) |
                            dish_bits::u32(leftSide));
}

bool isSwitchInputReport(const uint8_t* buf, const size_t len) {
    return len >= kSwitchInputMinLen && buf[0] == kSwitchInputReport;
}

void decodeSwitchLeftStick(const uint8_t* buf, ParserState& sticks, DeviceState& s) {
    uint16_t lx = 0;
    uint16_t ly = 0;
    unpackTwo12Bit(buf + kSwitchLeftStickOffset, lx, ly);
    s.sLX = scaleSwitchStickAuto(lx, sticks.lx);
    s.sLY = scaleSwitchStickAuto(ly, sticks.ly);
}

void decodeSwitchRightStick(const uint8_t* buf, ParserState& sticks, DeviceState& s) {
    uint16_t rx = 0;
    uint16_t ry = 0;
    unpackTwo12Bit(buf + kSwitchRightStickOffset, rx, ry);
    s.sRX = scaleSwitchStickAuto(rx, sticks.rx);
    s.sRY = scaleSwitchStickAuto(ry, sticks.ry);
}

// hid-nintendo's bat_con: bits 7..5 the charge in five steps (empty, critical, low, medium,
// full), bit 4 charging, bit 0 host-powered. The percent is the step's midpoint, the same coarse
// number the framework shows for this pad.
constexpr uint32_t kSwitchBatteryStepShift = 5;
constexpr uint8_t kSwitchChargingBit = 0x10;
constexpr uint8_t kSwitchHostPoweredBit = 0x01;
constexpr uint8_t kSwitchBatteryStepPercent[] = {5, 25, 50, 75, 100};
constexpr uint8_t kSwitchBatteryFullStep = 4;

void decodeSwitchProBattery(const uint8_t batCon, DeviceState& s) {
    const uint8_t step = dish_bits::lowByte(dish_bits::u32(batCon) >> kSwitchBatteryStepShift);
    const bool charging = (batCon & kSwitchChargingBit) != 0;
    const bool hostPowered = (batCon & kSwitchHostPoweredBit) != 0;
    const bool stepIsKnown = step <= kSwitchBatteryFullStep;
    s.batteryValid = true;
    s.batteryLevel = stepIsKnown ? kSwitchBatteryStepPercent[step] : PAD_BATTERY_LEVEL_UNKNOWN;
    if (charging) {
        s.batteryStatus = PAD_BATTERY_STATUS_CHARGING;
        return;
    }
    const bool toppedOffOnTheCable = hostPowered && step == kSwitchBatteryFullStep;
    s.batteryStatus =
        toppedOffOnTheCable ? PAD_BATTERY_STATUS_FULL : PAD_BATTERY_STATUS_DISCHARGING;
}

struct SwitchImuSum {
    int32_t ax, ay, az, gx, gy, gz;
    int32_t frames;
};

// The pad packs up to three ~5ms samples per report; one 12-byte frame is accel int16 LE x3 then
// gyro x3, the first at byte 13.
constexpr size_t kSwitchImuFirstFrame = 13;
constexpr size_t kSwitchImuFrameBytes = 12;
constexpr size_t kSwitchImuMaxFrames = 3;

SwitchImuSum sumSwitchImuFrames(const uint8_t* buf, const size_t len) {
    SwitchImuSum sum = {0, 0, 0, 0, 0, 0, 0};
    const size_t available =
        len >= kSwitchImuFirstFrame ? (len - kSwitchImuFirstFrame) / kSwitchImuFrameBytes : 0;
    const size_t frames = std::min(available, kSwitchImuMaxFrames);
    for (size_t f = 0; f < frames; f++) {
        const int off = (int)(kSwitchImuFirstFrame + kSwitchImuFrameBytes * f);
        sum.ax += rdLe16(buf, off);
        sum.ay += rdLe16(buf, off + 2);
        sum.az += rdLe16(buf, off + 4);
        sum.gx += rdLe16(buf, off + 6);
        sum.gy += rdLe16(buf, off + 8);
        sum.gz += rdLe16(buf, off + 10);
    }
    sum.frames = (int32_t)frames;
    return sum;
}

// Rotate the Switch IMU frame onto the DS4 wire convention (wire gyro X=pitch, Y=yaw, Z=roll); the
// pad reports those on raw gyro Y/Z/X. Pitch and roll are negated to match the DS4 sign
// convention. Hardware testing confirmed pitch and yaw; roll's sign and the accel signs are
// unverified.
void applySwitchProMotion(const SwitchImuSum& sum, DeviceState& s) {
    const int32_t n = sum.frames;
    s.gyroX = switchGyroToWire(clampI16(-(sum.gy / n)));
    s.gyroY = switchGyroToWire(clampI16(sum.gz / n));
    s.gyroZ = switchGyroToWire(clampI16(-(sum.gx / n)));
    s.accelX = switchAccelToWire(clampI16(sum.ay / n));
    s.accelY = switchAccelToWire(clampI16(sum.az / n));
    s.accelZ = switchAccelToWire(clampI16(sum.ax / n));
    s.motionValid = true;
}

constexpr ButtonBit kN64RightByteBits[] = {{0x04, XUSB_B}, {0x08, XUSB_A}, {0x40, XUSB_RB}};
constexpr ButtonBit kN64SharedByteBits[] = {
    {0x02, XUSB_START},
    {0x10, XUSB_GUIDE},
    {0x20, XUSB_BACK},
};
constexpr ButtonBit kN64LeftByteBits[] = {
    {0x01, XUSB_DPAD_DOWN}, {0x02, XUSB_DPAD_UP}, {0x04, XUSB_DPAD_RIGHT},
    {0x08, XUSB_DPAD_LEFT}, {0x40, XUSB_LB},
};
constexpr uint8_t kN64RightCUpBit = 0x01;
constexpr uint8_t kN64RightCLeftBit = 0x02;
constexpr uint8_t kN64RightCDownBit = 0x80;
constexpr uint8_t kN64SharedCRightBit = 0x01;
constexpr uint8_t kN64SharedZrBit = 0x08;
constexpr uint8_t kN64LeftZBit = 0x80;

uint8_t n64CButtons(const uint8_t right, const uint8_t shared) {
    uint8_t c = 0;
    if (dish_bits::anyBit(right, kN64RightCUpBit)) c |= gamepad::N64_C_UP;
    if (dish_bits::anyBit(right, kN64RightCDownBit)) c |= gamepad::N64_C_DOWN;
    if (dish_bits::anyBit(right, kN64RightCLeftBit)) c |= gamepad::N64_C_LEFT;
    if (dish_bits::anyBit(shared, kN64SharedCRightBit)) c |= gamepad::N64_C_RIGHT;
    return c;
}

// Switch Pro HD-rumble amplitude codes from the Linux hid-nintendo table; frequency held at the
// neutral default so a coarse strong/weak motor still encodes a faithful buzz. See docs/rumble.md.
struct SwitchAmpCode {
    uint8_t high;
    uint16_t low;
    uint16_t amp;
};

constexpr SwitchAmpCode kSwitchAmpCodes[] = {
    {0x00, 0x0040, 0},   {0x02, 0x8040, 10},  {0x08, 0x0042, 17},  {0x10, 0x0044, 33},
    {0x40, 0x0050, 230}, {0x70, 0x005c, 387}, {0xa0, 0x0068, 650}, {0xc8, 0x0072, 1003},
};

constexpr uint32_t kWireMotorMax = 65535;
constexpr uint32_t kSwitchAmpMax = 1003;
constexpr uint8_t kSwitchMotorHighBase = 0x01;
constexpr uint8_t kSwitchMotorLowBase = 0x40;

// The largest table code at or below the wire level, as four HD-rumble bytes.
void switchEncodeMotor(uint8_t* out, const uint16_t magnitude) {
    const uint32_t amp = (uint32_t)magnitude * kSwitchAmpMax / kWireMotorMax;
    const SwitchAmpCode* code = &kSwitchAmpCodes[0];
    for (const SwitchAmpCode& e : kSwitchAmpCodes) {
        if (e.amp <= amp) {
            code = &e;
        } else {
            break;
        }
    }
    out[0] = 0x00;
    out[1] = (uint8_t)(kSwitchMotorHighBase + code->high);
    out[2] = (uint8_t)(kSwitchMotorLowBase + highByte(code->low));
    out[3] = (uint8_t)code->low;
}

// The Switch start's USB commands, each a full 64-byte packet as SDL writes them (the 8BitDo USB
// Wireless Adapter 2 ignores a two-byte write): the handshake (0x80 0x02, answered 0x81 0x02 on the
// IN endpoint), the switch of the link to 3 Mbit (0x80 0x03, answered 0x81 0x03) and the timeout
// disable (0x80 0x04) that keeps the pad reporting.
constexpr size_t kSwitchUsbPacketBytes = 64;
constexpr uint8_t kSwitchHandshake[kSwitchUsbPacketBytes] = {0x80, 0x02};
constexpr uint8_t kSwitchThreeMegabit[kSwitchUsbPacketBytes] = {0x80, 0x03};
constexpr uint8_t kSwitchDisableTimeout[kSwitchUsbPacketBytes] = {0x80, 0x04};

// Input report mode 0x30 (buttons + sticks + IMU) as one rumble + subcommand output report:
// report id 0x01, packet counter, 8-byte neutral rumble pattern, subcommand 0x03, argument 0x30.
constexpr uint8_t kSwitchSetReportMode[] = {
    0x01, 0x00, 0x00, 0x01, 0x40, 0x40, 0x00, 0x01, 0x40, 0x40, 0x03, 0x30,
};

// Subcommand 0x48 arg 0x01, so later rumble-only (0x10) reports take effect.
constexpr uint8_t kSwitchEnableVibration[] = {
    0x01, 0x01, 0x00, 0x01, 0x40, 0x40, 0x00, 0x01, 0x40, 0x40, 0x48, 0x01,
};

// Subcommand 0x40 arg 0x01: the IMU is off until asked, and every IMU word of the 0x30 reports
// reads zero until then.
constexpr uint8_t kSwitchEnableImu[] = {
    0x01, 0x02, 0x00, 0x01, 0x40, 0x40, 0x00, 0x01, 0x40, 0x40, 0x40, 0x01,
};

constexpr unsigned kSwitchStatusTimeoutMs = 100;
constexpr unsigned kSwitchModeTimeoutMs = 200;

struct SwitchStartPacket {
    InitPacket packet;
    unsigned timeoutMs;
    bool isUsbCommand;
    const char* what;
};

template <size_t N>
constexpr SwitchStartPacket switchPacket(const uint8_t (&packet)[N], const unsigned timeoutMs,
                                         const bool isUsbCommand, const char* what) {
    return {{packet, N}, timeoutMs, isUsbCommand, what};
}

// Indexed by SwitchStartStep.
constexpr SwitchStartPacket kSwitchStartPackets[] = {
    switchPacket(kSwitchHandshake, kSwitchStatusTimeoutMs, true, "handshake"),
    switchPacket(kSwitchThreeMegabit, kSwitchStatusTimeoutMs, true, "3 Mbit write"),
    switchPacket(kSwitchHandshake, kSwitchStatusTimeoutMs, true, "handshake at 3 Mbit"),
    switchPacket(kSwitchDisableTimeout, kSwitchStatusTimeoutMs, true, "disable-timeout write"),
    switchPacket(kSwitchSetReportMode, kSwitchModeTimeoutMs, false, "set-report-mode write"),
    switchPacket(kSwitchEnableVibration, kSwitchModeTimeoutMs, false, "enable-vibration write"),
    switchPacket(kSwitchEnableImu, kSwitchModeTimeoutMs, false, "enable-IMU write"),
};

const SwitchStartPacket& switchPacketOf(const SwitchStartStep step) {
    return kSwitchStartPackets[static_cast<size_t>(step)];
}

constexpr uint8_t kSwitchUsbReply = 0x81;
constexpr uint8_t kSwitchSubcommandReply = 0x21;
constexpr size_t kSwitchReplyMinLen = 2;

// Switch Pro: the rumble-only report 0x10 and the rumble + subcommand report 0x01 both carry the
// 4-bit packet counter at [1] and the two 4-byte HD-rumble blocks from [2] and [6].
constexpr uint8_t kSwitchRumbleReport = 0x10;
constexpr size_t kSwitchRumbleReportLen = 10;
constexpr uint8_t kSwitchSubcommandReport = 0x01;
constexpr size_t kSwitchSubcommandReportLen = 12;
constexpr size_t kSwitchCounterByte = 1;
constexpr uint8_t kSwitchPacketCounterMask = 0x0F;
constexpr size_t kSwitchLeftMotorOffset = 2;
constexpr size_t kSwitchRightMotorOffset = 6;
constexpr size_t kSwitchSubcommandByte = 10;
constexpr size_t kSwitchSubcommandArgByte = 11;
constexpr uint8_t kSwitchSubcmdPlayerLights = 0x30;
constexpr uint8_t kSwitchPlayerLedMask = 0x0F;

bool hasSeen(const int64_t at) { return at != NEVER_SENT_MS; }

bool followsInSequence(const SwitchStartStep step, SwitchStartStep& next) {
    switch (step) {
    case SwitchStartStep::HANDSHAKE:
        next = SwitchStartStep::HIGH_SPEED;
        return true;
    case SwitchStartStep::HIGH_SPEED:
        next = SwitchStartStep::HANDSHAKE_AT_HIGH_SPEED;
        return true;
    case SwitchStartStep::HANDSHAKE_AT_HIGH_SPEED:
        next = SwitchStartStep::DISABLE_TIMEOUT;
        return true;
    case SwitchStartStep::DISABLE_TIMEOUT:
        next = SwitchStartStep::REPORT_MODE;
        return true;
    case SwitchStartStep::REPORT_MODE:
        next = SwitchStartStep::ENABLE_VIBRATION;
        return true;
    case SwitchStartStep::ENABLE_VIBRATION:
        next = SwitchStartStep::ENABLE_IMU;
        return true;
    case SwitchStartStep::ENABLE_IMU:
        return false;
    }
    return false;
}

SwitchReply replyTo(const SwitchStartStep step) {
    switch (step) {
    case SwitchStartStep::HANDSHAKE:
    case SwitchStartStep::HANDSHAKE_AT_HIGH_SPEED:
        return SwitchReply::HANDSHAKE;
    case SwitchStartStep::HIGH_SPEED:
        return SwitchReply::HIGH_SPEED;
    case SwitchStartStep::DISABLE_TIMEOUT:
        return SwitchReply::TIMEOUT_DISABLED;
    case SwitchStartStep::REPORT_MODE:
    case SwitchStartStep::ENABLE_VIBRATION:
    case SwitchStartStep::ENABLE_IMU:
        return SwitchReply::SUBCOMMAND;
    }
    return SwitchReply::NONE;
}

} // namespace

namespace detail {

bool decodeSwitchProUsb(const uint8_t* buf, const size_t len, DeviceState& s, ParserState& sticks) {
    if (!isSwitchInputReport(buf, len)) return false;

    const uint8_t rightByte = buf[kSwitchRightByte];
    const uint8_t sharedByte = buf[kSwitchSharedByte];
    const uint8_t leftByte = buf[kSwitchLeftByte];

    s.wButtons = decodeSwitchProButtons(rightByte, sharedByte, leftByte);
    s.extButtons =
        dish_bits::anyBit(sharedByte, kSwitchCaptureBit) ? dish_wire::EXT_BUTTON_MISC1 : 0;
    s.bLT = dish_bits::anyBit(leftByte, kSwitchZlBit) ? kTriggerMax : 0;
    s.bRT = dish_bits::anyBit(rightByte, kSwitchZrBit) ? kTriggerMax : 0;

    decodeSwitchLeftStick(buf, sticks, s);
    decodeSwitchRightStick(buf, sticks, s);
    decodeSwitchProBattery(buf[kSwitchBatteryByte], s);

    const SwitchImuSum imu = sumSwitchImuFrames(buf, len);
    const bool hasMotion = imu.frames > 0;
    if (hasMotion) applySwitchProMotion(imu, s);
    return true;
}

bool decodeSwitchN64Usb(const uint8_t* buf, const size_t len, DeviceState& s, ParserState& sticks) {
    if (!isSwitchInputReport(buf, len)) return false;

    const uint8_t rightByte = buf[kSwitchRightByte];
    const uint8_t sharedByte = buf[kSwitchSharedByte];
    const uint8_t leftByte = buf[kSwitchLeftByte];

    const uint16_t rightSide = buttonsFromByte(rightByte, kN64RightByteBits);
    const uint16_t middle = buttonsFromByte(sharedByte, kN64SharedByteBits);
    const uint16_t leftSide = buttonsFromByte(leftByte, kN64LeftByteBits);
    s.wButtons = dish_bits::low16(dish_bits::u32(rightSide) | dish_bits::u32(middle) |
                                  dish_bits::u32(leftSide));
    s.bLT = dish_bits::anyBit(leftByte, kN64LeftZBit) ? kTriggerMax : 0;
    s.bRT = dish_bits::anyBit(sharedByte, kN64SharedZrBit) ? kTriggerMax : 0;

    decodeSwitchLeftStick(buf, sticks, s);
    gamepad::applyCButtonStick(s, n64CButtons(rightByte, sharedByte));
    decodeSwitchProBattery(buf[kSwitchBatteryByte], s);
    return true;
}

size_t buildSwitchRumble(const uint16_t strong, const uint16_t weak, const uint8_t seq,
                         uint8_t* out, const size_t outCap) {
    const size_t n = startZeroedReport(kSwitchRumbleReport, kSwitchRumbleReportLen, out, outCap);
    if (n == 0) return 0;
    out[kSwitchCounterByte] = (uint8_t)(seq & kSwitchPacketCounterMask);
    switchEncodeMotor(&out[kSwitchLeftMotorOffset], strong);
    switchEncodeMotor(&out[kSwitchRightMotorOffset], weak);
    return n;
}

// The player-lights subcommand rides the rumble+subcommand report; neutral HD-rumble blocks keep
// the motors untouched.
size_t buildSwitchPlayerLeds(const uint8_t ledMask, const uint8_t seq, uint8_t* out,
                             const size_t outCap) {
    if (outCap < kSwitchSubcommandReportLen) return 0;
    out[0] = kSwitchSubcommandReport;
    out[kSwitchCounterByte] = (uint8_t)(seq & kSwitchPacketCounterMask);
    switchEncodeMotor(&out[kSwitchLeftMotorOffset], 0);
    switchEncodeMotor(&out[kSwitchRightMotorOffset], 0);
    out[kSwitchSubcommandByte] = kSwitchSubcmdPlayerLights;
    out[kSwitchSubcommandArgByte] = (uint8_t)(ledMask & kSwitchPlayerLedMask);
    return kSwitchSubcommandReportLen;
}

const char* switchStartStepName(const SwitchStartStep step) { return switchPacketOf(step).what; }

unsigned switchStartWriteTimeoutMs(const SwitchStartStep step) {
    return switchPacketOf(step).timeoutMs;
}

} // namespace detail

size_t buildSwitchStartPacket(const SwitchStartStep step, uint8_t* out, const size_t outCap) {
    return copyPacket(switchPacketOf(step).packet, out, outCap);
}

bool switchStartStepIsUsbCommand(const SwitchStartStep step) {
    return switchPacketOf(step).isUsbCommand;
}

bool isSwitchFullReport(const uint8_t* buf, const size_t len) {
    return len >= kSwitchInputMinLen && buf[0] == kSwitchInputReport;
}

SwitchReply switchReplyOf(const uint8_t* buf, const size_t len) {
    if (len < kSwitchReplyMinLen) return SwitchReply::NONE;
    if (buf[0] == kSwitchSubcommandReply) return SwitchReply::SUBCOMMAND;
    if (buf[0] != kSwitchUsbReply) return SwitchReply::NONE;
    switch (buf[1]) {
    case 0x02:
        return SwitchReply::HANDSHAKE;
    case 0x03:
        return SwitchReply::HIGH_SPEED;
    case 0x04:
        return SwitchReply::TIMEOUT_DISABLED;
    default:
        return SwitchReply::NONE;
    }
}

SwitchStartAction SwitchStart::due(const int64_t lastFullReportMs, const int64_t nowMs) const {
    using Kind = SwitchStartAction::Kind;
    const bool everStreamed = hasSeen(lastFullReportMs);
    const bool streaming = everStreamed && nowMs - lastFullReportMs < SWITCH_STALL_MS;

    if (hasNext_) {
        // The pad streams since the last write: the rest of the 0x80 commands are not needed, and
        // the one after the timeout disable would only unsettle it. Go on to the subcommands.
        const bool streamsSinceLastWrite = everStreamed && lastFullReportMs >= sentMs_;
        const bool skipsToSubcommands =
            switchStartStepIsUsbCommand(next_) && sent_ && streamsSinceLastWrite;
        const SwitchStartStep step = skipsToSubcommands ? SwitchStartStep::REPORT_MODE : next_;
        const int64_t sinceSent = nowMs - sentMs_;
        const bool repliedAndSettled = replied_ && sinceSent >= SWITCH_SETTLE_MS;
        const bool settledAfterStream = skipsToSubcommands && sinceSent >= SWITCH_SETTLE_MS;
        const bool ready =
            !sent_ || repliedAndSettled || settledAfterStream || sinceSent >= SWITCH_REPLY_WAIT_MS;
        return {ready ? Kind::SEND : Kind::WAIT, step};
    }
    if (streaming) {
        // Streaming and nothing sent: the phone's own driver brought it up. No USB command, only
        // the subcommands this app depends on.
        if (!sent_) return {Kind::SEND, SwitchStartStep::REPORT_MODE};
        return {Kind::STREAMING, SwitchStartStep::HANDSHAKE};
    }
    const bool inGrace = !everStreamed && nowMs - openedMs_ < SWITCH_GRACE_MS;
    if (inGrace) return {Kind::WAIT, SwitchStartStep::HANDSHAKE};
    if (!hasSeen(lastStartMs_)) return {Kind::SEND, SwitchStartStep::HANDSHAKE};
    const bool quick = startsWithoutStream_ < SWITCH_QUICK_STARTS;
    const int64_t interval = quick ? SWITCH_RETRY_MS : SWITCH_SLOW_RETRY_MS;
    return {nowMs - lastStartMs_ >= interval ? Kind::SEND : Kind::WAIT, SwitchStartStep::HANDSHAKE};
}

void SwitchStart::noteSent(const SwitchStartStep step, const int64_t nowMs) {
    sent_ = true;
    sentMs_ = nowMs;
    replied_ = false;
    lastSent_ = step;
    if (step == SwitchStartStep::HANDSHAKE) {
        lastStartMs_ = nowMs;
        startsWithoutStream_++;
    }
    hasNext_ = followsInSequence(step, next_);
}

void SwitchStart::noteReply(const SwitchReply reply) {
    if (sent_ && reply != SwitchReply::NONE && reply == replyTo(lastSent_)) replied_ = true;
}

void SwitchStart::noteStreaming() {
    startsWithoutStream_ = 0;
    lastStartMs_ = NEVER_SENT_MS;
}

} // namespace usbparsers
