// SPDX-License-Identifier: LGPL-3.0-or-later

#include "usb_parsers.h"

#include <string.h>

#include <memory>
#include <mutex>
#include <vector>

#include "known_devices.generated.h"
#include "usb_parsers_internal.h"

// The decoders and report builders live in the per-family translation units
// (usb_parser_xbox.cpp, usb_parser_sony.cpp, usb_parser_nintendo.cpp, usb_parser_steam.cpp,
// usb_parser_generic.cpp) and are pure and host-tested (usb_parsers_test.cpp). This unit owns the
// device identity tables, family dispatch, and the Android kernel USB transfer wrappers.
#ifdef __ANDROID__
#include <android/log.h>
#include <errno.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include "tracked_mutex.h"
#endif

namespace usbparsers {

using gamepad::DeviceState;

// kKnown, kImported and kBluetoothKnown come from known_devices.generated.h, written at build time
// from the bundled controller database (scripts/gen_controller_tables.py). The imported rows are a
// curated subset of SDL's src/joystick/controller_list.h and its hidapi drivers (zlib license,
// Copyright (C) Valve Corporation; see THIRD_PARTY.md), not hardware-verified here: lookupKnown
// names them, probeDecodable still guards the byte layout, and isVerifiedFastLane is false for them
// so auto-claim never silently moves an untested model onto Direct.

namespace {

template <size_t N>
const KnownDevice* findIn(const KnownDevice (&arr)[N], const uint16_t vid, const uint16_t pid) {
    for (const KnownDevice& d : arr) {
        const bool isTheModel = d.vid == vid && d.pid == pid;
        if (isTheModel) return &d;
    }
    return nullptr;
}

constexpr uint8_t kIfClassVendor = 0xFF;
constexpr uint8_t kXInputSubclass = 0x5D;
constexpr uint8_t kXInputProtocol = 0x01;
constexpr uint8_t kGipSubclass = 0x47;
constexpr uint8_t kGipProtocol = 0xD0;

bool isWiredXInputInterface(const uint8_t ifClass, const uint8_t ifSubclass,
                            const uint8_t ifProtocol) {
    const bool isVendorClass = ifClass == kIfClassVendor;
    const bool isXInput = ifSubclass == kXInputSubclass && ifProtocol == kXInputProtocol;
    return isVendorClass && isXInput;
}

bool isGipInterface(const uint8_t ifClass, const uint8_t ifSubclass, const uint8_t ifProtocol) {
    const bool isVendorClass = ifClass == kIfClassVendor;
    const bool isGip = ifSubclass == kGipSubclass && ifProtocol == kGipProtocol;
    return isVendorClass && isGip;
}

// One served set as the JVM handed it down. A set is never freed once installed: lookupKnown hands
// out pointers into it, and an attach that read one keeps it while a newer set arrives. A set is
// installed once per launch and once per controller database update, so the sets a process keeps
// stay a handful.
struct ServedSet {
    std::vector<KnownDevice> devices;
    std::vector<bool> verified;
};

std::mutex g_servedMtx;
std::vector<std::unique_ptr<const ServedSet>> g_servedSets;
const ServedSet* g_served = nullptr;

// The served row for an identity, and whether the record behind it is verified.
struct ServedHit {
    const KnownDevice* device = nullptr;
    bool verified = false;
};

ServedHit findServed(const uint16_t vid, const uint16_t pid) {
    const std::lock_guard<std::mutex> lock(g_servedMtx);
    if (g_served == nullptr) return {};
    const std::vector<KnownDevice>& devices = g_served->devices;
    for (size_t i = 0; i < devices.size(); i++) {
        const bool isTheModel = devices[i].vid == vid && devices[i].pid == pid;
        if (isTheModel) return {&devices[i], g_served->verified[i]};
    }
    return {};
}

const KnownDevice* lookupCompiled(const uint16_t vid, const uint16_t pid) {
    const KnownDevice* verified = findIn(kKnown, vid, pid);
    if (verified != nullptr) return verified;
    return findIn(kImported, vid, pid);
}

constexpr int32_t kMaxUsbId = 0xFFFF;

bool isAParser(const int32_t value) {
    const bool namesAFamily = value > static_cast<int32_t>(Parser::NONE);
    return namesAFamily && value <= static_cast<int32_t>(Parser::STEAM_CONTROLLER_BLE);
}

bool isAnInitKind(const int32_t value) {
    return value >= static_cast<int32_t>(InitKind::NONE) &&
           value <= static_cast<int32_t>(InitKind::STEAM_TRITON_QUIET);
}

bool isAButtonOrder(const int32_t value) {
    return value >= static_cast<int32_t>(ButtonOrder::WESTERN) &&
           value <= static_cast<int32_t>(ButtonOrder::PLAYSTATION_CLASSIC);
}

bool isAUsbId(const int32_t value) { return value >= 0 && value <= kMaxUsbId; }

bool isASteamController(const Parser p) {
    const bool isThe2015Pad = p == Parser::STEAM_CONTROLLER || p == Parser::STEAM_CONTROLLER_BLE;
    return isThe2015Pad || p == Parser::STEAM_TRITON;
}

SlotLinkStep slotLinkStepOnReport(const bool linked, const bool decodedState) {
    const bool missedItsConnect = decodedState && !linked;
    return missedItsConnect ? SlotLinkStep::ARRIVES : SlotLinkStep::STAYS;
}

constexpr uint16_t kDualSenseEdgeProductId = 0x0DF2;
constexpr uint16_t kSwitchProProductId = 0x2009;
constexpr uint16_t kSwitchChargingGripProductId = 0x200E;

} // namespace

bool servedDeviceOf(const int32_t vid, const int32_t pid, const int32_t parser, const int32_t init,
                    const int32_t order, const bool verified, ServedDevice& out) {
    const bool identifies = isAUsbId(vid) && isAUsbId(pid);
    const bool compiledHere = isAParser(parser) && isAnInitKind(init) && isAButtonOrder(order);
    if (!identifies || !compiledHere) return false;
    out.vid = static_cast<uint16_t>(vid);
    out.pid = static_cast<uint16_t>(pid);
    out.parser = static_cast<Parser>(parser);
    out.init = static_cast<InitKind>(init);
    out.order = static_cast<ButtonOrder>(order);
    out.verified = verified;
    return true;
}

void setServedDevices(const ServedDevice* rows, const size_t count) {
    auto set = std::make_unique<ServedSet>();
    set->devices.reserve(count);
    set->verified.reserve(count);
    for (size_t i = 0; i < count; i++) {
        const ServedDevice& row = rows[i];
        set->devices.push_back({row.vid, row.pid, nullptr, row.parser, row.init, row.order});
        set->verified.push_back(row.verified);
    }
    const std::lock_guard<std::mutex> lock(g_servedMtx);
    g_served = set.get();
    g_servedSets.push_back(std::move(set));
}

size_t servedDeviceCount() {
    const std::lock_guard<std::mutex> lock(g_servedMtx);
    return g_served == nullptr ? 0 : g_served->devices.size();
}

const KnownDevice* lookupKnown(const uint16_t vid, const uint16_t pid) {
    const KnownDevice* compiled = lookupCompiled(vid, pid);
    if (compiled != nullptr) return compiled;
    return findServed(vid, pid).device;
}

const KnownDevice* lookupBluetoothModel(const uint16_t vid, const uint16_t pid) {
    return findIn(kBluetoothKnown, vid, pid);
}

const KnownDevice* lookupModel(const uint16_t vid, const uint16_t pid) {
    const KnownDevice* onUsb = lookupKnown(vid, pid);
    if (onUsb != nullptr) return onUsb;
    return lookupBluetoothModel(vid, pid);
}

bool isVerifiedFastLane(const uint16_t vid, const uint16_t pid) {
    const KnownDevice* k = findIn(kKnown, vid, pid);
    if (k != nullptr) return k->parser != Parser::NONE;
    const bool compiledAsImported = findIn(kImported, vid, pid) != nullptr;
    if (compiledAsImported) return false;
    return findServed(vid, pid).verified;
}

bool modelExpectsFrameworkGamepad(const uint16_t vid, const uint16_t pid) {
    const KnownDevice* k = lookupModel(vid, pid);
    return k == nullptr || !isASteamController(k->parser);
}

SteamTrackpads modelSteamTrackpads(const uint16_t vid, const uint16_t pid) {
    const KnownDevice* k = lookupModel(vid, pid);
    if (k == nullptr) return SteamTrackpads::NONE;
    const bool isThe2015Pad =
        k->parser == Parser::STEAM_CONTROLLER || k->parser == Parser::STEAM_CONTROLLER_BLE;
    if (isThe2015Pad) return SteamTrackpads::PAD_2015;
    if (k->parser == Parser::STEAM_TRITON) return SteamTrackpads::PAD_2026;
    return SteamTrackpads::NONE;
}

bool modelHasExtendedButtons(const uint16_t vid, const uint16_t pid) {
    const KnownDevice* k = lookupModel(vid, pid);
    if (k == nullptr) return false;
    const bool isTheEdge = k->parser == Parser::DUALSENSE && pid == kDualSenseEdgeProductId;
    const bool hasCapture = k->parser == Parser::SWITCH_PRO_USB &&
                            (pid == kSwitchProProductId || pid == kSwitchChargingGripProductId);
    return isASteamController(k->parser) || isTheEdge || hasCapture;
}

bool parserStreamsUnprompted(const Parser p) {
    return p == Parser::DUALSHOCK4 || p == Parser::DUALSENSE || p == Parser::SWITCH_PRO_USB ||
           p == Parser::SWITCH_N64_USB;
}

bool probePermitsClaim(const ProbeOutcome outcome, const bool verifiedFastLane,
                       const Parser parser) {
    switch (outcome) {
    case ProbeOutcome::DECODED:
        return true;
    case ProbeOutcome::SILENT:
        return verifiedFastLane && !parserStreamsUnprompted(parser);
    case ProbeOutcome::UNDECODED:
        return false;
    }
    return false;
}

Classification classifyDevice(const uint16_t vid, const uint16_t pid, const uint8_t ifClass,
                              const uint8_t ifSubclass, const uint8_t ifProtocol) {
    const KnownDevice* known = lookupKnown(vid, pid);
    if (known != nullptr) return {known->parser, known->init, known->name, known->order};
    // Wired XInput streams unsolicited; GIP needs the power-on packet first.
    if (isWiredXInputInterface(ifClass, ifSubclass, ifProtocol)) {
        return {Parser::XINPUT_360, InitKind::NONE, nullptr};
    }
    if (isGipInterface(ifClass, ifSubclass, ifProtocol)) {
        return {Parser::XBOX_ONE_GIP, InitKind::XBOX_ONE_POWERON, nullptr};
    }
    return {Parser::GENERIC_HID_GAMEPAD, InitKind::NONE, nullptr};
}

const char* parserName(const Parser p) {
    switch (p) {
    case Parser::XINPUT_360:
        return "Xbox 360 protocol";
    case Parser::XINPUT_360_WIRELESS:
        return "Xbox 360 wireless protocol";
    case Parser::XBOX_ONE_GIP:
        return "Xbox One protocol";
    case Parser::DUALSHOCK4:
        return "DualShock 4 protocol";
    case Parser::DUALSENSE:
        return "DualSense protocol";
    case Parser::SWITCH_PRO_USB:
        return "Switch Pro protocol";
    case Parser::SWITCH_N64_USB:
        return "Switch N64 protocol";
    case Parser::STADIA:
        return "Stadia protocol";
    case Parser::GENERIC_HID_GAMEPAD:
        return "Generic HID gamepad";
    case Parser::STEAM_CONTROLLER:
        return "Steam Controller protocol";
    case Parser::STEAM_TRITON:
        return "Steam Controller (2026) protocol";
    case Parser::STEAM_CONTROLLER_BLE:
        return "Steam Controller Bluetooth LE protocol";
    case Parser::NONE:
        return "Unknown";
    }
    return "Unknown";
}

bool parserHasImu(const Parser p) {
    switch (p) {
    case Parser::SWITCH_PRO_USB:
    case Parser::DUALSHOCK4:
    case Parser::DUALSENSE:
    case Parser::STEAM_CONTROLLER:
    case Parser::STEAM_CONTROLLER_BLE:
    case Parser::STEAM_TRITON:
        return true;
    case Parser::XINPUT_360:
    case Parser::XINPUT_360_WIRELESS:
    case Parser::XBOX_ONE_GIP:
    case Parser::STADIA:
    case Parser::GENERIC_HID_GAMEPAD:
    case Parser::SWITCH_N64_USB:
    case Parser::NONE:
        return false;
    }
    return false;
}

bool parserHasRumble(const Parser p) {
    switch (p) {
    case Parser::XINPUT_360:
    case Parser::XINPUT_360_WIRELESS:
    case Parser::XBOX_ONE_GIP:
    case Parser::DUALSHOCK4:
    case Parser::DUALSENSE:
    case Parser::SWITCH_PRO_USB:
    case Parser::SWITCH_N64_USB:
    case Parser::STEAM_TRITON:
        return true;
    // The Steam Controller has no rumble motors, only trackpad voice coils driven by pulse trains;
    // its simple-rumble command is Steam Deck firmware only.
    case Parser::STEAM_CONTROLLER:
    case Parser::STEAM_CONTROLLER_BLE:
    case Parser::STADIA:
    case Parser::GENERIC_HID_GAMEPAD:
    case Parser::NONE:
        return false;
    }
    return false;
}

bool parserFrameworkRumbleUnreliable(const Parser p) {
    return p == Parser::SWITCH_PRO_USB || p == Parser::SWITCH_N64_USB;
}

bool parserHasTouchpad(const Parser p) { return p == Parser::DUALSHOCK4 || p == Parser::DUALSENSE; }

bool parserHasLightbar(const Parser p) { return p == Parser::DUALSHOCK4 || p == Parser::DUALSENSE; }

bool parserHasPlayerLeds(const Parser p) {
    return p == Parser::DUALSENSE || p == Parser::SWITCH_PRO_USB || p == Parser::SWITCH_N64_USB;
}

bool parserHasTriggerEffects(const Parser p) { return p == Parser::DUALSENSE; }

bool parserHasHapticLanes(const Parser p) { return p == Parser::DUALSENSE; }

bool parserHasTriggerRumble(const Parser p) { return p == Parser::XBOX_ONE_GIP; }

bool parserHasMicMuteLed(const Parser p) { return p == Parser::DUALSENSE; }

bool decodeReport(const Parser p, const uint8_t* buf, const size_t len, DeviceState& s,
                  ParserState* sticks) {
    switch (p) {
    case Parser::XINPUT_360:
    case Parser::XINPUT_360_WIRELESS:
        return detail::decodeXInput360(buf, len, s);
    case Parser::XBOX_ONE_GIP:
        return sticks != nullptr && detail::decodeXboxOneGip(buf, len, s, *sticks);
    case Parser::DUALSHOCK4:
        return detail::decodeDualShock4(buf, len, s, sticks != nullptr ? &sticks->psImu : nullptr);
    case Parser::DUALSENSE:
        return detail::decodeDualSense(buf, len, s, sticks);
    case Parser::SWITCH_PRO_USB:
        return sticks != nullptr && detail::decodeSwitchProUsb(buf, len, s, *sticks);
    case Parser::SWITCH_N64_USB:
        return sticks != nullptr && detail::decodeSwitchN64Usb(buf, len, s, *sticks);
    case Parser::STADIA:
        return detail::decodeStadia(buf, len, s);
    case Parser::STEAM_CONTROLLER:
        return sticks != nullptr && detail::decodeSteamController(buf, len, s, *sticks);
    case Parser::STEAM_TRITON:
        return sticks != nullptr && detail::decodeSteamTriton(buf, len, s, *sticks);
    case Parser::STEAM_CONTROLLER_BLE:
        return sticks != nullptr && detail::decodeSteamControllerBle(buf, len, s, *sticks);
    case Parser::GENERIC_HID_GAMEPAD: {
        const bool hasALayout = sticks != nullptr && sticks->hidLayout.valid;
        if (hasALayout) return usbhid::decodeFromLayout(buf, len, s, sticks->hidLayout);
        return decodeGenericHidGamepad(buf, len, s);
    }
    case Parser::NONE:
        return false;
    }
    return false;
}

WirelessEvent checkWirelessEvent(const Parser p, const uint8_t* buf, const size_t len) {
    switch (p) {
    case Parser::STEAM_CONTROLLER:
        return detail::steamWirelessEvent(buf, len);
    case Parser::STEAM_TRITON:
        return detail::tritonWirelessEvent(buf, len);
    case Parser::STEAM_CONTROLLER_BLE:
    case Parser::XINPUT_360:
    case Parser::XINPUT_360_WIRELESS:
    case Parser::XBOX_ONE_GIP:
    case Parser::DUALSHOCK4:
    case Parser::DUALSENSE:
    case Parser::SWITCH_PRO_USB:
    case Parser::SWITCH_N64_USB:
    case Parser::STADIA:
    case Parser::GENERIC_HID_GAMEPAD:
    case Parser::NONE:
        return WirelessEvent::NONE;
    }
    return WirelessEvent::NONE;
}

bool decodePadBatteryReport(const Parser p, const uint8_t* buf, const size_t len, DeviceState& s) {
    if (p != Parser::STEAM_TRITON) return false;
    return detail::decodeTritonBattery(buf, len, s);
}

SlotLinkStep slotLinkStep(const bool linked, const WirelessEvent event, const bool decodedState) {
    switch (event) {
    case WirelessEvent::CONNECT:
        return SlotLinkStep::ARRIVES;
    case WirelessEvent::DISCONNECT:
        return linked ? SlotLinkStep::LEAVES : SlotLinkStep::STAYS;
    case WirelessEvent::NONE:
        return slotLinkStepOnReport(linked, decodedState);
    }
    return SlotLinkStep::STAYS;
}

bool controllerIsThere(const bool receiverSlot, const bool linked) {
    return !receiverSlot || linked;
}

size_t buildRumbleReport(const Parser p, const uint16_t strong, const uint16_t weak,
                         const uint8_t seq, uint8_t* out, const size_t outCap) {
    FeedbackState fresh;
    fresh.strong = strong;
    fresh.weak = weak;
    return buildMergedRumbleReport(p, fresh, seq, out, outCap);
}

size_t buildMergedRumbleReport(const Parser p, FeedbackState& st, const uint8_t seq, uint8_t* out,
                               const size_t outCap) {
    switch (p) {
    case Parser::XINPUT_360:
        return detail::buildX360Rumble(st.strong, st.weak, out, outCap);
    case Parser::XINPUT_360_WIRELESS:
        return detail::buildX360WirelessRumble(st.strong, st.weak, out, outCap);
    case Parser::XBOX_ONE_GIP:
        return detail::buildGipRumble(seq, st.leftTrigger, st.rightTrigger, st.strong, st.weak, out,
                                      outCap);
    case Parser::DUALSHOCK4:
        return detail::buildDs4Rumble(st.strong, st.weak, out, outCap);
    case Parser::DUALSENSE:
        return detail::buildDs5Rumble(st, out, outCap);
    case Parser::SWITCH_PRO_USB:
    case Parser::SWITCH_N64_USB:
        return detail::buildSwitchRumble(st.strong, st.weak, seq, out, outCap);
    case Parser::STEAM_TRITON:
        return detail::buildTritonRumble(st.strong, st.weak, out, outCap);
    case Parser::STEAM_CONTROLLER:
    case Parser::STEAM_CONTROLLER_BLE:
    case Parser::STADIA:
    case Parser::GENERIC_HID_GAMEPAD:
    case Parser::NONE:
        return 0;
    }
    return 0;
}

size_t buildLightbarReport(const Parser p, FeedbackState& st, const uint8_t r, const uint8_t g,
                           const uint8_t b, uint8_t* out, const size_t outCap) {
    switch (p) {
    case Parser::DUALSHOCK4:
        return detail::buildDs4Lightbar(r, g, b, out, outCap);
    case Parser::DUALSENSE:
        return detail::buildDs5Lightbar(st, r, g, b, out, outCap);
    default:
        return 0;
    }
}

size_t buildPlayerLedsReport(const Parser p, const FeedbackState& st, const uint8_t ledMask,
                             const uint8_t seq, uint8_t* out, const size_t outCap) {
    switch (p) {
    case Parser::DUALSENSE:
        return detail::buildDs5PlayerLeds(st, ledMask, out, outCap);
    case Parser::SWITCH_PRO_USB:
    case Parser::SWITCH_N64_USB:
        return detail::buildSwitchPlayerLeds(ledMask, seq, out, outCap);
    default:
        return 0;
    }
}

OutputRoute outputRouteFor(const Parser p, const uint8_t epOut) {
    if (epOut != 0) return OutputRoute::INTERRUPT_OUT;
    const bool writesHidOutputReports = p == Parser::STEAM_TRITON;
    return writesHidOutputReports ? OutputRoute::CONTROL_SET_REPORT : OutputRoute::NONE;
}

OutputRoute endpointRouteFor(const uint8_t epOut) {
    return epOut != 0 ? OutputRoute::INTERRUPT_OUT : OutputRoute::NONE;
}

WriteVerdict writeVerdictOf(const OutputRoute route, const uint8_t epOut, const uint8_t* report,
                            const size_t n, const int32_t err, const int64_t atMs) {
    const bool builtAReport = n > 0 && report != nullptr;
    const bool hasARoute = route != OutputRoute::NONE;
    if (hasARoute && !builtAReport) return WriteVerdict{};
    WriteVerdict verdict;
    verdict.recorded = true;
    verdict.route = route;
    verdict.endpoint = route == OutputRoute::INTERRUPT_OUT ? epOut : 0;
    verdict.reportId = builtAReport ? report[0] : 0;
    verdict.ok = hasARoute && err == WRITE_OK;
    verdict.err = hasARoute ? err : WRITE_OK;
    verdict.atMs = atMs;
    return verdict;
}

#ifdef __ANDROID__
namespace {

constexpr const char* kLogTag = "SatelliteUsbParse";

inline void logInfo(const char* message) {
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "%s", message);
}

template <typename... Args> void logInfo(const char* fmt, const Args&... args) {
    __android_log_print(ANDROID_LOG_INFO, kLogTag, fmt, args...);
}

inline void logError(const char* message) {
    __android_log_print(ANDROID_LOG_ERROR, kLogTag, "%s", message);
}

template <typename... Args> void logError(const char* fmt, const Args&... args) {
    __android_log_print(ANDROID_LOG_ERROR, kLogTag, fmt, args...);
}

// WRITE_OK, WRITE_ERR_SHORT, or the errno the transfer failed with.
int32_t bulkWrite(const int fd, const uint8_t epOut, const uint8_t* data, const size_t len,
                  const unsigned timeoutMs) {
    if (epOut == 0) return EINVAL;
    struct usbdevfs_bulktransfer xfer = {};
    xfer.ep = epOut;
    xfer.len = (unsigned int)len;
    xfer.timeout = timeoutMs;
    xfer.data = (void*)data;
    blockingRegion("usb.bulk");
    const int n = ioctl(fd, USBDEVFS_BULK, &xfer);
    if (n < 0) {
        const int32_t err = errno;
        logError("USBDEVFS_BULK out to 0x%02X failed: %s", epOut, strerror(err));
        return err;
    }
    return (size_t)n == len ? WRITE_OK : WRITE_ERR_SHORT;
}

constexpr size_t kFeatureReportBytes = 64;
constexpr int kFeatureReportAttempts = 25;
constexpr int kFeatureReportOneAttempt = 1;
constexpr unsigned kFeatureReportRetryUs = 20000;
constexpr uint8_t kSteamFeatureReportId = 0;

// SET_REPORT(Feature), always a full 64-byte data stage: report id 0's payload as the 2015
// Steam Controller takes it, or, for a numbered report, the id byte and its payload, as hidapi
// sends one. EPIPE here is the wireless dongle under load, not a real failure; SDL and hid-steam
// both retry it rather than give up. hid-steam allows 50 tries; the cap is lower here so that even
// a wholly unresponsive device finishes init and teardown well inside the Kotlin side's 4s
// path-transition timeout.
int32_t sendFeatureReport(const int fd, const int interfaceNumber, const uint8_t reportId,
                          const uint8_t* data, const size_t len, const int attempts) {
    if (interfaceNumber < 0 || len > kFeatureReportBytes) return EINVAL;
    uint8_t buf[kFeatureReportBytes] = {};
    memcpy(buf, data, len);
    for (int attempt = 0; attempt < attempts; attempt++) {
        struct usbdevfs_ctrltransfer ct = {};
        ct.bRequestType = USB_REQUEST_TYPE_OUT_CLASS_INTERFACE;
        ct.bRequest = USB_REQUEST_SET_REPORT;
        ct.wValue = hidControlValue(HID_REPORT_TYPE_FEATURE, reportId);
        ct.wIndex = (uint16_t)interfaceNumber;
        ct.wLength = (uint16_t)sizeof(buf);
        ct.timeout = USB_CONTROL_TIMEOUT_MS;
        ct.data = buf;
        blockingRegion("usb.control");
        if (ioctl(fd, USBDEVFS_CONTROL, &ct) >= 0) return WRITE_OK;
        if (errno != EPIPE) break;
        usleep(kFeatureReportRetryUs);
    }
    const int32_t err = errno;
    logError("SET_REPORT 0x%02X to iface %d failed: %s", data[0], interfaceNumber, strerror(err));
    return err;
}

int32_t sendSteamFeatureReport(const int fd, const int interfaceNumber, const uint8_t* data,
                               const size_t len) {
    return sendFeatureReport(fd, interfaceNumber, kSteamFeatureReportId, data, len,
                             kFeatureReportAttempts);
}

int32_t sendTritonSetting(const int fd, const int interfaceNumber, const TritonSetting setting,
                          const int attempts) {
    uint8_t buf[TRITON_SETTINGS_REPORT_BYTES];
    const size_t n = buildTritonSettingsReport(setting, buf, sizeof(buf));
    return sendFeatureReport(fd, interfaceNumber, TRITON_SETTINGS_REPORT_ID, buf, n, attempts);
}

constexpr size_t kInitPacketMaxBytes = 16;
constexpr size_t kOutReportMaxBytes = 64;
constexpr unsigned kGipWriteTimeoutMs = 200;
constexpr unsigned kOutWriteTimeoutMs = 100;
constexpr unsigned kGipInterPacketUs = 10000;

bool runSteamQuietInit(const int fd, const int interfaceNumber, const int64_t atMs,
                       WriteVerdict& verdict) {
    uint8_t buf[kInitPacketMaxBytes];
    for (int i = 0;; i++) {
        const size_t n = buildSteamConfigPacket(SteamConfig::QUIET, i, buf, sizeof(buf));
        if (n == 0) break;
        const int32_t err = sendSteamFeatureReport(fd, interfaceNumber, buf, n);
        verdict = writeVerdictOf(OutputRoute::CONTROL_SET_REPORT, 0, buf, n, err, atMs);
        if (err != WRITE_OK) {
            logError("Steam Controller: quiet-mode packet %d failed", i);
            return false;
        }
    }
    logInfo("Steam Controller quiet-mode sequence sent");
    return true;
}

// SDL sends the lizard switch from its update loop and the IMU mode when sensors are enabled;
// both go out here so the pad streams motion and stops typing before the probe reads it.
bool runTritonQuietInit(const int fd, const int interfaceNumber, const int64_t atMs,
                        WriteVerdict& verdict) {
    const TritonSetting quiet[] = {TritonSetting::LIZARD_OFF, TritonSetting::RAW_IMU};
    for (const TritonSetting setting : quiet) {
        const int32_t err = sendTritonSetting(fd, interfaceNumber, setting, kFeatureReportAttempts);
        const uint8_t reportId[] = {TRITON_SETTINGS_REPORT_ID};
        verdict = writeVerdictOf(OutputRoute::CONTROL_SET_REPORT, 0, reportId, sizeof(reportId),
                                 err, atMs);
        if (err != WRITE_OK) {
            logError("Steam Controller (2026): setting %d failed", (int)setting);
            return false;
        }
    }
    logInfo("Steam Controller (2026) lizard mode off, raw IMU on");
    return true;
}

// One HID output report on the control pipe, its id the report's first byte, as hidapi writes one
// to an interface without an interrupt OUT endpoint.
int32_t writeHidOutputReport(const int fd, const int interfaceNumber, const uint8_t* buf,
                             const size_t n) {
    if (interfaceNumber < 0) return EINVAL;
    struct usbdevfs_ctrltransfer ct = {};
    ct.bRequestType = USB_REQUEST_TYPE_OUT_CLASS_INTERFACE;
    ct.bRequest = USB_REQUEST_SET_REPORT;
    ct.wValue = hidControlValue(HID_REPORT_TYPE_OUTPUT, buf[0]);
    ct.wIndex = (uint16_t)interfaceNumber;
    ct.wLength = (uint16_t)n;
    ct.timeout = USB_CONTROL_TIMEOUT_MS;
    ct.data = (void*)buf;
    blockingRegion("usb.control");
    if (ioctl(fd, USBDEVFS_CONTROL, &ct) >= 0) return WRITE_OK;
    const int32_t err = errno;
    logError("SET_REPORT(Output) 0x%02X to iface %d failed: %s", buf[0], interfaceNumber,
             strerror(err));
    return err;
}

int32_t writeRoutedReport(const OutputRoute route, const int fd, const int interfaceNumber,
                          const uint8_t epOut, const uint8_t* buf, const size_t n) {
    switch (route) {
    case OutputRoute::INTERRUPT_OUT:
        return bulkWrite(fd, epOut, buf, n, kOutWriteTimeoutMs);
    case OutputRoute::CONTROL_SET_REPORT:
        return writeHidOutputReport(fd, interfaceNumber, buf, n);
    case OutputRoute::NONE:
        return EINVAL;
    }
    return EINVAL;
}

// A built report written by its route, and the verdict; a report that built to nothing is no
// write.
WriteVerdict writeBuilt(const OutputRoute route, const int fd, const int interfaceNumber,
                        const uint8_t epOut, const uint8_t* buf, const size_t n,
                        const int64_t atMs) {
    if (n == 0) return WriteVerdict{};
    const int32_t err = writeRoutedReport(route, fd, interfaceNumber, epOut, buf, n);
    return writeVerdictOf(route, epOut, buf, n, err, atMs);
}

// GIP init: power-on tells the pad to start sending input reports; the rest of the sequence (LED,
// auth-done, and the S set-mode) starts the models the lone power-on left silent.
bool runGipInit(const int fd, const uint8_t epOut, const InitKind init, const int64_t atMs,
                WriteVerdict& verdict) {
    const OutputRoute route = endpointRouteFor(epOut);
    uint8_t buf[kInitPacketMaxBytes];
    for (int i = 0;; i++) {
        const size_t n = buildGipInitPacket(init, i, (uint8_t)i, buf, sizeof(buf));
        if (n == 0) break;
        const int32_t err = bulkWrite(fd, epOut, buf, n, kGipWriteTimeoutMs);
        verdict = writeVerdictOf(route, epOut, buf, n, err, atMs);
        const bool powerOnFailed = i == 0 && err != WRITE_OK;
        if (powerOnFailed) {
            logError("Xbox One power-on write failed");
            return false;
        }
        usleep(kGipInterPacketUs);
    }
    return true;
}

bool runSwitchProHandshake(const int, const uint8_t epOut, const int64_t atMs,
                           WriteVerdict& verdict) {
    // Nothing is sent when the pad is claimed: SwitchStart decides from what the pad sends, once
    // the poller reads the IN endpoint. Only the OUT endpoint is needed.
    if (epOut != 0) return true;
    uint8_t first[kOutReportMaxBytes];
    const size_t n = buildSwitchStartPacket(SwitchStartStep::HANDSHAKE, first, sizeof(first));
    verdict = writeVerdictOf(OutputRoute::NONE, 0, first, n, WRITE_OK, atMs);
    logError("Switch Pro: no OUT endpoint, cannot start");
    return false;
}

} // namespace

bool runSwitchStartStep(const int fd, const uint8_t epOut, const SwitchStartStep step,
                        const int64_t atMs, WriteVerdict& verdict) {
    uint8_t buf[kOutReportMaxBytes];
    const size_t n = buildSwitchStartPacket(step, buf, sizeof(buf));
    const int32_t err = bulkWrite(fd, epOut, buf, n, detail::switchStartWriteTimeoutMs(step));
    verdict = writeVerdictOf(OutputRoute::INTERRUPT_OUT, epOut, buf, n, err, atMs);
    const bool sent = err == WRITE_OK;
    if (!sent) logInfo("Switch Pro: %s failed (non-fatal)", detail::switchStartStepName(step));
    return sent;
}

// One OUT report, as built by the feedback builders: nothing to write is a refusal, not a no-op.
bool writeOutReport(const int fd, const uint8_t epOut, const uint8_t* buf, const size_t n) {
    if (n == 0) return false;
    return bulkWrite(fd, epOut, buf, n, kOutWriteTimeoutMs) == WRITE_OK;
}

bool runInit(const int fd, const int interfaceNumber, const uint8_t epOut, const InitKind init,
             const int64_t atMs, WriteVerdict& verdict) {
    switch (init) {
    case InitKind::NONE:
        return true;
    case InitKind::STEAM_QUIET:
        return runSteamQuietInit(fd, interfaceNumber, atMs, verdict);
    case InitKind::STEAM_TRITON_QUIET:
        return runTritonQuietInit(fd, interfaceNumber, atMs, verdict);
    case InitKind::XBOX_ONE_POWERON:
    case InitKind::XBOX_ONE_S:
        return runGipInit(fd, epOut, init, atMs, verdict);
    case InitKind::SWITCH_PRO_HANDSHAKE:
        return runSwitchProHandshake(fd, epOut, atMs, verdict);
    }
    return false;
}

void runTeardown(const int fd, const int interfaceNumber, const Parser p) {
    if (p != Parser::STEAM_CONTROLLER) return;
    uint8_t buf[kInitPacketMaxBytes];
    for (int i = 0;; i++) {
        const size_t n = buildSteamConfigPacket(SteamConfig::RESTORE, i, buf, sizeof(buf));
        if (n == 0) break;
        sendSteamFeatureReport(fd, interfaceNumber, buf, n);
    }
    logInfo("Steam Controller restored to stand-alone mode");
}

bool runReceiverStateRequest(const int fd, const int interfaceNumber, const Parser p) {
    uint8_t buf[kInitPacketMaxBytes];
    const size_t n = buildReceiverStateRequest(p, buf, sizeof(buf));
    if (n == 0) return false;
    return sendSteamFeatureReport(fd, interfaceNumber, buf, n) == WRITE_OK;
}

bool runSettingsRefresh(const int fd, const int interfaceNumber, const Parser p) {
    if (p != Parser::STEAM_TRITON) return false;
    return sendTritonSetting(fd, interfaceNumber, TritonSetting::LIZARD_OFF,
                             kFeatureReportOneAttempt) == WRITE_OK;
}

WriteVerdict runMergedRumble(const int fd, const int interfaceNumber, const uint8_t epOut,
                             const Parser p, FeedbackState& st, const uint8_t seq,
                             const int64_t atMs) {
    const OutputRoute route = outputRouteFor(p, epOut);
    uint8_t buf[kOutReportMaxBytes];
    if (route == OutputRoute::NONE) {
        FeedbackState unsent = st;
        const size_t n = buildMergedRumbleReport(p, unsent, seq, buf, sizeof(buf));
        return writeVerdictOf(route, epOut, buf, n, WRITE_OK, atMs);
    }
    const size_t n = buildMergedRumbleReport(p, st, seq, buf, sizeof(buf));
    return writeBuilt(route, fd, interfaceNumber, epOut, buf, n, atMs);
}

WriteVerdict runLightbar(const int fd, const uint8_t epOut, const Parser p, FeedbackState& st,
                         const uint8_t r, const uint8_t g, const uint8_t b, const int64_t atMs) {
    const OutputRoute route = endpointRouteFor(epOut);
    uint8_t buf[kOutReportMaxBytes];
    if (route == OutputRoute::NONE) {
        FeedbackState unsent = st;
        const size_t n = buildLightbarReport(p, unsent, r, g, b, buf, sizeof(buf));
        return writeVerdictOf(route, epOut, buf, n, WRITE_OK, atMs);
    }
    const size_t n = buildLightbarReport(p, st, r, g, b, buf, sizeof(buf));
    return writeBuilt(route, fd, -1, epOut, buf, n, atMs);
}

WriteVerdict runPlayerLeds(const int fd, const uint8_t epOut, const Parser p,
                           const FeedbackState& st, const uint8_t ledMask, const uint8_t seq,
                           const int64_t atMs) {
    const OutputRoute route = endpointRouteFor(epOut);
    uint8_t buf[kOutReportMaxBytes];
    const size_t n = buildPlayerLedsReport(p, st, ledMask, seq, buf, sizeof(buf));
    if (route == OutputRoute::NONE) return writeVerdictOf(route, epOut, buf, n, WRITE_OK, atMs);
    return writeBuilt(route, fd, -1, epOut, buf, n, atMs);
}

WriteVerdict runTriggerEffects(const int fd, const uint8_t epOut, const Parser p,
                               const FeedbackState& st,
                               const uint8_t left[TRIGGER_EFFECT_BLOCK_LEN],
                               const uint8_t right[TRIGGER_EFFECT_BLOCK_LEN], const int64_t atMs) {
    const OutputRoute route = endpointRouteFor(epOut);
    uint8_t buf[kOutReportMaxBytes];
    const size_t n = buildTriggerEffectsReport(p, st, left, right, buf, sizeof(buf));
    if (route == OutputRoute::NONE) return writeVerdictOf(route, epOut, buf, n, WRITE_OK, atMs);
    return writeBuilt(route, fd, -1, epOut, buf, n, atMs);
}

WriteVerdict runMicMuteLed(const int fd, const uint8_t epOut, const Parser p, FeedbackState& st,
                           const uint8_t state, const int64_t atMs) {
    const OutputRoute route = endpointRouteFor(epOut);
    uint8_t buf[kOutReportMaxBytes];
    if (route == OutputRoute::NONE) {
        FeedbackState unsent = st;
        const size_t n = buildMicMuteLedReport(p, unsent, state, buf, sizeof(buf));
        return writeVerdictOf(route, epOut, buf, n, WRITE_OK, atMs);
    }
    const size_t n = buildMicMuteLedReport(p, st, state, buf, sizeof(buf));
    return writeBuilt(route, fd, -1, epOut, buf, n, atMs);
}
#endif

} // namespace usbparsers
