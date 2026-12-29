// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "usb_parser_io.h"

#include <gtest/gtest.h>

#include <cerrno>
#include <cstdint>
#include <cstring>
#include <deque>
#include <vector>

#include "usb_transport.h"

namespace {

using dish_usb::ControlTransfer;
using dish_usb::PollOutcome;
using dish_usb::ReapedUrb;
using dish_usb::TransferResult;
using dish_usb::UsbTransport;

struct RecordedControl {
    uint8_t requestType = 0;
    uint8_t request = 0;
    uint16_t value = 0;
    uint16_t index = 0;
    std::vector<uint8_t> data;
};

struct RecordedBulkOut {
    uint8_t epOut = 0;
    std::vector<uint8_t> data;
    unsigned timeoutMs = 0;
};

class FakeUsbTransport final : public UsbTransport {
  public:
    bool claimInterface(int) override { return true; }
    void releaseAndReattach(int) override {}
    void close() override {}

    TransferResult controlTransfer(const ControlTransfer& xfer) override {
        std::vector<uint8_t> payload;
        if (xfer.data != nullptr && xfer.length > 0) {
            payload.assign(xfer.data, xfer.data + xfer.length);
        }
        controls.push_back(
            RecordedControl{xfer.requestType, xfer.request, xfer.value, xfer.index, payload});
        if (!controlReplies.empty()) {
            auto reply = controlReplies.front();
            controlReplies.pop_front();
            if (reply.err != 0) return {-1, reply.err};
            if (!reply.inBytes.empty() && xfer.data != nullptr) {
                const size_t n = std::min<size_t>(reply.inBytes.size(), xfer.length);
                std::memcpy(xfer.data, reply.inBytes.data(), n);
                return {static_cast<int32_t>(n), 0};
            }
            return {static_cast<int32_t>(xfer.length), 0};
        }
        return {static_cast<int32_t>(xfer.length), 0};
    }

    TransferResult bulkOut(const uint8_t epOut, const uint8_t* const data, const size_t len,
                           const unsigned timeoutMs) override {
        bulkOuts.push_back(
            RecordedBulkOut{epOut, std::vector<uint8_t>(data, data + len), timeoutMs});
        if (!bulkOutResults.empty()) {
            const TransferResult res = bulkOutResults.front();
            bulkOutResults.pop_front();
            return res;
        }
        return {static_cast<int32_t>(len), 0};
    }

    TransferResult bulkIn(uint8_t, uint8_t*, size_t, unsigned) override { return {-1, EAGAIN}; }

    void sleepUs(const unsigned micros) override {
        ++sleepCalls;
        totalSleepUs += micros;
    }

    int startReadRing(uint8_t, uint16_t) override { return 0; }
    PollOutcome waitForRead(int, const std::atomic<bool>&) override { return PollOutcome::Stop; }
    ReapedUrb reapRead() override { return {}; }
    bool resubmitRead(int) override { return false; }
    void discardAndDrainReads() override {}

    struct ControlReply {
        int32_t err = 0;
        std::vector<uint8_t> inBytes;
    };

    std::deque<ControlReply> controlReplies;
    std::deque<TransferResult> bulkOutResults;
    std::vector<RecordedControl> controls;
    std::vector<RecordedBulkOut> bulkOuts;
    int sleepCalls = 0;
    uint64_t totalSleepUs = 0;
};

} // namespace

TEST(UsbParserIo, SteamQuietInitRetriesTransientEpipeAndSucceeds) {
    FakeUsbTransport transport;
    // First feature report hits two EPIPE stalls, then succeeds; remaining packets succeed.
    transport.controlReplies.push_back({EPIPE, {}});
    transport.controlReplies.push_back({EPIPE, {}});

    usbparsers::WriteVerdict verdict;
    ASSERT_TRUE(
        usbparsers::runInit(transport, 2, 0, usbparsers::InitKind::STEAM_QUIET, 1234, verdict));
    EXPECT_TRUE(verdict.recorded);
    EXPECT_TRUE(verdict.ok);
    EXPECT_EQ(verdict.route, usbparsers::OutputRoute::CONTROL_SET_REPORT);
    EXPECT_EQ(verdict.atMs, 1234);
    EXPECT_EQ(transport.sleepCalls, 2);
    EXPECT_GT(transport.controls.size(), 2U);
    EXPECT_EQ(transport.controls[0].request, usbparsers::USB_REQUEST_SET_REPORT);
    EXPECT_EQ(transport.controls[0].index, 2U);
}

TEST(UsbParserIo, XboxGipInitFailsIfPowerOnPacketFailsAndSleepsBetweenPackets) {
    FakeUsbTransport failTransport;
    failTransport.bulkOutResults.push_back({-1, EIO});
    usbparsers::WriteVerdict verdict;
    EXPECT_FALSE(usbparsers::runInit(failTransport, 0, 0x02, usbparsers::InitKind::XBOX_ONE_POWERON,
                                     500, verdict));
    EXPECT_TRUE(verdict.recorded);
    EXPECT_FALSE(verdict.ok);
    EXPECT_EQ(verdict.err, EIO);
    EXPECT_EQ(failTransport.bulkOuts.size(), 1U);

    FakeUsbTransport okTransport;
    ASSERT_TRUE(
        usbparsers::runInit(okTransport, 0, 0x02, usbparsers::InitKind::XBOX_ONE_S, 600, verdict));
    EXPECT_TRUE(verdict.ok);
    EXPECT_GE(okTransport.bulkOuts.size(), 2U);
    EXPECT_EQ(okTransport.sleepCalls, static_cast<int>(okTransport.bulkOuts.size()));
}

TEST(UsbParserIo, SwitchInitRefusesMissingOutEndpoint) {
    FakeUsbTransport transport;
    usbparsers::WriteVerdict verdict;
    EXPECT_FALSE(usbparsers::runInit(transport, 0, 0, usbparsers::InitKind::SWITCH_PRO_HANDSHAKE,
                                     700, verdict));
    EXPECT_TRUE(verdict.recorded);
    EXPECT_EQ(verdict.route, usbparsers::OutputRoute::NONE);
    EXPECT_FALSE(verdict.ok);

    ASSERT_TRUE(usbparsers::runInit(transport, 0, 0x01, usbparsers::InitKind::SWITCH_PRO_HANDSHAKE,
                                    700, verdict));
}

TEST(UsbParserIo, TritonRumbleUsesControlSetReportWhenNoInterruptOutEndpoint) {
    FakeUsbTransport transport;
    usbparsers::FeedbackState st;
    st.strong = 0x8000;
    st.weak = 0x4000;

    const usbparsers::WriteVerdict v =
        usbparsers::runMergedRumble(transport, 3, 0, usbparsers::Parser::STEAM_TRITON, st, 0, 900);
    EXPECT_TRUE(v.recorded);
    EXPECT_TRUE(v.ok);
    EXPECT_EQ(v.route, usbparsers::OutputRoute::CONTROL_SET_REPORT);
    ASSERT_EQ(transport.controls.size(), 1U);
    EXPECT_EQ(transport.controls[0].request, usbparsers::USB_REQUEST_SET_REPORT);
    EXPECT_EQ(transport.controls[0].index, 3U);
}

TEST(UsbParserIo, DualSenseFeedbackPreservesStateAndRefusesMissingOutWithoutMutatingState) {
    FakeUsbTransport transport;
    usbparsers::FeedbackState st;

    // Without epOut, lightbar must refuse WITHOUT setting ds5LightbarSetupSent.
    const usbparsers::WriteVerdict refused = usbparsers::runLightbar(
        transport, 0, usbparsers::Parser::DUALSENSE, st, 0xFF, 0x00, 0x80, 100);
    EXPECT_TRUE(refused.recorded);
    EXPECT_FALSE(refused.ok);
    EXPECT_EQ(refused.route, usbparsers::OutputRoute::NONE);
    EXPECT_FALSE(st.ds5LightbarSetupSent);
    EXPECT_TRUE(transport.bulkOuts.empty());

    // With epOut, mic LED + lightbar + player LEDs + trigger effects all succeed over
    // INTERRUPT_OUT.
    const usbparsers::WriteVerdict mic = usbparsers::runMicMuteLed(
        transport, 0x03, usbparsers::Parser::DUALSENSE, st, usbparsers::MIC_MUTE_LED_ON, 110);
    EXPECT_TRUE(mic.ok);
    EXPECT_TRUE(st.ds5MicMuteLedSet);
    EXPECT_EQ(st.ds5MicMuteLed, usbparsers::MIC_MUTE_LED_ON);

    const usbparsers::WriteVerdict lb = usbparsers::runLightbar(
        transport, 0x03, usbparsers::Parser::DUALSENSE, st, 0x10, 0x20, 0x30, 120);
    EXPECT_TRUE(lb.ok);
    EXPECT_TRUE(st.ds5LightbarSetupSent);

    const usbparsers::WriteVerdict leds =
        usbparsers::runPlayerLeds(transport, 0x03, usbparsers::Parser::DUALSENSE, st, 0x05, 1, 130);
    EXPECT_TRUE(leds.ok);

    const uint8_t left[usbparsers::TRIGGER_EFFECT_BLOCK_LEN] = {0x02, 1, 2, 3};
    const uint8_t right[usbparsers::TRIGGER_EFFECT_BLOCK_LEN] = {0x02, 4, 5, 6};
    const usbparsers::WriteVerdict trig = usbparsers::runTriggerEffects(
        transport, 0x03, usbparsers::Parser::DUALSENSE, st, left, right, 140);
    EXPECT_TRUE(trig.ok);
    EXPECT_EQ(transport.bulkOuts.size(), 4U);
}

TEST(UsbParserIo, ReadsDualSenseFirmwareInfoOverFeatureControlTransfer) {
    FakeUsbTransport transport;
    std::vector<uint8_t> fwReport(usbparsers::DS5_FIRMWARE_INFO_REPORT_BYTES, 0);
    fwReport[0] = usbparsers::DS5_FIRMWARE_INFO_REPORT_ID;
    fwReport[44] = 0x21;
    fwReport[45] = 0x02; // feature version 0x0221 (2.21)
    transport.controlReplies.push_back({0, fwReport});

    usbparsers::Ds5FirmwareInfo info;
    ASSERT_TRUE(usbparsers::fetchDs5FirmwareInfo(transport, 3, info));
    EXPECT_TRUE(info.valid);
    EXPECT_EQ(info.featureVersion, 0x0221U);
    ASSERT_EQ(transport.controls.size(), 1U);
    EXPECT_EQ(transport.controls[0].request, usbparsers::USB_REQUEST_GET_REPORT);
}

TEST(UsbParserIo, TeardownAndReceiverStateAndSettingsRefreshDispatchByFamily) {
    FakeUsbTransport transport;

    // Non-Steam teardown does nothing; Steam 2015 teardown sends restore feature reports.
    usbparsers::runTeardown(transport, 1, usbparsers::Parser::DUALSENSE);
    EXPECT_TRUE(transport.controls.empty());
    usbparsers::runTeardown(transport, 1, usbparsers::Parser::STEAM_CONTROLLER);
    EXPECT_FALSE(transport.controls.empty());

    // Receiver state request only applies to Steam 2015 receiver.
    transport.controls.clear();
    EXPECT_FALSE(usbparsers::runReceiverStateRequest(transport, 1, usbparsers::Parser::DUALSENSE));
    EXPECT_TRUE(
        usbparsers::runReceiverStateRequest(transport, 1, usbparsers::Parser::STEAM_CONTROLLER));
    EXPECT_EQ(transport.controls.size(), 1U);

    // Settings refresh only applies to Steam Triton (2026), with single-attempt transfer.
    transport.controls.clear();
    EXPECT_FALSE(usbparsers::runSettingsRefresh(transport, 2, usbparsers::Parser::DUALSENSE));
    EXPECT_TRUE(usbparsers::runSettingsRefresh(transport, 2, usbparsers::Parser::STEAM_TRITON));
    EXPECT_EQ(transport.controls.size(), 1U);

    transport.controls.clear();
    transport.controlReplies.push_back({EPIPE, {}});
    EXPECT_FALSE(usbparsers::runSettingsRefresh(transport, 2, usbparsers::Parser::STEAM_TRITON));
    EXPECT_EQ(transport.controls.size(), 1U);
}

TEST(UsbParserIo, FetchPsCalibrationAndHidLayoutRejectShortOrFailedTransfers) {
    FakeUsbTransport transport;
    usbparsers::PsImuCalib calib;
    transport.controlReplies.push_back({EIO, {}});
    EXPECT_FALSE(usbparsers::fetchPsCalibration(transport, 3, 0x05, calib));
    EXPECT_FALSE(calib.valid);

    transport.controlReplies.push_back({0, std::vector<uint8_t>(10, 0)});
    EXPECT_FALSE(usbparsers::fetchPsCalibration(transport, 3, 0x05, calib));

    usbhid::HidLayout layout;
    EXPECT_FALSE(usbparsers::fetchHidLayout(transport, -1, layout));
    transport.controlReplies.push_back({EIO, {}});
    EXPECT_FALSE(usbparsers::fetchHidLayout(transport, 0, layout));
}

TEST(UsbParserIo, WriteOutReportRejectsEmptyOrShortBulkTransfer) {
    FakeUsbTransport transport;
    const uint8_t pkt[4] = {0x01, 0x02, 0x03, 0x04};
    EXPECT_FALSE(usbparsers::writeOutReport(transport, 0x02, pkt, 0));
    EXPECT_FALSE(usbparsers::writeOutReport(transport, 0, pkt, sizeof(pkt)));

    transport.bulkOutResults.push_back({2, 0}); // short write
    EXPECT_FALSE(usbparsers::writeOutReport(transport, 0x02, pkt, sizeof(pkt)));

    EXPECT_TRUE(usbparsers::writeOutReport(transport, 0x02, pkt, sizeof(pkt)));
}

TEST(UsbParserIo, TritonQuietInitSendsLizardOffAndRawImuSettings) {
    FakeUsbTransport transport;
    usbparsers::WriteVerdict verdict;
    ASSERT_TRUE(usbparsers::runInit(transport, 2, 0, usbparsers::InitKind::STEAM_TRITON_QUIET, 2222,
                                    verdict));
    EXPECT_TRUE(verdict.recorded);
    EXPECT_TRUE(verdict.ok);
    EXPECT_EQ(verdict.route, usbparsers::OutputRoute::CONTROL_SET_REPORT);
    EXPECT_EQ(transport.controls.size(), 2U);
}

TEST(UsbParserIo, RunSwitchStartStepRecordsEndpointAndVerdictOnSuccessAndFailure) {
    FakeUsbTransport transport;
    usbparsers::WriteVerdict verdict;
    ASSERT_TRUE(usbparsers::runSwitchStartStep(
        transport, 0x01, usbparsers::SwitchStartStep::HANDSHAKE, 300, verdict));
    EXPECT_TRUE(verdict.ok);
    EXPECT_EQ(verdict.endpoint, 0x01U);

    transport.bulkOutResults.push_back({-1, ENODEV});
    EXPECT_FALSE(usbparsers::runSwitchStartStep(
        transport, 0x01, usbparsers::SwitchStartStep::ENABLE_IMU, 400, verdict));
    EXPECT_FALSE(verdict.ok);
    EXPECT_EQ(verdict.err, ENODEV);
}

TEST(UsbParserIo, RunInitWithNoneSucceedsWithoutTransfers) {
    FakeUsbTransport transport;
    usbparsers::WriteVerdict verdict;
    EXPECT_TRUE(usbparsers::runInit(transport, 0, 0, usbparsers::InitKind::NONE, 100, verdict));
    EXPECT_FALSE(verdict.recorded);
    EXPECT_TRUE(transport.controls.empty());
    EXPECT_TRUE(transport.bulkOuts.empty());
}
