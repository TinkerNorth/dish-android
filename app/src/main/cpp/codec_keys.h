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

inline constexpr std::array<VendorKey, 7> VENDOR_KEYS = {{
    {"c2.qti.", "vendor.qti-ext-dec-low-latency.enable", 1},
    {"OMX.qcom.", "vendor.qti-ext-dec-low-latency.enable", 1},
    {"c2.qti.", "vendor.qti-ext-dec-picture-order.enable", 1},
    {"OMX.qcom.", "vendor.qti-ext-dec-picture-order.enable", 1},
    {"c2.exynos.", "vendor.rtc-ext-dec-low-latency.enable", 1},
    {"OMX.Exynos.", "vendor.rtc-ext-dec-low-latency.enable", 1},
    {"OMX.MTK.", "vdec-lowlatency", 1},
}};

constexpr bool isKnownTo(const VendorKey& key, const std::string_view decoderName) noexcept {
    return decoderName.substr(0, key.decoder.size()) == key.decoder;
}

} // namespace dish_screen
