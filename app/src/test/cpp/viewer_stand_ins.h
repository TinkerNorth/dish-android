// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// Stand-ins for what only a device has: a window, a decoder and a sound output.

#pragma once

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <utility>

#include "picture_thread.h"
#include "queue_output.h"
#include "sound_thread.h"
#include "spsc_ring.h"
#include "tracked_mutex.h"
#include "waiting_decoder.h"
#include "worker_wake.h"

namespace stand_ins {

using namespace dish_screen;

inline ANativeWindow* windowAt(const uintptr_t n) {
    return reinterpret_cast<ANativeWindow*>(n * 16);
}

struct Seen {
    std::atomic<ANativeWindow*> window{nullptr};
    // How long a decoder takes to let go of its window.
    std::atomic<int> stopTakesMs{0};
    std::atomic<int> decoders{0};
    std::atomic<int> soundStarts{0};
    std::atomic<int> bursts{0};
};

// Decodes at once: every frame that goes in comes out.
class InstantDecoder : public PictureDecoder {
  public:
    explicit InstantDecoder(Seen& seen) : seen_(seen) {}
    ~InstantDecoder() override { stop(); }
    const std::string& name() const override { return name_; }
    uint32_t steps() const override { return 2; }
    bool start(uint32_t, ANativeWindow* window, DecoderEvents& events) override {
        events_ = &events;
        ++seen_.decoders;
        seen_.window = window;
        events.inputFree(0);
        return true;
    }
    bool moveTo(ANativeWindow* window) override {
        seen_.window = window;
        return true;
    }
    bool decode(const int32_t input, const ReadyFrame& frame) override {
        events_->outputReady(DecoderOutput{0, frame.frame, true});
        events_->inputFree(input);
        return true;
    }
    bool release(int32_t, bool) override { return true; }
    void stop() override {
        if (seen_.window.load() == nullptr) return;
        std::this_thread::sleep_for(std::chrono::milliseconds(seen_.stopTakesMs.load()));
        seen_.window = nullptr;
    }

  private:
    Seen& seen_;
    std::string name_ = "instant";
    DecoderEvents* events_ = nullptr;
};

// The same as a codec that has to be waited on. Its waits take nothing from the heap.
class InstantCodec final : public WaitingCodec {
  public:
    explicit InstantCodec(Seen& seen) : seen_(seen) {}
    const std::string& name() const override { return name_; }
    uint32_t steps() const override { return 2; }
    bool start(uint32_t, ANativeWindow* window) override {
        int32_t input = 0;
        while (inputs_.tryPop(input)) {}
        DecoderOutput output;
        while (outputs_.tryPop(output)) {}
        isHalted_ = false;
        ++seen_.decoders;
        seen_.window = window;
        inputs_.tryPush(0);
        return true;
    }
    int32_t waitForInput() override {
        int32_t input = NONE;
        waitFor(inputWake_, inputs_, input);
        return input;
    }
    DecoderOutput waitForOutput() override {
        DecoderOutput output{NONE, 0, false};
        waitFor(outputWake_, outputs_, output);
        return output;
    }
    bool moveTo(ANativeWindow* window) override {
        seen_.window = window;
        return true;
    }
    bool decode(const int32_t input, const ReadyFrame& frame) override {
        outputs_.tryPush(DecoderOutput{0, frame.frame, true});
        outputWake_.notify();
        inputs_.tryPush(input);
        inputWake_.notify();
        return true;
    }
    bool release(int32_t, bool) override { return true; }
    void halt() override {
        isHalted_ = true;
        inputWake_.notify();
        outputWake_.notify();
    }
    void discard() override { seen_.window = nullptr; }

  private:
    template <typename Ring, typename Item>
    void waitFor(dish_hot::WorkerWake& wake, Ring& ring, Item& into) {
        while (!isHalted_.load() && !ring.tryPop(into)) {
            wake.sleepUnless([&] { return isHalted_.load() || !ring.empty(); });
        }
    }

    Seen& seen_;
    std::string name_ = "instant";
    std::atomic<bool> isHalted_{true};
    dish_hot::SpscRing<int32_t, 128> inputs_;
    dish_hot::SpscRing<DecoderOutput, 128> outputs_;
    dish_hot::WorkerWake inputWake_;
    dish_hot::WorkerWake outputWake_;
};

// Asks for a burst every two milliseconds from a thread of its own, as a device does.
class AskingQueue final : public BurstQueue {
  public:
    explicit AskingQueue(Seen& seen) : seen_(seen) {}
    ~AskingQueue() override { close(); }
    bool open(uint32_t, BurstCallbacks& callbacks) override {
        callbacks_ = &callbacks;
        return true;
    }
    bool add(const int16_t*, size_t) override { return true; }
    bool play() override {
        // The platform's own thread, and not something this side took from the heap.
        const ScopedThreadRole platform(ThreadRole::Other);
        ++seen_.soundStarts;
        isClosed_ = false;
        thread_ = std::thread([this] {
            while (!isClosed_.load()) {
                callbacks_->onTurn();
                ++seen_.bursts;
                std::this_thread::sleep_for(std::chrono::milliseconds(2));
            }
        });
        return true;
    }
    void close() override {
        isClosed_ = true;
        if (thread_.joinable()) thread_.join();
    }

  private:
    Seen& seen_;
    BurstCallbacks* callbacks_ = nullptr;
    std::atomic<bool> isClosed_{false};
    std::thread thread_;
};

// Takes its time over each frame and returns a picture only once so many later frames are in. The
// pictures come from a thread of its own, as a device's do.
class SlowDecoder : public PictureDecoder {
  public:
    SlowDecoder(const std::chrono::milliseconds decode, const uint32_t holdsBack)
        : decode_(decode), holdsBack_(holdsBack) {}
    ~SlowDecoder() override { stop(); }
    const std::string& name() const override { return name_; }
    uint32_t steps() const override { return 1; }
    bool start(uint32_t, ANativeWindow*, DecoderEvents& events) override {
        events_ = &events;
        stopping_ = false;
        frames_.clear();
        for (int32_t i = 0; i < 8; ++i) events.inputFree(i);
        thread_ = std::thread([this] { run(); });
        return true;
    }
    bool moveTo(ANativeWindow*) override { return true; }
    bool decode(const int32_t input, const ReadyFrame& frame) override {
        const std::lock_guard<std::mutex> lock(mutex_);
        frames_.push_back({input, frame.frame});
        given_ = frame.frame;
        news_.notify_one();
        return true;
    }
    bool release(int32_t, bool) override { return true; }
    void stop() override {
        {
            const std::lock_guard<std::mutex> lock(mutex_);
            stopping_ = true;
        }
        news_.notify_one();
        if (thread_.joinable()) thread_.join();
    }

  private:
    void run() {
        std::unique_lock<std::mutex> lock(mutex_);
        while (!stopping_) {
            const bool isReady = !frames_.empty() && given_ - frames_.front().second >= holdsBack_;
            if (!isReady) {
                news_.wait(lock);
                continue;
            }
            const auto [input, frame] = frames_.front();
            frames_.pop_front();
            news_.wait_for(lock, decode_, [this] { return stopping_; });
            if (stopping_) return;
            events_->inputFree(input);
            events_->outputReady(DecoderOutput{0, frame, true});
        }
    }

    std::chrono::milliseconds decode_;
    uint32_t holdsBack_;
    std::string name_ = "slow";
    DecoderEvents* events_ = nullptr;
    std::mutex mutex_;
    std::condition_variable news_;
    std::deque<std::pair<int32_t, uint32_t>> frames_;
    uint32_t given_ = 0;
    bool stopping_ = false;
    std::thread thread_;
};

class NoSound : public SoundOutput {
  public:
    explicit NoSound(Seen& seen) : seen_(seen) {}
    bool start(PlaybackBuffer&, dish_hot::WorkerWake&) override {
        ++seen_.soundStarts;
        return true;
    }
    void stop() override {}
    bool isLost() const override { return false; }
    uint32_t burstFrames() const override { return 96; }

  private:
    Seen& seen_;
};

} // namespace stand_ins
