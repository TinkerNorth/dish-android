// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <string>

#include "gamepad_input.h"
#include "send_path.h"
#include "slot_table.h"
#include "usb_device_table.h"
#include "usb_output.h"
#include "usb_parsers.h"
#include "usb_transport.h"

// Pure host-testable Direct-USB & BLE report pipeline: 125 Hz IMU cap, touch throttling,
// mic-mute edge forwarding, receiver slot-link tracking, GIP ack scheduling, Switch handshake
// machine, endpoint probe, UsbOutput/BleOutput refresh schedulers, and diagnostics JSON formatting.
namespace dish_usb {

// Minimum spacing between MSG_MOTION sends per device (~125 Hz). Caps the motion stream so a
// high-rate IMU (DS4/DualSense report far above the Switch's rate) cannot flood the UDP queue;
// the input reports themselves are never throttled.
inline constexpr int64_t MOTION_MIN_INTERVAL_NS = 8'000'000;

inline constexpr int64_t SWITCH_START_BUDGET_MS = 4000;
inline constexpr int64_t SWITCH_SETTLE_AFTER_SEQUENCE_MS = 300;
inline constexpr int PROBE_MAX_READS = 16;
inline constexpr unsigned PROBE_READ_TIMEOUT_MS = 80;
inline constexpr int PROBE_MAX_TIMEOUTS = 4;

using ClockMsFn = int64_t (*)(void* ctx);

inline int64_t defaultClockMs(void*) { return outputClockMs(); }

struct ReportPipelineCallbacks {
    void (*markInputRead)(void* ctx, int32_t deviceId) = nullptr;
    void (*applyUsbReport)(void* ctx, int32_t deviceId,
                           const gamepad::DeviceState& state) = nullptr;
    void (*applyUsbFrame)(void* ctx, int32_t deviceId, const dish_slots::UsbFrame& frame) = nullptr;
    void (*applyPadMicMute)(void* ctx, int32_t deviceId, bool muted) = nullptr;
    int64_t (*monotonicNowNs)(void* ctx) = nullptr;
    void* ctx = nullptr;
};

struct UsbReportPipeline {
    int32_t deviceId = 0;
    usbparsers::Parser parser = usbparsers::Parser::NONE;
    bool receiverSlot = false;
    bool linked = true;
    int64_t lastMotionNs = 0;
    bool lastMicMuted = false;
    gamepad::TouchpadGate touchGate;
    usbparsers::ParserState stickRange;
    std::atomic<uint8_t> trackpadPick{static_cast<uint8_t>(gamepad::TrackpadPick::STICK)};
    UsbDevice* entry = nullptr;

    void markLinked(bool isLinked);
    void publishBattery(const gamepad::DeviceState& scratch);
    void publishMicMuteEdge(const ReportPipelineCallbacks& cb);
    bool dueMotion(const gamepad::DeviceState& scratch, int64_t nowNs,
                   dish_send::MotionSample& out);
    bool dueTouch(const gamepad::DeviceState& scratch, int64_t nowNs);
    void followSlotLink(usbparsers::WirelessEvent wev, bool decodedState);
    void followWirelessEvent(usbparsers::WirelessEvent wev);
    void publishWirelessEvent(usbparsers::WirelessEvent wev, gamepad::DeviceState& scratch,
                              const ReportPipelineCallbacks& cb);
    void ackGipReport(const uint8_t* report, size_t len);
    void publishDecodedReport(const gamepad::DeviceState& scratch,
                              const ReportPipelineCallbacks& cb);
    void publishReport(const uint8_t* report, size_t len, gamepad::DeviceState& scratch,
                       const ReportPipelineCallbacks& cb);
    void publishBleNotification(uint8_t reportId, const uint8_t* value, size_t len,
                                gamepad::DeviceState& scratch, const ReportPipelineCallbacks& cb);
};

// A USB pad's OUT endpoint as its output worker drives it through UsbTransport.
class UsbOutputAdapter final : public OutputDevice {
  public:
    void rumble(uint16_t strong, uint16_t weak) override;
    void triggerRumble(uint16_t left, uint16_t right) override;
    void lightbar(uint8_t r, uint8_t g, uint8_t b) override;
    void playerLeds(uint8_t ledMask) override;
    void triggerEffects(const uint8_t* left, const uint8_t* right) override;
    void micLed(uint8_t state) override;
    void ack(const uint8_t* bytes, size_t len) override;
    void reconnected() override;
    void left() override;
    uint32_t refresh(int64_t nowMs) override;

    UsbTransport* transport = nullptr;
    int interfaceNumber = -1;
    uint8_t epOut = 0;
    usbparsers::Parser parser = usbparsers::Parser::NONE;
    usbparsers::InitKind init = usbparsers::InitKind::NONE;
    usbparsers::FeedbackState feedback;
    uint8_t outSeq = 0;
    Mailbox<usbparsers::WriteVerdict>* verdicts = nullptr;
    ClockMsFn clockMs = &defaultClockMs;
    void* clockCtx = nullptr;

  private:
    int64_t currentTimeMs() const { return clockMs(clockCtx); }
    void writeRumble(int64_t nowMs);
    void record(const usbparsers::WriteVerdict& verdict);
};

using BleWriteFn = bool (*)(void* ctx, int32_t padId, uint8_t target, const uint8_t* bytes,
                            size_t len);

// A Bluetooth LE Steam Controller's output worker adapter: 3 s lizard-off refresh and 40 ms
// running-rumble refresh with throttled refusal logging.
class BleOutputAdapter final : public OutputDevice {
  public:
    void rumble(uint16_t strong, uint16_t weak) override;
    void triggerRumble(uint16_t, uint16_t) override {}
    void lightbar(uint8_t, uint8_t, uint8_t) override {}
    void playerLeds(uint8_t) override {}
    void triggerEffects(const uint8_t*, const uint8_t*) override {}
    void micLed(uint8_t) override {}
    void ack(const uint8_t*, size_t) override {}
    void reconnected() override {}
    void left() override {}
    uint32_t refresh(int64_t nowMs) override;

    int32_t padId = 0;
    usbparsers::Parser parser = usbparsers::Parser::NONE;
    usbparsers::FeedbackState feedback;
    BleWriteFn writeBle = nullptr;
    void* writeBleCtx = nullptr;
    ClockMsFn clockMs = &defaultClockMs;
    void* clockCtx = nullptr;

  private:
    static constexpr int64_t kRefusalLogIntervalMs = 5000;

    int64_t currentTimeMs() const { return clockMs(clockCtx); }
    bool sendBle(const usbparsers::BleWrite& w) const;
    void writeRumble(int64_t nowMs);
    void writeSettingsRefresh(int64_t nowMs);

    int64_t lastRumbleRefusalLogMs_ = -kRefusalLogIntervalMs;
    int64_t lastRefreshRefusalLogMs_ = -kRefusalLogIntervalMs;
};

// Probes a claimed IN endpoint to verify its reports decode under `parser`.
usbparsers::ProbeOutcome probeEndpoint(UsbTransport& transport, uint8_t epIn,
                                       uint16_t epInMaxPacket, usbparsers::Parser parser);

// Walks the Switch-family start state machine over `transport` until full 0x30 reports stream or
// the start budget expires.
usbparsers::ProbeOutcome
startSwitchPad(UsbTransport& transport, uint8_t epIn, uint16_t epInMaxPacket, uint8_t epOut,
               usbparsers::Parser parser, usbparsers::WriteVerdict& verdict,
               ClockMsFn clockMs = &defaultClockMs, void* clockCtx = nullptr);

struct DeviceInfoSummary {
    std::string modelName;
    std::string parserName;
    usbparsers::InitKind init = usbparsers::InitKind::NONE;
    uint16_t epInMaxPacket = 0;
    uint8_t epOut = 0;
    int32_t lastUrbStatus = 0;
    usbparsers::Ds5FirmwareInfo firmware;
};

std::string formatDeviceInfoJson(const DeviceInfoSummary& info);
std::string formatCapturedReportsJson(const CapturedReport* reports, size_t count, int64_t nowMs);

} // namespace dish_usb
