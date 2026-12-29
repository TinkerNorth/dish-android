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
// device identity tables and family dispatch; USB I/O lives in usb_parser_io.cpp over UsbTransport.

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

uint32_t modelCapabilities(const uint16_t vid, const uint16_t pid) {
    uint32_t mask = 0U;
    if (isVerifiedFastLane(vid, pid)) mask |= MODEL_CAP_FAST_LANE;
    if (modelExpectsFrameworkGamepad(vid, pid)) mask |= MODEL_CAP_EXPECTS_FRAMEWORK_GAMEPAD;
    if (modelHasExtendedButtons(vid, pid)) mask |= MODEL_CAP_EXTENDED_BUTTONS;
    const uint32_t trackpads = static_cast<uint32_t>(modelSteamTrackpads(vid, pid)) & 0x3U;
    mask |= trackpads << MODEL_CAP_STEAM_TRACKPADS_SHIFT;
    const KnownDevice* const k = lookupModel(vid, pid);
    if (k == nullptr) return mask;
    const Parser p = k->parser;
    if (parserHasImu(p)) mask |= MODEL_CAP_IMU;
    if (parserHasRumble(p)) mask |= MODEL_CAP_RUMBLE;
    if (parserHasLightbar(p)) mask |= MODEL_CAP_LIGHTBAR;
    if (parserHasPlayerLeds(p)) mask |= MODEL_CAP_PLAYER_LEDS;
    if (parserHasTriggerEffects(p)) mask |= MODEL_CAP_TRIGGER_EFFECTS;
    if (parserHasMicMuteLed(p)) mask |= MODEL_CAP_MIC_MUTE_LED;
    if (parserHasHapticLanes(p)) mask |= MODEL_CAP_HAPTIC_LANES;
    if (parserHasTriggerRumble(p)) mask |= MODEL_CAP_TRIGGER_RUMBLE;
    if (parserHasTouchpad(p)) mask |= MODEL_CAP_TOUCHPAD;
    if (parserFrameworkRumbleUnreliable(p)) mask |= MODEL_CAP_FRAMEWORK_RUMBLE_UNRELIABLE;
    return mask;
}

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

} // namespace usbparsers
