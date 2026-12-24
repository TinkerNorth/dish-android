// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>

#include "spsc_ring.h"

namespace dish_screen {

inline constexpr uint32_t SOUND_RATE_HZ = 48000;
inline constexpr size_t SOUND_CHANNELS = 2;
// One packet of the lane, 5 ms.
inline constexpr size_t SOUND_PACKET_FRAMES = 240;

// The sound waiting to be played, between the thread that decodes it and the audio callback that
// plays it. After it runs dry it waits until it is as deep as asked, or until what came first has
// waited that long, before it plays again: that depth is what hides an uneven network, and a sound
// shorter than it is played all the same.
class PlaybackBuffer {
  public:
    static constexpr uint32_t MIN_DEPTH_FRAMES = SOUND_PACKET_FRAMES * 3; // 15 ms
    static constexpr uint32_t MAX_DEPTH_FRAMES = SOUND_PACKET_FRAMES * 5; // 25 ms

    // The callback's side: copies what there is and pads with silence. Never waits.
    void play(int16_t* out, const size_t frames) noexcept {
        if (frames > mostAsked_.load(std::memory_order_relaxed)) {
            mostAsked_.store(static_cast<uint32_t>(frames), std::memory_order_relaxed);
        }
        const size_t waiting = samples_.depth() / SOUND_CHANNELS;
        const uint32_t depth = wantedFrames();
        if (filling_ && waiting < std::max<size_t>(depth, frames) && waited_ < depth) {
            waited_ = waiting == 0 ? 0 : waited_ + static_cast<uint32_t>(frames);
            std::fill_n(out, frames * SOUND_CHANNELS, int16_t{0});
            return;
        }
        filling_ = false;
        waited_ = 0;
        const size_t got = samples_.pop(out, frames * SOUND_CHANNELS);
        if (got == frames * SOUND_CHANNELS) return;
        std::fill_n(out + got, frames * SOUND_CHANNELS - got, int16_t{0});
        filling_ = true;
        ranDry_.fetch_add(1, std::memory_order_release);
    }

    // The decoding side. What does not fit is dropped; there is room for several times the depth.
    void add(const int16_t* samples, const size_t frames) noexcept {
        samples_.push(samples, frames * SOUND_CHANNELS);
    }
    size_t waitingFrames() const noexcept { return samples_.depth() / SOUND_CHANNELS; }
    uint32_t wantedFrames() const noexcept { return wanted_.load(std::memory_order_relaxed); }
    void want(const uint32_t frames) noexcept { wanted_.store(frames, std::memory_order_relaxed); }
    // The most the callback has asked for at once.
    uint32_t mostAskedFrames() const noexcept { return mostAsked_.load(std::memory_order_relaxed); }
    // How often it ran dry.
    uint32_t timesDry() const noexcept { return ranDry_.load(std::memory_order_acquire); }

    // Only while nothing plays.
    void clear() noexcept {
        std::array<int16_t, SOUND_PACKET_FRAMES * SOUND_CHANNELS> scrap{};
        while (samples_.pop(scrap.data(), scrap.size()) != 0) {}
        filling_ = true;
        waited_ = 0;
    }

  private:
    // 170 ms of stereo.
    static constexpr size_t SAMPLES = 16384;

    dish_hot::SpscRing<int16_t, SAMPLES> samples_;
    std::atomic<uint32_t> wanted_{MIN_DEPTH_FRAMES};
    std::atomic<uint32_t> ranDry_{0};
    std::atomic<uint32_t> mostAsked_{0};
    // The callback's own.
    bool filling_ = true;
    // For how many frames of silence there has been something waiting.
    uint32_t waited_ = 0;
};

} // namespace dish_screen
