// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <deque>
#include <mutex>
#include <thread>

#include "playback_buffer.h"
#include "tracked_mutex.h"
#include "worker_wake.h"

namespace dish_screen {

// The callbacks that are inside a state right now, so that whoever takes something out of it can
// wait until none still holds it.
class Visitors {
  public:
    class Visit {
      public:
        explicit Visit(Visitors& to) noexcept : inside_(to.inside_) {
            inside_.fetch_add(1, std::memory_order_seq_cst);
        }
        ~Visit() { inside_.fetch_sub(1, std::memory_order_seq_cst); }
        Visit(const Visit&) = delete;
        Visit& operator=(const Visit&) = delete;

      private:
        std::atomic<int>& inside_;
    };

    void waitUntilNone() const noexcept {
        while (inside_.load(std::memory_order_seq_cst) != 0) std::this_thread::yield();
    }

  private:
    std::atomic<int> inside_{0};
};

// What the platform's callbacks are given. No documentation says that a callback is never running
// once its stream is closed, so nothing they are given is ever freed: a callback that comes too
// late finds a state with nobody behind it. The callbacks take no lock.
class SoundCallbacks {
  public:
    // From the platform's threads.
    void onData(int16_t* out, const size_t frames) noexcept {
        const Visitors::Visit visit(visitors_);
        PlaybackBuffer* const buffer = buffer_.load(std::memory_order_seq_cst);
        const bool downmix = downmixToStereo_.load(std::memory_order_acquire);
        if (buffer != nullptr) {
            if (!downmix || buffer->channels() <= SOUND_CHANNELS) {
                buffer->play(out, frames);
            } else {
                playDownmixedToStereo(*buffer, out, frames);
            }
        } else {
            const size_t outCh =
                downmix ? SOUND_CHANNELS : channels_.load(std::memory_order_acquire);
            std::fill_n(out, frames * outCh, int16_t{0});
        }
    }
    void onError() noexcept {
        const Visitors::Visit visit(visitors_);
        lost_.store(true, std::memory_order_seq_cst);
        dish_hot::WorkerWake* const wake = onLost_.load(std::memory_order_seq_cst);
        if (wake != nullptr) wake->notify();
    }

    // From the sound thread.
    void attach(PlaybackBuffer& buffer, dish_hot::WorkerWake& onLost,
                const bool downmixToStereo = false) noexcept {
        channels_.store(buffer.channels(), std::memory_order_release);
        downmixToStereo_.store(downmixToStereo, std::memory_order_release);
        lost_.store(false, std::memory_order_seq_cst);
        onLost_.store(&onLost, std::memory_order_seq_cst);
        buffer_.store(&buffer, std::memory_order_seq_cst);
    }
    // Once this returns no callback touches the buffer or the wake, though one may still come.
    void detach() noexcept {
        buffer_.store(nullptr, std::memory_order_seq_cst);
        onLost_.store(nullptr, std::memory_order_seq_cst);
        visitors_.waitUntilNone();
    }
    bool isLost() const noexcept { return lost_.load(std::memory_order_seq_cst); }

  private:
    static int16_t clampS16(const int32_t v) noexcept {
        if (v > INT16_MAX) return INT16_MAX;
        if (v < INT16_MIN) return INT16_MIN;
        return static_cast<int16_t>(v);
    }

    // Lock-free, zero-allocation Android/MPEG 5.1/7.1 -> stereo fold-down for stereo fallback
    // outputs (e.g., Bluetooth headphones when surround AAudio fails to open).
    static void playDownmixedToStereo(PlaybackBuffer& buffer, int16_t* out,
                                      const size_t frames) noexcept {
        constexpr size_t CHUNK_FRAMES = 256;
        const size_t inCh = buffer.channels();
        std::array<int16_t, CHUNK_FRAMES * MAX_SOUND_CHANNELS> scratch{};
        size_t done = 0;
        while (done < frames) {
            const size_t n = std::min(CHUNK_FRAMES, frames - done);
            buffer.play(scratch.data(), n);
            for (size_t f = 0; f < n; ++f) {
                const int16_t* s = scratch.data() + f * inCh;
                // Android/MPEG order: 5.1 [FL,FR,FC,LFE,RL,RR], 7.1 [FL,FR,FC,LFE,RL,RR,SL,SR].
                // Fixed-point 0.707 ~= 181/256, 0.5 = 128/256.
                const int32_t fc = (static_cast<int32_t>(s[2]) * 181) / 256;
                int32_t left =
                    static_cast<int32_t>(s[0]) + fc + (static_cast<int32_t>(s[4]) * 181) / 256;
                int32_t right =
                    static_cast<int32_t>(s[1]) + fc + (static_cast<int32_t>(s[5]) * 181) / 256;
                if (inCh == 8U) {
                    left += static_cast<int32_t>(s[6]) / 2;
                    right += static_cast<int32_t>(s[7]) / 2;
                }
                out[(done + f) * SOUND_CHANNELS] = clampS16(left);
                out[(done + f) * SOUND_CHANNELS + 1U] = clampS16(right);
            }
            done += n;
        }
    }

    std::atomic<PlaybackBuffer*> buffer_{nullptr};
    std::atomic<dish_hot::WorkerWake*> onLost_{nullptr};
    std::atomic<size_t> channels_{SOUND_CHANNELS};
    std::atomic<bool> downmixToStereo_{false};
    Visitors visitors_;
    std::atomic<bool> lost_{false};
};

// Lends the states out, one for each output there is. A returned one is lent again, so there are
// never more than there were outputs at once, and none is freed. A callback of a stream long closed
// that comes to a state lent again can only make its new holder open its device once more.
template <typename Callbacks> class CallbackPool {
  public:
    Callbacks& borrow() {
        const std::lock_guard<TrackedMutex> lock(mutex_);
        for (Lent& one : all_) {
            if (one.isLent) continue;
            one.isLent = true;
            return one.callbacks;
        }
        return all_.emplace_back().callbacks;
    }
    void giveBack(const Callbacks& callbacks) {
        const std::lock_guard<TrackedMutex> lock(mutex_);
        for (Lent& one : all_) one.isLent = one.isLent && &one.callbacks != &callbacks;
    }
    size_t size() {
        const std::lock_guard<TrackedMutex> lock(mutex_);
        return all_.size();
    }

  private:
    struct Lent {
        Callbacks callbacks;
        bool isLent = true;
    };

    TrackedMutex mutex_{"viewer.soundCallbacks"};
    std::deque<Lent> all_;
};

using SoundCallbackPool = CallbackPool<SoundCallbacks>;

} // namespace dish_screen
