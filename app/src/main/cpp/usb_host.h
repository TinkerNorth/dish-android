// SPDX-License-Identifier: LGPL-3.0-or-later

#pragma once

#include <stdint.h>

#include "gamepad_input.h"
#include "usb_parsers.h"
#include "usb_report_pipeline.h"

namespace usbhost {

struct AttachResult {
    int32_t syntheticDeviceId = 0;
    bool ok = false;
};

// A receiver slot is claimed to listen: no init and no probe, its controller set up once one is
// there.
AttachResult attachDevice(int fd, uint16_t vid, uint16_t pid, int interfaceNumber, uint8_t epIn,
                          uint16_t epInMaxPacket, uint8_t epOut, uint8_t ifClass,
                          uint8_t ifSubclass, uint8_t ifProtocol, bool receiverSlot);

void detachDevice(int32_t syntheticDeviceId);

// A Steam Controller on Bluetooth LE as a Direct pad, its reports handed in from the JVM's GATT
// client rather than read by a poller. Its id comes from the allocator the USB pads draw from, so
// the two never collide. Nothing is written to the pad yet; not ok for a model that is no Bluetooth
// LE Steam Controller, or with every entry taken.
AttachResult attachBlePad(uint16_t vid, uint16_t pid, uint8_t inputReportId);

// The writes that take the pad out of lizard mode, then its output worker; false when one was
// refused.
bool startBlePad(int32_t padId);

// One notification of the pad's input characteristic, as the JVM received it.
void deliverBleReport(int32_t padId, const uint8_t* value, size_t len);

// restore gives the 2015 pad its stand-alone settings back over the link before the claim ends.
void detachBlePad(int32_t padId, bool restore);

uint64_t getUrbCount(int32_t deviceId);

uint64_t getMotionCount(int32_t deviceId);

// URBs that reaped with an error status, failed to submit, or failed to reap.
uint64_t getUrbErrorCount(int32_t deviceId);

// Whether the claimed pad's controller is there: a receiver slot's while one is connected to it,
// any other pad's always. False for a device that is gone.
bool isPadLinked(int32_t deviceId);

// Lock-free check for whether syntheticDeviceId is an actively claimed Direct USB/BLE pad.
bool isClaimedDevice(int32_t deviceId);

// The claimed pad's own charge, as its last report carried it: level << 8 | status in
// usbparsers::PAD_BATTERY_* terms, or -1 when the device is gone or no report has carried a
// reading yet. Kotlin's battery source polls this on its own 30 s cadence: the slot card shows it,
// and the wire carries the lower of it and the phone's.
int32_t getPadBattery(int32_t deviceId);

// Fills model/parser/init/endpoint/firmware summary for a claimed device; false if gone.
bool readDeviceInfo(int32_t deviceId, dish_usb::DeviceInfoSummary& out);

// The pad's last output write and how long ago it was, on the output worker's clock; an
// unrecorded verdict for a pad that has written nothing or is gone.
struct LastWrite {
    usbparsers::WriteVerdict verdict;
    int64_t ageMs = 0;
};

LastWrite lastWrite(int32_t deviceId);

// Keeps the pad's next twenty input reports for the diagnostics bundle; false for a pad that is
// gone or already capturing.
bool armReportCapture(int32_t deviceId);

// Copies up to `maxCount` captured reports (oldest first) and writes the capture clock `nowMsOut`.
size_t readCapturedReports(int32_t deviceId, dish_usb::CapturedReport* out, size_t maxCount,
                           int64_t& nowMsOut);

void sendRumble(int32_t syntheticDeviceId, uint16_t strong, uint16_t weak, uint16_t durationMs = 0);

void sendTriggerRumble(int32_t syntheticDeviceId, uint16_t left, uint16_t right,
                       uint16_t durationMs = 0);

void sendLightbar(int32_t syntheticDeviceId, uint8_t r, uint8_t g, uint8_t b);

void sendPlayerLeds(int32_t syntheticDeviceId, uint8_t ledMask);

// left/right are the raw 11-byte DualSense trigger-effect blocks.
void sendTriggerEffects(int32_t syntheticDeviceId, const uint8_t* left, const uint8_t* right);

// MSG_MIC_LED's own state byte: 0 off, 1 on, 2 pulse. Only the DualSense has the lamp; every other
// family drops the write in the builder.
void sendMicMuteLed(int32_t syntheticDeviceId, uint8_t state);

// The slot's trackpad pick for a Steam Controller (gamepad::TrackpadPick), read by its poller
// before each decode.
void setTrackpadPick(int32_t syntheticDeviceId, gamepad::TrackpadPick pick);

} // namespace usbhost
