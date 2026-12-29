// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>

#include "audio_resampler.h"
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

    explicit PlaybackBuffer(const size_t channels = SOUND_CHANNELS) noexcept
        : channels_(channels == 6 || channels == 8 ? channels : SOUND_CHANNELS) {}

    size_t channels() const noexcept { return channels_.load(std::memory_order_acquire); }

    // The callback's side: copies what there is and pads with silence. Never waits.
    void play(int16_t* out, const size_t frames) noexcept {
        if (frames > mostAsked_.load(std::memory_order_relaxed)) {
            mostAsked_.store(static_cast<uint32_t>(frames), std::memory_order_relaxed);
        }
        const size_t ch = channels_.load(std::memory_order_acquire);
        const size_t waiting = samples_.depth() / ch;
        const uint32_t depth = wantedFrames();
        if (filling_ && waiting < std::max<size_t>(depth, frames) && waited_ < depth) {
            waited_ = waiting == 0 ? 0 : waited_ + static_cast<uint32_t>(frames);
            std::fill_n(out, frames * ch, int16_t{0});
            return;
        }
        filling_ = false;
        waited_ = 0;
        const size_t got = samples_.pop(out, frames * ch);
        playedCallbacks_.fetch_add(1, std::memory_order_relaxed);
        if (got == frames * ch) return;
        std::fill_n(out + got, frames * ch - got, int16_t{0});
        filling_ = true;
        ranDry_.fetch_add(1, std::memory_order_release);
    }

    // The decoding side. What does not fit is dropped; there is room for several times the depth.
    void add(const int16_t* samples, const size_t frames) noexcept {
        samples_.push(samples, frames * channels_.load(std::memory_order_acquire));
    }
    size_t waitingFrames() const noexcept {
        return samples_.depth() / channels_.load(std::memory_order_acquire);
    }
    uint32_t wantedFrames() const noexcept { return wanted_.load(std::memory_order_relaxed); }
    void want(const uint32_t frames) noexcept { wanted_.store(frames, std::memory_order_relaxed); }
    // The most the callback has asked for at once.
    uint32_t mostAskedFrames() const noexcept { return mostAsked_.load(std::memory_order_relaxed); }
    // How often it ran dry.
    uint32_t timesDry() const noexcept { return ranDry_.load(std::memory_order_acquire); }
    // How many non-priming audio callbacks have drained from the buffer.
    uint64_t playedCallbacks() const noexcept {
        return playedCallbacks_.load(std::memory_order_relaxed);
    }

    // Only while nothing plays.
    void clear() noexcept {
        const size_t ch = channels_.load(std::memory_order_acquire);
        std::array<int16_t, SOUND_PACKET_FRAMES * MAX_SOUND_CHANNELS> scrap{};
        while (samples_.pop(scrap.data(), SOUND_PACKET_FRAMES * ch) != 0) {}
        filling_ = true;
        waited_ = 0;
    }

    // Only while nothing plays (strictly after output_->stop() and callback detach).
    void setChannels(const size_t channels) noexcept {
        clear();
        const size_t clamped = channels == 6 || channels == 8 ? channels : SOUND_CHANNELS;
        channels_.store(clamped, std::memory_order_release);
        mostAsked_.store(0, std::memory_order_relaxed);
    }

  private:
    // 170 ms at 4 ch / 85 ms at 8 ch (341 ms at stereo).
    static constexpr size_t SAMPLES = 32768;

    std::atomic<size_t> channels_{SOUND_CHANNELS};
    dish_hot::SpscRing<int16_t, SAMPLES> samples_;
    std::atomic<uint32_t> wanted_{MIN_DEPTH_FRAMES};
    std::atomic<uint32_t> ranDry_{0};
    std::atomic<uint32_t> mostAsked_{0};
    std::atomic<uint64_t> playedCallbacks_{0};
    // The callback's own.
    bool filling_ = true;
    // For how many frames of silence there has been something waiting.
    uint32_t waited_ = 0;
};

} // namespace dish_screen
