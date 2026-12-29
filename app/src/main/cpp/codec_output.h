// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <cstdint>

#include "picture_thread.h"

namespace dish_screen {

// The decoder gives a picture's time back untouched, so the time says which frame it is.
// Using realistic per-stream frame spacing (e.g. 16,666 us at 60 fps, 8,333 us at 120 fps)
// prevents hardware video decoders (NVIDIA NVDEC / Shield NVMEDIA) from estimating 1000 FPS
// and over-clocking / spamming logcat, while keeping frame recovery exact and lock-free.
inline constexpr uint32_t DEFAULT_PTS_STEP_US = 16'667U;

constexpr uint32_t ptsStepUsForFps(const int32_t fps) noexcept {
    const int32_t clamped = fps < 1 ? 60 : (fps > 480 ? 480 : fps);
    return 1'000'000U / static_cast<uint32_t>(clamped);
}

constexpr uint64_t timeOfFrame(const uint32_t frame,
                               const uint32_t ptsStepUs = DEFAULT_PTS_STEP_US) noexcept {
    return static_cast<uint64_t>(frame) * static_cast<uint64_t>(ptsStepUs);
}

constexpr uint32_t frameOfTime(const int64_t timeUs,
                               const uint32_t ptsStepUs = DEFAULT_PTS_STEP_US) noexcept {
    if (timeUs <= 0 || ptsStepUs == 0U) return 0U;
    return static_cast<uint32_t>((static_cast<uint64_t>(timeUs) + ptsStepUs / 2U) / ptsStepUs);
}

constexpr DecoderOutput outputOf(const int32_t index, const int64_t timeUs, const int32_t size,
                                 const bool isConfig, const bool isEndOfStream = false,
                                 const uint32_t ptsStepUs = DEFAULT_PTS_STEP_US) noexcept {
    DecoderOutput output;
    output.index = index;
    output.frame = frameOfTime(timeUs, ptsStepUs);
    // Surface-mode decoders deliver opaque graphic buffers where info.size may be 0 on valid
    // frames; only codec config buffers and empty end-of-stream markers are non-pictures.
    output.isPicture = index >= 0 && !isConfig && (!isEndOfStream || size != 0);
    return output;
}

} // namespace dish_screen
