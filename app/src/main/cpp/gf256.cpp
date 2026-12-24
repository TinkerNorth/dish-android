// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "gf256.h"

#if defined(__ARM_NEON)
#include <arm_neon.h>
#elif defined(__SSSE3__)
#include <tmmintrin.h>
#endif

namespace dish_gf {

namespace {

constexpr size_t LANE_BYTES = 16;
constexpr size_t NIBBLE_VALUES = 16;

// factor * n and factor * (n << 4) for every nibble n: a product is the sum of the two halves.
struct NibbleProducts {
    alignas(LANE_BYTES) std::array<uint8_t, NIBBLE_VALUES> low{};
    alignas(LANE_BYTES) std::array<uint8_t, NIBBLE_VALUES> high{};
};

constexpr std::array<NibbleProducts, FIELD_SIZE> makeNibbleProducts() noexcept {
    std::array<NibbleProducts, FIELD_SIZE> all{};
    for (size_t factor = 0; factor < FIELD_SIZE; ++factor) {
        for (size_t n = 0; n < NIBBLE_VALUES; ++n) {
            const auto f = static_cast<uint8_t>(factor);
            all[factor].low[n] = mul(f, static_cast<uint8_t>(n));
            all[factor].high[n] = mul(f, static_cast<uint8_t>(n << 4U));
        }
    }
    return all;
}

constexpr std::array<NibbleProducts, FIELD_SIZE> PRODUCTS = makeNibbleProducts();

#if defined(__aarch64__) && defined(__ARM_NEON)
constexpr const char* KERNEL = "neon64";

size_t addScaledLanes(uint8_t* target, const uint8_t* source, const NibbleProducts& p,
                      const size_t len) noexcept {
    const uint8x16_t low = vld1q_u8(p.low.data());
    const uint8x16_t high = vld1q_u8(p.high.data());
    const uint8x16_t nibble = vdupq_n_u8(0x0F);
    size_t i = 0;
    for (; i + LANE_BYTES <= len; i += LANE_BYTES) {
        const uint8x16_t in = vld1q_u8(source + i);
        const uint8x16_t product =
            veorq_u8(vqtbl1q_u8(low, vandq_u8(in, nibble)), vqtbl1q_u8(high, vshrq_n_u8(in, 4)));
        vst1q_u8(target + i, veorq_u8(vld1q_u8(target + i), product));
    }
    return i;
}
#elif defined(__ARM_NEON)
constexpr const char* KERNEL = "neon32";

size_t addScaledLanes(uint8_t* target, const uint8_t* source, const NibbleProducts& p,
                      const size_t len) noexcept {
    const uint8x8x2_t low = {{vld1_u8(p.low.data()), vld1_u8(p.low.data() + 8)}};
    const uint8x8x2_t high = {{vld1_u8(p.high.data()), vld1_u8(p.high.data() + 8)}};
    const uint8x8_t nibble = vdup_n_u8(0x0F);
    size_t i = 0;
    for (; i + LANE_BYTES <= len; i += LANE_BYTES) {
        const uint8x16_t in = vld1q_u8(source + i);
        const uint8x8_t first = vget_low_u8(in);
        const uint8x8_t second = vget_high_u8(in);
        const uint8x8_t a =
            veor_u8(vtbl2_u8(low, vand_u8(first, nibble)), vtbl2_u8(high, vshr_n_u8(first, 4)));
        const uint8x8_t b =
            veor_u8(vtbl2_u8(low, vand_u8(second, nibble)), vtbl2_u8(high, vshr_n_u8(second, 4)));
        vst1q_u8(target + i, veorq_u8(vld1q_u8(target + i), vcombine_u8(a, b)));
    }
    return i;
}
#elif defined(__SSSE3__)
constexpr const char* KERNEL = "ssse3";

size_t addScaledLanes(uint8_t* target, const uint8_t* source, const NibbleProducts& p,
                      const size_t len) noexcept {
    const __m128i low = _mm_load_si128(reinterpret_cast<const __m128i*>(p.low.data()));
    const __m128i high = _mm_load_si128(reinterpret_cast<const __m128i*>(p.high.data()));
    const __m128i nibble = _mm_set1_epi8(0x0F);
    size_t i = 0;
    for (; i + LANE_BYTES <= len; i += LANE_BYTES) {
        const __m128i in = _mm_loadu_si128(reinterpret_cast<const __m128i*>(source + i));
        const __m128i upper = _mm_and_si128(_mm_srli_epi64(in, 4), nibble);
        const __m128i product = _mm_xor_si128(_mm_shuffle_epi8(low, _mm_and_si128(in, nibble)),
                                              _mm_shuffle_epi8(high, upper));
        auto* out = reinterpret_cast<__m128i*>(target + i);
        _mm_storeu_si128(out, _mm_xor_si128(_mm_loadu_si128(out), product));
    }
    return i;
}
#else
constexpr const char* KERNEL = "portable";

size_t addScaledLanes(uint8_t*, const uint8_t*, const NibbleProducts&, const size_t) noexcept {
    return 0;
}
#endif

void addScaledBytes(uint8_t* target, const uint8_t* source, const NibbleProducts& p,
                    const size_t from, const size_t len) noexcept {
    for (size_t i = from; i < len; ++i) {
        const uint8_t in = source[i];
        target[i] = static_cast<uint8_t>(uint32_t{target[i]} ^ p.low[in & 0x0FU] ^
                                         p.high[uint32_t{in} >> 4U]);
    }
}

} // namespace

void addScaled(uint8_t* target, const uint8_t* source, const uint8_t factor,
               const size_t len) noexcept {
    if (factor == 0) return;
    const NibbleProducts& p = PRODUCTS[factor];
    addScaledBytes(target, source, p, addScaledLanes(target, source, p, len), len);
}

void addScaledPortable(uint8_t* target, const uint8_t* source, const uint8_t factor,
                       const size_t len) noexcept {
    if (factor == 0) return;
    addScaledBytes(target, source, PRODUCTS[factor], 0, len);
}

const char* kernelName() noexcept { return KERNEL; }

} // namespace dish_gf
