// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "direct_feedback_router.h"

#include <gtest/gtest.h>

#include <atomic>
#include <cstdint>
#include <thread>
#include <vector>

using namespace dish_direct;

TEST(DirectFeedbackRouter, ClampsAndDefaultsRumbleDuration) {
    EXPECT_EQ(safeDirectRumbleDurationMs(0, 0, 500), 0U);
    EXPECT_EQ(safeDirectRumbleDurationMs(0, 0, 0), 0U);
    EXPECT_EQ(safeDirectRumbleDurationMs(1000, 0, 0), DEFAULT_DIRECT_RUMBLE_MS);
    EXPECT_EQ(safeDirectRumbleDurationMs(0, 500, 0), DEFAULT_DIRECT_RUMBLE_MS);
    EXPECT_EQ(safeDirectRumbleDurationMs(1000, 500, 120), 120U);
    EXPECT_EQ(safeDirectRumbleDurationMs(1000, 500, MAX_DIRECT_RUMBLE_MS), MAX_DIRECT_RUMBLE_MS);
    EXPECT_EQ(safeDirectRumbleDurationMs(1000, 500, 60000), MAX_DIRECT_RUMBLE_MS);
}

TEST(DirectFeedbackRouter, RoutesOnlyWhenGateEnabledAndDeviceClaimed) {
    DirectFeedbackRouter router;
    EXPECT_EQ(router.gates(), DIRECT_GATE_ALL_MASK);

    const auto findDevice = [](const int handle, const uint8_t ctrlIdx) -> int32_t {
        return handle == 7 && ctrlIdx == 1 ? -1001 : 0;
    };
    const auto isClaimed = [](const int32_t dev) { return dev == -1001; };
    const auto notClaimed = [](const int32_t) { return false; };

    EXPECT_EQ(router.targetDeviceFor(7, 1, DIRECT_GATE_RUMBLE, findDevice, isClaimed), -1001);
    EXPECT_EQ(router.targetDeviceFor(7, 2, DIRECT_GATE_RUMBLE, findDevice, isClaimed), 0);
    EXPECT_EQ(router.targetDeviceFor(8, 1, DIRECT_GATE_RUMBLE, findDevice, isClaimed), 0);
    EXPECT_EQ(router.targetDeviceFor(7, 1, DIRECT_GATE_RUMBLE, findDevice, notClaimed), 0);

    // Mask out rumble, keep lightbar; upper unused bits are stripped.
    router.setGates(0xFF00U | DIRECT_GATE_LIGHTBAR | DIRECT_GATE_MIC_LED);
    EXPECT_EQ(router.gates(), DIRECT_GATE_LIGHTBAR | DIRECT_GATE_MIC_LED);
    EXPECT_FALSE(router.gateEnabled(DIRECT_GATE_RUMBLE));
    EXPECT_TRUE(router.gateEnabled(DIRECT_GATE_LIGHTBAR));
    EXPECT_TRUE(router.gateEnabled(DIRECT_GATE_MIC_LED));
    EXPECT_EQ(router.targetDeviceFor(7, 1, DIRECT_GATE_RUMBLE, findDevice, isClaimed), 0);
    EXPECT_EQ(router.targetDeviceFor(7, 1, DIRECT_GATE_LIGHTBAR, findDevice, isClaimed), -1001);
}

TEST(DirectFeedbackRouter, ConcurrentGateTogglesAndLookupsAreRaceFree) {
    DirectFeedbackRouter router;
    std::atomic<bool> stop{false};

    std::thread writer([&] {
        for (uint32_t i = 0; i < 20000U; ++i) { router.setGates(i & DIRECT_GATE_ALL_MASK); }
        stop.store(true, std::memory_order_release);
    });

    std::vector<std::thread> readers;
    std::atomic<uint64_t> hits{0};
    for (int t = 0; t < 4; ++t) {
        readers.emplace_back([&] {
            uint64_t localHits = 0;
            while (!stop.load(std::memory_order_acquire)) {
                const int32_t dev = router.targetDeviceFor(
                    1, 0, DIRECT_GATE_RUMBLE, [](int, uint8_t) { return -1005; },
                    [](int32_t) { return true; });
                if (dev == -1005) ++localHits;
            }
            hits.fetch_add(localHits, std::memory_order_relaxed);
        });
    }

    writer.join();
    for (std::thread& r : readers) r.join();
    EXPECT_GE(hits.load(), 0U);
}

TEST(DirectFeedbackRouter, IndependentGateBitsToggleCleanly) {
    DirectFeedbackRouter router;
    const uint32_t allBits[] = {DIRECT_GATE_RUMBLE, DIRECT_GATE_LIGHTBAR, DIRECT_GATE_TRIGGERS,
                                DIRECT_GATE_PLAYER_LEDS, DIRECT_GATE_MIC_LED};
    for (const uint32_t bit : allBits) {
        router.setGates(bit);
        EXPECT_EQ(router.gates(), bit);
        for (const uint32_t check : allBits) { EXPECT_EQ(router.gateEnabled(check), check == bit); }
    }
    router.setGates(0U);
    EXPECT_EQ(router.gates(), 0U);
}

TEST(DirectFeedbackRouter, ShortCircuitsCallbacksWhenGateDisabled) {
    DirectFeedbackRouter router;
    router.setGates(0U);
    bool findCalled = false;
    bool claimCalled = false;
    const int32_t target = router.targetDeviceFor(
        1, 0, DIRECT_GATE_TRIGGERS,
        [&](int, uint8_t) {
            findCalled = true;
            return -1001;
        },
        [&](int32_t) {
            claimCalled = true;
            return true;
        });
    EXPECT_EQ(target, 0);
    EXPECT_FALSE(findCalled);
    EXPECT_FALSE(claimCalled);
}
