// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "codec_decoder.h"

#include <utility>

#include <android/api-level.h>
#include <dlfcn.h>

#include "codec_keys.h"
#include "codec_output.h"
#include "log_port.h"

namespace dish_screen {

namespace {

// AMediaCodec_setAsyncNotifyCallback (API 28+), opened dynamically so API 24-27 devices keep
// linking cleanly.
using SetCallback = media_status_t (*)(AMediaCodec*, AMediaCodecOnAsyncNotifyCallback, void*);

SetCallback findSetCallback() {
    static const auto found =
        reinterpret_cast<SetCallback>(dlsym(RTLD_DEFAULT, "AMediaCodec_setAsyncNotifyCallback"));
    return found;
}

DecoderEvents& eventsOf(void* userdata) { return *static_cast<DecoderEvents*>(userdata); }

void onInput(AMediaCodec*, void* userdata, const int32_t index) {
    eventsOf(userdata).inputFree(index);
}

void onOutput(AMediaCodec*, void* userdata, const int32_t index, AMediaCodecBufferInfo* info) {
    const bool isConfig = (info->flags & AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG) != 0;
    const bool isEndOfStream = (info->flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0;
    DecoderEvents& events = eventsOf(userdata);
    const uint32_t stepUs = events.ptsStepUs.load(std::memory_order_relaxed);
    events.outputReady(
        outputOf(index, info->presentationTimeUs, info->size, isConfig, isEndOfStream, stepUs));
}

// Propagates live in-band resolution and color-transfer changes (SDR <-> HDR10) lock-free into
// DecoderEvents so the Play surface refits aspect ratio, colorMode, and preferredDisplayModeId.
void onFormat(AMediaCodec*, void* userdata, AMediaFormat* format) {
    if (userdata == nullptr || format == nullptr) return;
    const ParsedOutputFormat parsed = extractOutputFormat(format);
    eventsOf(userdata).formatChanged(parsed.width, parsed.height, parsed.hasTransfer,
                                     parsed.isHdr10);
}

void onError(AMediaCodec*, void* userdata, const media_status_t error, const int32_t action,
             const char* detail) {
    dish_log::error("picture decoder: error %d, action %d: %s", static_cast<int>(error), action,
                    detail == nullptr ? "" : detail);
    eventsOf(userdata).failed();
}

class CodecDecoder final : public PictureDecoder {
  public:
    explicit CodecDecoder(PictureFormat format)
        : codec_(std::move(format), android_get_device_api_level()) {}
    ~CodecDecoder() override { stop(); }

    const std::string& name() const override { return codec_.name(); }
    uint32_t steps() const override { return codec_.steps(); }

    bool start(const uint32_t step, ANativeWindow* window, DecoderEvents& events) override {
        const auto listen = [this, &events](AMediaCodec* codec) {
            events.ptsStepUs.store(codec_.ptsStepUs(), std::memory_order_release);
            const AMediaCodecOnAsyncNotifyCallback callback = {onInput, onOutput, onFormat,
                                                               onError};
            return findSetCallback()(codec, callback, &events) == AMEDIA_OK;
        };
        return codec_.start(step, window, listen);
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
    void stop() override {
        codec_.halt();
        codec_.discard();
    }

  private:
    PlatformCodec codec_;
};

} // namespace

std::unique_ptr<PictureDecoder> makeCodecDecoder(PictureFormat format) {
    if (findSetCallback() == nullptr) return nullptr;
    return std::make_unique<CodecDecoder>(std::move(format));
}

} // namespace dish_screen
