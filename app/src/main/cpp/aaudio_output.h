// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstdint>
#include <memory>

#include "sound_thread.h"

namespace dish_screen {

enum class AAudioSharing : uint8_t { Exclusive, Shared };
enum class AAudioPerformance : uint8_t { LowLatency, None };

struct AAudioMode {
    AAudioSharing sharing = AAudioSharing::Exclusive;
    AAudioPerformance performance = AAudioPerformance::LowLatency;
};

// Try exclusive low-latency first, then shared low-latency, then shared none so quirky audio HALs
// on Android 9/10 (Samsung, BT-SCO, USB DACs) still open instead of going permanently silent.
inline constexpr std::array<AAudioMode, 3> AAUDIO_OPEN_MODES = {{
    {AAudioSharing::Exclusive, AAudioPerformance::LowLatency},
    {AAudioSharing::Shared, AAudioPerformance::LowLatency},
    {AAudioSharing::Shared, AAudioPerformance::None},
}};

template <typename Attempt> bool openAAudioWithFallback(Attempt&& attempt) {
    for (const AAudioMode mode : AAUDIO_OPEN_MODES) {
        if (attempt(mode)) return true;
    }
    return false;
}

// Plays through AAudio in its low-latency mode (2.0 stereo, 5.1, or 7.1 surround). Null where the
// system has no AAudio or one that cannot be told what the sound is for, which is below Android 9.
std::unique_ptr<SoundOutput> makeAAudioOutput(uint32_t channels = SOUND_CHANNELS);

} // namespace dish_screen
