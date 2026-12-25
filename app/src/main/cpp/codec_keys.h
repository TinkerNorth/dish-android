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

inline constexpr std::array<VendorKey, 13> VENDOR_KEYS = {{
    {"c2.qti.", "vendor.qti-ext-dec-low-latency.enable", 1},
    {"OMX.qcom.", "vendor.qti-ext-dec-low-latency.enable", 1},
    {"c2.qti.", "vendor.qti-ext-dec-picture-order.enable", 1},
    {"OMX.qcom.", "vendor.qti-ext-dec-picture-order.enable", 1},
    {"c2.exynos.", "vendor.rtc-ext-dec-low-latency.enable", 1},
    {"OMX.Exynos.", "vendor.rtc-ext-dec-low-latency.enable", 1},
    {"OMX.MTK.", "vdec-lowlatency", 1},
    {"c2.mtk.", "vendor.mtk-codec2.low-latency-mode", 1},
    {"c2.mtk.", "vendor.mtk-codec2.game-mode", 1},
    {"OMX.amlogic.", "vendor.low-latency.enable", 1},
    {"OMX.amlogic.", "vdec-lowlatency", 1},
    {"OMX.hisi.", "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1},
    {"OMX.hisi.", "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-rdy", -1},
}};

constexpr bool startsWith(const std::string_view name, const std::string_view start) {
    return name.substr(0, start.size()) == start;
}

constexpr bool isKnownTo(const VendorKey& key, const std::string_view decoderName) {
    return startsWith(decoderName, key.decoder);
}

// Android hands a decoder the keys that begin with `vendor.` from Android 8 on; the others are read
// by the maker's own changes to it, on any version.
inline constexpr int FIRST_API_WITH_VENDOR_KEYS = 26;

constexpr bool isGivenTo(const VendorKey& key, const std::string_view decoderName,
                         const int apiLevel) {
    return isKnownTo(key, decoderName) &&
           (apiLevel >= FIRST_API_WITH_VENDOR_KEYS || !startsWith(key.key, "vendor."));
}

// How much is asked of a decoder when it is started: everything first, and less when it would not
// start so or showed nothing.
enum class Eagerness : uint8_t { Vendor, Platform, Plain };

// The ways a decoder is started, in order. One that cannot be given a maker's key has nothing to
// gain from being asked for them.
constexpr uint32_t startsOf(const std::string_view decoderName, const int apiLevel) {
    for (const VendorKey& key : VENDOR_KEYS) {
        if (isGivenTo(key, decoderName, apiLevel)) return 3;
    }
    return 2;
}
constexpr Eagerness eagernessAt(const std::string_view decoderName, const uint32_t step,
                                const int apiLevel) {
    return static_cast<Eagerness>(step + 3 - startsOf(decoderName, apiLevel));
}

// The decoders that are not told Android's own `low-latency`. The first three are reported to start
// with it and then show little or nothing, which costs a viewer two seconds to notice; HiSilicon's
// refuses to start with it, and would then start without its own keys too.
inline constexpr std::array<std::string_view, 4> NO_LOW_LATENCY = {
    "c2.amlogic.hevc.", "c2.realtek.", "OMX.realtek.", "OMX.hisi."};

// Whether the decoder is told Android's own `low-latency`.
constexpr bool takesLowLatency(const std::string_view decoderName) {
    for (const std::string_view start : NO_LOW_LATENCY) {
        if (startsWith(decoderName, start)) return false;
    }
    return true;
}

} // namespace dish_screen
