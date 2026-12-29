// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "usb_report_pipeline.h"

#include <gtest/gtest.h>

#include <atomic>
#include <cerrno>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <deque>
#include <string>
#include <thread>
#include <vector>

#include "usb_transport.h"

namespace {

using dish_usb::BleOutputAdapter;
using dish_usb::CapturedReport;
using dish_usb::ControlTransfer;
using dish_usb::DeviceInfoSummary;
using dish_usb::PollOutcome;
using dish_usb::ReapedUrb;
using dish_usb::ReportPipelineCallbacks;
using dish_usb::TransferResult;
using dish_usb::UsbDevice;
using dish_usb::UsbOutputAdapter;
using dish_usb::UsbReportPipeline;
using dish_usb::UsbTransport;

struct RecordedCallbacks {
    int markCount = 0;
    int applyReportCount = 0;
    int applyFrameCount = 0;
    int motionCount = 0;
    int touchCount = 0;
    int16_t lastScrollV = 0;
    uint32_t lastMotionDeltaUs = 0;
    std::vector<bool> micMuteEdges;
    int64_t nowNs = 1'000'000'000LL;
};

ReportPipelineCallbacks makeCallbacks(RecordedCallbacks& rec) {
    return ReportPipelineCallbacks{
        [](void* ctx, int32_t) { static_cast<RecordedCallbacks*>(ctx)->markCount++; },
        [](void* ctx, int32_t, const gamepad::DeviceState&) {
            static_cast<RecordedCallbacks*>(ctx)->applyReportCount++;
        },
        [](void* ctx, int32_t, const dish_slots::UsbFrame& frame) {
            auto* r = static_cast<RecordedCallbacks*>(ctx);
            r->applyFrameCount++;
            if (frame.motion != nullptr) {
                r->motionCount++;
                r->lastMotionDeltaUs = frame.motion->timestampDeltaUs;
            }
            if (frame.touch != nullptr) {
                r->touchCount++;
                r->lastScrollV = frame.touchScrollV;
            }
        },
        [](void* ctx, int32_t, const bool muted) {
            static_cast<RecordedCallbacks*>(ctx)->micMuteEdges.push_back(muted);
        },
        [](void* ctx) { return static_cast<RecordedCallbacks*>(ctx)->nowNs; },
        &rec,
    };
}

class SwitchFakeTransport final : public UsbTransport {
  public:
    bool claimInterface(int) override { return true; }
    void releaseAndReattach(int) override {}
    void close() override {}
    TransferResult controlTransfer(const ControlTransfer& xfer) override {
        return {static_cast<int32_t>(xfer.length), 0};
    }

    TransferResult bulkOut(const uint8_t epOut, const uint8_t* const data, const size_t len,
                           unsigned) override {
        sentPackets.emplace_back(data, data + len);
        sentEndpoints.push_back(epOut);
        if (onOut != nullptr) onOut(*this, data, len);
        return {static_cast<int32_t>(len), 0};
    }

    TransferResult bulkIn(uint8_t, uint8_t* const buf, const size_t cap, unsigned) override {
        fakeClockMs += stepPerReadMs;
        if (inQueue.empty()) return {-1, EAGAIN};
        const std::vector<uint8_t> pkt = inQueue.front();
        inQueue.pop_front();
        if (pkt.empty()) return {-1, EAGAIN};
        const size_t n = std::min<size_t>(pkt.size(), cap);
        std::memcpy(buf, pkt.data(), n);
        return {static_cast<int32_t>(n), 0};
    }

    void sleepUs(unsigned) override {}
    int startReadRing(uint8_t, uint16_t) override { return 0; }
    PollOutcome waitForRead(int, const std::atomic<bool>&) override { return PollOutcome::Stop; }
    ReapedUrb reapRead() override { return {}; }
    bool resubmitRead(int) override { return false; }
    void discardAndDrainReads() override {}

    int64_t fakeClockMs = 1000;
    int64_t stepPerReadMs = 50;
    std::deque<std::vector<uint8_t>> inQueue;
    std::vector<std::vector<uint8_t>> sentPackets;
    std::vector<uint8_t> sentEndpoints;
    void (*onOut)(SwitchFakeTransport&, const uint8_t*, size_t) = nullptr;
};

int64_t readSwitchClock(void* ctx) { return static_cast<SwitchFakeTransport*>(ctx)->fakeClockMs; }

std::vector<uint8_t> makeSwitchFullReport() {
    std::vector<uint8_t> r(49, 0);
    r[0] = 0x30; // full standard input report
    r[1] = 0x01;
    // Neutral 12-bit stick center (0x800, 0x800) packed into bytes 6..8 and 9..11.
    r[6] = 0x00;
    r[7] = 0x08;
    r[8] = 0x80;
    r[9] = 0x00;
    r[10] = 0x08;
    r[11] = 0x80;
    return r;
}

std::vector<uint8_t> makeSwitchUsbReply(const uint8_t replyCode) {
    std::vector<uint8_t> r(64, 0);
    r[0] = 0x81;
    r[1] = replyCode;
    return r;
}

std::vector<uint8_t> makeSwitchSubcommandReply() {
    std::vector<uint8_t> r(49, 0);
    r[0] = 0x21;
    return r;
}

} // namespace

TEST(UsbReportPipeline, Enforces125HzImuCapAndComputesDeltaUs) {
    UsbDevice device;
    UsbReportPipeline pipeline;
    pipeline.deviceId = -1001;
    pipeline.entry = &device;

    RecordedCallbacks rec;
    const ReportPipelineCallbacks cb = makeCallbacks(rec);

    gamepad::DeviceState st{};
    st.motionValid = true;
    st.gyroX = 100;
    st.accelZ = 8192;

    // First sample passes with deltaUs == 0.
    rec.nowNs = 100'000'000LL;
    pipeline.publishDecodedReport(st, cb);
    EXPECT_EQ(rec.applyFrameCount, 1);
    EXPECT_EQ(rec.motionCount, 1);
    EXPECT_EQ(rec.lastMotionDeltaUs, 0U);
    EXPECT_EQ(device.stats.motionCount.load(), 1U);

    // 4 ms later (< 8 ms): input report still publishes, IMU sample is throttled!
    rec.nowNs = 104'000'000LL;
    pipeline.publishDecodedReport(st, cb);
    EXPECT_EQ(rec.applyFrameCount, 2);
    EXPECT_EQ(rec.motionCount, 1);
    EXPECT_EQ(device.stats.motionCount.load(), 1U);

    // 7.999 ms later (< 8 ms): still throttled.
    rec.nowNs = 107'999'999LL;
    pipeline.publishDecodedReport(st, cb);
    EXPECT_EQ(rec.motionCount, 1);

    // Exactly 8.000 ms later (125 Hz boundary): passes with deltaUs == 8000.
    rec.nowNs = 108'000'000LL;
    pipeline.publishDecodedReport(st, cb);
    EXPECT_EQ(rec.motionCount, 2);
    EXPECT_EQ(rec.lastMotionDeltaUs, 8000U);
    EXPECT_EQ(device.stats.motionCount.load(), 2U);
}

TEST(UsbReportPipeline, ForwardsMicMuteOnlyOnEdgesAndAllowsTouchScrollEvents) {
    UsbDevice device;
    UsbReportPipeline pipeline;
    pipeline.deviceId = -1002;
    pipeline.entry = &device;

    RecordedCallbacks rec;
    const ReportPipelineCallbacks cb = makeCallbacks(rec);

    gamepad::DeviceState st{};
    st.batteryValid = true;
    st.batteryLevel = 80;
    st.batteryStatus = usbparsers::PAD_BATTERY_STATUS_DISCHARGING;
    st.touchValid = true;
    st.touch0Active = false;

    // Initial unmuted state produces no edge.
    pipeline.publishDecodedReport(st, cb);
    EXPECT_TRUE(rec.micMuteEdges.empty());
    EXPECT_EQ(device.stats.lastBattery.load(),
              static_cast<int32_t>((80U << 8U) | usbparsers::PAD_BATTERY_STATUS_DISCHARGING));

    // Press flips latch to muted -> emits true once.
    pipeline.stickRange.micMuted = true;
    pipeline.publishDecodedReport(st, cb);
    pipeline.publishDecodedReport(st, cb);
    ASSERT_EQ(rec.micMuteEdges.size(), 1U);
    EXPECT_TRUE(rec.micMuteEdges[0]);

    // Scroll event passes touch gate even with unchanged idle fingers.
    const int touchesBefore = rec.touchCount;
    st.touchScrollV = 120;
    rec.nowNs += 50'000'000LL;
    pipeline.publishDecodedReport(st, cb);
    EXPECT_EQ(rec.touchCount, touchesBefore + 1);
    EXPECT_EQ(rec.lastScrollV, 120);
}

TEST(UsbReportPipeline, WarmSwitchProSkipsHighSpeedUsbCommandsAndDecodes) {
    SwitchFakeTransport transport;
    // Pad already streams 0x30 reports immediately upon claim.
    for (int i = 0; i < 20; ++i) transport.inQueue.push_back(makeSwitchFullReport());

    usbparsers::WriteVerdict verdict;
    const usbparsers::ProbeOutcome outcome =
        dish_usb::startSwitchPad(transport, 0x81, 64, 0x01, usbparsers::Parser::SWITCH_PRO_USB,
                                 verdict, &readSwitchClock, &transport);
    EXPECT_EQ(outcome, usbparsers::ProbeOutcome::DECODED);
    // Warm pad MUST NOT receive any 0x80 USB command (especially 0x80 0x03 high-speed)!
    for (const auto& pkt : transport.sentPackets) {
        ASSERT_FALSE(pkt.empty());
        EXPECT_NE(pkt[0], 0x80U) << "warm Switch Pro must not receive 0x80 USB handshake commands";
    }
}

TEST(UsbReportPipeline, ColdSwitchProWalksFullHandshakeStateMachine) {
    SwitchFakeTransport transport;
    transport.stepPerReadMs = 100;
    transport.onOut = [](SwitchFakeTransport& t, const uint8_t* data, const size_t len) {
        if (len < 2) return;
        if (data[0] == 0x80) {
            if (data[1] == 0x02) t.inQueue.push_back(makeSwitchUsbReply(0x02));
            if (data[1] == 0x03) t.inQueue.push_back(makeSwitchUsbReply(0x03));
            if (data[1] == 0x04) t.inQueue.push_back(makeSwitchUsbReply(0x04));
        } else if (data[0] == 0x01) {
            t.inQueue.push_back(makeSwitchSubcommandReply());
            // Once ENABLE_IMU (subcommand 0x40 at offset 10) goes out, full 0x30 reports begin.
            if (len >= 11 && data[10] == 0x40) {
                t.inQueue.push_back(makeSwitchFullReport());
                t.inQueue.push_back(makeSwitchFullReport());
            }
        }
    };

    usbparsers::WriteVerdict verdict;
    const usbparsers::ProbeOutcome outcome =
        dish_usb::startSwitchPad(transport, 0x81, 64, 0x01, usbparsers::Parser::SWITCH_PRO_USB,
                                 verdict, &readSwitchClock, &transport);
    EXPECT_EQ(outcome, usbparsers::ProbeOutcome::DECODED);

    bool sawHandshake = false;
    bool sawHighSpeed = false;
    bool sawDisableTimeout = false;
    bool sawEnableImu = false;
    for (const auto& pkt : transport.sentPackets) {
        if (pkt.size() >= 2 && pkt[0] == 0x80 && pkt[1] == 0x02) sawHandshake = true;
        if (pkt.size() >= 2 && pkt[0] == 0x80 && pkt[1] == 0x03) sawHighSpeed = true;
        if (pkt.size() >= 2 && pkt[0] == 0x80 && pkt[1] == 0x04) sawDisableTimeout = true;
        if (pkt.size() >= 11 && pkt[0] == 0x01 && pkt[10] == 0x40) sawEnableImu = true;
    }
    EXPECT_TRUE(sawHandshake);
    EXPECT_TRUE(sawHighSpeed);
    EXPECT_TRUE(sawDisableTimeout);
    EXPECT_TRUE(sawEnableImu);
}

TEST(UsbReportPipeline, SilentSwitchPadReturnsSilentWhenBudgetExpires) {
    SwitchFakeTransport transport;
    transport.stepPerReadMs = 250;
    usbparsers::WriteVerdict verdict;
    const usbparsers::ProbeOutcome outcome =
        dish_usb::startSwitchPad(transport, 0x81, 64, 0x01, usbparsers::Parser::SWITCH_PRO_USB,
                                 verdict, &readSwitchClock, &transport);
    EXPECT_EQ(outcome, usbparsers::ProbeOutcome::SILENT);
}

TEST(UsbReportPipeline, ProbeEndpointDistinguishesDecodedUndecodedAndSilent) {
    SwitchFakeTransport silent;
    EXPECT_EQ(dish_usb::probeEndpoint(silent, 0x81, 64, usbparsers::Parser::XINPUT_360),
              usbparsers::ProbeOutcome::SILENT);

    SwitchFakeTransport undecoded;
    undecoded.inQueue.push_back({0x99, 0x88, 0x77});
    EXPECT_EQ(dish_usb::probeEndpoint(undecoded, 0x81, 64, usbparsers::Parser::XINPUT_360),
              usbparsers::ProbeOutcome::UNDECODED);

    SwitchFakeTransport decoded;
    std::vector<uint8_t> x360(20, 0);
    x360[0] = 0x00;
    x360[1] = 0x14;
    decoded.inQueue.push_back(x360);
    EXPECT_EQ(dish_usb::probeEndpoint(decoded, 0x81, 64, usbparsers::Parser::XINPUT_360),
              usbparsers::ProbeOutcome::DECODED);
}

TEST(UsbReportPipeline, BleOutputSchedulerDrivesLizardRefreshAndRumbleCadence) {
    struct BleLog {
        int64_t nowMs = 1000;
        bool acceptWrites = true;
        std::vector<uint8_t> targets;
        std::vector<std::vector<uint8_t>> payloads;
    } log;

    BleOutputAdapter ble;
    ble.padId = -1010;
    ble.parser = usbparsers::Parser::STEAM_TRITON;
    ble.feedback.settingsSentMs = 1000;
    ble.clockCtx = &log;
    ble.clockMs = [](void* ctx) { return static_cast<BleLog*>(ctx)->nowMs; };
    ble.writeBleCtx = &log;
    ble.writeBle = [](void* ctx, int32_t, const uint8_t target, const uint8_t* bytes,
                      const size_t len) {
        auto* l = static_cast<BleLog*>(ctx);
        l->targets.push_back(target);
        l->payloads.emplace_back(bytes, bytes + len);
        return l->acceptWrites;
    };

    // At +1000 ms, settings refresh (3000 ms cadence) is not due yet.
    const uint32_t wait1 = ble.refresh(2000);
    EXPECT_EQ(wait1, 2000U);
    EXPECT_TRUE(log.payloads.empty());

    // Start rumble at t=2000 ms -> writes immediately and schedules 40 ms rumble refresh.
    log.nowMs = 2000;
    ble.rumble(0x8000, 0x4000);
    ASSERT_EQ(log.payloads.size(), 1U);
    const uint32_t waitRumble = ble.refresh(2010);
    EXPECT_LE(waitRumble, 30U);

    // At t=2040 ms -> rumble refresh fires.
    static_cast<void>(ble.refresh(2040));
    EXPECT_EQ(log.payloads.size(), 2U);

    // Stop rumble at t=2050 ms -> writes stop packet; next refresh returns to 3 s lizard cadence.
    log.nowMs = 2050;
    ble.rumble(0, 0);
    EXPECT_EQ(log.payloads.size(), 3U);

    // At t=4000 ms (3000 ms since settingsSentMs=1000) -> lizard-off settings refresh fires.
    static_cast<void>(ble.refresh(4000));
    EXPECT_EQ(log.payloads.size(), 4U);
    EXPECT_EQ(log.targets.back(), usbparsers::BLE_FEATURE_TARGET);

    // Refused writes still stamp settingsSentMs so the worker does not busy-spin.
    log.acceptWrites = false;
    const uint32_t waitAfterRefusal = ble.refresh(7000);
    EXPECT_EQ(log.payloads.size(), 5U);
    EXPECT_EQ(waitAfterRefusal, 3000U);
}

TEST(UsbReportPipeline, FormatsDeviceInfoAndCapturedReportsJsonSafely) {
    DeviceInfoSummary info;
    info.modelName = "DualSense \"Edge\" \\ Test";
    info.parserName = "DualSense protocol";
    info.init = usbparsers::InitKind::STEAM_TRITON_QUIET;
    info.epInMaxPacket = 64;
    info.epOut = 0x03;
    info.lastUrbStatus = -71;
    info.firmware.valid = true;
    info.firmware.featureVersion = 0x0221;

    const std::string json = dish_usb::formatDeviceInfoJson(info);
    EXPECT_EQ(json, R"({"model":"DualSense \"Edge\" \\ Test","parser":"DualSense protocol",)"
                    R"("init":"Steam (2026) quiet mode","reportBytes":64,"endpointOut":true,)"
                    R"("lastUrbStatus":-71,"firmware":"2.21"})");

    CapturedReport reports[2]{};
    reports[0].atMs = 1000;
    reports[0].len = 3;
    reports[0].bytes[0] = 0x01;
    reports[0].bytes[1] = 0xAB;
    reports[0].bytes[2] = 0x0F;
    reports[1].atMs = 1025;
    reports[1].len = 2;
    reports[1].bytes[0] = 0xFF;
    reports[1].bytes[1] = 0x00;

    EXPECT_EQ(dish_usb::formatCapturedReportsJson(reports, 2, 1050),
              R"([{"ageMs":50,"hex":"01ab0f"},{"ageMs":25,"hex":"ff00"}])");
    EXPECT_EQ(dish_usb::formatCapturedReportsJson(reports, 0, 1050), "[]");
}

TEST(UsbReportPipeline, ReceiverSlotTracksWirelessDisconnectAndReconnect) {
    UsbDevice device;
    UsbReportPipeline pipeline;
    pipeline.deviceId = -1020;
    pipeline.parser = usbparsers::Parser::STEAM_CONTROLLER;
    pipeline.receiverSlot = true;
    pipeline.linked = true;
    pipeline.entry = &device;

    device.stats.lastBattery.store(0x5001);
    pipeline.stickRange.steamStickX = 12345;
    pipeline.stickRange.steamStickY = -12345;

    RecordedCallbacks rec;
    const ReportPipelineCallbacks cb = makeCallbacks(rec);
    gamepad::DeviceState scratch{};

    // Steam wireless disconnect event packet (0x01, 0x00, 0x03, 0x01, 0x01).
    uint8_t disconnectPkt[64] = {};
    disconnectPkt[0] = 0x01;
    disconnectPkt[1] = 0x00;
    disconnectPkt[2] = 0x03;
    disconnectPkt[3] = 0x01;
    disconnectPkt[4] = 0x01;

    pipeline.publishReport(disconnectPkt, sizeof(disconnectPkt), scratch, cb);
    EXPECT_FALSE(pipeline.linked);
    EXPECT_FALSE(device.stats.linked.load());
    EXPECT_EQ(device.stats.lastBattery.load(), -1);
    EXPECT_EQ(pipeline.stickRange.steamStickX, 0);
    EXPECT_EQ(pipeline.stickRange.steamStickY, 0);
    EXPECT_EQ(rec.applyReportCount, 1);
    EXPECT_EQ(device.stats.urbCount.load(), 1U);

    // Steam wireless connect event packet (0x01, 0x00, 0x03, 0x01, 0x02).
    disconnectPkt[4] = 0x02;
    pipeline.publishReport(disconnectPkt, sizeof(disconnectPkt), scratch, cb);
    EXPECT_TRUE(pipeline.linked);
    EXPECT_TRUE(device.stats.linked.load());
    EXPECT_EQ(rec.applyReportCount, 2);
}

TEST(UsbReportPipeline, UsbOutputAdapterRoutesRumbleAndTracksVerdictsAndRefresh) {
    SwitchFakeTransport transport;
    dish_usb::Mailbox<usbparsers::WriteVerdict> verdicts;
    int64_t nowMs = 500;

    UsbOutputAdapter out;
    out.transport = &transport;
    out.interfaceNumber = 1;
    out.epOut = 0x02;
    out.parser = usbparsers::Parser::XBOX_ONE_GIP;
    out.init = usbparsers::InitKind::XBOX_ONE_POWERON;
    out.verdicts = &verdicts;
    out.clockCtx = &nowMs;
    out.clockMs = [](void* ctx) { return *static_cast<int64_t*>(ctx); };

    out.rumble(0x4000, 0x2000);
    out.triggerRumble(0x1000, 0x3000);
    EXPECT_EQ(transport.sentPackets.size(), 2U);
    EXPECT_EQ(verdicts.read().ok, true);
    EXPECT_EQ(verdicts.read().endpoint, 0x02U);
    EXPECT_EQ(verdicts.read().atMs, 500);

    out.left();
    EXPECT_TRUE(out.feedback.controllerAway);
    EXPECT_EQ(out.feedback.strong, 0U);
    EXPECT_EQ(out.feedback.weak, 0U);

    nowMs = 900;
    out.reconnected();
    EXPECT_FALSE(out.feedback.controllerAway);
    EXPECT_EQ(out.feedback.settingsSentMs, 900);
    EXPECT_GT(transport.sentPackets.size(), 2U);
}

TEST(UsbReportPipeline, QueuesGipAckForXboxOneModeButtonReport) {
    UsbDevice device;
    UsbReportPipeline pipeline;
    pipeline.deviceId = -1030;
    pipeline.parser = usbparsers::Parser::XBOX_ONE_GIP;
    pipeline.entry = &device;

    struct RecordingOut final : public dish_usb::OutputDevice {
        void rumble(uint16_t, uint16_t) override {}
        void triggerRumble(uint16_t, uint16_t) override {}
        void lightbar(uint8_t, uint8_t, uint8_t) override {}
        void playerLeds(uint8_t) override {}
        void triggerEffects(const uint8_t*, const uint8_t*) override {}
        void micLed(uint8_t) override {}
        void ack(const uint8_t* bytes, const size_t len) override {
            acks.emplace_back(bytes, bytes + len);
            ackCount.fetch_add(1, std::memory_order_release);
        }
        void reconnected() override {}
        void left() override {}
        uint32_t refresh(int64_t) override { return usbparsers::NO_REFRESH; }
        std::vector<std::vector<uint8_t>> acks;
        std::atomic<int> ackCount{0};
    } recOut;

    device.output.start(-1030, recOut);
    // GIP guide button report (cmd 0x07, flags 0x30 asking for ack, seq 0x05, len 2).
    const uint8_t gipModeReport[] = {0x07, 0x30, 0x05, 0x02, 0x01, 0x5B};
    RecordedCallbacks rec;
    gamepad::DeviceState scratch{};
    pipeline.publishReport(gipModeReport, sizeof(gipModeReport), scratch, makeCallbacks(rec));
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(1);
    while (recOut.ackCount.load(std::memory_order_acquire) == 0 &&
           std::chrono::steady_clock::now() < deadline) {
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    device.output.stop();

    ASSERT_EQ(recOut.acks.size(), 1U);
    EXPECT_EQ(recOut.acks[0].size(), usbparsers::kGipAckBytes);
    EXPECT_EQ(recOut.acks[0][2], 0x05U);
    EXPECT_EQ(recOut.acks[0][5], 0x07U);
}

TEST(UsbReportPipeline, NonGipParserDoesNotQueueAck) {
    UsbDevice device;
    UsbReportPipeline pipeline;
    pipeline.deviceId = -1032;
    pipeline.parser = usbparsers::Parser::XINPUT_360;
    pipeline.entry = &device;

    const uint8_t gipModeReport[] = {0x07, 0x30, 0x05, 0x02, 0x01, 0x5B};
    RecordedCallbacks rec;
    gamepad::DeviceState scratch{};
    pipeline.publishReport(gipModeReport, sizeof(gipModeReport), scratch, makeCallbacks(rec));
    EXPECT_EQ(device.stats.urbCount.load(), 1U);
}

TEST(UsbReportPipeline, PublishBleNotificationDropsOversizedAndFramesValidPayload) {
    UsbDevice device;
    UsbReportPipeline pipeline;
    pipeline.deviceId = -1033;
    pipeline.parser = usbparsers::Parser::STEAM_CONTROLLER_BLE;
    pipeline.entry = &device;

    RecordedCallbacks rec;
    gamepad::DeviceState scratch{};
    std::vector<uint8_t> tooBig(usbparsers::BLE_REPORT_MAX_BYTES + 10, 0x01);
    pipeline.publishBleNotification(0x03, tooBig.data(), tooBig.size(), scratch,
                                    makeCallbacks(rec));
    EXPECT_EQ(device.stats.urbCount.load(), 0U);

    // Valid-sized BLE notification enters publishReport and bumps urbCount.
    const uint8_t segment[19] = {0xC0, 0x04, 0x00};
    pipeline.publishBleNotification(0x03, segment, sizeof(segment), scratch, makeCallbacks(rec));
    EXPECT_EQ(device.stats.urbCount.load(), 1U);
}

TEST(UsbReportPipeline, ReceiverSlotAutoArrivesOnFirstDecodedInputWhenConnectWasMissed) {
    UsbDevice device;
    UsbReportPipeline pipeline;
    pipeline.deviceId = -1034;
    pipeline.parser = usbparsers::Parser::XINPUT_360;
    pipeline.receiverSlot = true;
    pipeline.linked = false;
    pipeline.entry = &device;
    device.stats.linked.store(false);

    uint8_t x360[20] = {};
    x360[0] = 0x00;
    x360[1] = 0x14;
    RecordedCallbacks rec;
    gamepad::DeviceState scratch{};
    pipeline.publishReport(x360, sizeof(x360), scratch, makeCallbacks(rec));
    EXPECT_TRUE(pipeline.linked);
    EXPECT_TRUE(device.stats.linked.load());
    EXPECT_EQ(rec.applyFrameCount, 1);
}

TEST(UsbReportPipeline, UsbOutputAdapterNoOpsSafelyWithNullTransport) {
    UsbOutputAdapter out;
    out.transport = nullptr;
    out.parser = usbparsers::Parser::DUALSENSE;
    out.rumble(100, 200);
    out.triggerRumble(100, 200);
    out.lightbar(1, 2, 3);
    out.playerLeds(0x0F);
    const uint8_t block[usbparsers::TRIGGER_EFFECT_BLOCK_LEN] = {};
    out.triggerEffects(block, block);
    out.micLed(1);
    out.ack(block, 4);
    out.reconnected();
    EXPECT_EQ(out.refresh(1000), usbparsers::NO_REFRESH);
}

TEST(UsbReportPipeline, BleOutputAdapterNoOpsWhenCallbackUnset) {
    BleOutputAdapter ble;
    ble.padId = -1035;
    ble.parser = usbparsers::Parser::STEAM_TRITON;
    ble.feedback.settingsSentMs = 0;
    ble.rumble(0x4000, 0x2000);
    EXPECT_GT(ble.refresh(5000), 0U);
}

TEST(UsbReportPipeline, DeviceInfoJsonStripsControlCharacters) {
    DeviceInfoSummary info;
    info.modelName = std::string("Pad\x01\x1FName");
    info.parserName = "Generic HID gamepad";
    info.init = usbparsers::InitKind::NONE;
    info.epInMaxPacket = 32;
    info.epOut = 0;
    info.lastUrbStatus = 0;
    EXPECT_NE(dish_usb::formatDeviceInfoJson(info).find("\"model\":\"PadName\""),
              std::string::npos);
}

TEST(UsbReportPipeline, BatteryOnlyReportUpdatesChargeWithoutPublishingNeutralInput) {
    UsbDevice device;
    UsbReportPipeline pipeline;
    pipeline.deviceId = -1031;
    pipeline.parser = usbparsers::Parser::STEAM_TRITON;
    pipeline.entry = &device;

    // Triton battery-only report (id 0x08, 64 bytes, percent at byte 13, charging flag at byte 12).
    uint8_t battReport[64] = {};
    battReport[0] = 0x08;
    battReport[12] = 0x00;
    battReport[13] = 75;

    RecordedCallbacks rec;
    gamepad::DeviceState scratch{};
    pipeline.publishReport(battReport, sizeof(battReport), scratch, makeCallbacks(rec));
    EXPECT_EQ(rec.applyFrameCount, 0);
    EXPECT_EQ(rec.applyReportCount, 0);
    EXPECT_EQ(device.stats.urbCount.load(), 1U);
}

TEST(UsbReportPipeline, FormatsAllInitKindNamesAndOmitsInvalidFirmware) {
    DeviceInfoSummary info;
    info.modelName = "Plain Pad";
    info.parserName = "Xbox One protocol";
    info.init = usbparsers::InitKind::XBOX_ONE_POWERON;
    info.epInMaxPacket = 64;
    info.epOut = 0;
    info.lastUrbStatus = 0;
    info.firmware.valid = false;
    EXPECT_EQ(dish_usb::formatDeviceInfoJson(info),
              R"({"model":"Plain Pad","parser":"Xbox One protocol","init":"Xbox One power-on",)"
              R"("reportBytes":64,"endpointOut":false,"lastUrbStatus":0})");

    info.init = usbparsers::InitKind::XBOX_ONE_S;
    EXPECT_NE(dish_usb::formatDeviceInfoJson(info).find("Xbox One S set-mode"), std::string::npos);
    info.init = usbparsers::InitKind::SWITCH_PRO_HANDSHAKE;
    EXPECT_NE(dish_usb::formatDeviceInfoJson(info).find("Switch Pro handshake"), std::string::npos);
    info.init = usbparsers::InitKind::STEAM_QUIET;
    EXPECT_NE(dish_usb::formatDeviceInfoJson(info).find("Steam quiet mode"), std::string::npos);
    info.init = usbparsers::InitKind::NONE;
    EXPECT_NE(dish_usb::formatDeviceInfoJson(info).find("\"init\":\"\""), std::string::npos);
}
