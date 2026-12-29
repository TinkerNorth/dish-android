// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <cstdint>

namespace dish_screen {

struct AAudioBufferPlan {
    int32_t requestedCapacityFrames = 0; // 0 = leave platform default
    int32_t initialBufferFrames = 0;
    int32_t initialBursts = 2;
    int32_t maxBursts = 4;
};

// Resolves whether an opened AAudio stream actually received LOW_LATENCY mode (LIVE-AND-1).
// On Android TV / Shield / HDMI / BT, requesting LOW_LATENCY often succeeds while silently
// downgrading to PERFORMANCE_MODE_NONE. Fall back conservatively to false when the runtime query
// symbol is unavailable so buffer sizing never under-provisions a downgraded stream.
constexpr bool resolveGrantedAAudioLowLatency(const int32_t grantedMode,
                                              const int32_t lowLatencyModeConstant,
                                              const bool hasPerformanceModeQuery) noexcept {
    return hasPerformanceModeQuery && grantedMode == lowLatencyModeConstant;
}

// Pure host-testable AAudio buffer sizing policy (LIVE-AND-1).
// On Android TV / Shield DirectOutputThread (AAUDIO_PERFORMANCE_MODE_NONE or surround > 2 ch),
// a 2-burst (512 frame / 10.7 ms) AAudio buffer underruns under normal Wi-Fi jitter (AudioFlinger
// pauses when framesReady < 256). Request >= 2048 frame capacity and start at
// max(burst * 4, 1024) frames (21.3 ms) with up to 6-burst xrun/dry escalation.
constexpr AAudioBufferPlan planAAudioBuffer(const int32_t burstFrames, const int32_t capacityFrames,
                                            const uint32_t activeChannels,
                                            const bool isLowLatencyMode) noexcept {
    AAudioBufferPlan plan;
    const bool needsDeepBuffer = activeChannels > 2U || !isLowLatencyMode;
    plan.requestedCapacityFrames = needsDeepBuffer ? 2048 : 0;
    plan.initialBursts = needsDeepBuffer ? 4 : 2;
    plan.maxBursts = needsDeepBuffer ? 6 : 4;
    if (burstFrames <= 0) return plan;
    const int32_t desired = needsDeepBuffer ? std::max(burstFrames * plan.initialBursts, 1024)
                                            : burstFrames * plan.initialBursts;
    plan.initialBufferFrames = capacityFrames > 0 ? std::min(capacityFrames, desired) : desired;
    return plan;
}

} // namespace dish_screen
