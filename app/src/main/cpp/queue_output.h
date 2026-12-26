// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <atomic>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <memory>

#include "playback_buffer.h"
#include "sound_callbacks.h"
#include "sound_thread.h"

namespace dish_screen {

class BurstCallbacks;

// A device that plays bursts from a queue and asks for one more each time it has played one.
class BurstQueue {
  public:
    virtual ~BurstQueue() = default;
    // Opens the device, silent, with room for so many bursts. It asks by calling onTurn.
    virtual bool open(uint32_t bursts, BurstCallbacks& callbacks) = 0;
    // From any thread. The samples stay as they are until the device asks for more.
    virtual bool add(const int16_t* samples, size_t bytes) = 0;
    virtual bool play() = 0;
    // Does nothing to one that is not open. A last onTurn may still come.
    virtual void close() = 0;
};

// What the callbacks of such a device are given. Never freed, as the bursts in it are what the
// device reads.
class BurstCallbacks {
  public:
    static constexpr uint32_t MOST_FRAMES = 2048;
    static constexpr uint32_t BURSTS = 2;
    using Clock = std::chrono::steady_clock;

    // From the device's thread.
    void onTurn() noexcept;

    // From the sound thread.
    void attach(PlaybackBuffer& buffer, dish_hot::WorkerWake& onLost, BurstQueue& queue,
                uint32_t frames) noexcept;
    // Once this returns no callback touches the buffer, the wake or the queue.
    void detach() noexcept;
    // Hands the device its first bursts, which are silent.
    bool prime() noexcept;
    bool isLost() const noexcept { return sound_.isLost(); }
    Clock::duration sinceLastTurn(const Clock::time_point now) const noexcept {
        return now.time_since_epoch() - Clock::duration(turnedAt_.load(std::memory_order_relaxed));
    }

  private:
    void noteTurn() noexcept {
        turnedAt_.store(Clock::now().time_since_epoch().count(), std::memory_order_relaxed);
    }

    SoundCallbacks sound_;
    Visitors visitors_;
    std::atomic<BurstQueue*> queue_{nullptr};
    std::atomic<Clock::rep> turnedAt_{0};
    // The device's own once it plays.
    std::array<std::array<int16_t, MOST_FRAMES * SOUND_CHANNELS>, BURSTS> bursts_{};
    uint32_t frames_ = 0;
    uint32_t next_ = 0;
};

// Plays through such a device. `deviceBurst` is how many frames it takes at once on its fast path,
// 0 when nobody knows.
class QueueOutput final : public SoundOutput {
  public:
    // A device that plays asks for a burst every few milliseconds, also while the PC is silent.
    static constexpr std::chrono::milliseconds LOST_AFTER{2000};
    static constexpr uint32_t USUAL_BURST = 256;

    QueueOutput(std::unique_ptr<BurstQueue> queue, uint32_t deviceBurst);
    ~QueueOutput() override;

    bool start(PlaybackBuffer& buffer, dish_hot::WorkerWake& onLost) override;
    void stop() override;
    bool isLost() const override { return isLostAt(BurstCallbacks::Clock::now()); }
    bool isLostAt(BurstCallbacks::Clock::time_point now) const {
        return callbacks_.isLost() || callbacks_.sinceLastTurn(now) >= LOST_AFTER;
    }
    uint32_t burstFrames() const override { return burstFrames_; }

  private:
    BurstCallbacks& callbacks_;
    std::unique_ptr<BurstQueue> queue_;
    uint32_t burstFrames_;
};

} // namespace dish_screen
