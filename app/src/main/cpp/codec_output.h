// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <cstdint>

#include "picture_thread.h"

namespace dish_screen {

// The decoder gives a picture's time back untouched, so the time says which frame it is. A
// millisecond apart, because some decoders take times closer than that for the same picture.
inline constexpr int64_t US_PER_FRAME_NUMBER = 1000;

constexpr uint64_t timeOfFrame(const uint32_t frame) {
    return static_cast<uint64_t>(frame) * US_PER_FRAME_NUMBER;
}

constexpr DecoderOutput outputOf(const int32_t index, const int64_t timeUs, const int32_t size,
                                 const bool isConfig, const bool isEndOfStream = false) {
    DecoderOutput output;
    output.index = index;
    output.frame = static_cast<uint32_t>(timeUs / US_PER_FRAME_NUMBER);
    // Surface-mode decoders deliver opaque graphic buffers where info.size may be 0 on valid
    // frames; only codec config buffers and empty end-of-stream markers are non-pictures.
    output.isPicture = index >= 0 && !isConfig && (!isEndOfStream || size != 0);
    return output;
}

} // namespace dish_screen
