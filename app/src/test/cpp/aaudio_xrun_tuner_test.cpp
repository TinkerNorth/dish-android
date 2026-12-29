// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "aaudio_sizing.h"

#include <gtest/gtest.h>

#include <cstdint>
#include <limits>
#include <optional>

using namespace dish_screen;

TEST(AAudioSizing, ResolvesGrantedLowLatencyConservatively) {
    EXPECT_TRUE(resolveGrantedAAudioLowLatency(12, 12, true));
    EXPECT_FALSE(resolveGrantedAAudioLowLatency(10, 12, true));
    EXPECT_FALSE(resolveGrantedAAudioLowLatency(12, 12, false));
}

TEST(AAudioSizing, PlansLowLatencyStereoAndDeepSurroundBuffers) {
    const AAudioBufferPlan lowStereo = planAAudioBuffer(96, 1024, 2, true);
    EXPECT_EQ(lowStereo.requestedCapacityFrames, 0);
    EXPECT_EQ(lowStereo.initialBursts, 2);
    EXPECT_EQ(lowStereo.maxBursts, 4);
    EXPECT_EQ(lowStereo.initialBufferFrames, 192);

    const AAudioBufferPlan downgradedStereo = planAAudioBuffer(192, 2048, 2, false);
    EXPECT_EQ(downgradedStereo.requestedCapacityFrames, 2048);
    EXPECT_EQ(downgradedStereo.initialBursts, 4);
    EXPECT_EQ(downgradedStereo.maxBursts, 6);
    EXPECT_EQ(downgradedStereo.initialBufferFrames, 1024);

    const AAudioBufferPlan surroundCap = planAAudioBuffer(256, 768, 6, true);
    EXPECT_EQ(surroundCap.requestedCapacityFrames, 2048);
    EXPECT_EQ(surroundCap.initialBursts, 4);
    EXPECT_EQ(surroundCap.maxBursts, 6);
    EXPECT_EQ(surroundCap.initialBufferFrames, 768);
}

TEST(AAudioXRunTuner, Enforces100MsPollThrottle) {
    AAudioXRunTuner tuner;
    tuner.reset(96, 2, 4, 0, 0, 1000);

    EXPECT_FALSE(tuner.shouldPoll(1099));
    EXPECT_EQ(tuner.evaluate(1099, 3, 2, 1024), std::nullopt);
    EXPECT_EQ(tuner.currentBursts(), 2);

    EXPECT_TRUE(tuner.shouldPoll(1100));
    const std::optional<int32_t> stepped = tuner.evaluate(1100, 3, 0, 1024);
    ASSERT_TRUE(stepped.has_value());
    EXPECT_EQ(*stepped, 288);
    EXPECT_EQ(tuner.currentBursts(), 3);

    // Next poll must wait another full 100 ms even if more xruns arrive immediately.
    EXPECT_EQ(tuner.evaluate(1150, 4, 1, 1024), std::nullopt);
    EXPECT_EQ(tuner.currentBursts(), 3);
}

TEST(AAudioXRunTuner, EscalatesOnEitherHardwareXRunOrBufferDryAndCombinesSimultaneous) {
    AAudioXRunTuner tuner;
    tuner.reset(128, 2, 6, 5, 10, 0);

    // No change in counters at poll interval does not escalate.
    EXPECT_EQ(tuner.evaluate(100, 5, 10, 2048), std::nullopt);
    EXPECT_EQ(tuner.currentBursts(), 2);

    // Hardware xrun alone escalates by 1 burst.
    EXPECT_EQ(tuner.evaluate(200, 6, 10, 2048), 384);
    EXPECT_EQ(tuner.currentBursts(), 3);

    // Buffer dry alone escalates by 1 burst.
    EXPECT_EQ(tuner.evaluate(300, 6, 11, 2048), 512);
    EXPECT_EQ(tuner.currentBursts(), 4);

    // Simultaneous xrun + dry still escalates by only 1 burst.
    EXPECT_EQ(tuner.evaluate(400, 9, 15, 2048), 640);
    EXPECT_EQ(tuner.currentBursts(), 5);

    // Final step hits maxBursts = 6.
    EXPECT_EQ(tuner.evaluate(500, 10, 15, 2048), 768);
    EXPECT_EQ(tuner.currentBursts(), 6);

    // Further xruns past maxBursts stop polling and return nullopt.
    EXPECT_FALSE(tuner.shouldPoll(600));
    EXPECT_EQ(tuner.evaluate(600, 11, 16, 2048), std::nullopt);
    EXPECT_EQ(tuner.currentBursts(), 6);
}

TEST(AAudioXRunTuner, ClampsTargetToCapacityAndHandlesZeroBurst) {
    AAudioXRunTuner tuner;
    tuner.reset(256, 4, 6, 0, 0, 500);

    // 5 * 256 = 1280, clamped to stream capacity 1100.
    EXPECT_EQ(tuner.evaluate(600, 1, 0, 1100), 1100);
    // Capacity <= 0 leaves target unclamped (6 * 256 = 1536).
    EXPECT_EQ(tuner.evaluate(700, 2, 0, 0), 1536);

    // Zero or negative burst frames disables tuning cleanly.
    tuner.reset(0, 2, 4, 0, 0, 0);
    EXPECT_FALSE(tuner.shouldPoll(1000));
    EXPECT_EQ(tuner.evaluate(1000, 5, 5, 1024), std::nullopt);
}

TEST(AAudioSizing, PlansZeroBurstAndSurround71DeepBuffer) {
    const AAudioBufferPlan zeroBurst = planAAudioBuffer(0, 2048, 2, true);
    EXPECT_EQ(zeroBurst.initialBufferFrames, 0);
    EXPECT_EQ(zeroBurst.requestedCapacityFrames, 0);

    const AAudioBufferPlan surround71 = planAAudioBuffer(192, 0, 8, true);
    EXPECT_EQ(surround71.requestedCapacityFrames, 2048);
    EXPECT_EQ(surround71.initialBursts, 4);
    EXPECT_EQ(surround71.maxBursts, 6);
    EXPECT_EQ(surround71.initialBufferFrames, 1024);
}

TEST(AAudioXRunTuner, ResetRestartsEscalationWindowAndBaselineCounters) {
    AAudioXRunTuner tuner;
    tuner.reset(96, 2, 4, 0, 0, 0);
    EXPECT_EQ(tuner.evaluate(100, 1, 0, 1024), 288);
    EXPECT_EQ(tuner.evaluate(200, 2, 0, 1024), 384);
    EXPECT_FALSE(tuner.shouldPoll(300));

    // Reopening a stream resets bursts and baselines cleanly.
    tuner.reset(192, 4, 6, 10, 20, 5000);
    EXPECT_EQ(tuner.currentBursts(), 4);
    EXPECT_EQ(tuner.maxBursts(), 6);
    EXPECT_EQ(tuner.lastXRuns(), 10);
    EXPECT_FALSE(tuner.shouldPoll(5099));
    EXPECT_EQ(tuner.evaluate(5100, 10, 20, 2048), std::nullopt);
    EXPECT_EQ(tuner.evaluate(5200, 10, 21, 2048), 960);
}

TEST(AAudioXRunTuner, CanEscalateTracksBurstCapAndClampsInt64Overflow) {
    AAudioXRunTuner tuner;
    tuner.reset(0, 2, 4, 0, 0, 0);
    EXPECT_FALSE(tuner.canEscalate());

    tuner.reset(128, 2, 3, 0, 0, 0);
    EXPECT_TRUE(tuner.canEscalate());
    EXPECT_EQ(tuner.evaluate(100, 1, 0, 2048), 384);
    EXPECT_FALSE(tuner.canEscalate());

    // Huge burstFrames * currentBursts must use int64_t and clamp to INT32_MAX without signed UB.
    const int32_t hugeBurst = std::numeric_limits<int32_t>::max() / 2;
    tuner.reset(hugeBurst, 2, 4, 0, 0, 0);
    EXPECT_TRUE(tuner.canEscalate());
    EXPECT_EQ(tuner.evaluate(100, 1, 0, 0), std::numeric_limits<int32_t>::max());
}
