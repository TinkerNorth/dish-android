// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "usb_parsers_internal.h"
#include "wire_encoders.h"

#include <string.h>

#include <algorithm>

namespace usbparsers {

using detail::ButtonBit;
using detail::buttonsFromByte;
using detail::clampI16;
using detail::kAxisMax;
using detail::kAxisMin;
using detail::kLowNibbleMask;
using detail::kPercentFull;
using detail::kWireAxisSpan;
using detail::rdLe16;
using detail::setBattery;
using detail::setBatteryUnknown;
using detail::setDpadFromHat;
using detail::startZeroedReport;
using detail::unpackTwo12Bit;
using gamepad::DeviceState;
using gamepad::WBUTTON_MIC_MUTE;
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

// DualShock 4 / DualSense calibrated-IMU resolution (Linux hid-playstation).
constexpr int32_t kPsGyroResPerDegS = 1024;
constexpr int32_t kPsAccelResPerG = 8192;
constexpr int64_t kWireGyroFullScaleDegS = 2000;
constexpr int64_t kWireAccelFullScaleG = 4;

// Inclusive logical maxima of the touch surfaces (hid-sony / hid-playstation): the DS4 pad is
// 1920x942, the DualSense's is 1920x1080.
constexpr uint16_t kDs4TouchMaxX = 1919;
constexpr uint16_t kDs4TouchMaxY = 941;
constexpr uint16_t kDualSenseTouchMaxX = 1919;
constexpr uint16_t kDualSenseTouchMaxY = 1079;

// Touchpad surfaces differ per model but the wire is resolution-agnostic: full-range int16,
// same normalization the on-screen overlay applies to its view space.
int16_t touchAxisToWire(const uint16_t raw, const uint16_t maxRaw) {
    const uint16_t onSurface = std::min(raw, maxRaw);
    const int32_t scaled = ((int32_t)onSurface * kWireAxisSpan) / maxRaw + (int32_t)kAxisMin;
    return clampI16(scaled);
}

// One DS4/DualSense touch point: [0] bit7 = inactive, bits 0-6 = contact id; 12-bit x/y packed
// into [1..3]. Coordinates zero on lift to match the overlay's lift frames.
constexpr uint8_t kPsTouchInactiveBit = 0x80;
constexpr uint8_t kPsTouchIdMask = 0x7F;
constexpr size_t kPsTouchPointBytes = 4;

void decodePsTouchPoint(const uint8_t* p, const uint16_t maxX, const uint16_t maxY, bool& active,
                        uint8_t& id, int16_t& x, int16_t& y) {
    active = (p[0] & kPsTouchInactiveBit) == 0;
    id = (uint8_t)(p[0] & kPsTouchIdMask);
    if (!active) {
        x = 0;
        y = 0;
        return;
    }
    uint16_t rawX = 0;
    uint16_t rawY = 0;
    unpackTwo12Bit(p + 1, rawX, rawY);
    x = touchAxisToWire(rawX, maxX);
    y = touchAxisToWire(rawY, maxY);
}

// DS4/DualSense raw -> calibrated (1024/deg-s) -> wire.
int16_t ds4GyroAxisToWire(const int32_t raw, const PsImuCalib& c, const int axis) {
    const int64_t calibrated = (int64_t)c.gyroNumer[axis] * raw / c.gyroDenom[axis];
    return clampI16(calibrated * kAxisMax / (kPsGyroResPerDegS * kWireGyroFullScaleDegS));
}

// DS4/DualSense raw -> calibrated (8192/g) -> wire.
int16_t ds4AccelAxisToWire(const int32_t raw, const PsImuCalib& c, const int axis) {
    const int64_t calibrated =
        (int64_t)c.accelNumer[axis] * (raw - c.accelBias[axis]) / c.accelDenom[axis];
    return clampI16(calibrated * kAxisMax / (kPsAccelResPerG * kWireAccelFullScaleG));
}

// DualShock 4 and DualSense USB report 0x01. The face buttons map to the XInput "muscle memory"
// positions (Cross is A, Circle is B, Square is X, Triangle is Y) and the two pads share the button
// bits; only the byte offsets move.
constexpr uint8_t kPsInputReport = 0x01;
constexpr size_t kPsSticksOffset = 1;
constexpr uint8_t kPsTouchClickBit = 0x02;
constexpr ButtonBit kPsFaceByteBits[] = {
    {0x10, XUSB_X},
    {0x20, XUSB_A},
    {0x40, XUSB_B},
    {0x80, XUSB_Y},
};
constexpr ButtonBit kPsShoulderByteBits[] = {
    {0x01, XUSB_LB},    {0x02, XUSB_RB},      {0x10, XUSB_BACK},
    {0x20, XUSB_START}, {0x40, XUSB_THUMB_L}, {0x80, XUSB_THUMB_R},
};

constexpr size_t kDs4MinLen = 10;
constexpr size_t kDs4FaceByte = 5;
constexpr size_t kDs4ShoulderByte = 6;
constexpr size_t kDs4TouchClickByte = 7;
constexpr size_t kDs4LeftTriggerByte = 8;
constexpr size_t kDs4RightTriggerByte = 9;
// gyro pitch/yaw/roll then accel x/y/z as int16 LE. Axis signs are an unflipped straight map,
// still unverified on hardware like the Switch IMU.
constexpr int kDs4GyroOffset = 13;
constexpr int kDs4AccelOffset = 19;
constexpr size_t kDs4MotionMinLen = 25;
constexpr size_t kDs4BatteryByte = 30;
constexpr size_t kDs4BatteryMinLen = 31;
// Bundled 9-byte touch frames (a timestamp byte plus two points): the count at [33], the frames
// from [34].
constexpr size_t kDs4TouchFrameCountByte = 33;
constexpr size_t kDs4TouchFramesOffset = 34;
constexpr size_t kDs4TouchFrameBytes = 9;
constexpr size_t kDs4TouchFrameTimestampBytes = 1;
constexpr size_t kDs4MaxTouchFrames = 3;
constexpr size_t kDs4TouchMinLen = kDs4TouchFramesOffset + kDs4TouchFrameBytes;

constexpr size_t kDs5MinLen = 11;
constexpr size_t kDs5LeftTriggerByte = 5;
constexpr size_t kDs5RightTriggerByte = 6;
constexpr size_t kDs5FaceByte = 8;
constexpr size_t kDs5ShoulderByte = 9;
// Byte 10 carries the touchpad click and, beside it, the mic-mute button.
constexpr size_t kDs5MiscByte = 10;
constexpr uint8_t kDs5MicMuteButtonBit = 0x04;
constexpr int kDs5GyroOffset = 16;
constexpr int kDs5AccelOffset = 22;
constexpr size_t kDs5MotionMinLen = 28;
// Two 4-byte points in every report (no DS4-style frame bundling).
constexpr size_t kDs5Touch0Offset = 33;
constexpr size_t kDs5Touch1Offset = 37;
constexpr size_t kDs5TouchMinLen = 41;
constexpr size_t kDs5BatteryByte = 53;
constexpr size_t kDs5BatteryMinLen = 54;

// The Sony pads report charge in tenths (0 = 0..9 %, 1 = 10..19 %, ...), and the platforms show
// the midpoint of each band, capped at 100.
constexpr unsigned kPercentPerTenth = 10;
constexpr unsigned kTenthMidpointPercent = 5;
constexpr uint8_t kSonyTenthsMask = 0x0F;
constexpr uint8_t kDs4CableBit = 0x10;
constexpr uint8_t kSonyTenthsStillCharging = 10;
constexpr uint8_t kSonyTenthsFull = 11;
constexpr uint32_t kDs5BatteryStateShift = 4;
constexpr uint8_t kDs5BatteryDischarging = 0x0;
constexpr uint8_t kDs5BatteryCharging = 0x1;
constexpr uint8_t kDs5BatteryFull = 0x2;

// The DualSense Edge's back buttons in the misc byte, SDL's PS5_LEFT/RIGHT_FUNCTION and
// PS5_LEFT/RIGHT_PADDLE, as the contract's paddle 2 (Fn) and paddle 1 (back) bits.
constexpr uint8_t kDs5EdgeLeftFnBit = 0x10;
constexpr uint8_t kDs5EdgeRightFnBit = 0x20;
constexpr uint8_t kDs5EdgeLeftPaddleBit = 0x40;
constexpr uint8_t kDs5EdgeRightPaddleBit = 0x80;

// hid-playstation: feature version 2.21 brought the DualSense its revised classic-rumble mode; the
// DualSense Edge shipped with it.
constexpr size_t kDs5FeatureVersionOffset = 44;
constexpr uint16_t kDs5FeatureVersionVibrationV2 = 0x0215;
constexpr uint16_t kDualSenseEdgePid = 0x0DF2;

// DualShock 4 output report 0x05: the valid flags at [1], weak then strong at [4]/[5], RGB from
// [6]. A colour write claims only the lightbar, so it never stomps a live rumble.
constexpr uint8_t kDs4OutputReportId = 0x05;
constexpr size_t kDs4OutputReportLen = 32;
constexpr size_t kDs4ValidFlagsByte = 1;
constexpr uint8_t kDs4ValidFlagMotors = 0x01;
constexpr uint8_t kDs4ValidFlagLightbar = 0x02;
constexpr size_t kDs4WeakMotorByte = 4;
constexpr size_t kDs4StrongMotorByte = 5;
constexpr size_t kDs4LightbarByte = 6;

// DualSense output report 0x02 field offsets and flag bits, in this file's convention: the report
// id lives at out[0], so these are hid-playstation's RID-stripped offsets plus one.
constexpr uint8_t kDs5OutputReportId = 0x02;
constexpr size_t kDs5OutputReportLen = 63;
constexpr size_t kDs5ValidFlag0Byte = 1;
constexpr uint8_t kDs5ValidFlag0CompatibleVibration = 0x01;
constexpr uint8_t kDs5ValidFlag0HapticsSelect = 0x02;
constexpr uint8_t kDs5ValidFlag0TriggerRight = 0x04;
constexpr uint8_t kDs5ValidFlag0TriggerLeft = 0x08;
constexpr size_t kDs5ValidFlag1Byte = 2;
constexpr uint8_t kDs5ValidFlag1MicMuteLed = 0x01;
constexpr uint8_t kDs5ValidFlag1PowerSave = 0x02;
constexpr uint8_t kDs5ValidFlag1Lightbar = 0x04;
constexpr uint8_t kDs5ValidFlag1PlayerLeds = 0x10;
constexpr size_t kDs5WeakMotorByte = 3;
constexpr size_t kDs5StrongMotorByte = 4;
constexpr size_t kDs5MicMuteLedByte = 9;
constexpr size_t kDs5PowerSaveByte = 10;
constexpr uint8_t kDs5PowerSaveMicMute = 0x10;
constexpr size_t kDs5TriggerRightOffset = 11;
constexpr size_t kDs5TriggerLeftOffset = 22;
constexpr size_t kDs5ValidFlag2Byte = 39;
constexpr uint8_t kDs5ValidFlag2LightbarSetup = 0x02;
constexpr uint8_t kDs5ValidFlag2CompatibleVibration2 = 0x04;
constexpr size_t kDs5LightbarSetupByte = 42;
// LIGHTBAR_SETUP light-out stops the firmware's own blue glow so the host colour shows; a one-time
// handoff, as hid-playstation does at probe.
constexpr uint8_t kDs5LightbarSetupLightOut = 0x02;
constexpr size_t kDs5PlayerLedByte = 44;
constexpr uint8_t kDs5PlayerLedMask = 0x1F;
constexpr size_t kDs5LightbarByte = 45;

uint8_t sonyTenthsToPercent(const uint8_t tenths) {
    const unsigned pct = (unsigned)tenths * kPercentPerTenth + kTenthMidpointPercent;
    return (uint8_t)std::min(pct, kPercentFull);
}

uint16_t decodePsButtons(const uint8_t faceByte, const uint8_t shoulderByte) {
    const uint16_t face = buttonsFromByte(faceByte, kPsFaceByteBits);
    const uint16_t shoulders = buttonsFromByte(shoulderByte, kPsShoulderByteBits);
    return setDpadFromHat((uint16_t)(face | shoulders), (uint8_t)(faceByte & kLowNibbleMask));
}

// Both pads lay the IMU out as six int16 LE words, gyro then accel; only the base offsets move.
void decodePsMotion(const uint8_t* buf, const int gyroBase, const int accelBase,
                    const PsImuCalib& calib, DeviceState& s) {
    s.gyroX = ds4GyroAxisToWire(rdLe16(buf, gyroBase), calib, 0);
    s.gyroY = ds4GyroAxisToWire(rdLe16(buf, gyroBase + 2), calib, 1);
    s.gyroZ = ds4GyroAxisToWire(rdLe16(buf, gyroBase + 4), calib, 2);
    s.accelX = ds4AccelAxisToWire(rdLe16(buf, accelBase), calib, 0);
    s.accelY = ds4AccelAxisToWire(rdLe16(buf, accelBase + 2), calib, 1);
    s.accelZ = ds4AccelAxisToWire(rdLe16(buf, accelBase + 4), calib, 2);
    s.motionValid = true;
}

// hid-playstation's status[0]: low nibble the charge in tenths, 0x10 the cable. With the cable in,
// 10 is still charging, 11 is full, and 12..15 are the firmware's error states.
void decodeDs4Battery(const uint8_t status, DeviceState& s) {
    const auto tenths = static_cast<uint8_t>(status & kSonyTenthsMask);
    const bool cableIn = (status & kDs4CableBit) != 0;
    s.batteryValid = true;
    if (!cableIn) return setBattery(s, sonyTenthsToPercent(tenths), PAD_BATTERY_STATUS_DISCHARGING);

    const bool stillCharging = tenths <= kSonyTenthsStillCharging;
    if (stillCharging) {
        return setBattery(s, sonyTenthsToPercent(tenths), PAD_BATTERY_STATUS_CHARGING);
    }

    const bool full = tenths == kSonyTenthsFull;
    if (full) return setBattery(s, (uint8_t)kPercentFull, PAD_BATTERY_STATUS_FULL);
    setBatteryUnknown(s);
}

// hid-playstation's status: low nibble the charge in tenths, high nibble the state. 0xA/0xB are a
// temperature or voltage fault and 0xF a charging fault; a fault has no charge worth showing.
void decodeDualSenseBattery(const uint8_t status, DeviceState& s) {
    const auto tenths = static_cast<uint8_t>(status & kSonyTenthsMask);
    const uint8_t state = dish_bits::lowByte(dish_bits::u32(status) >> kDs5BatteryStateShift);
    s.batteryValid = true;
    switch (state) {
    case kDs5BatteryDischarging:
        return setBattery(s, sonyTenthsToPercent(tenths), PAD_BATTERY_STATUS_DISCHARGING);
    case kDs5BatteryCharging:
        return setBattery(s, sonyTenthsToPercent(tenths), PAD_BATTERY_STATUS_CHARGING);
    case kDs5BatteryFull:
        return setBattery(s, (uint8_t)kPercentFull, PAD_BATTERY_STATUS_FULL);
    default:
        return setBatteryUnknown(s);
    }
}

// The press is an edge, the wire bit is a state: the latch flips on the way down.
void applyMicMuteLatch(const uint8_t buttonByte, ParserState& sticks, uint16_t& buttons) {
    const bool muteDown = (buttonByte & kDs5MicMuteButtonBit) != 0;
    const bool isAFreshPress = muteDown && !sticks.micMuteHeld;
    if (isAFreshPress) sticks.micMuted = !sticks.micMuted;
    sticks.micMuteHeld = muteDown;
    if (sticks.micMuted) buttons |= WBUTTON_MIC_MUTE;
}

// [33] is the bundled frame count; only the newest frame matters, since the wire stream
// supersedes per send.
void decodeDs4Touch(const uint8_t* buf, const size_t len, DeviceState& s) {
    if (len < kDs4TouchMinLen) return;
    const uint8_t bundled = buf[kDs4TouchFrameCountByte];
    if (bundled == 0) return;
    const size_t frames = std::min<size_t>(bundled, kDs4MaxTouchFrames);
    const size_t newest = kDs4TouchFramesOffset + kDs4TouchFrameBytes * (frames - 1);
    if (len < newest + kDs4TouchFrameBytes) return;
    const uint8_t* points = buf + newest + kDs4TouchFrameTimestampBytes;
    decodePsTouchPoint(points, kDs4TouchMaxX, kDs4TouchMaxY, s.touch0Active, s.touch0Id, s.touch0X,
                       s.touch0Y);
    decodePsTouchPoint(points + kPsTouchPointBytes, kDs4TouchMaxX, kDs4TouchMaxY, s.touch1Active,
                       s.touch1Id, s.touch1X, s.touch1Y);
    s.touchClick = (buf[kDs4TouchClickByte] & kPsTouchClickBit) != 0;
    s.touchValid = true;
}

void decodeDualSenseTouch(const uint8_t* buf, const size_t len, DeviceState& s) {
    if (len < kDs5TouchMinLen) return;
    decodePsTouchPoint(buf + kDs5Touch0Offset, kDualSenseTouchMaxX, kDualSenseTouchMaxY,
                       s.touch0Active, s.touch0Id, s.touch0X, s.touch0Y);
    decodePsTouchPoint(buf + kDs5Touch1Offset, kDualSenseTouchMaxX, kDualSenseTouchMaxY,
                       s.touch1Active, s.touch1Id, s.touch1X, s.touch1Y);
    s.touchClick = (buf[kDs5MiscByte] & kPsTouchClickBit) != 0;
    s.touchValid = true;
}

uint32_t dualSenseEdgeExtendedButtons(const uint8_t misc) {
    uint32_t word = 0;
    if (dish_bits::anyBit(misc, kDs5EdgeLeftFnBit)) { word |= dish_wire::EXT_BUTTON_LEFT_PADDLE2; }
    if (dish_bits::anyBit(misc, kDs5EdgeRightFnBit)) {
        word |= dish_wire::EXT_BUTTON_RIGHT_PADDLE2;
    }
    if (dish_bits::anyBit(misc, kDs5EdgeLeftPaddleBit)) {
        word |= dish_wire::EXT_BUTTON_LEFT_PADDLE1;
    }
    if (dish_bits::anyBit(misc, kDs5EdgeRightPaddleBit)) {
        word |= dish_wire::EXT_BUTTON_RIGHT_PADDLE1;
    }
    return word;
}

// Gyro calibration occupies bytes 1..21: a per-axis bias, the readings at the two rotation
// extremes, and the two speed words whose sum is the scale. A zero span means the pad never
// answered with usable calibration.
bool parsePsGyroCalibration(const uint8_t* buf, PsImuCalib& out) {
    const int32_t gyroBias[3] = {rdLe16(buf, 1), rdLe16(buf, 3), rdLe16(buf, 5)};
    const int32_t gyroPlus[3] = {rdLe16(buf, 7), rdLe16(buf, 11), rdLe16(buf, 15)};
    const int32_t gyroMinus[3] = {rdLe16(buf, 9), rdLe16(buf, 13), rdLe16(buf, 17)};
    const int32_t speed2x = rdLe16(buf, 19) + rdLe16(buf, 21);
    for (int i = 0; i < 3; i++) {
        const int32_t a = gyroPlus[i] - gyroBias[i];
        const int32_t b = gyroMinus[i] - gyroBias[i];
        const int32_t denom = (a < 0 ? -a : a) + (b < 0 ? -b : b);
        if (denom == 0) return false;
        out.gyroNumer[i] = speed2x * kPsGyroResPerDegS;
        out.gyroDenom[i] = denom;
    }
    return true;
}

// Accel calibration occupies bytes 23..34: the +1g and -1g reading per axis, whose midpoint is
// the bias and whose span is the full 2g range.
bool parsePsAccelCalibration(const uint8_t* buf, PsImuCalib& out) {
    const int32_t accPlus[3] = {rdLe16(buf, 23), rdLe16(buf, 27), rdLe16(buf, 31)};
    const int32_t accMinus[3] = {rdLe16(buf, 25), rdLe16(buf, 29), rdLe16(buf, 33)};
    for (int i = 0; i < 3; i++) {
        const int32_t range2g = accPlus[i] - accMinus[i];
        if (range2g == 0) return false;
        out.accelBias[i] = accPlus[i] - range2g / 2;
        out.accelNumer[i] = 2 * kPsAccelResPerG;
        out.accelDenom[i] = range2g;
    }
    return true;
}

// Stamps the shadowed lamp onto a DualSense 0x02 report built for something else; the firmware
// applies whatever the valid flags claim, and every builder here starts from a zeroed report. The
// power-save bit rides along because the lamp and the microphone amplifier are one thing on this
// pad, and pulse counts as lit.
void reassertDs5MicMuteLed(const FeedbackState& st, uint8_t* out) {
    if (!st.ds5MicMuteLedSet) return;
    out[kDs5ValidFlag1Byte] = dish_bits::lowByte(dish_bits::u32(out[kDs5ValidFlag1Byte]) |
                                                 dish_bits::u32(kDs5ValidFlag1MicMuteLed) |
                                                 dish_bits::u32(kDs5ValidFlag1PowerSave));
    out[kDs5MicMuteLedByte] = st.ds5MicMuteLed;
    const bool lampIsLit = st.ds5MicMuteLed != MIC_MUTE_LED_OFF;
    out[kDs5PowerSaveByte] = lampIsLit ? kDs5PowerSaveMicMute : 0x00;
}

} // namespace

namespace detail {

bool decodeDualShock4(const uint8_t* buf, const size_t len, DeviceState& s,
                      const PsImuCalib* calib) {
    if (len < kDs4MinLen) return false;
    if (buf[0] != kPsInputReport) return false;

    decodeU8Sticks(buf + kPsSticksOffset, s);
    s.wButtons = decodePsButtons(buf[kDs4FaceByte], buf[kDs4ShoulderByte]);
    s.bLT = buf[kDs4LeftTriggerByte];
    s.bRT = buf[kDs4RightTriggerByte];

    const bool hasMotion = calib != nullptr && calib->valid && len >= kDs4MotionMinLen;
    if (hasMotion) decodePsMotion(buf, kDs4GyroOffset, kDs4AccelOffset, *calib, s);

    decodeDs4Touch(buf, len, s);
    if (len >= kDs4BatteryMinLen) decodeDs4Battery(buf[kDs4BatteryByte], s);
    return true;
}

// Takes the whole ParserState rather than just the IMU calibration because the mic-mute button
// needs a latch across reports; a null one decodes everything except the mute state, which is the
// honest answer for a caller that kept no per-device memory.
bool decodeDualSense(const uint8_t* buf, const size_t len, DeviceState& s, ParserState* sticks) {
    if (len < kDs5MinLen) return false;
    if (buf[0] != kPsInputReport) return false;
    const PsImuCalib* calib = sticks != nullptr ? &sticks->psImu : nullptr;

    decodeU8Sticks(buf + kPsSticksOffset, s);
    s.bLT = buf[kDs5LeftTriggerByte];
    s.bRT = buf[kDs5RightTriggerByte];

    uint16_t buttons = decodePsButtons(buf[kDs5FaceByte], buf[kDs5ShoulderByte]);
    if (sticks != nullptr) applyMicMuteLatch(buf[kDs5MiscByte], *sticks, buttons);
    s.wButtons = buttons;
    const bool isTheEdge = sticks != nullptr && sticks->productId == kDualSenseEdgePid;
    s.extButtons = isTheEdge ? dualSenseEdgeExtendedButtons(buf[kDs5MiscByte]) : 0;

    const bool hasMotion = calib != nullptr && calib->valid && len >= kDs5MotionMinLen;
    if (hasMotion) decodePsMotion(buf, kDs5GyroOffset, kDs5AccelOffset, *calib, s);

    decodeDualSenseTouch(buf, len, s);
    if (len >= kDs5BatteryMinLen) decodeDualSenseBattery(buf[kDs5BatteryByte], s);
    return true;
}

size_t buildDs4Rumble(const uint16_t strong, const uint16_t weak, uint8_t* out,
                      const size_t outCap) {
    const size_t n = startZeroedReport(kDs4OutputReportId, kDs4OutputReportLen, out, outCap);
    if (n == 0) return 0;
    out[kDs4ValidFlagsByte] = kDs4ValidFlagMotors;
    out[kDs4WeakMotorByte] = highByte(weak);
    out[kDs4StrongMotorByte] = highByte(strong);
    return n;
}

// hid-playstation's rumble write: HAPTICS_SELECT moves the actuators from audio haptics to classic
// rumble, and the mode flag the pad's firmware takes turns the motor bytes on.
size_t buildDs5Rumble(const FeedbackState& st, uint8_t* out, const size_t outCap) {
    const size_t n = startZeroedReport(kDs5OutputReportId, kDs5OutputReportLen, out, outCap);
    if (n == 0) return 0;
    out[kDs5ValidFlag0Byte] = kDs5ValidFlag0HapticsSelect;
    if (st.ds5VibrationV2) {
        out[kDs5ValidFlag2Byte] = kDs5ValidFlag2CompatibleVibration2;
    } else {
        out[kDs5ValidFlag0Byte] |= kDs5ValidFlag0CompatibleVibration;
    }
    out[kDs5WeakMotorByte] = highByte(st.weak);
    out[kDs5StrongMotorByte] = highByte(st.strong);
    reassertDs5MicMuteLed(st, out);
    return n;
}

size_t buildDs4Lightbar(const uint8_t r, const uint8_t g, const uint8_t b, uint8_t* out,
                        const size_t outCap) {
    const size_t n = startZeroedReport(kDs4OutputReportId, kDs4OutputReportLen, out, outCap);
    if (n == 0) return 0;
    out[kDs4ValidFlagsByte] = kDs4ValidFlagLightbar;
    out[kDs4LightbarByte] = r;
    out[kDs4LightbarByte + 1] = g;
    out[kDs4LightbarByte + 2] = b;
    return n;
}

size_t buildDs5Lightbar(FeedbackState& st, const uint8_t r, const uint8_t g, const uint8_t b,
                        uint8_t* out, const size_t outCap) {
    const size_t n = startZeroedReport(kDs5OutputReportId, kDs5OutputReportLen, out, outCap);
    if (n == 0) return 0;
    out[kDs5ValidFlag1Byte] = kDs5ValidFlag1Lightbar;
    if (!st.ds5LightbarSetupSent) {
        out[kDs5ValidFlag2Byte] = kDs5ValidFlag2LightbarSetup;
        out[kDs5LightbarSetupByte] = kDs5LightbarSetupLightOut;
        st.ds5LightbarSetupSent = true;
    }
    out[kDs5LightbarByte] = r;
    out[kDs5LightbarByte + 1] = g;
    out[kDs5LightbarByte + 2] = b;
    reassertDs5MicMuteLed(st, out);
    return n;
}

size_t buildDs5PlayerLeds(const FeedbackState& st, const uint8_t ledMask, uint8_t* out,
                          const size_t outCap) {
    const size_t n = startZeroedReport(kDs5OutputReportId, kDs5OutputReportLen, out, outCap);
    if (n == 0) return 0;
    out[kDs5ValidFlag1Byte] = kDs5ValidFlag1PlayerLeds;
    out[kDs5PlayerLedByte] = (uint8_t)(ledMask & kDs5PlayerLedMask);
    reassertDs5MicMuteLed(st, out);
    return n;
}

} // namespace detail

bool parsePsCalibration(const uint8_t* buf, const size_t len, PsImuCalib& out) {
    out = PsImuCalib{};
    if (len < PS_CALIBRATION_REPORT_BYTES) return false;
    if (!parsePsGyroCalibration(buf, out)) return false;
    if (!parsePsAccelCalibration(buf, out)) return false;
    out.valid = true;
    return true;
}

bool parseDs5FirmwareInfo(const uint8_t* buf, const size_t len, Ds5FirmwareInfo& out) {
    out = Ds5FirmwareInfo{};
    if (len != DS5_FIRMWARE_INFO_REPORT_BYTES) return false;
    if (buf[0] != DS5_FIRMWARE_INFO_REPORT_ID) return false;
    out.valid = true;
    out.featureVersion = static_cast<uint16_t>(rdLe16(buf, (int)kDs5FeatureVersionOffset));
    return true;
}

bool ds5UsesVibrationV2(const uint16_t productId, const Ds5FirmwareInfo& info) {
    if (productId == kDualSenseEdgePid) return true;
    return info.valid && info.featureVersion >= kDs5FeatureVersionVibrationV2;
}

size_t buildTriggerEffectsReport(const Parser p, const FeedbackState& st,
                                 const uint8_t left[TRIGGER_EFFECT_BLOCK_LEN],
                                 const uint8_t right[TRIGGER_EFFECT_BLOCK_LEN], uint8_t* out,
                                 const size_t outCap) {
    if (p != Parser::DUALSENSE) return 0;
    const size_t n = startZeroedReport(kDs5OutputReportId, kDs5OutputReportLen, out, outCap);
    if (n == 0) return 0;
    out[kDs5ValidFlag0Byte] = kDs5ValidFlag0TriggerRight | kDs5ValidFlag0TriggerLeft;
    memcpy(out + kDs5TriggerRightOffset, right, TRIGGER_EFFECT_BLOCK_LEN);
    memcpy(out + kDs5TriggerLeftOffset, left, TRIGGER_EFFECT_BLOCK_LEN);
    reassertDs5MicMuteLed(st, out);
    return n;
}

size_t buildMicMuteLedReport(const Parser p, FeedbackState& st, const uint8_t state, uint8_t* out,
                             const size_t outCap) {
    if (p != Parser::DUALSENSE) return 0;
    if (state > MIC_MUTE_LED_PULSE) return 0;
    if (outCap < kDs5OutputReportLen) return 0;
    st.ds5MicMuteLed = state;
    st.ds5MicMuteLedSet = true;
    startZeroedReport(kDs5OutputReportId, kDs5OutputReportLen, out, outCap);
    reassertDs5MicMuteLed(st, out);
    return kDs5OutputReportLen;
}

} // namespace usbparsers
