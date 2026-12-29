// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>

#include <media/NdkMediaCodec.h>

#include "picture_config_mailbox.h"
#include "picture_thread.h"

namespace dish_screen {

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

    // `prepare` is given the codec between its making and its configuring, and may refuse it.
    template <typename Prepare>
    bool start(const uint32_t step, ANativeWindow* window, Prepare&& prepare) {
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
    AMediaCodec* codec_ = nullptr;
};

} // namespace dish_screen
