// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <thread>

#include "picture_thread.h"
#include "tracked_mutex.h"
#include "worker_wake.h"

namespace dish_screen {

// A decoder that says nothing by itself: whoever wants to know waits for it. One thread may be in
// each wait while a third makes the other calls (docs/ARCHITECTURE.md, "Android 7 and 8").
class WaitingCodec {
  public:
    static constexpr int32_t NONE = -1;

    virtual ~WaitingCodec() = default;
    virtual const std::string& name() const = 0;
    virtual uint32_t steps() const = 0;
    virtual bool start(uint32_t step, ANativeWindow* window) = 0;
    // Optional sink for out-of-band output-format changes (API 24-27 Adaptive Playback).
    virtual void attachEvents(DecoderEvents* /*events*/) noexcept {}
    // Until an input is free. NONE once the codec has failed or was halted, and from then on.
    virtual int32_t waitForInput() = 0;
    // Until an output is ready. Its index is NONE where waitForInput would be.
    virtual DecoderOutput waitForOutput() = 0;
    virtual bool moveTo(ANativeWindow* window) = 0;
    virtual bool setHdr10(bool /*hdr10*/) noexcept { return false; }
    virtual bool setHdrStaticInfo(const uint8_t* /*data*/, size_t /*len*/) noexcept {
        return false;
    }
    virtual void setFrameRate(int32_t /*fps*/) noexcept {}
    virtual void applyWindowFrameRate(ANativeWindow* /*window*/) noexcept {}
    virtual bool decode(int32_t input, const ReadyFrame& frame) = 0;
    virtual bool release(int32_t output, bool show) = 0;
    // Stops the codec, and both waits return.
    virtual void halt() = 0;
    // Once nobody waits any more.
    virtual void discard() = 0;
};

// Bounded dequeue step for Android 7/8 HALs whose blocking dequeue ignores AMediaCodec_stop.
inline constexpr int64_t WAITING_DEQUEUE_STEP_US = 20'000;

template <typename Wait, typename IsRetry>
int32_t dequeueIndex(const std::atomic<bool>& halted, Wait&& wait, IsRetry&& isRetry) {
    while (!halted.load(std::memory_order_acquire)) {
        const auto answer = wait();
        if (isRetry(answer)) continue;
        return answer < 0 ? WaitingCodec::NONE : static_cast<int32_t>(answer);
    }
    return WaitingCodec::NONE;
}

// Makes a decoder that tells what happens of one that has to be waited on. Two threads do the
// waiting, one for the inputs that are free and one for the outputs that are ready, so neither has
// to be polled and a held picture never keeps a free input from being seen. Both live as long as
// this does and sleep between two runs, so starting a decoder starts no thread.
class WaitingDecoder final : public PictureDecoder {
  public:
    // Throws when the system has no thread left.
    explicit WaitingDecoder(std::unique_ptr<WaitingCodec> codec);
    ~WaitingDecoder() override;

    const std::string& name() const override { return codec_->name(); }
    uint32_t steps() const override { return codec_->steps(); }
    bool start(uint32_t step, ANativeWindow* window, DecoderEvents& events) override;
    bool moveTo(ANativeWindow* window) override { return codec_->moveTo(window); }
    bool setHdr10(const bool hdr10) noexcept override { return codec_->setHdr10(hdr10); }
    bool setHdrStaticInfo(const uint8_t* data, const size_t len) noexcept override {
        return codec_->setHdrStaticInfo(data, len);
    }
    void setFrameRate(const int32_t fps) noexcept override { codec_->setFrameRate(fps); }
    void applyWindowFrameRate(ANativeWindow* window) noexcept override {
        codec_->applyWindowFrameRate(window);
    }
    bool decode(const int32_t input, const ReadyFrame& frame) override {
        return codec_->decode(input, frame);
    }
    bool release(const int32_t output, const bool show) override {
        return codec_->release(output, show);
    }
    void stop() override;

  private:
    // One of the two threads.
    struct Waiter {
        dish_hot::WorkerWake wake;
        // The runs it was asked to follow and the runs it has left.
        std::atomic<uint32_t> asked{0};
        std::atomic<uint32_t> left{0};
        std::thread thread;
    };

    template <typename Follow> void live(const char* name, Waiter& self, Follow&& follow) noexcept;
    bool takeInput() noexcept;
    bool takeOutput() noexcept;
    void quit() noexcept;
    void waitUntilLeft(const Waiter& waiter) noexcept;

    std::unique_ptr<WaitingCodec> codec_;
    // Set while no waiter follows a run.
    DecoderEvents* events_ = nullptr;
    bool isFollowed_ = false;
    std::atomic<bool> halted_{false};
    std::atomic<bool> quitting_{false};
    dish_hot::WorkerWake leftWake_;
    Waiter inputs_;
    Waiter outputs_;
};

} // namespace dish_screen
