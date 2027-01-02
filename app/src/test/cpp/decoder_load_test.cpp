// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "decoder_load.h"

#include <gtest/gtest.h>

#include <initializer_list>

using dish_screen::DecoderLoad;

namespace {

constexpr uint64_t MS = 1000;

// Tells the load what a decoder does, frame by frame.
class Load : public ::testing::Test {
  protected:
    DecoderLoad load;
    uint32_t newest = 0;
    uint32_t oldest = 1;

    void give(const uint64_t nowUs, const int count = 1) {
        for (int i = 0; i < count; ++i) load.given(++newest, nowUs);
        load.judge(0, nowUs);
    }
    // Pictures that are there together are judged together.
    void leave(const uint64_t nowUs, const int count = 1) {
        for (int i = 0; i < count; ++i) load.left(oldest++);
        load.judge(0, nowUs);
    }
    // One frame in and its picture out, so the decoder is known to hold nothing back.
    void keepUpOnce() {
        give(0);
        leave(0);
        ASSERT_FALSE(load.isBehind());
    }
};

} // namespace

TEST_F(Load, UntilTheFirstPictureNothingWaits) {
    for (int i = 0; i < 12; ++i) {
        give(static_cast<uint64_t>(i) * 16 * MS);
        EXPECT_FALSE(load.isBehind());
    }
}

TEST_F(Load, IsBehindWhenTwoWaitAsAPictureLeaves) {
    keepUpOnce();
    give(10 * MS, 3);
    EXPECT_FALSE(load.isBehind());
    leave(20 * MS);
    EXPECT_TRUE(load.isBehind());
}

TEST_F(Load, IsNotBehindWhenOneWaitsAsAPictureLeaves) {
    keepUpOnce();
    give(10 * MS, 2);
    leave(20 * MS);
    EXPECT_FALSE(load.isBehind());
}

TEST_F(Load, IsBehindWhenFourWaitAtAnyTime) {
    keepUpOnce();
    give(10 * MS, 3);
    EXPECT_FALSE(load.isBehind());
    give(11 * MS);
    EXPECT_TRUE(load.isBehind());
}

TEST_F(Load, AFrameThatFindsNoInputBufferWaitsToo) {
    keepUpOnce();
    give(10 * MS, 2);
    load.judge(1, 11 * MS);
    EXPECT_FALSE(load.isBehind());
    load.judge(2, 12 * MS);
    EXPECT_TRUE(load.isBehind());
}

TEST_F(Load, StopsBeingBehindWhenAtMostOneWaitsAsAPictureLeaves) {
    keepUpOnce();
    give(10 * MS, 4);
    ASSERT_TRUE(load.isBehind());
    leave(30 * MS);
    EXPECT_TRUE(load.isBehind());
    leave(50 * MS);
    EXPECT_TRUE(load.isBehind());
    leave(70 * MS);
    EXPECT_FALSE(load.isBehind());
}

TEST_F(Load, FramesThatCameTogetherAndAreDecodedAtOnceNeverWait) {
    keepUpOnce();
    for (uint64_t at = 1; at < 50; ++at) {
        give(at * 50 * MS, 3);
        leave(at * 50 * MS + 100, 3);
        EXPECT_FALSE(load.isBehind());
    }
}

TEST_F(Load, IsNeverBehindForLongerThanATenthOfASecondWithoutAPicture) {
    keepUpOnce();
    give(10 * MS, 4);
    ASSERT_TRUE(load.isBehind());
    EXPECT_EQ(load.nextUs(), 110 * MS);
    load.judge(0, 110 * MS - 1);
    EXPECT_TRUE(load.isBehind());
    load.judge(0, 110 * MS);
    EXPECT_FALSE(load.isBehind());
    // What it holds is what it holds when it keeps up: only four more would wait.
    give(120 * MS, 3);
    EXPECT_FALSE(load.isBehind());
    give(121 * MS);
    EXPECT_TRUE(load.isBehind());
}

TEST_F(Load, EachPictureGivesItAnotherTenthOfASecond) {
    keepUpOnce();
    give(10 * MS, 6);
    leave(100 * MS);
    load.judge(0, 199 * MS);
    EXPECT_TRUE(load.isBehind());
}

TEST_F(Load, ADecoderThatIsOnlySlowIsNotTakenForOneThatHoldsPicturesBack) {
    keepUpOnce();
    give(10 * MS, 4);
    load.judge(0, 110 * MS);
    ASSERT_FALSE(load.isBehind());
    // A picture with nothing new to spur it: three waited all along.
    leave(160 * MS);
    EXPECT_TRUE(load.isBehind());
}

TEST_F(Load, ADecoderThatHoldsTwoPicturesBackIsNeverBehind) {
    for (uint64_t at = 0; at < 100; ++at) {
        give(at * 16 * MS);
        if (at >= 2) leave(at * 16 * MS + 5 * MS);
        EXPECT_FALSE(load.isBehind()) << at;
    }
}

TEST_F(Load, FramesThatPiledUpBehindASlowFirstPictureWait) {
    give(0, 12);
    leave(300 * MS);
    EXPECT_TRUE(load.isBehind());
}

TEST_F(Load, AFrameTheDecoderSwallowedIsNotWaitedFor) {
    keepUpOnce();
    // Every other picture comes out.
    for (uint64_t at = 1; at < 200; ++at) {
        give(at * 16 * MS);
        if (newest % 2 != 0) continue;
        load.left(newest);
        load.judge(0, at * 16 * MS + MS);
        EXPECT_FALSE(load.isBehind()) << at;
    }
}

TEST_F(Load, HasStoppedTwoSecondsAfterTheFirstFrameWithoutAPicture) {
    EXPECT_EQ(load.nextUs(), DecoderLoad::NEVER);
    give(500 * MS);
    for (uint64_t at = 600; at < 2500; at += 100) {
        give(at * MS);
        ASSERT_FALSE(load.hasStopped(at * MS)) << at;
    }
    EXPECT_FALSE(load.hasStopped(2500 * MS - 1));
    EXPECT_TRUE(load.hasStopped(2500 * MS));
}

TEST_F(Load, HasStoppedAlsoWhenTheFramesPauseMeanwhile) {
    keepUpOnce();
    give(1000 * MS, 4);
    load.judge(0, 1100 * MS);
    give(1900 * MS);
    EXPECT_FALSE(load.hasStopped(2999 * MS));
    EXPECT_TRUE(load.hasStopped(3000 * MS));
}

TEST_F(Load, ADecoderThatIsOnlySlowHasNeverStopped) {
    give(0, 20);
    for (uint64_t at = 1900; at < 30000; at += 1900) {
        ASSERT_FALSE(load.hasStopped(at * MS));
        leave(at * MS);
        give(at * MS + 1);
    }
}

TEST_F(Load, ADecoderThatHoldsPicturesOfAStillScreenHasNotStopped) {
    give(0, 2);
    give(16 * MS);
    leave(20 * MS);
    EXPECT_FALSE(load.hasStopped(3'600'000 * MS));
    EXPECT_EQ(load.nextUs(), DecoderLoad::NEVER);
}

TEST_F(Load, AFrameThatFoundNoInputBufferCountsAsGiven) {
    keepUpOnce();
    load.judge(1, 1000 * MS);
    load.judge(1, 2000 * MS);
    EXPECT_TRUE(load.hasStopped(3000 * MS));
}

TEST_F(Load, KnowsNothingOfTheDecoderBefore) {
    keepUpOnce();
    give(10 * MS, 5);
    ASSERT_TRUE(load.isBehind());
    leave(40 * MS);
    leave(70 * MS);
    ASSERT_GT(load.decode10us(70 * MS), 0u);
    load.startOver();
    EXPECT_FALSE(load.isBehind());
    EXPECT_FALSE(load.returnsPictures());
    EXPECT_FALSE(load.hasStopped(9000 * MS));
    EXPECT_EQ(load.decode10us(70 * MS), 0u);
}

TEST_F(Load, DecodeTimeIsZeroUntilAFrameWaitedAsThePictureBeforeLeft) {
    EXPECT_EQ(load.decode10us(0), 0u);
    keepUpOnce();
    EXPECT_EQ(load.decode10us(0), 0u);
    give(10 * MS, 3);
    // Nothing waited when picture 1 left at 0, so picture 2's leave records no sample.
    leave(20 * MS);
    EXPECT_EQ(load.decode10us(20 * MS), 0u);
    // Two frames waited when picture 2 left at 20 ms, so picture 3's leave measures 30 ms.
    leave(50 * MS);
    EXPECT_EQ(load.decode10us(50 * MS), 3000u);
    // And on the leave that turns BEHIND off, decode10us is still reported.
    EXPECT_FALSE(load.isBehind());
}

TEST_F(Load, DecodeTimeIsTheMeanOfTheLastFourWaitingPictures) {
    keepUpOnce();
    give(10 * MS, 6);
    leave(20 * MS);
    leave(40 * MS);  // 20 ms
    leave(70 * MS);  // 30 ms
    leave(110 * MS); // 40 ms
    leave(160 * MS); // 50 ms -> mean(20, 30, 40, 50) = 35 ms
    EXPECT_EQ(load.decode10us(160 * MS), 3500u);
    leave(220 * MS); // 60 ms -> mean(30, 40, 50, 60) = 45 ms
    EXPECT_EQ(load.decode10us(220 * MS), 4500u);
}

TEST_F(Load, DecodeTimeForgetsSamplesOlderThanTwoSeconds) {
    keepUpOnce();
    give(10 * MS, 4);
    leave(20 * MS);
    leave(50 * MS);  // 30 ms at t = 50 ms
    leave(500 * MS); // 450 ms at t = 500 ms
    EXPECT_EQ(load.decode10us(500 * MS), 24000u);
    EXPECT_EQ(load.decode10us(2050 * MS), 24000u);
    EXPECT_EQ(load.decode10us(2050 * MS + 1), 45000u);
    EXPECT_EQ(load.decode10us(2500 * MS + 1), 0u);
}

TEST_F(Load, DecodeTimeSaturatesAtTheFieldsEnd) {
    keepUpOnce();
    give(10 * MS, 3);
    leave(20 * MS);
    leave(720 * MS); // 700 ms = 70,000 * 10 us > 65,535
    EXPECT_EQ(load.decode10us(720 * MS), 0xFFFFu);
}

TEST_F(Load, DecodeTimeIgnoresIdleGapsAfterTheDecoderDrains) {
    keepUpOnce();
    give(10 * MS, 2);
    leave(20 * MS);
    leave(45 * MS); // 25 ms; decoder now holds 0
    EXPECT_EQ(load.decode10us(45 * MS), 2500u);
    give(500 * MS);
    leave(510 * MS); // nothing waited when the previous picture left
    EXPECT_EQ(load.decode10us(510 * MS), 2500u);
}

TEST_F(Load, BehindAtReadyTracksRemainingRoomBeforeBehind) {
    EXPECT_EQ(load.behindAtReady(), SIZE_MAX);
    give(0);
    EXPECT_EQ(load.behindAtReady(), SIZE_MAX);
    leave(0);
    EXPECT_EQ(load.behindAtReady(), DecoderLoad::WAITING_AT_ANY_TIME);
    give(10 * MS, 2);
    EXPECT_EQ(load.behindAtReady(), DecoderLoad::WAITING_AT_ANY_TIME - 2);
    give(11 * MS, 2);
    ASSERT_TRUE(load.isBehind());
    EXPECT_EQ(load.behindAtReady(), SIZE_MAX);
    // After 100 ms with no picture leaving, teach(4) raises keepsUpWith to 4 and leaves 4 ready slots.
    load.judge(0, 111 * MS);
    ASSERT_FALSE(load.isBehind());
    EXPECT_EQ(load.behindAtReady(), DecoderLoad::WAITING_AT_ANY_TIME);
}

TEST_F(Load, DoesNotTeachWhileFramesWaitAtTheDoor) {
    keepUpOnce();
    give(10 * MS, 2);
    load.judge(2, 12 * MS);
    ASSERT_TRUE(load.isBehind());
    // While input buffers are full (atTheDoor > 0), a long software-decode stall must stay BEHIND
    // and never escalate keepsUpWith_ or spin nextUs() past LONGEST_BEHIND_US.
    load.judge(2, 200 * MS);
    EXPECT_TRUE(load.isBehind());
    EXPECT_EQ(load.nextUs(), 10 * MS + DecoderLoad::STOPPED_AFTER_US);
    // Once the decoder frees input buffers and drains the door back to 0, LONGEST_BEHIND_US
    // restarts from that moment before teach() can fire.
    give(210 * MS, 2);
    EXPECT_TRUE(load.isBehind());
    load.judge(0, 309 * MS);
    EXPECT_TRUE(load.isBehind());
    load.judge(0, 310 * MS);
    EXPECT_FALSE(load.isBehind());
}
