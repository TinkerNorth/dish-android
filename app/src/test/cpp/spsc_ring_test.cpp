// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "spsc_ring.h"

#include <gtest/gtest.h>

#include <array>
#include <cstdint>
#include <thread>

using dish_hot::SpscRing;

TEST(SpscRing, KeepsItsOrderAndRefusesWhenFull) {
    SpscRing<int, 4> ring;
    for (int i = 0; i < 4; ++i) EXPECT_TRUE(ring.tryPush(i));
    EXPECT_FALSE(ring.tryPush(4));
    EXPECT_EQ(ring.depth(), 4u);
    int out = -1;
    for (int i = 0; i < 4; ++i) {
        ASSERT_TRUE(ring.tryPop(out));
        EXPECT_EQ(out, i);
    }
    EXPECT_FALSE(ring.tryPop(out));
    EXPECT_TRUE(ring.empty());
}

TEST(SpscRing, MovesRunsAcrossItsEnd) {
    SpscRing<int, 8> ring;
    std::array<int, 6> in{};
    std::array<int, 6> out{};
    int next = 0;
    int expected = 0;
    for (int round = 0; round < 20; ++round) {
        for (int& v : in) v = next++;
        ASSERT_EQ(ring.push(in.data(), in.size()), in.size());
        ASSERT_EQ(ring.pop(out.data(), out.size()), out.size());
        for (const int v : out) ASSERT_EQ(v, expected++);
    }
    ASSERT_EQ(ring.push(in.data(), 6), 6u);
    EXPECT_EQ(ring.push(in.data(), 6), 2u);
}

TEST(SpscRing, CarriesEverythingBetweenTwoThreads) {
    constexpr uint64_t COUNT = 200000;
    SpscRing<uint64_t, 64> ring;
    std::thread producer([&ring] {
        for (uint64_t i = 0; i < COUNT;) {
            if (ring.tryPush(i)) {
                ++i;
            } else {
                std::this_thread::yield();
            }
        }
    });
    uint64_t expected = 0;
    while (expected < COUNT) {
        uint64_t out = 0;
        if (!ring.tryPop(out)) {
            std::this_thread::yield();
            continue;
        }
        ASSERT_EQ(out, expected);
        ++expected;
    }
    producer.join();
}
