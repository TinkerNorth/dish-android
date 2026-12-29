// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <cstdint>
#include <limits>
#include <optional>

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

// Pure host-testable AAudio xrun/dry burst-escalation tuner.
// Steps AAudio's internal buffer up by one burst (capped at maxBursts and stream capacity) when
// hardware xruns or PlaybackBuffer dry underruns advance, throttled to 100 ms intervals so tuning
// stays off the RT callback and never over-escalates on a single transient burst.
class AAudioXRunTuner {
  public:
    static constexpr int64_t POLL_INTERVAL_MS = 100;

    constexpr void reset(const int32_t burstFrames, const int32_t initialBursts,
                         const int32_t maxBursts, const int32_t initialXRuns,
                         const uint32_t initialTimesDry, const int64_t nowMs) noexcept {
        burstFrames_ = burstFrames > 0 ? burstFrames : 0;
        currentBursts_ = initialBursts;
        maxBursts_ = maxBursts;
        lastXRuns_ = initialXRuns;
        lastTimesDry_ = initialTimesDry;
        lastCheckMs_ = nowMs;
    }

    constexpr bool canEscalate() const noexcept {
        return burstFrames_ > 0 && currentBursts_ < maxBursts_;
    }

    constexpr bool shouldPoll(const int64_t nowMs) const noexcept {
        return canEscalate() && nowMs - lastCheckMs_ >= POLL_INTERVAL_MS;
    }

    constexpr std::optional<int32_t> evaluate(const int64_t nowMs, const int32_t hardwareXRuns,
                                              const uint32_t bufferTimesDry,
                                              const int32_t capacityFrames) noexcept {
        if (!shouldPoll(nowMs)) return std::nullopt;
        lastCheckMs_ = nowMs;
        const bool hadXRun = hardwareXRuns > lastXRuns_;
        const bool hadDry = bufferTimesDry > lastTimesDry_;
        if (!hadXRun && !hadDry) return std::nullopt;
        if (hadXRun) lastXRuns_ = hardwareXRuns;
        if (hadDry) lastTimesDry_ = bufferTimesDry;
        ++currentBursts_;
        const int64_t rawTarget =
            static_cast<int64_t>(burstFrames_) * static_cast<int64_t>(currentBursts_);
        const int32_t target = rawTarget > std::numeric_limits<int32_t>::max()
                                   ? std::numeric_limits<int32_t>::max()
                                   : static_cast<int32_t>(rawTarget);
        return capacityFrames > 0 ? std::min(target, capacityFrames) : target;
    }

    constexpr int32_t currentBursts() const noexcept { return currentBursts_; }
    constexpr int32_t maxBursts() const noexcept { return maxBursts_; }
    constexpr int32_t lastXRuns() const noexcept { return lastXRuns_; }

  private:
    int32_t burstFrames_ = 0;
    int32_t currentBursts_ = 2;
    int32_t maxBursts_ = 4;
    int32_t lastXRuns_ = 0;
    uint32_t lastTimesDry_ = 0;
    int64_t lastCheckMs_ = 0;
};

} // namespace dish_screen
