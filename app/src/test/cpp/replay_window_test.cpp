// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "replay_window.h"

#include <gtest/gtest.h>

#include <cstdint>
#include <random>
#include <set>

using dish_screen::ReplayWindow;

TEST(ReplayWindow, TakesTheFirstNumberWhateverItIs) {
    ReplayWindow window;
    EXPECT_TRUE(window.mayAccept(0));
    EXPECT_TRUE(window.mayAccept(1ULL << 40U));
    window.accept(0);
    EXPECT_FALSE(window.mayAccept(0));
    EXPECT_TRUE(window.mayAccept(1));
}

TEST(ReplayWindow, TakesEachNumberInsideTheWindowOnceInAnyOrder) {
    ReplayWindow window;
    window.accept(20000);
    EXPECT_TRUE(window.mayAccept(20000 - ReplayWindow::SPAN));
    EXPECT_FALSE(window.mayAccept(20000 - ReplayWindow::SPAN - 1));
    window.accept(20000 - ReplayWindow::SPAN);
    EXPECT_FALSE(window.mayAccept(20000 - ReplayWindow::SPAN));
    EXPECT_TRUE(window.mayAccept(19999));
    window.accept(19999);
    EXPECT_FALSE(window.mayAccept(19999));
    EXPECT_FALSE(window.mayAccept(20000));
}

TEST(ReplayWindow, AgreesWithASetOfEveryNumberItTook) {
    ReplayWindow window;
    std::set<uint64_t> taken;
    std::mt19937 random(7);
    uint64_t top = 100;
    for (int i = 0; i < 200000; ++i) {
        top += random() % 3;
        if (random() % 4000 == 0) top += random() % 60000;
        const uint64_t back = random() % 20000;
        const uint64_t number = back > top ? 0 : top - back;
        const uint64_t highest = taken.empty() ? 0 : *taken.rbegin();
        const bool isNew =
            taken.count(number) == 0 && (taken.empty() || number + ReplayWindow::SPAN >= highest);
        ASSERT_EQ(window.mayAccept(number), isNew) << number << " under " << highest;
        if (!isNew) continue;
        window.accept(number);
        taken.insert(number);
    }
}

TEST(ReplayWindow, FindsTheLongestRunThatNeverCame) {
    ReplayWindow window;
    for (uint64_t n = 0; n < 1000; ++n) {
        const bool isLost = (n >= 100 && n < 103) || (n >= 500 && n < 700) || n == 900;
        if (!isLost) window.accept(n);
    }
    EXPECT_EQ(window.longestGapSince(0), 200u);
    EXPECT_EQ(window.longestGapSince(699), 1u);
    EXPECT_EQ(window.longestGapSince(950), 0u);
    window.accept(600);
    EXPECT_EQ(window.longestGapSince(0), 100u);
}

TEST(ReplayWindow, LooksForGapsNoFurtherBackThanTheWindow) {
    ReplayWindow window;
    window.accept(0);
    window.accept(100000);
    EXPECT_EQ(window.longestGapSince(0), ReplayWindow::SPAN);
    EXPECT_EQ(window.longestGapSince(100000), 0u);
}

TEST(ReplayWindow, TerminatesCleanlyAtUint64MaxWithoutWrapping) {
    ReplayWindow window;
    window.accept(0);
    window.accept(UINT64_MAX);
    EXPECT_EQ(window.longestGapSince(0), ReplayWindow::SPAN);
    EXPECT_EQ(window.longestGapSince(UINT64_MAX - 10), 9u);
    EXPECT_EQ(window.longestGapSince(UINT64_MAX), 0u);

    ReplayWindow fullEnd;
    for (uint64_t n = UINT64_MAX - 127; n != UINT64_MAX; ++n) fullEnd.accept(n);
    fullEnd.accept(UINT64_MAX);
    EXPECT_EQ(fullEnd.longestGapSince(UINT64_MAX - 127), 0u);
}
