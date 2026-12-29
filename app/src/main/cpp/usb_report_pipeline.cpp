// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "usb_report_pipeline.h"

#include <vector>

#include "bits.h"
#include "log_port.h"
#include "text_format.h"
#include "usb_parser_io.h"

namespace dish_usb {

namespace {

const char* initKindName(const usbparsers::InitKind init) {
    switch (init) {
    case usbparsers::InitKind::XBOX_ONE_POWERON:
        return "Xbox One power-on";
    case usbparsers::InitKind::XBOX_ONE_S:
        return "Xbox One S set-mode";
    case usbparsers::InitKind::SWITCH_PRO_HANDSHAKE:
        return "Switch Pro handshake";
    case usbparsers::InitKind::STEAM_QUIET:
        return "Steam quiet mode";
    case usbparsers::InitKind::STEAM_TRITON_QUIET:
        return "Steam (2026) quiet mode";
    case usbparsers::InitKind::NONE:
    default:
        return "";
    }
}

void appendJsonString(std::string& out, const std::string& value) {
    out += '"';
    for (const char c : value) {
        if (c == '"' || c == '\\') out += '\\';
        if (static_cast<unsigned char>(c) < 0x20U) continue;
        out += c;
    }
    out += '"';
}

} // namespace

void UsbReportPipeline::markLinked(const bool isLinked) {
    linked = isLinked;
    if (entry != nullptr) entry->stats.linked.store(isLinked, std::memory_order_relaxed);
}

void UsbReportPipeline::publishBattery(const gamepad::DeviceState& scratch) {
    if (!scratch.batteryValid || entry == nullptr) return;
    const uint32_t packed =
        (dish_bits::u32(scratch.batteryLevel) << 8U) | dish_bits::u32(scratch.batteryStatus);
    entry->stats.lastBattery.store(dish_bits::asInt32(packed), std::memory_order_relaxed);
}

void UsbReportPipeline::publishMicMuteEdge(const ReportPipelineCallbacks& cb) {
    const bool changed = stickRange.micMuted != lastMicMuted;
    if (!changed) return;
    lastMicMuted = stickRange.micMuted;
    if (cb.applyPadMicMute != nullptr) cb.applyPadMicMute(cb.ctx, deviceId, lastMicMuted);
}

bool UsbReportPipeline::dueMotion(const gamepad::DeviceState& scratch, const int64_t nowNs,
                                  dish_send::MotionSample& out) {
    const bool isFirstSample = lastMotionNs == 0;
    const bool intervalElapsed = nowNs - lastMotionNs >= MOTION_MIN_INTERVAL_NS;
    if (!isFirstSample && !intervalElapsed) return false;

    const auto deltaUs =
        isFirstSample ? uint32_t{0} : static_cast<uint32_t>((nowNs - lastMotionNs) / 1000);
    lastMotionNs = nowNs;
    if (entry != nullptr) bump(entry->stats.motionCount);
    out = dish_send::MotionSample{{scratch.gyroX, scratch.gyroY, scratch.gyroZ},
                                  {scratch.accelX, scratch.accelY, scratch.accelZ},
                                  deltaUs};
    return true;
}

bool UsbReportPipeline::dueTouch(const gamepad::DeviceState& scratch, const int64_t nowNs) {
    gamepad::TouchpadState cur;
    cur.f0Active = scratch.touch0Active;
    cur.f1Active = scratch.touch1Active;
    cur.clickDown = scratch.touchClick;
    cur.rightDown = scratch.touchRightDown;
    cur.f0Id = scratch.touch0Id;
    cur.f1Id = scratch.touch1Id;
    cur.f0X = scratch.touch0X;
    cur.f0Y = scratch.touch0Y;
    cur.f1X = scratch.touch1X;
    cur.f1Y = scratch.touch1Y;
    const bool stateDue = touchGate.decide(cur, nowNs) != gamepad::TouchpadSend::SKIP;
    return stateDue || scratch.touchScrollV != 0;
}

void UsbReportPipeline::followSlotLink(const usbparsers::WirelessEvent wev,
                                       const bool decodedState) {
    switch (usbparsers::slotLinkStep(linked, wev, decodedState)) {
    case usbparsers::SlotLinkStep::STAYS:
        return;
    case usbparsers::SlotLinkStep::ARRIVES:
        markLinked(true);
        if (entry != nullptr) entry->output.postReconnected(deviceId);
        return;
    case usbparsers::SlotLinkStep::LEAVES:
        linked = false;
        if (entry != nullptr) {
            controllerLeft(entry->stats);
            entry->output.postLeft(deviceId);
        }
        return;
    }
}

void UsbReportPipeline::followWirelessEvent(const usbparsers::WirelessEvent wev) {
    if (receiverSlot) {
        followSlotLink(wev, false);
        return;
    }
    if (wev == usbparsers::WirelessEvent::CONNECT && entry != nullptr) {
        entry->output.postReconnected(deviceId);
    }
}

void UsbReportPipeline::publishWirelessEvent(const usbparsers::WirelessEvent wev,
                                             gamepad::DeviceState& scratch,
                                             const ReportPipelineCallbacks& cb) {
    stickRange.steamStickX = 0;
    stickRange.steamStickY = 0;
    if (cb.applyUsbReport != nullptr) cb.applyUsbReport(cb.ctx, deviceId, scratch);
    followWirelessEvent(wev);
}

void UsbReportPipeline::ackGipReport(const uint8_t* const report, const size_t len) {
    if (parser != usbparsers::Parser::XBOX_ONE_GIP || entry == nullptr) return;
    uint8_t ack[usbparsers::kGipAckBytes];
    const size_t n = usbparsers::buildGipAck(report, len, ack, sizeof(ack));
    if (n == 0) return;
    entry->output.postAck(deviceId, ack, n);
}

void UsbReportPipeline::publishDecodedReport(const gamepad::DeviceState& scratch,
                                             const ReportPipelineCallbacks& cb) {
    const bool needsTimestamp = scratch.motionValid || scratch.touchValid;
    const int64_t nowNs =
        needsTimestamp && cb.monotonicNowNs != nullptr ? cb.monotonicNowNs(cb.ctx) : 0;
    dish_send::MotionSample motion{};
    const bool hasMotion = scratch.motionValid && dueMotion(scratch, nowNs, motion);
    const bool hasTouch = scratch.touchValid && dueTouch(scratch, nowNs);

    dish_slots::UsbFrame frame;
    frame.report = &scratch;
    frame.motion = hasMotion ? &motion : nullptr;
    frame.touch = hasTouch ? &touchGate.lastSent() : nullptr;
    frame.touchEventTimeMs = static_cast<uint32_t>(touchGate.lastEventTimeMs());
    frame.touchScrollV = hasTouch ? scratch.touchScrollV : 0;
    if (cb.applyUsbFrame != nullptr) cb.applyUsbFrame(cb.ctx, deviceId, frame);
    publishMicMuteEdge(cb);
    publishBattery(scratch);
}

void UsbReportPipeline::publishReport(const uint8_t* const report, const size_t len,
                                      gamepad::DeviceState& scratch,
                                      const ReportPipelineCallbacks& cb) {
    if (cb.markInputRead != nullptr) cb.markInputRead(cb.ctx, deviceId);
    if (entry != nullptr) bump(entry->stats.urbCount);
    ackGipReport(report, len);
    scratch = gamepad::DeviceState{};

    const usbparsers::WirelessEvent wev = usbparsers::checkWirelessEvent(parser, report, len);
    if (wev != usbparsers::WirelessEvent::NONE) {
        publishWirelessEvent(wev, scratch, cb);
        return;
    }
    const bool isABatteryReport = usbparsers::decodePadBatteryReport(parser, report, len, scratch);
    if (isABatteryReport) {
        publishBattery(scratch);
        return;
    }
    stickRange.trackpadPick =
        static_cast<gamepad::TrackpadPick>(trackpadPick.load(std::memory_order_relaxed));
    const bool decoded = usbparsers::decodeReport(parser, report, len, scratch, &stickRange);
    if (!decoded) return;
    if (receiverSlot) followSlotLink(usbparsers::WirelessEvent::NONE, decoded);
    publishDecodedReport(scratch, cb);
}

void UsbReportPipeline::publishBleNotification(const uint8_t reportId, const uint8_t* const value,
                                               const size_t len, gamepad::DeviceState& scratch,
                                               const ReportPipelineCallbacks& cb) {
    uint8_t framed[usbparsers::BLE_REPORT_MAX_BYTES];
    const size_t n = usbparsers::bleInputReport(reportId, value, len, framed, sizeof(framed));
    if (n == 0) return;
    publishReport(framed, n, scratch, cb);
}

void UsbOutputAdapter::rumble(const uint16_t strong, const uint16_t weak) {
    feedback.strong = strong;
    feedback.weak = weak;
    writeRumble(currentTimeMs());
}

void UsbOutputAdapter::triggerRumble(const uint16_t left, const uint16_t right) {
    if (!usbparsers::parserHasTriggerRumble(parser)) return;
    feedback.leftTrigger = left;
    feedback.rightTrigger = right;
    writeRumble(currentTimeMs());
}

void UsbOutputAdapter::lightbar(const uint8_t r, const uint8_t g, const uint8_t b) {
    if (transport == nullptr) return;
    record(usbparsers::runLightbar(*transport, epOut, parser, feedback, r, g, b, currentTimeMs()));
}

void UsbOutputAdapter::playerLeds(const uint8_t ledMask) {
    if (transport == nullptr) return;
    record(usbparsers::runPlayerLeds(*transport, epOut, parser, feedback, ledMask, outSeq++,
                                     currentTimeMs()));
}

void UsbOutputAdapter::triggerEffects(const uint8_t* const left, const uint8_t* const right) {
    if (transport == nullptr) return;
    record(usbparsers::runTriggerEffects(*transport, epOut, parser, feedback, left, right,
                                         currentTimeMs()));
}

void UsbOutputAdapter::micLed(const uint8_t state) {
    if (transport == nullptr) return;
    record(usbparsers::runMicMuteLed(*transport, epOut, parser, feedback, state, currentTimeMs()));
}

void UsbOutputAdapter::ack(const uint8_t* const bytes, const size_t len) {
    if (transport == nullptr) return;
    usbparsers::writeOutReport(*transport, epOut, bytes, len);
}

void UsbOutputAdapter::reconnected() {
    feedback.controllerAway = false;
    if (transport == nullptr) return;
    usbparsers::WriteVerdict verdict;
    usbparsers::runInit(*transport, interfaceNumber, epOut, init, currentTimeMs(), verdict);
    record(verdict);
    feedback.settingsSentMs = currentTimeMs();
}

void UsbOutputAdapter::left() {
    feedback.controllerAway = true;
    feedback.strong = 0;
    feedback.weak = 0;
}

uint32_t UsbOutputAdapter::refresh(const int64_t nowMs) {
    const usbparsers::RefreshDue due = usbparsers::refreshDue(parser, feedback, nowMs);
    if (due.settings) {
        if (transport != nullptr) {
            usbparsers::runSettingsRefresh(*transport, interfaceNumber, parser);
        }
        feedback.settingsSentMs = nowMs;
    }
    if (due.rumble) writeRumble(nowMs);
    return usbparsers::nextRefreshInMs(parser, feedback, nowMs);
}

void UsbOutputAdapter::writeRumble(const int64_t nowMs) {
    if (transport != nullptr) {
        record(usbparsers::runMergedRumble(*transport, interfaceNumber, epOut, parser, feedback,
                                           outSeq++, nowMs));
    }
    feedback.rumbleSentMs = nowMs;
}

void UsbOutputAdapter::record(const usbparsers::WriteVerdict& verdict) {
    if (verdict.recorded && verdicts != nullptr) verdicts->post(verdict);
}

void BleOutputAdapter::rumble(const uint16_t strong, const uint16_t weak) {
    feedback.strong = strong;
    feedback.weak = weak;
    writeRumble(currentTimeMs());
}

uint32_t BleOutputAdapter::refresh(const int64_t nowMs) {
    const usbparsers::RefreshDue due = usbparsers::refreshDue(parser, feedback, nowMs);
    if (due.settings) {
        writeSettingsRefresh(nowMs);
        feedback.settingsSentMs = nowMs;
    }
    if (due.rumble) writeRumble(nowMs);
    return usbparsers::nextRefreshInMs(parser, feedback, nowMs);
}

bool BleOutputAdapter::sendBle(const usbparsers::BleWrite& w) const {
    return writeBle != nullptr && writeBle(writeBleCtx, padId, w.target, w.bytes, w.len);
}

void BleOutputAdapter::writeRumble(const int64_t nowMs) {
    feedback.rumbleSentMs = nowMs;
    usbparsers::BleWrite w;
    if (!usbparsers::buildSteamBleRumbleWrite(parser, feedback, w)) return;
    if (!sendBle(w) && nowMs - lastRumbleRefusalLogMs_ >= kRefusalLogIntervalMs) {
        lastRumbleRefusalLogMs_ = nowMs;
        dish_log::info("dev=%d Bluetooth LE rumble write refused", padId);
    }
}

void BleOutputAdapter::writeSettingsRefresh(const int64_t nowMs) {
    usbparsers::BleWrite w;
    if (!usbparsers::buildSteamBleSettingsRefresh(parser, w)) return;
    if (!sendBle(w) && nowMs - lastRefreshRefusalLogMs_ >= kRefusalLogIntervalMs) {
        lastRefreshRefusalLogMs_ = nowMs;
        dish_log::info("dev=%d Bluetooth LE settings refresh refused", padId);
    }
}

usbparsers::ProbeOutcome probeEndpoint(UsbTransport& transport, const uint8_t epIn,
                                       const uint16_t epInMaxPacket,
                                       const usbparsers::Parser parser) {
    std::vector<uint8_t> buf(epInMaxPacket == 0 ? 64U : static_cast<size_t>(epInMaxPacket));
    gamepad::DeviceState scratch{};
    usbparsers::ParserState probeSticks;
    bool sawTraffic = false;
    int consecutiveTimeouts = 0;
    for (int i = 0; i < PROBE_MAX_READS; i++) {
        const TransferResult res =
            transport.bulkIn(epIn, buf.data(), buf.size(), PROBE_READ_TIMEOUT_MS);
        if (res.bytes <= 0) {
            if (++consecutiveTimeouts >= PROBE_MAX_TIMEOUTS) break;
            continue;
        }
        consecutiveTimeouts = 0;
        sawTraffic = true;
        const auto len = static_cast<size_t>(res.bytes);
        if (usbparsers::checkWirelessEvent(parser, buf.data(), len) !=
            usbparsers::WirelessEvent::NONE) {
            return usbparsers::ProbeOutcome::DECODED;
        }
        scratch = gamepad::DeviceState{};
        if (usbparsers::decodeReport(parser, buf.data(), len, scratch, &probeSticks)) {
            return usbparsers::ProbeOutcome::DECODED;
        }
    }
    return sawTraffic ? usbparsers::ProbeOutcome::UNDECODED : usbparsers::ProbeOutcome::SILENT;
}

usbparsers::ProbeOutcome startSwitchPad(UsbTransport& transport, const uint8_t epIn,
                                        const uint16_t epInMaxPacket, const uint8_t epOut,
                                        const usbparsers::Parser parser,
                                        usbparsers::WriteVerdict& verdict, const ClockMsFn clockMs,
                                        void* const clockCtx) {
    std::vector<uint8_t> buf(epInMaxPacket == 0 ? 64U : static_cast<size_t>(epInMaxPacket));
    gamepad::DeviceState scratch{};
    usbparsers::ParserState sticks;
    const int64_t openedMs = clockMs(clockCtx);
    usbparsers::SwitchStart start(openedMs);
    int64_t lastFullMs = usbparsers::NEVER_SENT_MS;
    int64_t sequenceDoneMs = usbparsers::NEVER_SENT_MS;
    bool sawTraffic = false;
    bool decoded = false;
    while (clockMs(clockCtx) - openedMs < SWITCH_START_BUDGET_MS) {
        const TransferResult res =
            transport.bulkIn(epIn, buf.data(), buf.size(), PROBE_READ_TIMEOUT_MS);
        const int64_t atMs = clockMs(clockCtx);
        if (res.bytes > 0) {
            sawTraffic = true;
            const auto len = static_cast<size_t>(res.bytes);
            if (usbparsers::isSwitchFullReport(buf.data(), len)) {
                lastFullMs = atMs;
                scratch = gamepad::DeviceState{};
                decoded =
                    usbparsers::decodeReport(parser, buf.data(), len, scratch, &sticks) || decoded;
                start.noteStreaming();
            } else {
                start.noteReply(usbparsers::switchReplyOf(buf.data(), len));
            }
        }
        const usbparsers::SwitchStartAction action = start.due(lastFullMs, atMs);
        if (action.kind == usbparsers::SwitchStartAction::Kind::SEND) {
            usbparsers::runSwitchStartStep(transport, epOut, action.step, atMs, verdict);
            start.noteSent(action.step, clockMs(clockCtx));
        }
        const bool done = start.sequenceDone();
        if (done && sequenceDoneMs == usbparsers::NEVER_SENT_MS) sequenceDoneMs = atMs;
        const bool streamsAfterStart = done && decoded && lastFullMs != usbparsers::NEVER_SENT_MS;
        if (streamsAfterStart) return usbparsers::ProbeOutcome::DECODED;
        const bool outWaited = done && atMs - sequenceDoneMs >= SWITCH_SETTLE_AFTER_SEQUENCE_MS;
        if (outWaited) break;
    }
    if (decoded) return usbparsers::ProbeOutcome::DECODED;
    return sawTraffic ? usbparsers::ProbeOutcome::UNDECODED : usbparsers::ProbeOutcome::SILENT;
}

std::string formatDeviceInfoJson(const DeviceInfoSummary& info) {
    std::string out = "{\"model\":";
    appendJsonString(out, info.modelName);
    out += ",\"parser\":";
    appendJsonString(out, info.parserName);
    out += ",\"init\":";
    appendJsonString(out, initKindName(info.init));
    dish_text::appendFormatted<96>(
        out, ",\"reportBytes\":%u,\"endpointOut\":%s,\"lastUrbStatus\":%d",
        static_cast<unsigned>(info.epInMaxPacket), info.epOut != 0 ? "true" : "false",
        static_cast<int>(info.lastUrbStatus));
    if (info.firmware.valid) {
        // The DualSense's feature version as its firmware names it: 0x0221 is 2.21.
        dish_text::appendFormatted<96>(
            out, ",\"firmware\":\"%X.%02X\"",
            dish_bits::byteOf(dish_bits::u32(info.firmware.featureVersion), 1U),
            dish_bits::byteOf(dish_bits::u32(info.firmware.featureVersion), 0U));
    }
    out += '}';
    return out;
}

std::string formatCapturedReportsJson(const CapturedReport* const reports, const size_t count,
                                      const int64_t nowMs) {
    std::string out = "[";
    for (size_t i = 0; i < count; i++) {
        if (i > 0) out += ',';
        dish_text::appendFormatted<32>(out, "{\"ageMs\":%lld,\"hex\":\"",
                                       static_cast<long long>(nowMs - reports[i].atMs));
        for (size_t b = 0; b < reports[i].len; b++) {
            dish_text::appendFormatted<32>(out, "%02x", static_cast<unsigned>(reports[i].bytes[b]));
        }
        out += "\"}";
    }
    out += ']';
    return out;
}

} // namespace dish_usb
