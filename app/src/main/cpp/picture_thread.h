// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>
#include <thread>

#include "adpf_hint.h"
#include "decoder_load.h"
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
    virtual const std::string& name() const = 0;
    // How many ways there are to start it, the one that asks the most of it first.
    virtual uint32_t steps() const = 0;
    // Makes the decoder and sets it going, in the given one of its ways. False when it would not.
    virtual bool start(uint32_t step, ANativeWindow* window, DecoderEvents& events) = 0;
    // Shows on another window from the next picture on, with nothing lost.
    virtual bool moveTo(ANativeWindow* window) = 0;
    // Updates dynamic-range colorimetry for the next decoder start; returns true when the decoder
    // must be stopped and restarted cleanly to apply the new colorimetry.
    virtual bool setHdr10(bool /*hdr10*/) noexcept { return false; }
    virtual bool decode(int32_t input, const ReadyFrame& frame) = 0;
    // Gives the output back, shown now or not at all.
    virtual bool release(int32_t output, bool show) = 0;
    // After this no event comes.
    virtual void stop() = 0;
};

// How far down the ways of starting one decoder a viewing has come. It outlives a stream, so a way
// that showed nothing is not tried again when the stream is replaced. One picture thread at a time
// has it.
struct DecoderLadder {
    uint32_t step = 0;
    // Runs on this step, one after another, that showed pictures and soon failed.
    uint32_t shortRuns = 0;
};

// The thread that feeds the decoder and shows what comes out. Frames go in as they come and
// pictures out at once, the newest of those that are ready: the others are given back unshown, so
// there is never a queue. A decoder that fails or loses its window raises the link's life, which is
// how the receive thread knows to ask for a keyframe, and is made anew while the stream goes on:
// at once the first time, then after a growing pause. A way of starting it that ends without a
// picture, or falls silent, is not tried again. While no decoder could take a keyframe the link
// says so and none is asked for.
class PictureThread {
  public:
    PictureThread(DecoderLink& link, ViewerCounters& counters, const StreamClock& clock,
                  WindowMailbox& windows, std::unique_ptr<PictureDecoder> decoder,
                  DecoderLadder& ladder, uint32_t targetFps = 60);
    ~PictureThread();
    PictureThread(const PictureThread&) = delete;
    PictureThread& operator=(const PictureThread&) = delete;

    // `laneHasNews` is called on the thread whenever the link says something new to the lane: the
    // decoder has lost everything, a keyframe could be used again, or frames wait in the decoder.
    // Throws when the system has no thread left.
    void start(void* context, void (*laneHasNews)(void* context));
    void stop();
    void wake() noexcept { events_.wake.notify(); }

  private:
    static constexpr uint64_t FIRST_PAUSE_US = 50'000;
    static constexpr uint64_t LONGEST_PAUSE_US = 2'000'000;
    // A decoder that failed sooner than this after it started has had a short run.
    static constexpr uint64_t SHORT_RUN_US = 2'000'000;
    static constexpr uint32_t MOST_SHORT_RUNS = 3;
    static constexpr uint32_t LONG_SLEEP_MS = 1000;
    static constexpr size_t FED_STAMPS = 64;

    struct FrameStamp {
        uint32_t frame = 0;
        uint64_t fedUs = 0;
    };

    enum class Ending : uint8_t { Failed, Stopped };

    void run() noexcept;
    void takeWindow() noexcept;
    void showNewest() noexcept;
    void feed() noexcept;
    void reconfigureForColorimetry() noexcept;
    void giveBack(const ReadyFrame& frame) noexcept;
    void discardAll() noexcept;
    bool mayStart() const noexcept;
    void startDecoder() noexcept;
    void stopDecoder() noexcept;
    void endRun(Ending ending) noexcept;
    void stepDown() noexcept;
    void pause() noexcept;
    void raiseLife() noexcept;
    void sayWhetherAKeyframeHelps() noexcept;
    bool sayWhetherFramesWait(uint64_t nowUs) noexcept;
    void judgeTheLoad() noexcept;
    bool isSpent() const noexcept { return ladder_.step >= decoder_->steps(); }
    bool hasWork() const noexcept;
    uint32_t sleepMs() const noexcept;

    DecoderLink& link_;
    ViewerCounters& counters_;
    const StreamClock& clock_;
    WindowMailbox& windows_;
    std::unique_ptr<PictureDecoder> decoder_;
    DecoderLadder& ladder_;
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
    DecoderLoad load_;
    size_t lastJudgedReady_ = 0;
    size_t lastBehindAtReady_ = SIZE_MAX;
    uint64_t startedUs_ = 0;
    // No decoder is started before this, on the stream clock.
    uint64_t startAtUs_ = 0;
    uint64_t pauseUs_ = 0;
    std::array<FrameStamp, FED_STAMPS> fedStamps_{};
    int64_t targetFrameNs_ = 16'666'667;
    AdpfHintSession adpf_{};

    std::thread thread_;
};

} // namespace dish_screen
