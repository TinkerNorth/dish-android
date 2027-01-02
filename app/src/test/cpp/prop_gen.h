// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <cstdint>
#include <cstdlib>

namespace dish_prop {

// Zero-dependency SplitMix64 generator for deterministic stateful property & model-checking tests
// (default seed 0x5EED2027, overridable via DISH_PROP_SEED).
struct PropGen {
    uint64_t state;

    explicit PropGen(uint64_t seed = defaultSeed()) noexcept : state(seed) {}

    static uint64_t defaultSeed() noexcept {
        if (const char* env = std::getenv("DISH_PROP_SEED"); env != nullptr && env[0] != '\0') {
            char* end = nullptr;
            const unsigned long long parsed = std::strtoull(env, &end, 0);
            if (end != env && *end == '\0') return static_cast<uint64_t>(parsed);
        }
        return 0x5EED2027ULL;
    }

    uint64_t nextU64() noexcept {
        uint64_t z = (state += 0x9E3779B97F4A7C15ULL);
        z = (z ^ (z >> 30U)) * 0xBF58476D1CE4E5B9ULL;
        z = (z ^ (z >> 27U)) * 0x94D049BB133111EBULL;
        return z ^ (z >> 31U);
    }

    uint32_t nextU32() noexcept { return static_cast<uint32_t>(nextU64() >> 32U); }

    uint8_t nextByte() noexcept { return static_cast<uint8_t>(nextU64() & 0xFFU); }

    bool nextBool() noexcept { return (nextU64() & 1ULL) != 0ULL; }

    size_t nextRange(const size_t bound) noexcept {
        return bound == 0 ? 0 : static_cast<size_t>(nextU64() % bound);
    }
};

} // namespace dish_prop
