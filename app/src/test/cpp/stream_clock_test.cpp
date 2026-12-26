// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "stream_clock.h"

#include <gtest/gtest.h>

using dish_screen::ClockOffset;
using dish_screen::Pong;

namespace {

// The PC's clock reads `ahead` more than ours; the way there and the way back take these times.
Pong exchange(const uint64_t sentUs, const uint64_t ahead, const uint64_t there,
              const uint64_t held) {
    return Pong{1, sentUs, sentUs + there + ahead, sentUs + there + held + ahead};
}

} // namespace

TEST(ClockOffset, FindsTheOffsetAndTheRoundTrip) {
    ClockOffset offset;
    EXPECT_FALSE(offset.isKnown());
    offset.take(exchange(1000, 5000000, 400, 50), 1850);
    ASSERT_TRUE(offset.isKnown());
    EXPECT_EQ(offset.latestRoundTripUs(), 800u);
    EXPECT_EQ(offset.onHost(2000), 5002000u);
}

TEST(ClockOffset, TrustsTheShortestTripAndForgetsOldOnes) {
    ClockOffset offset;
    offset.take(exchange(1000, 5000000, 400, 0), 1800);
    // Held up on the way there: a round trip of 20 ms, and an offset 9.6 ms wrong.
    offset.take(exchange(2000, 5000000, 19600, 0), 22000);
    EXPECT_EQ(offset.latestRoundTripUs(), 20000u);
    EXPECT_EQ(offset.onHost(0), 5000000u);
    // The two clocks have drifted 3 ms apart since; in time the old exchange stops counting.
    for (int i = 0; i < 16; ++i) offset.take(exchange(30000, 5003000, 500, 0), 31000);
    EXPECT_EQ(offset.onHost(0), 5003000u);
}

TEST(ClockOffset, TakesNoAnswerThatCannotBeTrue) {
    ClockOffset offset;
    offset.take(Pong{1, 5000, 1, 2}, 4000);
    offset.take(Pong{1, 1000, 9, 2}, 4000);
    offset.take(Pong{1, 1000, 0, 9000}, 4000);
    EXPECT_FALSE(offset.isKnown());
}

TEST(ClockOffset, WorksWhicheverClockIsAhead) {
    ClockOffset offset;
    // Ours reads a million more than the PC's.
    offset.take(Pong{1, 2000000, 1000400, 1000400}, 2000800);
    EXPECT_EQ(offset.onHost(2001000), 1001000u);
}
