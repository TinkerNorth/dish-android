// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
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
        if (buffer != nullptr) {
            buffer->play(out, frames);
        } else {
            std::fill_n(out, frames * SOUND_CHANNELS, int16_t{0});
        }
    }
    void onError() noexcept {
        const Visitors::Visit visit(visitors_);
        lost_.store(true, std::memory_order_seq_cst);
        dish_hot::WorkerWake* const wake = onLost_.load(std::memory_order_seq_cst);
        if (wake != nullptr) wake->notify();
    }

    // From the sound thread.
    void attach(PlaybackBuffer& buffer, dish_hot::WorkerWake& onLost) noexcept {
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
    std::atomic<PlaybackBuffer*> buffer_{nullptr};
    std::atomic<dish_hot::WorkerWake*> onLost_{nullptr};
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
