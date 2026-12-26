// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "media_path.h"

#include <gtest/gtest.h>

using namespace dish_screen;

TEST(MediaPath, Android7And8WaitAndEveryLaterVersionIsCalledBack) {
    for (const int api : {24, 25, 26, 27}) EXPECT_EQ(mediaPathOf(api), MediaPath::Waits) << api;
    for (const int api : {28, 29, 30, 35, 36, 40}) {
        EXPECT_EQ(mediaPathOf(api), MediaPath::Callbacks) << api;
    }
}
