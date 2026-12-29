// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>

#include <media/NdkMediaCodec.h>

#include "codec_output.h"
#include "picture_config_mailbox.h"
#include "picture_thread.h"

namespace dish_screen {

struct ParsedOutputFormat {
    int32_t width = 0;
    int32_t height = 0;
    bool hasTransfer = false;
    bool isHdr10 = false;
};

// Shared NDK output-format parser (crop rect -> crop-* int32 -> padded width/height + color
// transfer) used by both async CodecDecoder (API 28+) and sync PlatformWaitingCodec (API 24-27).
ParsedOutputFormat extractOutputFormat(AMediaFormat* format) noexcept;

struct PictureFormat {
    std::string decoderName;
    std::string mime;
    int32_t width = 0;
    int32_t height = 0;
    int32_t framesPerSecond = 0;
    uint32_t maxFrameBytes = 0;
    bool hdr10 = false;
    bool allowHdr10 = false;
    bool hasHdrStaticInfo = false;
    std::array<uint8_t, HDR_STATIC_INFO_BYTES> hdrStaticInfo{};
    int32_t maxWidth = 0;
    int32_t maxHeight = 0;
};

// The platform's decoder of a stream's picture: how it is configured and what is done with its
// buffers, whichever way it tells of them.
class PlatformCodec {
  public:
    PlatformCodec(PictureFormat format, int apiLevel);
    ~PlatformCodec();
    PlatformCodec(const PlatformCodec&) = delete;
    PlatformCodec& operator=(const PlatformCodec&) = delete;

    const std::string& name() const { return format_.decoderName; }
    uint32_t steps() const;
    // Immutable per codec run; computed before prepare() & AMediaCodec_start().
    uint32_t ptsStepUs() const noexcept { return runPtsStepUs_; }

    // `prepare` is given the codec between its making and its configuring, and may refuse it.
    template <typename Prepare>
    bool start(const uint32_t step, ANativeWindow* window, Prepare&& prepare) {
        runPtsStepUs_ = ptsStepUsForFps(format_.framesPerSecond);
        return say(step, create() && prepare(codec_) && run(step, window));
    }
    bool moveTo(ANativeWindow* window);
    bool setHdr10(bool hdr10) noexcept;
    bool setHdrStaticInfo(const uint8_t* data, size_t len) noexcept;
    void setFrameRate(int32_t framesPerSecond) noexcept;
    void applyWindowFrameRate(ANativeWindow* window) noexcept;
    bool decode(int32_t input, const ReadyFrame& frame);
    bool release(int32_t output, bool show);
    // Each does nothing where there is no codec.
    void halt();
    void discard();

    AMediaCodec* codec() const { return codec_; }

  private:
    bool create();
    bool run(uint32_t step, ANativeWindow* window);
    bool say(uint32_t step, bool isFine) const;

    PictureFormat format_;
    int apiLevel_;
    uint32_t runPtsStepUs_ = DEFAULT_PTS_STEP_US;
    AMediaCodec* codec_ = nullptr;
};

} // namespace dish_screen
