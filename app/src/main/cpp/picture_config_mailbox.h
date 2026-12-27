// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <thread>

namespace dish_screen {

// CTA-861.3 Type 1 HDR static metadata descriptor: 1-byte descriptor ID (0x00) + 24 bytes
// SMPTE ST 2086 mastering primaries/luminance + MaxCLL/MaxFALL.
inline constexpr size_t HDR_STATIC_INFO_BYTES = 25;

enum class PacingMode : uint8_t {
    LowestLatency = 0,
    Balanced = 1,
    Smooth = 2,
};

enum class HdrOverrideMode : uint8_t {
    FollowStream = 0,
    ForceSdr = 1,
    ForceHdr10 = 2,
};

struct PictureConfig {
    PacingMode pacing = PacingMode::Balanced;
    HdrOverrideMode hdrOverride = HdrOverrideMode::FollowStream;
    bool hasHdrStaticInfo = false;
    // 0 keeps the decoder's current frame rate; positive values update ANativeWindow_setFrameRate
    // and ADPF frame-budget targets across HDR10 <-> SDR restarts and Fast Path 2 changes.
    uint16_t targetFps = 0;
    std::array<uint8_t, HDR_STATIC_INFO_BYTES> hdrStaticInfo{};
};

// Lock-free, zero-allocation atomic-word seqlock mailbox handing live pacing, target FPS, and
// HDR10/SDR metadata updates from cold interface/control threads to PictureThread
// (ThreadRole::PictureDecode). Writers serialize externally (e.g. under cold viewer turn_); every
// shared byte lives in lock-free std::atomic words with acquire/release ordering (zero non-atomic
// shared state, zero atomic_thread_fence, sound on ARM64 and clean under GCC/Clang TSan).
class PictureConfigMailbox {
  public:
    PictureConfigMailbox() noexcept {
        const std::array<uint64_t, WORDS> initial = pack(PictureConfig{});
        for (size_t i = 0; i < WORDS; ++i) {
            words_[i].store(initial[i], std::memory_order_relaxed);
        }
    }

    void publish(const PictureConfig& next) noexcept {
        const std::array<uint64_t, WORDS> raw = pack(next);
        const uint32_t seq = seq_.load(std::memory_order_relaxed);
        // Enter odd generation via acq_rel exchange so subsequent word stores cannot hoist above
        // the odd sequence announcement on weakly ordered ARM64 cores.
        seq_.exchange(seq + 1U, std::memory_order_acq_rel);
        for (size_t i = 0; i < WORDS; ++i) { words_[i].store(raw[i], std::memory_order_release); }
        seq_.store(seq + 2U, std::memory_order_release);
    }

    bool hasNews(const uint32_t lastSeenSeq) const noexcept {
        const uint32_t seq = seq_.load(std::memory_order_acquire);
        return seq != lastSeenSeq && (seq & 1U) == 0U;
    }

    bool tryRead(uint32_t& lastSeenSeq, PictureConfig& out) const noexcept {
        const uint32_t before = seq_.load(std::memory_order_acquire);
        if (before == lastSeenSeq || (before & 1U) != 0U) return false;
        std::array<uint64_t, WORDS> raw{};
        for (size_t i = 0; i < WORDS; ++i) { raw[i] = words_[i].load(std::memory_order_acquire); }
        const uint32_t after = seq_.load(std::memory_order_acquire);
        if (after != before) return false;
        out = unpack(raw);
        lastSeenSeq = before;
        return true;
    }

    PictureConfig current() const noexcept {
        for (;;) {
            const uint32_t before = seq_.load(std::memory_order_acquire);
            if ((before & 1U) != 0U) {
                std::this_thread::yield();
                continue;
            }
            std::array<uint64_t, WORDS> raw{};
            for (size_t i = 0; i < WORDS; ++i) {
                raw[i] = words_[i].load(std::memory_order_acquire);
            }
            if (seq_.load(std::memory_order_acquire) == before) { return unpack(raw); }
        }
    }

  private:
    static constexpr size_t HEADER_BYTES = 5U;
    static constexpr size_t PACKED_BYTES = HEADER_BYTES + HDR_STATIC_INFO_BYTES;
    static constexpr size_t WORDS = 4U;

    static_assert(HDR_STATIC_INFO_BYTES == 25U, "CTA-861.3 Type 1 HDR static info is 25 bytes");
    static_assert(PACKED_BYTES <= WORDS * sizeof(uint64_t),
                  "PictureConfig packed layout must fit inside WORDS 64-bit atomic words");
    static_assert(std::atomic<uint32_t>::is_always_lock_free,
                  "PictureConfigMailbox sequence counter must be lock-free");
    static_assert(std::atomic<uint64_t>::is_always_lock_free,
                  "PictureConfigMailbox data words must be lock-free");

    static std::array<uint64_t, WORDS> pack(const PictureConfig& cfg) noexcept {
        std::array<uint8_t, WORDS * sizeof(uint64_t)> bytes{};
        bytes[0] = static_cast<uint8_t>(cfg.pacing);
        bytes[1] = static_cast<uint8_t>(cfg.hdrOverride);
        bytes[2] = cfg.hasHdrStaticInfo ? uint8_t{1} : uint8_t{0};
        bytes[3] = static_cast<uint8_t>(static_cast<uint32_t>(cfg.targetFps) & 0xFFU);
        bytes[4] = static_cast<uint8_t>((static_cast<uint32_t>(cfg.targetFps) >> 8U) & 0xFFU);
        std::memcpy(bytes.data() + HEADER_BYTES, cfg.hdrStaticInfo.data(), HDR_STATIC_INFO_BYTES);
        std::array<uint64_t, WORDS> raw{};
        for (size_t i = 0; i < WORDS; ++i) {
            std::memcpy(&raw[i], bytes.data() + i * sizeof(uint64_t), sizeof(uint64_t));
        }
        return raw;
    }

    static PictureConfig unpack(const std::array<uint64_t, WORDS>& raw) noexcept {
        std::array<uint8_t, WORDS * sizeof(uint64_t)> bytes{};
        for (size_t i = 0; i < WORDS; ++i) {
            std::memcpy(bytes.data() + i * sizeof(uint64_t), &raw[i], sizeof(uint64_t));
        }
        PictureConfig cfg{};
        cfg.pacing = bytes[0] <= static_cast<uint8_t>(PacingMode::Smooth)
                         ? static_cast<PacingMode>(bytes[0])
                         : PacingMode::Balanced;
        cfg.hdrOverride = bytes[1] <= static_cast<uint8_t>(HdrOverrideMode::ForceHdr10)
                              ? static_cast<HdrOverrideMode>(bytes[1])
                              : HdrOverrideMode::FollowStream;
        cfg.hasHdrStaticInfo = bytes[2] != 0U;
        cfg.targetFps = static_cast<uint16_t>(static_cast<uint32_t>(bytes[3]) |
                                              (static_cast<uint32_t>(bytes[4]) << 8U));
        std::memcpy(cfg.hdrStaticInfo.data(), bytes.data() + HEADER_BYTES, HDR_STATIC_INFO_BYTES);
        return cfg;
    }

    alignas(64) std::atomic<uint32_t> seq_{0};
    std::array<std::atomic<uint64_t>, WORDS> words_{};
};

inline void copyHdrStaticInfo(const uint8_t* src, const size_t len, bool& hasInfo,
                              std::array<uint8_t, HDR_STATIC_INFO_BYTES>& dst) noexcept {
    if (src == nullptr || len < HDR_STATIC_INFO_BYTES) {
        hasInfo = false;
        dst.fill(0);
        return;
    }
    std::memcpy(dst.data(), src, HDR_STATIC_INFO_BYTES);
    hasInfo = true;
}

} // namespace dish_screen
