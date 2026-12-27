// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "moonlight_crypto.h"

#include <cstring>

#include "bits.h"

namespace dish_moonlight {

namespace {

// Standard NIST FIPS 197 AES S-box.
constexpr uint8_t SBOX[256] = {
    0x63, 0x7c, 0x77, 0x7b, 0xf2, 0x6b, 0x6f, 0xc5, 0x30, 0x01, 0x67, 0x2b, 0xfe, 0xd7, 0xab, 0x76,
    0xca, 0x82, 0xc9, 0x7d, 0xfa, 0x59, 0x47, 0xf0, 0xad, 0xd4, 0xa2, 0xaf, 0x9c, 0xa4, 0x72, 0xc0,
    0xb7, 0xfd, 0x93, 0x26, 0x36, 0x3f, 0xf7, 0xcc, 0x34, 0xa5, 0xe5, 0xf1, 0x71, 0xd8, 0x31, 0x15,
    0x04, 0xc7, 0x23, 0xc3, 0x18, 0x96, 0x05, 0x9a, 0x07, 0x12, 0x80, 0xe2, 0xeb, 0x27, 0xb2, 0x75,
    0x09, 0x83, 0x2c, 0x1a, 0x1b, 0x6e, 0x5a, 0xa0, 0x52, 0x3b, 0xd6, 0xb3, 0x29, 0xe3, 0x2f, 0x84,
    0x53, 0xd1, 0x00, 0xed, 0x20, 0xfc, 0xb1, 0x5b, 0x6a, 0xcb, 0xbe, 0x39, 0x4a, 0x4c, 0x58, 0xcf,
    0xd0, 0xef, 0xaa, 0xfb, 0x43, 0x4d, 0x33, 0x85, 0x45, 0xf9, 0x02, 0x7f, 0x50, 0x3c, 0x9f, 0xa8,
    0x51, 0xa3, 0x40, 0x8f, 0x92, 0x9d, 0x38, 0xf5, 0xbc, 0xb6, 0xda, 0x21, 0x10, 0xff, 0xf3, 0xd2,
    0xcd, 0x0c, 0x13, 0xec, 0x5f, 0x97, 0x44, 0x17, 0xc4, 0xa7, 0x7e, 0x3d, 0x64, 0x5d, 0x19, 0x73,
    0x60, 0x81, 0x4f, 0xdc, 0x22, 0x2a, 0x90, 0x88, 0x46, 0xee, 0xb8, 0x14, 0xde, 0x5e, 0x0b, 0xdb,
    0xe0, 0x32, 0x3a, 0x0a, 0x49, 0x06, 0x24, 0x5c, 0xc2, 0xd3, 0xac, 0x62, 0x91, 0x95, 0xe4, 0x79,
    0xe7, 0xc8, 0x37, 0x6d, 0x8d, 0xd5, 0x4e, 0xa9, 0x6c, 0x56, 0xf4, 0xea, 0x65, 0x7a, 0xae, 0x08,
    0xba, 0x78, 0x25, 0x2e, 0x1c, 0xa6, 0xb4, 0xc6, 0xe8, 0xdd, 0x74, 0x1f, 0x4b, 0xbd, 0x8b, 0x8a,
    0x70, 0x3e, 0xb5, 0x66, 0x48, 0x03, 0xf6, 0x0e, 0x61, 0x35, 0x57, 0xb9, 0x86, 0xc1, 0x1d, 0x9e,
    0xe1, 0xf8, 0x98, 0x11, 0x69, 0xd9, 0x8e, 0x94, 0x9b, 0x1e, 0x87, 0xe9, 0xce, 0x55, 0x28, 0xdf,
    0x8c, 0xa1, 0x89, 0x0d, 0xbf, 0xe6, 0x42, 0x68, 0x41, 0x99, 0x2d, 0x0f, 0xb0, 0x54, 0xbb, 0x16,
};

// Standard NIST FIPS 197 AES Inverse S-box.
constexpr uint8_t INV_SBOX[256] = {
    0x52, 0x09, 0x6a, 0xd5, 0x30, 0x36, 0xa5, 0x38, 0xbf, 0x40, 0xa3, 0x9e, 0x81, 0xf3, 0xd7, 0xfb,
    0x7c, 0xe3, 0x39, 0x82, 0x9b, 0x2f, 0xff, 0x87, 0x34, 0x8e, 0x43, 0x44, 0xc4, 0xde, 0xe9, 0xcb,
    0x54, 0x7b, 0x94, 0x32, 0xa6, 0xc2, 0x23, 0x3d, 0xee, 0x4c, 0x95, 0x0b, 0x42, 0xfa, 0xc3, 0x4e,
    0x08, 0x2e, 0xa1, 0x66, 0x28, 0xd9, 0x24, 0xb2, 0x76, 0x5b, 0xa2, 0x49, 0x6d, 0x8b, 0xd1, 0x25,
    0x72, 0xf8, 0xf6, 0x64, 0x86, 0x68, 0x98, 0x16, 0xd4, 0xa4, 0x5c, 0xcc, 0x5d, 0x65, 0xb6, 0x92,
    0x6c, 0x70, 0x48, 0x50, 0xfd, 0xed, 0xb9, 0xda, 0x5e, 0x15, 0x46, 0x57, 0xa7, 0x8d, 0x9d, 0x84,
    0x90, 0xd8, 0xab, 0x00, 0x8c, 0xbc, 0xd3, 0x0a, 0xf7, 0xe4, 0x58, 0x05, 0xb8, 0xb3, 0x45, 0x06,
    0xd0, 0x2c, 0x1e, 0x8f, 0xca, 0x3f, 0x0f, 0x02, 0xc1, 0xaf, 0xbd, 0x03, 0x01, 0x13, 0x8a, 0x6b,
    0x3a, 0x91, 0x11, 0x41, 0x4f, 0x67, 0xdc, 0xea, 0x97, 0xf2, 0xcf, 0xce, 0xf0, 0xb4, 0xe6, 0x73,
    0x96, 0xac, 0x74, 0x22, 0xe7, 0xad, 0x35, 0x85, 0xe2, 0xf9, 0x37, 0xe8, 0x1c, 0x75, 0xdf, 0x6e,
    0x47, 0xf1, 0x1a, 0x71, 0x1d, 0x29, 0xc5, 0x89, 0x6f, 0xb7, 0x62, 0x0e, 0xaa, 0x18, 0xbe, 0x1b,
    0xfc, 0x56, 0x3e, 0x4b, 0xc6, 0xd2, 0x79, 0x20, 0x9a, 0xdb, 0xc0, 0xfe, 0x78, 0xcd, 0x5a, 0xf4,
    0x1f, 0xdd, 0xa8, 0x33, 0x88, 0x07, 0xc7, 0x31, 0xb1, 0x12, 0x10, 0x59, 0x27, 0x80, 0xec, 0x5f,
    0x60, 0x51, 0x7f, 0xa9, 0x19, 0xb5, 0x4a, 0x0d, 0x2d, 0xe5, 0x7a, 0x9f, 0x93, 0xc9, 0x9c, 0xef,
    0xa0, 0xe0, 0x3b, 0x4d, 0xae, 0x2a, 0xf5, 0xb0, 0xc8, 0xeb, 0xbb, 0x3c, 0x83, 0x53, 0x99, 0x61,
    0x17, 0x2b, 0x04, 0x7e, 0xba, 0x77, 0xd6, 0x26, 0xe1, 0x69, 0x14, 0x63, 0x55, 0x21, 0x0c, 0x7d,
};

constexpr uint8_t RCON[10] = {0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80, 0x1B, 0x36};

inline uint32_t u32(const uint8_t x) noexcept { return static_cast<uint32_t>(x); }

inline uint8_t xor8(const uint8_t a, const uint8_t b) noexcept {
    return static_cast<uint8_t>(u32(a) ^ u32(b));
}

inline uint8_t xtime(const uint8_t x) noexcept {
    const uint32_t ux = u32(x);
    return static_cast<uint8_t>((ux << 1U) ^ ((ux & 0x80U) != 0U ? 0x1BU : 0x00U));
}

inline uint8_t gfMulAes(uint8_t a, uint8_t b) noexcept {
    uint8_t p = 0;
    for (int i = 0; i < 8; ++i) {
        if ((u32(b) & 1U) != 0U) p = xor8(p, a);
        a = xtime(a);
        b = static_cast<uint8_t>(u32(b) >> 1U);
    }
    return p;
}

void addRoundKey(uint8_t s[16], const uint8_t rk[16]) noexcept {
    for (size_t i = 0; i < 16; ++i) s[i] = xor8(s[i], rk[i]);
}

void subBytes(uint8_t s[16]) noexcept {
    for (int i = 0; i < 16; ++i) s[i] = SBOX[s[i]];
}

void invSubBytes(uint8_t s[16]) noexcept {
    for (int i = 0; i < 16; ++i) s[i] = INV_SBOX[s[i]];
}

void shiftRows(uint8_t s[16]) noexcept {
    uint8_t t = s[1];
    s[1] = s[5];
    s[5] = s[9];
    s[9] = s[13];
    s[13] = t;

    t = s[2];
    s[2] = s[10];
    s[10] = t;
    t = s[6];
    s[6] = s[14];
    s[14] = t;

    t = s[15];
    s[15] = s[11];
    s[11] = s[7];
    s[7] = s[3];
    s[3] = t;
}

void invShiftRows(uint8_t s[16]) noexcept {
    uint8_t t = s[13];
    s[13] = s[9];
    s[9] = s[5];
    s[5] = s[1];
    s[1] = t;

    t = s[2];
    s[2] = s[10];
    s[10] = t;
    t = s[6];
    s[6] = s[14];
    s[14] = t;

    t = s[3];
    s[3] = s[7];
    s[7] = s[11];
    s[11] = s[15];
    s[15] = t;
}

void mixColumns(uint8_t s[16]) noexcept {
    for (size_t c = 0; c < 4; ++c) {
        const size_t i = c * size_t{4};
        const uint32_t a0 = s[i];
        const uint32_t a1 = s[i + 1];
        const uint32_t a2 = s[i + 2];
        const uint32_t a3 = s[i + 3];
        const uint32_t t = a0 ^ a1 ^ a2 ^ a3;
        s[i] = static_cast<uint8_t>(a0 ^ t ^ u32(xtime(static_cast<uint8_t>(a0 ^ a1))));
        s[i + 1] = static_cast<uint8_t>(a1 ^ t ^ u32(xtime(static_cast<uint8_t>(a1 ^ a2))));
        s[i + 2] = static_cast<uint8_t>(a2 ^ t ^ u32(xtime(static_cast<uint8_t>(a2 ^ a3))));
        s[i + 3] = static_cast<uint8_t>(a3 ^ t ^ u32(xtime(static_cast<uint8_t>(a3 ^ a0))));
    }
}

void invMixColumns(uint8_t s[16]) noexcept {
    for (size_t c = 0; c < 4; ++c) {
        const size_t i = c * size_t{4};
        const uint8_t a0 = s[i];
        const uint8_t a1 = s[i + 1];
        const uint8_t a2 = s[i + 2];
        const uint8_t a3 = s[i + 3];
        s[i] = static_cast<uint8_t>(u32(gfMulAes(a0, 14)) ^ u32(gfMulAes(a1, 11)) ^
                                    u32(gfMulAes(a2, 13)) ^ u32(gfMulAes(a3, 9)));
        s[i + 1] = static_cast<uint8_t>(u32(gfMulAes(a0, 9)) ^ u32(gfMulAes(a1, 14)) ^
                                        u32(gfMulAes(a2, 11)) ^ u32(gfMulAes(a3, 13)));
        s[i + 2] = static_cast<uint8_t>(u32(gfMulAes(a0, 13)) ^ u32(gfMulAes(a1, 9)) ^
                                        u32(gfMulAes(a2, 14)) ^ u32(gfMulAes(a3, 11)));
        s[i + 3] = static_cast<uint8_t>(u32(gfMulAes(a0, 11)) ^ u32(gfMulAes(a1, 13)) ^
                                        u32(gfMulAes(a2, 9)) ^ u32(gfMulAes(a3, 14)));
    }
}

uint64_t loadBe64(const uint8_t* p) noexcept {
    return (static_cast<uint64_t>(dish_bits::loadBe32(p)) << 32U) |
           static_cast<uint64_t>(dish_bits::loadBe32(p + 4));
}

void storeBe64(uint8_t* p, const uint64_t v) noexcept {
    dish_bits::storeBe32(p, static_cast<uint32_t>(v >> 32U));
    dish_bits::storeBe32(p + 4, static_cast<uint32_t>(v & 0xFFFFFFFFU));
}

// Constant-time GF(2^128) multiplication per NIST SP 800-38D §6.3 (R = 0xE1 << 120).
void gf128Mul(uint8_t x[16], const uint8_t h[16]) noexcept {
    uint64_t vHi = loadBe64(h);
    uint64_t vLo = loadBe64(h + 8);
    uint64_t zHi = 0;
    uint64_t zLo = 0;
    const uint64_t xHi = loadBe64(x);
    const uint64_t xLo = loadBe64(x + 8);
    for (uint32_t bit = 0; bit < 128U; ++bit) {
        const uint64_t xWord = bit < 64U ? xHi : xLo;
        const uint32_t shift = 63U - (bit & 63U);
        const uint64_t mask = uint64_t{0} - ((xWord >> shift) & 1ULL);
        zHi ^= vHi & mask;
        zLo ^= vLo & mask;
        const uint64_t lsbMask = uint64_t{0} - (vLo & 1ULL);
        vLo = (vLo >> 1U) | (vHi << 63U);
        vHi = (vHi >> 1U) ^ (0xE100000000000000ULL & lsbMask);
    }
    storeBe64(x, zHi);
    storeBe64(x + 8, zLo);
}

void ghashUpdate(uint8_t y[16], const uint8_t h[16], const uint8_t* data, size_t len) noexcept {
    while (len >= 16) {
        for (size_t i = 0; i < 16; ++i) y[i] = xor8(y[i], data[i]);
        gf128Mul(y, h);
        data += 16;
        len -= 16;
    }
    if (len > 0) {
        for (size_t i = 0; i < len; ++i) y[i] = xor8(y[i], data[i]);
        gf128Mul(y, h);
    }
}

void inc32(uint8_t ctr[16]) noexcept {
    const uint32_t v = dish_bits::loadBe32(ctr + 12) + 1U;
    dish_bits::storeBe32(ctr + 12, v);
}

} // namespace

void Aes128Context::init(const uint8_t key[AES128_KEY_BYTES]) noexcept {
    memcpy(roundKeys_.data(), key, AES128_KEY_BYTES);
    for (size_t round = 1; round <= 10; ++round) {
        const uint8_t* prev = roundKeys_.data() + (round - 1U) * size_t{16};
        uint8_t* cur = roundKeys_.data() + round * size_t{16};
        uint8_t temp[4] = {SBOX[prev[13]], SBOX[prev[14]], SBOX[prev[15]], SBOX[prev[12]]};
        temp[0] = xor8(temp[0], RCON[round - 1U]);
        for (size_t i = 0; i < 4; ++i) cur[i] = xor8(prev[i], temp[i]);
        for (size_t i = 4; i < 16; ++i) cur[i] = xor8(prev[i], cur[i - 4]);
    }
    ready_ = true;
    const uint8_t zero[16] = {};
    encryptBlock(zero, h_.data());
}

void Aes128Context::encryptBlock(const uint8_t in[AES128_BLOCK_BYTES],
                                 uint8_t out[AES128_BLOCK_BYTES]) const noexcept {
    uint8_t s[16];
    memcpy(s, in, 16);
    addRoundKey(s, roundKeys_.data());
    for (size_t round = 1; round <= 9; ++round) {
        subBytes(s);
        shiftRows(s);
        mixColumns(s);
        addRoundKey(s, roundKeys_.data() + round * size_t{16});
    }
    subBytes(s);
    shiftRows(s);
    addRoundKey(s, roundKeys_.data() + size_t{10} * size_t{16});
    memcpy(out, s, 16);
}

void Aes128Context::decryptBlock(const uint8_t in[AES128_BLOCK_BYTES],
                                 uint8_t out[AES128_BLOCK_BYTES]) const noexcept {
    uint8_t s[16];
    memcpy(s, in, 16);
    addRoundKey(s, roundKeys_.data() + size_t{10} * size_t{16});
    for (size_t round = 9; round >= 1; --round) {
        invShiftRows(s);
        invSubBytes(s);
        addRoundKey(s, roundKeys_.data() + round * size_t{16});
        invMixColumns(s);
    }
    invShiftRows(s);
    invSubBytes(s);
    addRoundKey(s, roundKeys_.data());
    memcpy(out, s, 16);
}

void Aes128Context::ghash(const uint8_t* aad, const size_t aadLen, const uint8_t* cipher,
                          const size_t cipherLen, uint8_t out[AES128_BLOCK_BYTES]) const noexcept {
    memset(out, 0, 16);
    if (aad != nullptr && aadLen > 0) ghashUpdate(out, h_.data(), aad, aadLen);
    if (cipher != nullptr && cipherLen > 0) ghashUpdate(out, h_.data(), cipher, cipherLen);
    uint8_t lengths[16];
    storeBe64(lengths, static_cast<uint64_t>(aadLen) * 8ULL);
    storeBe64(lengths + 8, static_cast<uint64_t>(cipherLen) * 8ULL);
    ghashUpdate(out, h_.data(), lengths, 16);
}

void Aes128Context::gctr(const uint8_t icb[AES128_BLOCK_BYTES], const uint8_t* in, size_t len,
                         uint8_t* out) const noexcept {
    uint8_t cb[16];
    memcpy(cb, icb, 16);
    uint8_t ks[16];
    size_t offset = 0;
    while (offset < len) {
        encryptBlock(cb, ks);
        inc32(cb);
        const size_t chunk = (len - offset) < 16 ? (len - offset) : 16;
        for (size_t i = 0; i < chunk; ++i) { out[offset + i] = xor8(in[offset + i], ks[i]); }
        offset += chunk;
    }
}

bool Aes128Context::sealGcm(const uint8_t* iv, const size_t ivLen, const uint8_t* aad,
                            const size_t aadLen, const uint8_t* plain, const size_t len,
                            uint8_t* cipherOut, uint8_t tagOut[GCM_TAG_BYTES]) const noexcept {
    if (!ready_ || iv == nullptr || ivLen == 0) return false;
    uint8_t j0[16] = {};
    if (ivLen == GCM_IV_BYTES) {
        memcpy(j0, iv, GCM_IV_BYTES);
        j0[15] = 1;
    } else {
        ghash(nullptr, 0, iv, ivLen, j0);
    }
    uint8_t icb[16];
    memcpy(icb, j0, 16);
    inc32(icb);
    if (len > 0) gctr(icb, plain, len, cipherOut);
    uint8_t s[16];
    ghash(aad, aadLen, cipherOut, len, s);
    uint8_t eJ0[16];
    encryptBlock(j0, eJ0);
    for (size_t i = 0; i < 16; ++i) tagOut[i] = xor8(s[i], eJ0[i]);
    return true;
}

bool Aes128Context::openGcm(const uint8_t* iv, const size_t ivLen, const uint8_t* aad,
                            const size_t aadLen, const uint8_t* cipher, const size_t len,
                            const uint8_t tag[GCM_TAG_BYTES], uint8_t* plainOut) const noexcept {
    if (!ready_ || iv == nullptr || ivLen == 0) return false;
    uint8_t j0[16] = {};
    if (ivLen == GCM_IV_BYTES) {
        memcpy(j0, iv, GCM_IV_BYTES);
        j0[15] = 1;
    } else {
        ghash(nullptr, 0, iv, ivLen, j0);
    }
    uint8_t s[16];
    ghash(aad, aadLen, cipher, len, s);
    uint8_t eJ0[16];
    encryptBlock(j0, eJ0);
    uint32_t diff = 0;
    for (size_t i = 0; i < 16; ++i) { diff |= (u32(s[i]) ^ u32(eJ0[i]) ^ u32(tag[i])); }
    if (diff != 0) {
        if (plainOut != nullptr && len > 0) memset(plainOut, 0, len);
        return false;
    }
    uint8_t icb[16];
    memcpy(icb, j0, 16);
    inc32(icb);
    if (len > 0) gctr(icb, cipher, len, plainOut);
    return true;
}

bool Aes128Context::decryptCbc(const uint8_t iv[AES128_BLOCK_BYTES], const uint8_t* cipher,
                               const size_t cipherLen, uint8_t* plainOut, size_t* outLen,
                               const bool pkcs7Unpad) const noexcept {
    if (!ready_ || cipher == nullptr || plainOut == nullptr || outLen == nullptr ||
        cipherLen == 0 || (cipherLen % 16U) != 0U) {
        return false;
    }
    uint8_t prev[16];
    memcpy(prev, iv, 16);
    for (size_t off = 0; off < cipherLen; off += 16) {
        uint8_t nextPrev[16];
        memcpy(nextPrev, cipher + off, 16);
        uint8_t dec[16];
        decryptBlock(cipher + off, dec);
        for (size_t i = 0; i < 16; ++i) plainOut[off + i] = xor8(dec[i], prev[i]);
        memcpy(prev, nextPrev, 16);
    }
    if (!pkcs7Unpad) {
        *outLen = cipherLen;
        return true;
    }
    const uint8_t pad = plainOut[cipherLen - 1];
    if (pad == 0 || pad > 16 || pad > cipherLen) return false;
    uint32_t bad = 0;
    for (size_t i = 0; i < pad; ++i) { bad |= (u32(plainOut[cipherLen - 1 - i]) ^ u32(pad)); }
    if (bad != 0) return false;
    *outLen = cipherLen - pad;
    return true;
}

bool Aes128Context::encryptCbc(const uint8_t iv[AES128_BLOCK_BYTES], const uint8_t* plain,
                               const size_t plainLen, uint8_t* cipherOut, const size_t cipherCap,
                               size_t* outLen, const bool pkcs7Pad) const noexcept {
    if (!ready_ || cipherOut == nullptr || outLen == nullptr) return false;
    const size_t pad = pkcs7Pad ? (16U - (plainLen % 16U)) : 0U;
    if (!pkcs7Pad && (plainLen == 0 || (plainLen % 16U) != 0U)) return false;
    const size_t total = plainLen + pad;
    if (total > cipherCap) return false;
    uint8_t prev[16];
    memcpy(prev, iv, 16);
    for (size_t off = 0; off < total; off += 16) {
        uint8_t block[16];
        for (size_t i = 0; i < 16; ++i) {
            const size_t idx = off + i;
            const uint8_t byte = idx < plainLen ? plain[idx] : static_cast<uint8_t>(pad);
            block[i] = xor8(byte, prev[i]);
        }
        encryptBlock(block, cipherOut + off);
        memcpy(prev, cipherOut + off, 16);
    }
    *outLen = total;
    return true;
}

void buildControlIvV2(const uint32_t seq, const bool clientToHost,
                      uint8_t ivOut[GCM_IV_BYTES]) noexcept {
    memset(ivOut, 0, GCM_IV_BYTES);
    dish_bits::storeLe32(ivOut, seq);
    ivOut[4] = static_cast<uint8_t>(clientToHost ? 'C' : 'H');
}

void buildControlIvLegacy(const uint32_t seq, uint8_t ivOut[AES128_BLOCK_BYTES]) noexcept {
    memset(ivOut, 0, AES128_BLOCK_BYTES);
    ivOut[0] = static_cast<uint8_t>(seq & 0xFFU);
}

void buildAudioIv(const uint32_t riKeyId, const uint16_t rtpSeq,
                  uint8_t ivOut[AES128_BLOCK_BYTES]) noexcept {
    memset(ivOut, 0, AES128_BLOCK_BYTES);
    dish_bits::storeBe32(ivOut, riKeyId + static_cast<uint32_t>(rtpSeq));
}

} // namespace dish_moonlight
