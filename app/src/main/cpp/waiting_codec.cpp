// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include <memory>
#include <utility>

#include <android/api-level.h>

#include "codec_decoder.h"
#include "codec_output.h"
#include "waiting_decoder.h"

namespace dish_screen {

namespace {

constexpr int64_t FOR_EVER = -1;

// What a wait says when nothing went wrong and no buffer came.
bool isOnlyNews(const ssize_t answer) {
    return answer == AMEDIACODEC_INFO_TRY_AGAIN_LATER ||
           answer == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED ||
           answer == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED;
}

template <typename Wait> int32_t indexFrom(Wait&& wait) {
    ssize_t answer = wait();
    while (isOnlyNews(answer)) answer = wait();
    return answer < 0 ? WaitingCodec::NONE : static_cast<int32_t>(answer);
}

class PlatformWaitingCodec final : public WaitingCodec {
  public:
    explicit PlatformWaitingCodec(PictureFormat format)
        : codec_(std::move(format), android_get_device_api_level()) {}

    const std::string& name() const override { return codec_.name(); }
    uint32_t steps() const override { return codec_.steps(); }
    bool start(const uint32_t step, ANativeWindow* window) override {
        return codec_.start(step, window, [](AMediaCodec*) { return true; });
    }
    int32_t waitForInput() override {
        return indexFrom(
            [this] { return AMediaCodec_dequeueInputBuffer(codec_.codec(), FOR_EVER); });
    }
    DecoderOutput waitForOutput() override {
        AMediaCodecBufferInfo info{};
        const int32_t index = indexFrom([this, &info] {
            return AMediaCodec_dequeueOutputBuffer(codec_.codec(), &info, FOR_EVER);
        });
        const bool isConfig = (info.flags & AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG) != 0;
        return outputOf(index, info.presentationTimeUs, info.size, isConfig);
    }
    bool moveTo(ANativeWindow* window) override { return codec_.moveTo(window); }
    bool decode(const int32_t input, const ReadyFrame& frame) override {
        return codec_.decode(input, frame);
    }
    bool release(const int32_t output, const bool show) override {
        return codec_.release(output, show);
    }
    void halt() override { codec_.halt(); }
    void discard() override { codec_.discard(); }

  private:
    PlatformCodec codec_;
};

} // namespace

std::unique_ptr<PictureDecoder> makeWaitingCodecDecoder(PictureFormat format) {
    return std::make_unique<WaitingDecoder>(
        std::make_unique<PlatformWaitingCodec>(std::move(format)));
}

} // namespace dish_screen
