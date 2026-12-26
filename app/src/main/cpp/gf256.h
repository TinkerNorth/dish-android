// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

// The field the media lane's parity is computed in: GF(2^8) with x^8+x^4+x^3+x^2+1 (0x11D).
namespace dish_gf {

inline constexpr uint32_t POLYNOMIAL = 0x11D;
inline constexpr size_t FIELD_SIZE = 256;
inline constexpr size_t GROUP_ORDER = 255;

struct LogTables {
    // Twice around, so a sum of two logarithms needs no reduction.
    std::array<uint8_t, GROUP_ORDER * 2> exp{};
    std::array<uint8_t, FIELD_SIZE> log{};
};

constexpr LogTables makeLogTables() noexcept {
    LogTables t{};
    uint32_t x = 1;
    for (size_t i = 0; i < GROUP_ORDER; ++i) {
        t.exp[i] = static_cast<uint8_t>(x);
        t.exp[i + GROUP_ORDER] = static_cast<uint8_t>(x);
        t.log[x] = static_cast<uint8_t>(i);
        x <<= 1U;
        if (x >= FIELD_SIZE) x ^= POLYNOMIAL;
    }
    return t;
}

inline constexpr LogTables LOGS = makeLogTables();

constexpr uint8_t mul(const uint8_t a, const uint8_t b) noexcept {
    if (a == 0 || b == 0) return 0;
    const size_t sum = size_t{LOGS.log[a]} + LOGS.log[b];
    return LOGS.exp[sum];
}

// `a` is never 0.
constexpr uint8_t inverse(const uint8_t a) noexcept { return LOGS.exp[GROUP_ORDER - LOGS.log[a]]; }

// target[i] ^= factor * source[i], sixteen bytes at a time where the processor can.
void addScaled(uint8_t* target, const uint8_t* source, uint8_t factor, size_t len) noexcept;

// The same in portable code, which every other form is held to.
void addScaledPortable(uint8_t* target, const uint8_t* source, uint8_t factor, size_t len) noexcept;

// Which form addScaled takes in this build.
const char* kernelName() noexcept;

} // namespace dish_gf
