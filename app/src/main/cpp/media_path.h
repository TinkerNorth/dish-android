// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <cstdint>

namespace dish_screen {

// Which of the platform's calls decode the picture and play the sound. The two go together: a
// device has one path or the other.
enum class MediaPath : uint8_t {
    // AMediaCodec calls back and AAudio plays.
    Callbacks,
    // AMediaCodec is waited on and OpenSL ES plays.
    Waits,
};

// Native code can set the codec's callbacks, and say what an AAudio stream is for, from Android 9
// on.
inline constexpr int FIRST_API_WITH_CALLBACKS = 28;

constexpr MediaPath mediaPathOf(const int apiLevel) {
    return apiLevel >= FIRST_API_WITH_CALLBACKS ? MediaPath::Callbacks : MediaPath::Waits;
}

} // namespace dish_screen
