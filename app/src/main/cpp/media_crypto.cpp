// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "media_crypto.h"

#include <cstring>

#include "bits.h"
#include "screen_wire.h"

namespace dish_screen {

namespace {

constexpr char MEDIA_INFO[] = "satellite-media-v1";
constexpr size_t MEDIA_INFO_BYTES = sizeof(MEDIA_INFO) - 1;
constexpr size_t NONCE_BYTES = 12;
constexpr size_t NONCE_ZERO_BYTES = 4;
constexpr size_t STREAM_ID_BYTES = 4;

static_assert(crypto_aead_chacha20poly1305_ietf_NPUBBYTES == NONCE_BYTES);
static_assert(crypto_aead_aes256gcm_NPUBBYTES == NONCE_BYTES);
static_assert(crypto_aead_chacha20poly1305_ietf_ABYTES == TAG_BYTES);
static_assert(crypto_aead_aes256gcm_ABYTES == TAG_BYTES);

using Nonce = std::array<uint8_t, NONCE_BYTES>;

Nonce nonceOf(const uint64_t packetNumber) noexcept {
    Nonce nonce{};
    dish_bits::storeBe64(nonce.data() + NONCE_ZERO_BYTES, packetNumber);
    return nonce;
}

} // namespace

bool hasHardwareAes() noexcept { return crypto_aead_aes256gcm_is_available() != 0; }

MediaKey deriveMediaKey(const uint8_t* pairingKey, const size_t pairingKeyLen,
                        const uint8_t* streamSalt, const Direction direction,
                        const uint32_t streamId) noexcept {
    std::array<uint8_t, MEDIA_INFO_BYTES + 1 + STREAM_ID_BYTES> info{};
    std::memcpy(info.data(), MEDIA_INFO, MEDIA_INFO_BYTES);
    info[MEDIA_INFO_BYTES] = static_cast<uint8_t>(direction);
    dish_bits::storeBe32(info.data() + MEDIA_INFO_BYTES + 1, streamId);

    std::array<uint8_t, crypto_kdf_hkdf_sha256_KEYBYTES> extracted{};
    MediaKey key{};
    crypto_kdf_hkdf_sha256_extract(extracted.data(), streamSalt, STREAM_SALT_BYTES, pairingKey,
                                   pairingKeyLen);
    crypto_kdf_hkdf_sha256_expand(key.data(), key.size(),
                                  reinterpret_cast<const char*>(info.data()), info.size(),
                                  extracted.data());
    sodium_memzero(extracted.data(), extracted.size());
    return key;
}

MediaSeal::~MediaSeal() {
    sodium_memzero(key_.data(), key_.size());
    sodium_memzero(&aes_, sizeof(aes_));
}

bool MediaSeal::arm(const MediaCipher cipher, const MediaKey& key,
                    const uint32_t streamId) noexcept {
    if (cipher == MediaCipher::Aes256Gcm) {
        if (!hasHardwareAes()) return false;
        if (crypto_aead_aes256gcm_beforenm(&aes_, key.data()) != 0) return false;
    }
    cipher_ = cipher;
    key_ = key;
    streamId_ = streamId;
    return true;
}

size_t MediaSeal::seal(const uint64_t packetNumber, const uint8_t* inner, const size_t innerLen,
                       uint8_t* out) const noexcept {
    dish_bits::storeBe32(out, streamId_);
    dish_bits::storeBe64(out + STREAM_ID_BYTES, packetNumber);
    const Nonce nonce = nonceOf(packetNumber);
    uint8_t* sealed = out + CLEAR_HEADER_BYTES;
    if (cipher_ == MediaCipher::Aes256Gcm) {
        crypto_aead_aes256gcm_encrypt_afternm(sealed, nullptr, inner, innerLen, out,
                                              CLEAR_HEADER_BYTES, nullptr, nonce.data(), &aes_);
    } else {
        crypto_aead_chacha20poly1305_ietf_encrypt(sealed, nullptr, inner, innerLen, out,
                                                  CLEAR_HEADER_BYTES, nullptr, nonce.data(),
                                                  key_.data());
    }
    return CLEAR_HEADER_BYTES + innerLen + TAG_BYTES;
}

bool MediaSeal::readHeader(const uint8_t* datagram, const size_t len,
                           uint64_t& packetNumber) const noexcept {
    if (len < MIN_DATAGRAM_BYTES || len > MAX_DATAGRAM_BYTES) return false;
    if (dish_bits::loadBe32(datagram) != streamId_) return false;
    packetNumber = dish_bits::loadBe64(datagram + STREAM_ID_BYTES);
    return true;
}

bool MediaSeal::open(uint8_t* datagram, const size_t len, const uint8_t*& inner,
                     size_t& innerLen) const noexcept {
    uint64_t packetNumber = 0;
    if (!readHeader(datagram, len, packetNumber)) return false;
    const Nonce nonce = nonceOf(packetNumber);
    uint8_t* sealed = datagram + CLEAR_HEADER_BYTES;
    const size_t sealedLen = len - CLEAR_HEADER_BYTES;
    const int verdict =
        cipher_ == MediaCipher::Aes256Gcm
            ? crypto_aead_aes256gcm_decrypt_afternm(sealed, nullptr, nullptr, sealed, sealedLen,
                                                    datagram, CLEAR_HEADER_BYTES, nonce.data(),
                                                    &aes_)
            : crypto_aead_chacha20poly1305_ietf_decrypt(sealed, nullptr, nullptr, sealed, sealedLen,
                                                        datagram, CLEAR_HEADER_BYTES, nonce.data(),
                                                        key_.data());
    if (verdict != 0) return false;
    inner = sealed;
    innerLen = sealedLen - TAG_BYTES;
    return true;
}

} // namespace dish_screen
