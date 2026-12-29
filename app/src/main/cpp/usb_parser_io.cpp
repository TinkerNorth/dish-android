// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "usb_parser_io.h"

#include <cerrno>
#include <cstring>

#include "log_port.h"
#include "usb_parsers_internal.h"

namespace usbparsers {

namespace {

constexpr size_t kFeatureReportBytes = 64;
constexpr int kFeatureReportAttempts = 25;
constexpr int kFeatureReportOneAttempt = 1;
constexpr unsigned kFeatureReportRetryUs = 20000;
constexpr uint8_t kSteamFeatureReportId = 0;

constexpr size_t kInitPacketMaxBytes = 16;
constexpr size_t kOutReportMaxBytes = 64;
constexpr unsigned kGipWriteTimeoutMs = 200;
constexpr unsigned kOutWriteTimeoutMs = 100;
constexpr unsigned kGipInterPacketUs = 10000;

// WRITE_OK, WRITE_ERR_SHORT, or the errno the transfer failed with.
int32_t bulkWrite(dish_usb::UsbTransport& transport, const uint8_t epOut, const uint8_t* const data,
                  const size_t len, const unsigned timeoutMs) {
    if (epOut == 0) return EINVAL;
    const dish_usb::TransferResult res = transport.bulkOut(epOut, data, len, timeoutMs);
    if (res.bytes < 0) {
        const int32_t err = res.err != 0 ? res.err : EIO;
        dish_log::error("USB bulk out to 0x%02X failed: %s", epOut, std::strerror(err));
        return err;
    }
    return static_cast<size_t>(res.bytes) == len ? WRITE_OK : WRITE_ERR_SHORT;
}

// SET_REPORT(Feature), always a full 64-byte data stage: report id 0's payload as the 2015 Steam
// Controller takes it, or, for a numbered report, the id byte and its payload, as hidapi sends
// one. EPIPE is the wireless dongle under load; retry up to `attempts`.
int32_t sendFeatureReport(dish_usb::UsbTransport& transport, const int interfaceNumber,
                          const uint8_t reportId, const uint8_t* const data, const size_t len,
                          const int attempts) {
    if (interfaceNumber < 0 || len == 0 || len > kFeatureReportBytes) return EINVAL;
    uint8_t buf[kFeatureReportBytes] = {};
    std::memcpy(buf, data, len);
    int32_t lastErr = EIO;
    for (int attempt = 0; attempt < attempts; attempt++) {
        dish_usb::ControlTransfer ct{};
        ct.requestType = USB_REQUEST_TYPE_OUT_CLASS_INTERFACE;
        ct.request = USB_REQUEST_SET_REPORT;
        ct.value = hidControlValue(HID_REPORT_TYPE_FEATURE, reportId);
        ct.index = static_cast<uint16_t>(interfaceNumber);
        ct.length = static_cast<uint16_t>(sizeof(buf));
        ct.timeoutMs = USB_CONTROL_TIMEOUT_MS;
        ct.data = buf;
        const dish_usb::TransferResult res = transport.controlTransfer(ct);
        if (res.bytes >= 0) return WRITE_OK;
        lastErr = res.err != 0 ? res.err : EIO;
        if (lastErr != EPIPE) break;
        transport.sleepUs(kFeatureReportRetryUs);
    }
    dish_log::error("SET_REPORT 0x%02X to iface %d failed: %s", data[0], interfaceNumber,
                    std::strerror(lastErr));
    return lastErr;
}

int32_t sendSteamFeatureReport(dish_usb::UsbTransport& transport, const int interfaceNumber,
                               const uint8_t* const data, const size_t len) {
    return sendFeatureReport(transport, interfaceNumber, kSteamFeatureReportId, data, len,
                             kFeatureReportAttempts);
}

int32_t sendTritonSetting(dish_usb::UsbTransport& transport, const int interfaceNumber,
                          const TritonSetting setting, const int attempts) {
    uint8_t buf[TRITON_SETTINGS_REPORT_BYTES];
    const size_t n = buildTritonSettingsReport(setting, buf, sizeof(buf));
    return sendFeatureReport(transport, interfaceNumber, TRITON_SETTINGS_REPORT_ID, buf, n,
                             attempts);
}

bool runSteamQuietInit(dish_usb::UsbTransport& transport, const int interfaceNumber,
                       const int64_t atMs, WriteVerdict& verdict) {
    uint8_t buf[kInitPacketMaxBytes];
    for (int i = 0;; i++) {
        const size_t n = buildSteamConfigPacket(SteamConfig::QUIET, i, buf, sizeof(buf));
        if (n == 0) break;
        const int32_t err = sendSteamFeatureReport(transport, interfaceNumber, buf, n);
        verdict = writeVerdictOf(OutputRoute::CONTROL_SET_REPORT, 0, buf, n, err, atMs);
        if (err != WRITE_OK) {
            dish_log::error("Steam Controller: quiet-mode packet %d failed", i);
            return false;
        }
    }
    dish_log::info("Steam Controller quiet-mode sequence sent");
    return true;
}

bool runTritonQuietInit(dish_usb::UsbTransport& transport, const int interfaceNumber,
                        const int64_t atMs, WriteVerdict& verdict) {
    const TritonSetting quiet[] = {TritonSetting::LIZARD_OFF, TritonSetting::RAW_IMU};
    for (const TritonSetting setting : quiet) {
        const int32_t err =
            sendTritonSetting(transport, interfaceNumber, setting, kFeatureReportAttempts);
        const uint8_t reportId[] = {TRITON_SETTINGS_REPORT_ID};
        verdict = writeVerdictOf(OutputRoute::CONTROL_SET_REPORT, 0, reportId, sizeof(reportId),
                                 err, atMs);
        if (err != WRITE_OK) {
            dish_log::error("Steam Controller (2026): setting %d failed",
                            static_cast<int>(setting));
            return false;
        }
    }
    dish_log::info("Steam Controller (2026) lizard mode off, raw IMU on");
    return true;
}

// One HID output report on the control pipe, its id the report's first byte, as hidapi writes one
// to an interface without an interrupt OUT endpoint.
int32_t writeHidOutputReport(dish_usb::UsbTransport& transport, const int interfaceNumber,
                             const uint8_t* const buf, const size_t n) {
    if (interfaceNumber < 0 || n == 0) return EINVAL;
    dish_usb::ControlTransfer ct{};
    ct.requestType = USB_REQUEST_TYPE_OUT_CLASS_INTERFACE;
    ct.request = USB_REQUEST_SET_REPORT;
    ct.value = hidControlValue(HID_REPORT_TYPE_OUTPUT, buf[0]);
    ct.index = static_cast<uint16_t>(interfaceNumber);
    ct.length = static_cast<uint16_t>(n);
    ct.timeoutMs = USB_CONTROL_TIMEOUT_MS;
    ct.data = const_cast<uint8_t*>(buf);
    const dish_usb::TransferResult res = transport.controlTransfer(ct);
    if (res.bytes >= 0) return WRITE_OK;
    const int32_t err = res.err != 0 ? res.err : EIO;
    dish_log::error("SET_REPORT(Output) 0x%02X to iface %d failed: %s", buf[0], interfaceNumber,
                    std::strerror(err));
    return err;
}

int32_t writeRoutedReport(const OutputRoute route, dish_usb::UsbTransport& transport,
                          const int interfaceNumber, const uint8_t epOut, const uint8_t* const buf,
                          const size_t n) {
    switch (route) {
    case OutputRoute::INTERRUPT_OUT:
        return bulkWrite(transport, epOut, buf, n, kOutWriteTimeoutMs);
    case OutputRoute::CONTROL_SET_REPORT:
        return writeHidOutputReport(transport, interfaceNumber, buf, n);
    case OutputRoute::NONE:
        return EINVAL;
    }
    return EINVAL;
}

WriteVerdict writeBuilt(const OutputRoute route, dish_usb::UsbTransport& transport,
                        const int interfaceNumber, const uint8_t epOut, const uint8_t* const buf,
                        const size_t n, const int64_t atMs) {
    if (n == 0) return WriteVerdict{};
    const int32_t err = writeRoutedReport(route, transport, interfaceNumber, epOut, buf, n);
    return writeVerdictOf(route, epOut, buf, n, err, atMs);
}

bool runGipInit(dish_usb::UsbTransport& transport, const uint8_t epOut, const InitKind init,
                const int64_t atMs, WriteVerdict& verdict) {
    const OutputRoute route = endpointRouteFor(epOut);
    uint8_t buf[kInitPacketMaxBytes];
    for (int i = 0;; i++) {
        const size_t n = buildGipInitPacket(init, i, static_cast<uint8_t>(i), buf, sizeof(buf));
        if (n == 0) break;
        const int32_t err = bulkWrite(transport, epOut, buf, n, kGipWriteTimeoutMs);
        verdict = writeVerdictOf(route, epOut, buf, n, err, atMs);
        const bool powerOnFailed = i == 0 && err != WRITE_OK;
        if (powerOnFailed) {
            dish_log::error("Xbox One power-on write failed");
            return false;
        }
        transport.sleepUs(kGipInterPacketUs);
    }
    return true;
}

bool runSwitchProHandshake(const uint8_t epOut, const int64_t atMs, WriteVerdict& verdict) {
    // Nothing is sent when the pad is claimed: SwitchStart decides from what the pad sends once
    // the IN endpoint is read. Only the OUT endpoint is required.
    if (epOut != 0) return true;
    uint8_t first[kOutReportMaxBytes];
    const size_t n = buildSwitchStartPacket(SwitchStartStep::HANDSHAKE, first, sizeof(first));
    verdict = writeVerdictOf(OutputRoute::NONE, 0, first, n, WRITE_OK, atMs);
    dish_log::error("Switch Pro: no OUT endpoint, cannot start");
    return false;
}

} // namespace

bool runSwitchStartStep(dish_usb::UsbTransport& transport, const uint8_t epOut,
                        const SwitchStartStep step, const int64_t atMs, WriteVerdict& verdict) {
    uint8_t buf[kOutReportMaxBytes];
    const size_t n = buildSwitchStartPacket(step, buf, sizeof(buf));
    const int32_t err =
        bulkWrite(transport, epOut, buf, n, detail::switchStartWriteTimeoutMs(step));
    verdict = writeVerdictOf(OutputRoute::INTERRUPT_OUT, epOut, buf, n, err, atMs);
    const bool sent = err == WRITE_OK;
    if (!sent) {
        dish_log::info("Switch Pro: %s failed (non-fatal)", detail::switchStartStepName(step));
    }
    return sent;
}

bool writeOutReport(dish_usb::UsbTransport& transport, const uint8_t epOut,
                    const uint8_t* const buf, const size_t n) {
    if (n == 0) return false;
    return bulkWrite(transport, epOut, buf, n, kOutWriteTimeoutMs) == WRITE_OK;
}

bool runInit(dish_usb::UsbTransport& transport, const int interfaceNumber, const uint8_t epOut,
             const InitKind init, const int64_t atMs, WriteVerdict& verdict) {
    switch (init) {
    case InitKind::NONE:
        return true;
    case InitKind::STEAM_QUIET:
        return runSteamQuietInit(transport, interfaceNumber, atMs, verdict);
    case InitKind::STEAM_TRITON_QUIET:
        return runTritonQuietInit(transport, interfaceNumber, atMs, verdict);
    case InitKind::XBOX_ONE_POWERON:
    case InitKind::XBOX_ONE_S:
        return runGipInit(transport, epOut, init, atMs, verdict);
    case InitKind::SWITCH_PRO_HANDSHAKE:
        return runSwitchProHandshake(epOut, atMs, verdict);
    }
    return false;
}

void runTeardown(dish_usb::UsbTransport& transport, const int interfaceNumber, const Parser p) {
    if (p != Parser::STEAM_CONTROLLER) return;
    uint8_t buf[kInitPacketMaxBytes];
    for (int i = 0;; i++) {
        const size_t n = buildSteamConfigPacket(SteamConfig::RESTORE, i, buf, sizeof(buf));
        if (n == 0) break;
        sendSteamFeatureReport(transport, interfaceNumber, buf, n);
    }
    dish_log::info("Steam Controller restored to stand-alone mode");
}

bool runReceiverStateRequest(dish_usb::UsbTransport& transport, const int interfaceNumber,
                             const Parser p) {
    uint8_t buf[kInitPacketMaxBytes];
    const size_t n = buildReceiverStateRequest(p, buf, sizeof(buf));
    if (n == 0) return false;
    return sendSteamFeatureReport(transport, interfaceNumber, buf, n) == WRITE_OK;
}

bool runSettingsRefresh(dish_usb::UsbTransport& transport, const int interfaceNumber,
                        const Parser p) {
    if (p != Parser::STEAM_TRITON) return false;
    return sendTritonSetting(transport, interfaceNumber, TritonSetting::LIZARD_OFF,
                             kFeatureReportOneAttempt) == WRITE_OK;
}

WriteVerdict runMergedRumble(dish_usb::UsbTransport& transport, const int interfaceNumber,
                             const uint8_t epOut, const Parser p, FeedbackState& st,
                             const uint8_t seq, const int64_t atMs) {
    const OutputRoute route = outputRouteFor(p, epOut);
    uint8_t buf[kOutReportMaxBytes];
    if (route == OutputRoute::NONE) {
        FeedbackState unsent = st;
        const size_t n = buildMergedRumbleReport(p, unsent, seq, buf, sizeof(buf));
        return writeVerdictOf(route, epOut, buf, n, WRITE_OK, atMs);
    }
    const size_t n = buildMergedRumbleReport(p, st, seq, buf, sizeof(buf));
    return writeBuilt(route, transport, interfaceNumber, epOut, buf, n, atMs);
}

WriteVerdict runLightbar(dish_usb::UsbTransport& transport, const uint8_t epOut, const Parser p,
                         FeedbackState& st, const uint8_t r, const uint8_t g, const uint8_t b,
                         const int64_t atMs) {
    const OutputRoute route = endpointRouteFor(epOut);
    uint8_t buf[kOutReportMaxBytes];
    if (route == OutputRoute::NONE) {
        FeedbackState unsent = st;
        const size_t n = buildLightbarReport(p, unsent, r, g, b, buf, sizeof(buf));
        return writeVerdictOf(route, epOut, buf, n, WRITE_OK, atMs);
    }
    const size_t n = buildLightbarReport(p, st, r, g, b, buf, sizeof(buf));
    return writeBuilt(route, transport, -1, epOut, buf, n, atMs);
}

WriteVerdict runPlayerLeds(dish_usb::UsbTransport& transport, const uint8_t epOut, const Parser p,
                           const FeedbackState& st, const uint8_t ledMask, const uint8_t seq,
                           const int64_t atMs) {
    const OutputRoute route = endpointRouteFor(epOut);
    uint8_t buf[kOutReportMaxBytes];
    const size_t n = buildPlayerLedsReport(p, st, ledMask, seq, buf, sizeof(buf));
    if (route == OutputRoute::NONE) return writeVerdictOf(route, epOut, buf, n, WRITE_OK, atMs);
    return writeBuilt(route, transport, -1, epOut, buf, n, atMs);
}

WriteVerdict runTriggerEffects(dish_usb::UsbTransport& transport, const uint8_t epOut,
                               const Parser p, const FeedbackState& st,
                               const uint8_t left[TRIGGER_EFFECT_BLOCK_LEN],
                               const uint8_t right[TRIGGER_EFFECT_BLOCK_LEN], const int64_t atMs) {
    const OutputRoute route = endpointRouteFor(epOut);
    uint8_t buf[kOutReportMaxBytes];
    const size_t n = buildTriggerEffectsReport(p, st, left, right, buf, sizeof(buf));
    if (route == OutputRoute::NONE) return writeVerdictOf(route, epOut, buf, n, WRITE_OK, atMs);
    return writeBuilt(route, transport, -1, epOut, buf, n, atMs);
}

WriteVerdict runMicMuteLed(dish_usb::UsbTransport& transport, const uint8_t epOut, const Parser p,
                           FeedbackState& st, const uint8_t state, const int64_t atMs) {
    const OutputRoute route = endpointRouteFor(epOut);
    uint8_t buf[kOutReportMaxBytes];
    if (route == OutputRoute::NONE) {
        FeedbackState unsent = st;
        const size_t n = buildMicMuteLedReport(p, unsent, state, buf, sizeof(buf));
        return writeVerdictOf(route, epOut, buf, n, WRITE_OK, atMs);
    }
    const size_t n = buildMicMuteLedReport(p, st, state, buf, sizeof(buf));
    return writeBuilt(route, transport, -1, epOut, buf, n, atMs);
}

bool fetchHidLayout(dish_usb::UsbTransport& transport, const int interfaceNumber,
                    usbhid::HidLayout& out) {
    if (interfaceNumber < 0) return false;
    uint8_t desc[512];
    dish_usb::ControlTransfer ct{};
    ct.requestType = USB_REQUEST_TYPE_IN_STANDARD_INTERFACE;
    ct.request = USB_REQUEST_GET_DESCRIPTOR;
    ct.value = hidControlValue(HID_DESCRIPTOR_TYPE_REPORT, 0);
    ct.index = static_cast<uint16_t>(interfaceNumber);
    ct.length = static_cast<uint16_t>(sizeof(desc));
    ct.timeoutMs = USB_CONTROL_TIMEOUT_MS;
    ct.data = desc;
    const dish_usb::TransferResult res = transport.controlTransfer(ct);
    if (res.bytes <= 0) return false;
    return usbhid::parseReportDescriptor(desc, static_cast<size_t>(res.bytes), out);
}

int32_t readFeatureReport(dish_usb::UsbTransport& transport, const int interfaceNumber,
                          const uint8_t reportId, uint8_t* const buf, const size_t cap) {
    if (interfaceNumber < 0 || buf == nullptr || cap == 0) return -1;
    dish_usb::ControlTransfer ct{};
    ct.requestType = USB_REQUEST_TYPE_IN_CLASS_INTERFACE;
    ct.request = USB_REQUEST_GET_REPORT;
    ct.value = hidControlValue(HID_REPORT_TYPE_FEATURE, reportId);
    ct.index = static_cast<uint16_t>(interfaceNumber);
    ct.length = static_cast<uint16_t>(cap);
    ct.timeoutMs = USB_CONTROL_TIMEOUT_MS;
    ct.data = buf;
    return transport.controlTransfer(ct).bytes;
}

bool fetchPsCalibration(dish_usb::UsbTransport& transport, const int interfaceNumber,
                        const uint8_t reportId, PsImuCalib& out) {
    if (interfaceNumber < 0) return false;
    uint8_t buf[64];
    const int32_t n = readFeatureReport(transport, interfaceNumber, reportId, buf, sizeof(buf));
    if (n < 0 || static_cast<size_t>(n) < PS_CALIBRATION_REPORT_BYTES) return false;
    return parsePsCalibration(buf, static_cast<size_t>(n), out);
}

bool fetchDs5FirmwareInfo(dish_usb::UsbTransport& transport, const int interfaceNumber,
                          Ds5FirmwareInfo& out) {
    if (interfaceNumber < 0) return false;
    uint8_t buf[DS5_FIRMWARE_INFO_REPORT_BYTES];
    const int32_t n = readFeatureReport(transport, interfaceNumber, DS5_FIRMWARE_INFO_REPORT_ID,
                                        buf, sizeof(buf));
    if (n < 0) return false;
    return parseDs5FirmwareInfo(buf, static_cast<size_t>(n), out);
}

} // namespace usbparsers
