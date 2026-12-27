// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>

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
    std::array<uint8_t, HDR_STATIC_INFO_BYTES> hdrStaticInfo{};
};

// Lock-free, zero-allocation mailbox handing live pacing and HDR10/SDR metadata updates from cold
// interface/control threads to PictureThread (ThreadRole::PictureDecode). Writers must serialize
// externally (e.g. under cold viewer turn_); the PictureThread reader takes zero locks and never
// allocates or blocks.
class PictureConfigMailbox {
  public:
    void publish(const PictureConfig& next) noexcept {
        const uint32_t seq = seq_.load(std::memory_order_relaxed);
        seq_.store(seq + 1U, std::memory_order_release);
        data_ = next;
        seq_.store(seq + 2U, std::memory_order_release);
    }

    bool hasNews(const uint32_t lastSeenSeq) const noexcept {
        const uint32_t seq = seq_.load(std::memory_order_acquire);
        return seq != lastSeenSeq && (seq & 1U) == 0U;
    }

    bool tryRead(uint32_t& lastSeenSeq, PictureConfig& out) const noexcept {
        const uint32_t before = seq_.load(std::memory_order_acquire);
        if (before == lastSeenSeq || (before & 1U) != 0U) return false;
        const PictureConfig snapshot = data_;
        std::atomic_thread_fence(std::memory_order_acquire);
        if (seq_.load(std::memory_order_relaxed) != before) return false;
        out = snapshot;
        lastSeenSeq = before;
        return true;
    }

    PictureConfig current() const noexcept { return data_; }

  private:
    std::atomic<uint32_t> seq_{0};
    PictureConfig data_{};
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
