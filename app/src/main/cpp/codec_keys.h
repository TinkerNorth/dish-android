// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string_view>

// What the chip makers' own decoders are told, beyond Android's documented keys, to answer each
// frame before the next one comes. docs/ARCHITECTURE.md ("Watching a PC") names the source of each.
namespace dish_screen {

struct VendorKey {
    // The start of the names of the decoders that know the key.
    std::string_view decoder;
    const char* key;
    int32_t value;
};

inline constexpr std::array<VendorKey, 28> VENDOR_KEYS = {{
    {"c2.qti.", "vendor.qti-ext-dec-low-latency.enable", 1},
    {"OMX.qcom.", "vendor.qti-ext-dec-low-latency.enable", 1},
    {"c2.qti.", "vendor.qti-ext-dec-picture-order.enable", 1},
    {"OMX.qcom.", "vendor.qti-ext-dec-picture-order.enable", 1},
    {"c2.exynos.", "vendor.rtc-ext-dec-low-latency.enable", 1},
    {"OMX.Exynos.", "vendor.rtc-ext-dec-low-latency.enable", 1},
    {"c2.sec.", "vendor.rtc-ext-dec-low-latency.enable", 1},
    {"OMX.MTK.", "vdec-lowlatency", 1},
    {"c2.mtk.", "vendor.mtk.vdec.low.latency.mode", 1},
    {"c2.mtk.", "vdec-lowlatency", 1},
    {"c2.mtk.", "vendor.mtk-codec2.low-latency-mode", 1},
    {"c2.mtk.", "vendor.mtk-codec2.game-mode", 1},
    {"OMX.amlogic.", "vendor.low-latency.enable", 1},
    {"OMX.amlogic.", "vdec-lowlatency", 1},
    {"c2.amlogic.avc.", "vendor.low-latency.enable", 1},
    {"c2.amlogic.avc.", "vdec-lowlatency", 1},
    {"c2.amlogic.av1.", "vendor.low-latency.enable", 1},
    {"c2.amlogic.av1.", "vdec-lowlatency", 1},
    {"OMX.Nvidia.", "vendor.low-latency.enable", 1},
    {"c2.nvidia.", "vendor.low-latency.enable", 1},
    {"c2.rk.", "vendor.low-latency.enable", 1},
    {"OMX.rk.", "vendor.low-latency.enable", 1},
    {"c2.brcm.", "vendor.low-latency.enable", 1},
    {"c2.img.", "vendor.low-latency.enable", 1},
    {"OMX.hisi.", "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1},
    {"OMX.hisi.", "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-rdy", -1},
    {"c2.hisi.", "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1},
    {"c2.hisi.", "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-rdy", -1},
}};

constexpr char asciiLower(const char c) noexcept {
    return c >= 'A' && c <= 'Z' ? static_cast<char>(c + ('a' - 'A')) : c;
}

constexpr bool startsWithIgnoreCase(const std::string_view name,
                                    const std::string_view start) noexcept {
    if (name.size() < start.size()) return false;
    for (size_t i = 0; i < start.size(); ++i) {
        if (asciiLower(name[i]) != asciiLower(start[i])) return false;
    }
    return true;
}

constexpr bool isKnownTo(const VendorKey& key, const std::string_view decoderName) noexcept {
    return startsWithIgnoreCase(decoderName, key.decoder);
}

// Android hands a decoder the keys that begin with `vendor.` from Android 8 on; the others are read
// by the maker's own changes to it, on any version.
inline constexpr int FIRST_API_WITH_VENDOR_KEYS = 26;

constexpr bool isGivenTo(const VendorKey& key, const std::string_view decoderName,
                         const int apiLevel) noexcept {
    return isKnownTo(key, decoderName) &&
           (apiLevel >= FIRST_API_WITH_VENDOR_KEYS || !startsWithIgnoreCase(key.key, "vendor."));
}

// How much is asked of a decoder when it is started: everything first, then dropping the operating
// rate before giving up low-latency or vendor keys, and finally bare format keys without a large
// max-input-size ceiling.
enum class Eagerness : uint8_t {
    VendorOperatingRate,
    Vendor,
    PlatformOperatingRate,
    Platform,
    Plain,
};

struct EagernessFlags {
    bool maxInputSize = false;
    bool platformLowLatency = false;
    bool operatingRate = false;
    bool vendorKeys = false;
};

constexpr EagernessFlags flagsOf(const Eagerness eagerness) noexcept {
    switch (eagerness) {
    case Eagerness::VendorOperatingRate:
        return {true, true, true, true};
    case Eagerness::Vendor:
        return {true, true, false, true};
    case Eagerness::PlatformOperatingRate:
        return {true, true, true, false};
    case Eagerness::Platform:
        return {true, true, false, false};
    case Eagerness::Plain:
        return {false, false, false, false};
    }
    return {};
}

constexpr bool hasVendorKeys(const std::string_view decoderName, const int apiLevel) noexcept {
    for (const VendorKey& key : VENDOR_KEYS) {
        if (isGivenTo(key, decoderName, apiLevel)) return true;
    }
    return false;
}

// The ways a decoder is started, in order. One that cannot be given a maker's key has nothing to
// gain from being asked for them.
constexpr uint32_t startsOf(const std::string_view decoderName, const int apiLevel) noexcept {
    return hasVendorKeys(decoderName, apiLevel) ? 4U : 3U;
}

constexpr Eagerness eagernessAt(const std::string_view decoderName, const uint32_t step,
                                const int apiLevel) noexcept {
    if (hasVendorKeys(decoderName, apiLevel)) {
        switch (step) {
        case 0:
            return Eagerness::VendorOperatingRate;
        case 1:
            return Eagerness::Vendor;
        case 2:
            return Eagerness::Platform;
        default:
            return Eagerness::Plain;
        }
    }
    switch (step) {
    case 0:
        return Eagerness::PlatformOperatingRate;
    case 1:
        return Eagerness::Platform;
    default:
        return Eagerness::Plain;
    }
}

// Short.MAX_VALUE asks the VPU for maximum clock/throughput; decoders that reject it step down
// automatically via the Eagerness fallback ladder (VendorOperatingRate -> Vendor -> Platform).
inline constexpr int32_t MAX_OPERATING_RATE = 32767;

constexpr int32_t operatingRateFor(const int32_t framesPerSecond) noexcept {
    if (framesPerSecond <= 0) return 0;
    return MAX_OPERATING_RATE;
}

// Explicit SDR and HDR10 colour keys matching Android MediaFormat and protocol contract.
inline constexpr int32_t COLOR_STANDARD_BT709 = 1;
inline constexpr int32_t COLOR_STANDARD_BT2020 = 6;
inline constexpr int32_t COLOR_RANGE_LIMITED = 2;
inline constexpr int32_t COLOR_TRANSFER_SDR_VIDEO = 3;
inline constexpr int32_t COLOR_TRANSFER_ST2084 = 6;
inline constexpr int32_t DATA_SPACE_BT709 = 281083904;
// STANDARD_BT2020 (6 << 16) | TRANSFER_ST2084 (7 << 22) | RANGE_LIMITED (2 << 27) = 0x11C60000.
inline constexpr int32_t DATA_SPACE_BT2020_PQ = 298188800;
inline constexpr int FIRST_API_WITH_HDR10_FORMAT = 24;
inline constexpr int FIRST_API_WITH_DATASPACE = 28;

struct ColorFormatKeys {
    int32_t standard = COLOR_STANDARD_BT709;
    int32_t range = COLOR_RANGE_LIMITED;
    int32_t transfer = COLOR_TRANSFER_SDR_VIDEO;
    int32_t dataSpace = DATA_SPACE_BT709;
};

constexpr ColorFormatKeys colorFormatFor(const bool hdr10, const int apiLevel) noexcept {
    if (hdr10 && apiLevel >= FIRST_API_WITH_HDR10_FORMAT) {
        return {COLOR_STANDARD_BT2020, COLOR_RANGE_LIMITED, COLOR_TRANSFER_ST2084,
                DATA_SPACE_BT2020_PQ};
    }
    return {COLOR_STANDARD_BT709, COLOR_RANGE_LIMITED, COLOR_TRANSFER_SDR_VIDEO, DATA_SPACE_BT709};
}

// The decoders that are not told Android's own `low-latency`. Amlogic HEVC and Realtek start with
// it and then show little or nothing, which costs a viewer two seconds to notice; HiSilicon's
// refuses to start with it, and would then start without its own keys too.
inline constexpr std::array<std::string_view, 7> NO_LOW_LATENCY = {
    "c2.amlogic.hevc.", "c2.realtek.", "OMX.realtek.", "OMX.RTK.",
    "c2.rtk.",          "OMX.hisi.",   "c2.hisi."};

// Whether the decoder is told Android's own `low-latency`.
constexpr bool takesLowLatency(const std::string_view decoderName) noexcept {
    for (const std::string_view start : NO_LOW_LATENCY) {
        if (startsWithIgnoreCase(decoderName, start)) return false;
    }
    return true;
}

} // namespace dish_screen
