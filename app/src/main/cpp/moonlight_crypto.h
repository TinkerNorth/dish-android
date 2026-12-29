// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

// Clean-room NIST FIPS 197 AES-128, SP 800-38D AES-128-GCM, and AES-128-CBC primitives for
// universal GameStream / Sunshine / Apollo / Wolf sessions. Pre-expanded round keys, optional
// runtime-detected ARMv8 Crypto (AES + PMULL) acceleration, and 4-bit Shoup GHASH tables keep
// per-packet sealing/opening completely lock-free and allocation-free.
namespace dish_moonlight {

inline constexpr size_t AES128_KEY_BYTES = 16;
inline constexpr size_t AES128_BLOCK_BYTES = 16;
inline constexpr size_t GCM_IV_BYTES = 12;
inline constexpr size_t GCM_TAG_BYTES = 16;

class Aes128Context {
  public:
    Aes128Context() noexcept = default;
    explicit Aes128Context(const uint8_t key[AES128_KEY_BYTES]) noexcept { init(key); }
    ~Aes128Context() noexcept { wipe(); }
    Aes128Context(const Aes128Context&) = delete;
    Aes128Context& operator=(const Aes128Context&) = delete;

    void init(const uint8_t key[AES128_KEY_BYTES]) noexcept;
    void wipe() noexcept;
    bool ready() const noexcept { return ready_; }

    void encryptBlock(const uint8_t in[AES128_BLOCK_BYTES],
                      uint8_t out[AES128_BLOCK_BYTES]) const noexcept;
    void decryptBlock(const uint8_t in[AES128_BLOCK_BYTES],
                      uint8_t out[AES128_BLOCK_BYTES]) const noexcept;

    // AES-128-GCM with 12-byte (SS_ENC_CONTROL_V2) or 16-byte (legacy GameStream) IV, optional
    // AAD, and 16-byte authentication tag. `cipherOut` may alias `plain`.
    bool sealGcm(const uint8_t* iv, size_t ivLen, const uint8_t* aad, size_t aadLen,
                 const uint8_t* plain, size_t len, uint8_t* cipherOut,
                 uint8_t tagOut[GCM_TAG_BYTES]) const noexcept;

    bool sealGcm(const uint8_t iv[GCM_IV_BYTES], const uint8_t* aad, size_t aadLen,
                 const uint8_t* plain, size_t len, uint8_t* cipherOut,
                 uint8_t tagOut[GCM_TAG_BYTES]) const noexcept {
        return sealGcm(iv, GCM_IV_BYTES, aad, aadLen, plain, len, cipherOut, tagOut);
    }

    // Verifies the 16-byte tag in constant time before exposing plaintext; zeroes `plainOut` on
    // tag mismatch. `plainOut` may alias `cipher`.
    bool openGcm(const uint8_t* iv, size_t ivLen, const uint8_t* aad, size_t aadLen,
                 const uint8_t* cipher, size_t len, const uint8_t tag[GCM_TAG_BYTES],
                 uint8_t* plainOut) const noexcept;

    bool openGcm(const uint8_t iv[GCM_IV_BYTES], const uint8_t* aad, size_t aadLen,
                 const uint8_t* cipher, size_t len, const uint8_t tag[GCM_TAG_BYTES],
                 uint8_t* plainOut) const noexcept {
        return openGcm(iv, GCM_IV_BYTES, aad, aadLen, cipher, len, tag, plainOut);
    }

    // AES-128-CBC decrypt with optional PKCS#7 unpadding. `cipherLen` must be a non-zero multiple
    // of 16. Writes unpadded length to `outLen`.
    bool decryptCbc(const uint8_t iv[AES128_BLOCK_BYTES], const uint8_t* cipher, size_t cipherLen,
                    uint8_t* plainOut, size_t* outLen, bool pkcs7Unpad) const noexcept;

    // AES-128-CBC encrypt with optional PKCS#7 padding (used by tests and control handshake).
    bool encryptCbc(const uint8_t iv[AES128_BLOCK_BYTES], const uint8_t* plain, size_t plainLen,
                    uint8_t* cipherOut, size_t cipherCap, size_t* outLen,
                    bool pkcs7Pad) const noexcept;

  private:
    void ghash(const uint8_t* aad, size_t aadLen, const uint8_t* cipher, size_t cipherLen,
               uint8_t out[AES128_BLOCK_BYTES]) const noexcept;
    void ghashUpdate(uint8_t y[AES128_BLOCK_BYTES], const uint8_t* data, size_t len) const noexcept;
    void ghashBlock(uint8_t y[AES128_BLOCK_BYTES]) const noexcept;
    void gctr(const uint8_t icb[AES128_BLOCK_BYTES], const uint8_t* in, size_t len,
              uint8_t* out) const noexcept;

    bool ready_ = false;
    bool useHwAes_ = false;
    bool useHwPmull_ = false;
    std::array<uint8_t, 11 * AES128_BLOCK_BYTES> roundKeys_{};
    // Equivalent inverse cipher round keys (InvMixColumns applied to rounds 1..9) for ARMv8 AESD.
    std::array<uint8_t, 11 * AES128_BLOCK_BYTES> invRoundKeys_{};
    std::array<uint8_t, AES128_BLOCK_BYTES> h_{};
    // 4-bit Shoup GHASH table (M[i] = i * H in GF(2^128)) for fast constant-time software GHASH.
    std::array<uint64_t, 16> hTableHi_{};
    std::array<uint64_t, 16> hTableLo_{};
};

// Sunshine/Apollo/Wolf SS_ENC_CONTROL_V2 IV: [seq LE u32]['C' or 'H'][0..0].
void buildControlIvV2(uint32_t seq, bool clientToHost, uint8_t ivOut[GCM_IV_BYTES]) noexcept;

// Legacy GameStream control IV (16 bytes): [seq & 0xFF, 0..0].
void buildControlIvLegacy(uint32_t seq, uint8_t ivOut[AES128_BLOCK_BYTES]) noexcept;

// GameStream/Sunshine/Wolf audio AES-128-CBC IV: [be32(riKeyId + rtpSeq), 0..0].
void buildAudioIv(uint32_t riKeyId, uint16_t rtpSeq, uint8_t ivOut[AES128_BLOCK_BYTES]) noexcept;

} // namespace dish_moonlight
