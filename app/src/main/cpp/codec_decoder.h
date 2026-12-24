// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <cstdint>
#include <memory>
#include <string>

#include "picture_thread.h"

namespace dish_screen {

struct PictureFormat {
    std::string decoderName;
    std::string mime;
    int32_t width = 0;
    int32_t height = 0;
    int32_t framesPerSecond = 0;
    uint32_t maxFrameBytes = 0;
};

// The platform's decoder of that name (AMediaCodec, asynchronous). Null below Android 9, which has
// no asynchronous decoder for native code.
std::unique_ptr<PictureDecoder> makeCodecDecoder(PictureFormat format);

} // namespace dish_screen
