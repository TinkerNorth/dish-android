// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

#include <sodium.h>

#include "secret.h"

namespace dish_screen {

// The two sealings a stream may be offered under, as `stream.aead` names them.
enum class MediaCipher : uint8_t { ChaCha20Poly1305 = 0, Aes256Gcm = 1 };

enum class Direction : uint8_t { Up = 0x00, Down = 0x01 };

inline constexpr size_t STREAM_SALT_BYTES = 16;
inline constexpr size_t VIEWER_TAG_BYTES = 8;

using PairingKey = Secret<32>;
using MediaKey = Secret<32>;
// Minted by the PC for each stream, and by the viewer for itself. The first is in the offer for any
// client to read; the second leaves this device only in the request for a stream.
using StreamSalt = std::array<uint8_t, STREAM_SALT_BYTES>;
using ViewerSalt = Secret<16>;
// What an offer names its viewer by.
using ViewerTag = std::array<uint8_t, VIEWER_TAG_BYTES>;

// Whether this processor runs AES-256-GCM in hardware, the only way libsodium runs it. sodium_init
// must have run.
bool hasHardwareAes() noexcept;

MediaKey deriveMediaKey(const PairingKey& pairingKey, const StreamSalt& streamSalt,
                        const ViewerSalt& viewerSalt, Direction direction,
                        uint32_t streamId) noexcept;

ViewerTag viewerTagOf(const ViewerSalt& salt) noexcept;

// One direction of one stream: its key ready for use, and the bytes around every datagram. Holds no
// packet number of its own.
class MediaSeal {
  public:
    MediaSeal() noexcept = default;
    ~MediaSeal();
    MediaSeal(const MediaSeal&) = delete;
    MediaSeal& operator=(const MediaSeal&) = delete;

    // False when the cipher cannot run here.
    bool arm(MediaCipher cipher, const MediaKey& key, uint32_t streamId) noexcept;

    // Seals `innerLen` bytes into `out`, which holds innerLen + 28. Returns the datagram's length.
    size_t seal(uint64_t packetNumber, const uint8_t* inner, size_t innerLen,
                uint8_t* out) const noexcept;

    // Whether the datagram is addressed to this stream; `packetNumber` is then what it claims.
    bool readHeader(const uint8_t* datagram, size_t len, uint64_t& packetNumber) const noexcept;

    // Opens the datagram in place: `inner` points into it. False when the tag does not verify.
    bool open(uint8_t* datagram, size_t len, const uint8_t*& inner,
              size_t& innerLen) const noexcept;

  private:
    // Built once by arm, so AES-GCM expands its key and its table once for a stream.
    crypto_aead_aes256gcm_state aes_{};
    MediaKey key_;
    uint32_t streamId_ = 0;
    MediaCipher cipher_ = MediaCipher::ChaCha20Poly1305;
};

} // namespace dish_screen
