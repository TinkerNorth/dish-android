// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include <atomic>
#include <memory>
#include <utility>

#include <android/api-level.h>

#include "codec_decoder.h"
#include "codec_output.h"
#include "waiting_decoder.h"

namespace dish_screen {

namespace {

// What a wait says when nothing went wrong and no buffer came.
bool isOnlyNews(const ssize_t answer) {
    return answer == AMEDIACODEC_INFO_TRY_AGAIN_LATER ||
           answer == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED ||
           answer == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED;
}

class PlatformWaitingCodec final : public WaitingCodec {
  public:
    explicit PlatformWaitingCodec(PictureFormat format)
        : codec_(std::move(format), android_get_device_api_level()) {}

    const std::string& name() const override { return codec_.name(); }
    uint32_t steps() const override { return codec_.steps(); }
    bool start(const uint32_t step, ANativeWindow* window) override {
        halted_.store(false, std::memory_order_release);
        return codec_.start(step, window, [](AMediaCodec*) { return true; });
    }
    int32_t waitForInput() override {
        return dequeueIndex(
            halted_,
            [this] {
                return AMediaCodec_dequeueInputBuffer(codec_.codec(), WAITING_DEQUEUE_STEP_US);
            },
            isOnlyNews);
    }
    DecoderOutput waitForOutput() override {
        AMediaCodecBufferInfo info{};
        const int32_t index = dequeueIndex(
            halted_,
            [this, &info] {
                return AMediaCodec_dequeueOutputBuffer(codec_.codec(), &info,
                                                       WAITING_DEQUEUE_STEP_US);
            },
            isOnlyNews);
        const bool isConfig = (info.flags & AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG) != 0;
        const bool isEndOfStream = (info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0;
        return outputOf(index, info.presentationTimeUs, info.size, isConfig, isEndOfStream);
    }
    bool moveTo(ANativeWindow* window) override { return codec_.moveTo(window); }
    bool setHdr10(const bool hdr10) noexcept override { return codec_.setHdr10(hdr10); }
    bool setHdrStaticInfo(const uint8_t* data, const size_t len) noexcept override {
        return codec_.setHdrStaticInfo(data, len);
    }
    void setFrameRate(const int32_t fps) noexcept override { codec_.setFrameRate(fps); }
    void applyWindowFrameRate(ANativeWindow* window) noexcept override {
        codec_.applyWindowFrameRate(window);
    }
    bool decode(const int32_t input, const ReadyFrame& frame) override {
        return codec_.decode(input, frame);
    }
    bool release(const int32_t output, const bool show) override {
        return codec_.release(output, show);
    }
    void halt() override {
        halted_.store(true, std::memory_order_release);
        codec_.halt();
    }
    void discard() override { codec_.discard(); }

  private:
    PlatformCodec codec_;
    std::atomic<bool> halted_{false};
};

} // namespace

std::unique_ptr<PictureDecoder> makeWaitingCodecDecoder(PictureFormat format) {
    return std::make_unique<WaitingDecoder>(
        std::make_unique<PlatformWaitingCodec>(std::move(format)));
}

} // namespace dish_screen
