// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <array>
#include <chrono>
#include <cstddef>
#include <cstdint>

#include "bits.h"
#include "screen_wire.h"

namespace dish_screen {

// Microseconds since the stream was opened, from the steady clock.
class StreamClock {
  public:
    StreamClock() noexcept : start_(std::chrono::steady_clock::now()) {}

    uint64_t nowUs() const noexcept {
        const auto passed = std::chrono::steady_clock::now() - start_;
        return static_cast<uint64_t>(
            std::chrono::duration_cast<std::chrono::microseconds>(passed).count());
    }

  private:
    std::chrono::steady_clock::time_point start_;
};

// How far the PC's stream clock is ahead of this one, from the PING exchange with the shortest
// round trip among the last few: a short trip bounds the error, and forgetting old ones keeps up
// with two clocks that drift apart.
class ClockOffset {
  public:
    void take(const Pong& pong, const uint64_t nowUs) noexcept {
        const uint64_t held = pong.hostSendUs - pong.hostReceiveUs;
        const uint64_t away = nowUs - pong.clientTimeUs;
        if (pong.clientTimeUs > nowUs || pong.hostSendUs < pong.hostReceiveUs || held > away) {
            return;
        }
        latestRoundTripUs_ = away - held;
        // The PC's clock at the middle of its hold, less ours at the middle of the wait. Modulo
        // 2^64, so either clock may be ahead.
        const uint64_t offset = pong.hostReceiveUs + held / 2 - (pong.clientTimeUs + away / 2);
        kept_[count_ % KEPT] = Exchange{latestRoundTripUs_, offset};
        ++count_;
    }

    bool isKnown() const noexcept { return count_ != 0; }
    uint64_t latestRoundTripUs() const noexcept { return latestRoundTripUs_; }

    // This moment on the PC's clock, its low 32 bits.
    uint32_t onHost(const uint64_t localUs) const noexcept {
        const size_t used = std::min(count_, KEPT);
        const Exchange* best = &kept_[0];
        for (size_t i = 1; i < used; ++i) {
            if (kept_[i].roundTripUs < best->roundTripUs) best = &kept_[i];
        }
        return dish_bits::low32(localUs + best->offset);
    }

  private:
    static constexpr size_t KEPT = 16;

    struct Exchange {
        uint64_t roundTripUs = 0;
        uint64_t offset = 0;
    };

    std::array<Exchange, KEPT> kept_{};
    size_t count_ = 0;
    uint64_t latestRoundTripUs_ = 0;
};

} // namespace dish_screen
