// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <type_traits>

#include "moonlight_crypto.h"
#include "moonlight_video_reassembler.h"

// Pure host-testable GameStream / Sunshine / Apollo / Wolf 5 ms Opus audio reassembler with
// systematic Vandermonde RS(6,4) GF(2^8) FEC, strictly in-order emission, and optional AES-128-CBC
// decryption. Implementation lives out-of-line in moonlight_audio_reassembler.cpp with zero heap
// allocations via a function-pointer sink.
namespace dish_moonlight {

inline constexpr uint8_t RTP_PT_AUDIO_OPUS = 97;
inline constexpr uint8_t RTP_PT_AUDIO_FEC = 127;
inline constexpr size_t AUDIO_FEC_HEADER_BYTES = 12;
inline constexpr size_t AUDIO_FEC_DATA_SHARDS = 4;
inline constexpr size_t AUDIO_FEC_PARITY_SHARDS = 2;

struct AudioPacketOutput {
    uint16_t seq = 0;
    const uint8_t* opusBytes = nullptr;
    size_t opusLen = 0;
};

using AudioEmitFn = void (*)(void* ctx, const AudioPacketOutput& pkt);

class MoonlightAudioReassembler {
  public:
    MoonlightAudioReassembler() noexcept;

    void configureCrypto(bool encrypted, const uint8_t aesKey[AES128_KEY_BYTES],
                         uint32_t riKeyId) noexcept;
    void reset() noexcept;

    // Pushes one UDP datagram from port 48000. Calls `onFrame` strictly in sequence order as
    // contiguous shards arrive or are reconstructed by RS(6,4) parity.
    void pushPacket(const uint8_t* packet, size_t len, AudioEmitFn onFrame, void* ctx) noexcept;

    template <typename Emit>
    void pushPacket(const uint8_t* const packet, const size_t len, Emit&& onFrame) {
        using Target = std::remove_reference_t<Emit>;
        const auto thunk = [](void* const ctx, const AudioPacketOutput& pkt) {
            (*static_cast<Target*>(ctx))(pkt);
        };
        pushPacket(packet, len, thunk, const_cast<void*>(static_cast<const void*>(&onFrame)));
    }

    // Flushes any buffered shards waiting behind an unrecovered gap (e.g. on stream end).
    void flush(AudioEmitFn onFrame, void* ctx) noexcept;

    template <typename Emit> void flush(Emit&& onFrame) {
        using Target = std::remove_reference_t<Emit>;
        const auto thunk = [](void* const ctx, const AudioPacketOutput& pkt) {
            (*static_cast<Target*>(ctx))(pkt);
        };
        flush(thunk, const_cast<void*>(static_cast<const void*>(&onFrame)));
    }

    uint64_t packetsRecovered() const noexcept { return recovered_; }

  private:
    static constexpr size_t MAX_AUDIO_PAYLOAD = 1024;

    struct FecGroup {
        bool active = false;
        uint16_t baseSeq = 0;
        uint16_t shardLen = 0;
        uint8_t nextEmitIdx = 0;
        std::array<bool, AUDIO_FEC_DATA_SHARDS> hasData{};
        std::array<uint16_t, AUDIO_FEC_DATA_SHARDS> dataLens{};
        std::array<std::array<uint8_t, MAX_AUDIO_PAYLOAD>, AUDIO_FEC_DATA_SHARDS> data{};
        std::array<bool, AUDIO_FEC_PARITY_SHARDS> hasParity{};
        std::array<uint16_t, AUDIO_FEC_PARITY_SHARDS> parityLens{};
        std::array<std::array<uint8_t, MAX_AUDIO_PAYLOAD>, AUDIO_FEC_PARITY_SHARDS> parity{};
    };

    static bool isNewerGroup(uint16_t candidateBase, uint16_t currentBase) noexcept;
    void resetGroup(uint16_t baseSeq) noexcept;
    bool decryptOpus(uint16_t rtpSeq, const uint8_t* raw, size_t rawLen, uint8_t* out,
                     size_t& outLen) const noexcept;
    bool reconstructMissingAudio() noexcept;
    void emitOpus(uint16_t seq, const uint8_t* raw, size_t rawLen, AudioEmitFn onFrame,
                  void* ctx) const noexcept;
    void emitContiguousReady(AudioEmitFn onFrame, void* ctx) noexcept;
    void flushRemainingInOrder(AudioEmitFn onFrame, void* ctx) noexcept;
    void handleDataPacket(const uint8_t* packet, size_t len, AudioEmitFn onFrame,
                          void* ctx) noexcept;
    void handleFecPacket(const uint8_t* packet, size_t len, AudioEmitFn onFrame,
                         void* ctx) noexcept;

    bool encrypted_ = false;
    uint32_t riKeyId_ = 0;
    Aes128Context aes_;
    FecGroup group_{};
    uint64_t recovered_ = 0;
    std::array<uint8_t, AUDIO_FEC_PARITY_SHARDS * AUDIO_FEC_DATA_SHARDS> rs64Parity_{};
};

} // namespace dish_moonlight
