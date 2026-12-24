// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <atomic>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <thread>

#include "spsc_ring.h"
#include "stream_clock.h"
#include "viewer_link.h"
#include "window_mailbox.h"
#include "worker_wake.h"

namespace dish_screen {

struct DecoderOutput {
    int32_t index = 0;
    uint32_t frame = 0;
    // False for a buffer that holds no picture, such as the codec's own configuration.
    bool isPicture = false;
};

// What a decoder tells the picture thread, from the one thread its callbacks run on. A callback
// only notes and wakes: the platform forbids it to call the decoder back.
class DecoderEvents {
  public:
    void inputFree(const int32_t index) noexcept { note(inputs.tryPush(index)); }
    void outputReady(const DecoderOutput& output) noexcept { note(outputs.tryPush(output)); }
    void failed() noexcept { note(false); }

    static constexpr size_t BUFFERS = 128;
    dish_hot::SpscRing<int32_t, BUFFERS> inputs;
    dish_hot::SpscRing<DecoderOutput, BUFFERS> outputs;
    std::atomic<bool> hasFailed{false};
    dish_hot::WorkerWake wake;

  private:
    // More buffers than any decoder has: one that does not fit means it can no longer be followed.
    void note(const bool isFine) noexcept {
        if (!isFine) hasFailed.store(true, std::memory_order_seq_cst);
        wake.notify();
    }
};

// One hardware decoder showing on one window. Only the picture thread calls it.
class PictureDecoder {
  public:
    virtual ~PictureDecoder() = default;
    // Makes the decoder and sets it going. False when it would not.
    virtual bool start(ANativeWindow* window, DecoderEvents& events) = 0;
    // Shows on another window from the next picture on, with nothing lost.
    virtual bool moveTo(ANativeWindow* window) = 0;
    virtual bool decode(int32_t input, const ReadyFrame& frame) = 0;
    // Gives the output back, shown now or not at all.
    virtual bool release(int32_t output, bool show) = 0;
    // After this no event comes.
    virtual void stop() = 0;
};

// The thread that feeds the decoder and shows what comes out. Frames go in as they come and
// pictures out at once, the newest of those that are ready: the others are given back unshown, so
// there is never a queue. A decoder that fails or loses its window raises the link's life, which is
// how the receive thread knows to ask for a keyframe, and is made anew while the stream goes on.
// With no window nothing could use a keyframe, so the link says so and none is asked for.
class PictureThread {
  public:
    PictureThread(DecoderLink& link, ViewerCounters& counters, const StreamClock& clock,
                  WindowMailbox& windows, std::unique_ptr<PictureDecoder> decoder);
    ~PictureThread();
    PictureThread(const PictureThread&) = delete;
    PictureThread& operator=(const PictureThread&) = delete;

    // `laneHasNews` is called on the thread whenever the link says something new to the lane: the
    // decoder has lost everything, or there is a window again.
    void start(void* context, void (*laneHasNews)(void* context));
    void stop();
    void wake() noexcept { events_.wake.notify(); }

  private:
    using Clock = std::chrono::steady_clock;
    static constexpr std::chrono::milliseconds FIRST_RETRY{50};
    static constexpr std::chrono::milliseconds LAST_RETRY{2000};
    static constexpr uint32_t LONG_SLEEP_MS = 1000;

    void run() noexcept;
    void takeWindow() noexcept;
    void showNewest() noexcept;
    void feed() noexcept;
    void giveBack(const ReadyFrame& frame) noexcept;
    void discard(const ReadyFrame& frame) noexcept;
    void discardAll() noexcept;
    void startDecoder() noexcept;
    void stopDecoder() noexcept;
    void fail() noexcept;
    void raiseLife() noexcept;
    bool mayRetry() const noexcept { return Clock::now() >= retryAt_; }
    bool hasWork() const noexcept;
    uint32_t sleepMs() const noexcept;

    DecoderLink& link_;
    ViewerCounters& counters_;
    const StreamClock& clock_;
    WindowMailbox& windows_;
    std::unique_ptr<PictureDecoder> decoder_;
    DecoderEvents events_;
    std::atomic<bool> stopping_{false};
    void* context_ = nullptr;
    void (*laneHasNews_)(void*) = nullptr;

    // The thread's own.
    ANativeWindow* window_ = nullptr;
    bool running_ = false;
    uint32_t life_ = 0;
    // A frame of this life was handed over, so the receive thread counts on the decoder having it.
    bool isOwed_ = false;
    ReadyFrame held_{};
    bool isHolding_ = false;
    Clock::time_point retryAt_{};
    std::chrono::milliseconds retryAfter_ = FIRST_RETRY;

    std::thread thread_;
};

} // namespace dish_screen
