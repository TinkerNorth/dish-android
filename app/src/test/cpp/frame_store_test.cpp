// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "frame_store.h"

#include <gtest/gtest.h>

#include <algorithm>
#include <random>
#include <set>
#include <stdexcept>

#include "screen_sender.h"

using namespace dish_screen;
using screen_sender::Bytes;
using screen_sender::pattern;

namespace {

constexpr uint32_t SHARD_LIMIT = 1140;

struct Sent {
    uint32_t frame = 0;
    uint32_t refFrame = 0;
    Bytes bytes;
    screen_sender::CutFrame cut;
    uint32_t parity = 0;

    Sent(const uint32_t frameNumber, const uint32_t ref, const size_t size,
         const uint32_t parityShards)
        : frame(frameNumber), refFrame(ref), bytes(pattern(size, frameNumber)),
          cut(screen_sender::cut(bytes, SHARD_LIMIT)), parity(parityShards) {}

    uint32_t total() const { return cut.dataShards + parity; }
};

class Frames : public ::testing::Test {
  protected:
    FrameStore store{300000};

    Placed give(const Sent& sent, const uint32_t shard, const uint64_t nowUs) {
        VideoHeader h;
        h.keyframe = sent.refFrame == 0;
        h.frame = sent.frame;
        h.refFrame = sent.refFrame;
        h.frameBytes = sent.cut.frameBytes;
        h.dataShards = static_cast<uint16_t>(sent.cut.dataShards);
        h.parityShards = static_cast<uint16_t>(sent.parity);
        h.shard = static_cast<uint16_t>(shard);
        h.sendTimeUs = 9000;
        h.captureAgeUs = 1000;
        const Bytes body = shard < sent.cut.dataShards
                               ? sent.cut.data[shard]
                               : sent.cut.parity(shard - sent.cut.dataShards);
        return store.place(h, body.data(), body.size(), nowUs);
    }

    void giveAll(const Sent& sent, const uint64_t nowUs, const std::set<uint32_t>& lost = {}) {
        for (uint32_t s = 0; s < sent.total(); ++s) {
            if (lost.count(s) == 0) give(sent, s, nowUs);
        }
    }

    // Takes the next frame, checks its bytes and gives the slot back. 0 when none is ready.
    uint32_t take(const Sent* expected = nullptr) {
        ReadyFrame ready;
        if (!store.nextReady(ready)) return 0;
        if (expected != nullptr) {
            EXPECT_EQ(Bytes(ready.bytes, ready.bytes + ready.len), expected->bytes);
        }
        store.giveBack(ready.slot);
        return ready.frame;
    }

    bool lateAt(const uint64_t nowUs) { return store.advanceLate(nowUs); }

    Gap gap() {
        Gap g;
        EXPECT_TRUE(store.oldestGap(g));
        return g;
    }

    bool hasGap() {
        Gap g;
        return store.oldestGap(g);
    }
};

} // namespace

TEST_F(Frames, AWholeKeyframeIsReadyAtItsLastShard) {
    const Sent key(1, 0, 5000, 0);
    EXPECT_TRUE(store.needsKeyframe());
    for (uint32_t s = 0; s + 1 < key.cut.dataShards; ++s) {
        EXPECT_EQ(give(key, s, 10 + s), Placed::Kept);
        EXPECT_EQ(take(), 0u);
    }
    EXPECT_EQ(give(key, key.cut.dataShards - 1, 50), Placed::Completed);
    EXPECT_EQ(take(&key), 1u);
    EXPECT_FALSE(store.needsKeyframe());
    ASSERT_NE(store.recordOf(1), nullptr);
    EXPECT_EQ(store.recordOf(1)->firstArrivalUs, 10u);
    EXPECT_EQ(store.recordOf(1)->completeUs, 50u);
    EXPECT_EQ(store.recordOf(1)->packets, key.cut.dataShards);
    EXPECT_EQ(store.recordOf(1)->captureUs, 8000u);
}

TEST_F(Frames, LostShardsComeBackFromParityInEveryBlock) {
    const Sent key(1, 0, 300000, 30);
    ASSERT_EQ(key.cut.blocks, 3u);
    std::set<uint32_t> lost;
    for (uint32_t s = 100; s < 130; ++s) lost.insert(s);
    giveAll(key, 1, lost);
    EXPECT_EQ(take(&key), 1u);
    EXPECT_EQ(store.repaired(), 1u);
}

TEST_F(Frames, AnyOrderAndAnyRepeatGiveTheSameFrame) {
    std::mt19937 random(3);
    for (uint32_t n = 1; n <= 40; ++n) {
        const Sent key(n, 0, 1 + random() % 299999, 40);
        std::vector<uint32_t> order;
        for (uint32_t s = 0; s < key.total(); ++s) {
            order.push_back(s);
            if (random() % 5 == 0) order.push_back(s);
        }
        std::shuffle(order.begin(), order.end(), random);
        for (const uint32_t s : order) give(key, s, n);
        ASSERT_EQ(take(&key), n);
    }
}

TEST_F(Frames, AShortLastShardIsRebuiltToItsOwnLength) {
    const Sent key(1, 0, 2281, 1);
    ASSERT_NE(key.cut.data.back().size(), key.cut.shardBytes);
    giveAll(key, 1, {key.cut.dataShards - 1});
    EXPECT_EQ(take(&key), 1u);
}

TEST_F(Frames, AShardThatDoesNotFitItsFrameIsDropped) {
    VideoHeader h;
    h.keyframe = true;
    h.frame = 1;
    h.frameBytes = 5000;
    h.dataShards = 5;
    const Bytes body = pattern(1001, 0);
    EXPECT_EQ(store.place(h, body.data(), 999, 0), Placed::Ignored);
    EXPECT_EQ(store.place(h, body.data(), 1001, 0), Placed::Ignored);
    // Row 251 of a block of 5 does not exist.
    h.shard = 5 + 251;
    EXPECT_EQ(store.place(h, body.data(), 1000, 0), Placed::Ignored);
    h.shard = 5 + 250;
    EXPECT_EQ(store.place(h, body.data(), 1000, 0), Placed::Kept);
    h.frameBytes = 300001;
    h.dataShards = 264;
    EXPECT_EQ(store.place(h, body.data(), 1137, 0), Placed::Ignored);
    h.frameBytes = 5000;
    h.dataShards = 5;
    h.keyframe = false;
    h.refFrame = 1;
    EXPECT_EQ(store.place(h, body.data(), 1000, 0), Placed::Ignored);
}

TEST_F(Frames, AFrameWaitsOnlyForTheOneItNeeds) {
    const Sent key(1, 0, 3000, 0);
    const Sent second(2, 1, 3000, 0);
    const Sent third(3, 2, 3000, 0);
    giveAll(third, 1);
    EXPECT_EQ(take(), 0u);
    giveAll(second, 2);
    EXPECT_EQ(take(), 0u);
    giveAll(key, 3);
    EXPECT_EQ(take(&key), 1u);
    EXPECT_EQ(take(&second), 2u);
    EXPECT_EQ(take(&third), 3u);
    EXPECT_EQ(take(), 0u);
    EXPECT_EQ(store.lost(), 0u);
}

TEST_F(Frames, ARepairFrameDropsEveryOlderOne) {
    giveAll(Sent(1, 0, 3000, 0), 1);
    EXPECT_EQ(take(), 1u);
    const Sent broken(2, 1, 3000, 0);
    giveAll(broken, 2, {1});
    giveAll(Sent(3, 2, 3000, 0), 3);
    EXPECT_EQ(take(), 0u);
    const Sent repair(4, 1, 3000, 0);
    giveAll(repair, 4);
    EXPECT_EQ(take(&repair), 4u);
    EXPECT_EQ(give(broken, 1, 5), Placed::Ignored);
    EXPECT_EQ(take(), 0u);
    EXPECT_EQ(store.lost(), 2u);
    EXPECT_FALSE(hasGap());
}

TEST_F(Frames, AKeyframeEndsTheOldChain) {
    giveAll(Sent(1, 0, 3000, 0), 1);
    EXPECT_EQ(take(), 1u);
    giveAll(Sent(2, 0, 3000, 0), 2);
    EXPECT_EQ(take(), 2u);
    // Frame 1 went out of the decoder with the keyframe.
    giveAll(Sent(3, 1, 3000, 0), 3);
    EXPECT_EQ(take(), 0u);
}

TEST_F(Frames, AnOlderDecodedFrameStaysGoodAsAReference) {
    giveAll(Sent(1, 0, 3000, 0), 1);
    EXPECT_EQ(take(), 1u);
    for (uint32_t n = 2; n <= 33; ++n) {
        giveAll(Sent(n, n - 1, 100, 0), n);
        ASSERT_EQ(take(), n);
    }
    giveAll(Sent(60, 2, 100, 0), 90);
    EXPECT_EQ(take(), 60u);
    giveAll(Sent(61, 50, 100, 0), 91);
    EXPECT_EQ(take(), 0u);
}

TEST_F(Frames, AFrameTurnsLateAThousandMicrosecondsAfterANewerOneBegan) {
    giveAll(Sent(1, 0, 3000, 0), 1);
    EXPECT_EQ(take(), 1u);
    const Sent broken(2, 1, 3000, 1);
    giveAll(broken, 5000, {0, 1});
    EXPECT_EQ(store.nextLateUs(), UINT64_MAX);
    give(Sent(3, 2, 3000, 0), 0, 6000);
    EXPECT_EQ(store.nextLateUs(), 7000u);
    EXPECT_FALSE(lateAt(6999));
    EXPECT_FALSE(hasGap());
    EXPECT_TRUE(lateAt(7000));
    const Gap g = gap();
    EXPECT_EQ(g.frame, 2u);
    ASSERT_EQ(g.neededCount, 1);
    EXPECT_EQ(g.needed[0], 1);
    // Fresh parity fills it.
    EXPECT_EQ(give(broken, broken.cut.dataShards + 7, 7500), Placed::Completed);
    EXPECT_EQ(take(&broken), 2u);
    EXPECT_FALSE(hasGap());
}

TEST_F(Frames, AGapNamesWhatEachBlockNeeds) {
    const Sent key(1, 0, 300000, 0);
    giveAll(key, 1, {0, 3, 4, 263});
    give(Sent(2, 1, 100, 0), 0, 10);
    EXPECT_TRUE(lateAt(1010));
    const Gap g = gap();
    EXPECT_EQ(g.frame, 1u);
    ASSERT_EQ(g.neededCount, 3);
    EXPECT_EQ(g.needed[0], 2);
    EXPECT_EQ(g.needed[1], 1);
    EXPECT_EQ(g.needed[2], 1);
}

TEST_F(Frames, AFrameNothingWasSeenOfIsAGapWithoutBlocks) {
    giveAll(Sent(1, 0, 3000, 0), 1);
    EXPECT_EQ(take(), 1u);
    giveAll(Sent(3, 2, 3000, 0), 100);
    EXPECT_TRUE(lateAt(1100));
    EXPECT_EQ(gap().frame, 2u);
    EXPECT_EQ(gap().neededCount, 0);
}

TEST_F(Frames, AnIdleFindsALostTail) {
    giveAll(Sent(1, 0, 3000, 0), 1);
    EXPECT_EQ(take(), 1u);
    store.sawIdle(1, 50);
    EXPECT_FALSE(lateAt(2000));
    store.sawIdle(2, 5000);
    EXPECT_EQ(store.highestFrame(), 2u);
    EXPECT_FALSE(lateAt(5999));
    EXPECT_TRUE(lateAt(6000));
    EXPECT_EQ(gap().frame, 2u);
    // Said once, then only repeated.
    store.sawIdle(2, 9000);
    EXPECT_FALSE(lateAt(20000));
    EXPECT_TRUE(hasGap());
}

TEST_F(Frames, AFrameThatFinishesInTimeIsNeverLate) {
    const Sent key(1, 0, 3000, 0);
    giveAll(key, 1, {1});
    giveAll(Sent(2, 1, 3000, 0), 10);
    give(key, 1, 1000);
    EXPECT_FALSE(lateAt(1010));
    EXPECT_FALSE(hasGap());
}

TEST_F(Frames, StartingOverWaitsForAKeyframeAndReportsNoGapInADeadChain) {
    giveAll(Sent(1, 0, 3000, 0), 1);
    EXPECT_EQ(take(), 1u);
    store.startOver(1);
    EXPECT_TRUE(store.needsKeyframe());
    giveAll(Sent(2, 1, 3000, 0), 2, {0});
    giveAll(Sent(3, 2, 3000, 0), 3);
    EXPECT_FALSE(lateAt(2000));
    EXPECT_FALSE(hasGap());
    EXPECT_EQ(take(), 0u);
    const Sent key(4, 0, 3000, 0);
    giveAll(key, 4);
    ReadyFrame ready;
    ASSERT_TRUE(store.nextReady(ready));
    EXPECT_EQ(ready.frame, 4u);
    EXPECT_EQ(ready.life, 1u);
    EXPECT_TRUE(ready.keyframe);
    EXPECT_FALSE(store.needsKeyframe());
}

TEST_F(Frames, AFrameNothingWasSeenOfIsNoGapWhileThereIsNothingToPredictFrom) {
    giveAll(Sent(2, 1, 3000, 0), 1);
    store.sawIdle(9, 2);
    EXPECT_FALSE(lateAt(5000));
    EXPECT_FALSE(hasGap());
}

TEST_F(Frames, StartingOverForgetsWhatWasGivenUp) {
    giveAll(Sent(1, 0, 3000, 0), 1);
    EXPECT_EQ(take(), 1u);
    giveAll(Sent(2, 1, 3000, 0), 2, {0});
    for (uint32_t n = 3; n < 60; ++n) giveAll(Sent(n, n - 1, 3000, 0), n);
    ASSERT_TRUE(hasGap());
    store.startOver(1);
    EXPECT_FALSE(hasGap());
    // Slots taken from frames of the dead chain are no gap either.
    for (uint32_t n = 60; n < 100; ++n) giveAll(Sent(n, n - 1, 3000, 0), n, {1});
    lateAt(9000);
    EXPECT_FALSE(hasGap());
}

TEST_F(Frames, ALongGapGivesItsSlotsToNewerFramesAndStaysReported) {
    giveAll(Sent(1, 0, 3000, 0), 1);
    EXPECT_EQ(take(), 1u);
    giveAll(Sent(2, 1, 3000, 0), 2, {0});
    for (uint32_t n = 3; n < 60; ++n) giveAll(Sent(n, n - 1, 3000, 0), n);
    lateAt(5000);
    EXPECT_EQ(gap().frame, 2u);
    EXPECT_EQ(gap().neededCount, 0);
    const Sent repair(60, 1, 3000, 0);
    giveAll(repair, 6000);
    EXPECT_EQ(take(&repair), 60u);
    EXPECT_FALSE(hasGap());
    EXPECT_EQ(store.lost(), 58u);
}

TEST_F(Frames, NoSlotIsReusedWhileTheDecoderReadsIt) {
    std::vector<ReadyFrame> held;
    std::vector<Sent> sent;
    for (uint32_t n = 1; n <= FrameStore::SLOTS; ++n) {
        sent.emplace_back(n, n - 1, 3000, 0);
        giveAll(sent.back(), n);
        ReadyFrame ready;
        ASSERT_TRUE(store.nextReady(ready));
        held.push_back(ready);
    }
    const Sent next(FrameStore::SLOTS + 1, FrameStore::SLOTS, 3000, 0);
    giveAll(next, 100);
    EXPECT_EQ(take(), 0u);
    for (size_t i = 0; i < held.size(); ++i) {
        EXPECT_EQ(Bytes(held[i].bytes, held[i].bytes + held[i].len), sent[i].bytes);
    }
    store.giveBack(held[0].slot);
    giveAll(next, 101);
    EXPECT_EQ(take(&next), FrameStore::SLOTS + 1);
}

// A decoder that is slower than the stream ends up with every slot. What comes then is refused, its
// repair too, and the gap stays reported until the PC starts again with a keyframe.
TEST_F(Frames, AFrameRefusedForWantOfASlotStaysAGapUntilAKeyframe) {
    std::vector<uint8_t> held;
    for (uint32_t n = 1; n <= FrameStore::SLOTS; ++n) {
        giveAll(Sent(n, n - 1, 3000, 0), n);
        ReadyFrame ready;
        ASSERT_TRUE(store.nextReady(ready));
        held.push_back(ready.slot);
    }
    const uint32_t refused = FrameStore::SLOTS + 1;
    giveAll(Sent(refused, refused - 1, 3000, 0), 100);
    giveAll(Sent(refused, refused - 1, 3000, 0), 200);
    store.sawIdle(refused, 300);
    EXPECT_TRUE(lateAt(5000));
    for (const uint8_t slot : held) store.giveBack(slot);
    giveAll(Sent(refused + 1, refused, 3000, 0), 6000);
    EXPECT_EQ(take(), 0u);
    EXPECT_EQ(gap().frame, refused);
    EXPECT_EQ(gap().neededCount, 0);
    EXPECT_FALSE(store.needsKeyframe());
    const Sent key(refused + 2, 0, 3000, 0);
    giveAll(key, 7000);
    EXPECT_EQ(take(&key), refused + 2);
    EXPECT_FALSE(hasGap());
}

TEST_F(Frames, RemembersTheLastFourCompletedNewestFirst) {
    EXPECT_EQ(store.recent(0), nullptr);
    giveAll(Sent(1, 0, 3000, 0), 1);
    giveAll(Sent(3, 2, 3000, 0), 3);
    giveAll(Sent(2, 1, 3000, 0), 4);
    ASSERT_NE(store.recent(0), nullptr);
    EXPECT_EQ(store.recent(0)->frame, 2u);
    EXPECT_EQ(store.recent(1)->frame, 3u);
    EXPECT_EQ(store.recent(2)->frame, 1u);
    EXPECT_EQ(store.recent(3), nullptr);
}

TEST(FrameStoreLimits, RejectsMaxFrameBytesAboveLaneLimit) {
    EXPECT_THROW(FrameStore(MAX_FRAME_BYTES + 1), std::invalid_argument);
    EXPECT_THROW(FrameStore(UINT32_MAX), std::invalid_argument);
    EXPECT_THROW(FrameStore(0xFFFFF800U), std::invalid_argument);
    FrameStore soundOnly(0);
    EXPECT_FALSE(soundOnly.holdsBuffers());
}

TEST_F(Frames, ModularWrapAheadOfLateThroughProducesNoFalseGap) {
    giveAll(Sent(1, 0, 3000, 0), 1);
    EXPECT_EQ(take(), 1u);
    // Advance past 2^31 and across the 32-bit wrap in valid forward steps (< 2^31 each) without
    // triggering late raises in between; lateThrough_ must advance so firstGapIn never wraps.
    for (const uint32_t next : {0x40000002U, 0x80000005U, 0xC0000008U, 0x0000000AU}) {
        giveAll(Sent(next, 0, 3000, 0), 2);
        EXPECT_EQ(take(), next);
        EXPECT_FALSE(hasGap());
    }
}

TEST_F(Frames, ReleaseDropsSlotBuffersAndIgnoresLaterVideo) {
    EXPECT_TRUE(store.holdsBuffers());
    store.release();
    EXPECT_FALSE(store.holdsBuffers());
    const Sent key(1, 0, 3000, 0);
    EXPECT_EQ(give(key, 0, 10), Placed::Ignored);
    EXPECT_EQ(take(), 0u);
}

TEST_F(Frames, RecordsAdditiveHostStageTimingsAndHdr10FlagAndResetsLegacyZeroes) {
    const Sent first(1, 0, 2280, 0);
    for (uint32_t s = 0; s < first.cut.dataShards; ++s) {
        VideoHeader h;
        h.keyframe = true;
        h.hdr10 = true;
        h.capture10us = 62;
        h.encode10us = 115;
        h.frame = 1;
        h.frameBytes = first.cut.frameBytes;
        h.dataShards = static_cast<uint16_t>(first.cut.dataShards);
        h.shard = static_cast<uint16_t>(s);
        h.sendTimeUs = 10'000;
        h.captureAgeUs = 2'000;
        const Placed placed =
            store.place(h, first.cut.data[s].data(), first.cut.data[s].size(), 100 + s);
        EXPECT_EQ(placed, s + 1 == first.cut.dataShards ? Placed::Completed : Placed::Kept);
    }
    const FrameRecord* rec1 = store.recordOf(1);
    ASSERT_NE(rec1, nullptr);
    EXPECT_EQ(rec1->hostCaptureUs, 620u);
    EXPECT_EQ(rec1->hostEncodeUs, 1150u);
    EXPECT_EQ(rec1->hostQueueUs, 230u);
    EXPECT_TRUE(rec1->hdr10);
    ReadyFrame ready;
    ASSERT_TRUE(store.nextReady(ready));
    EXPECT_TRUE(ready.hdr10);
    store.giveBack(ready.slot);

    // Legacy 0/0 SDR frame must report 0 for all host stage timings even with non-zero
    // captureAgeUs.
    const Sent second(2, 1, 1000, 0);
    VideoHeader legacy;
    legacy.frame = 2;
    legacy.refFrame = 1;
    legacy.frameBytes = second.cut.frameBytes;
    legacy.dataShards = 1;
    legacy.sendTimeUs = 26'000;
    legacy.captureAgeUs = 4'500;
    ASSERT_EQ(store.place(legacy, second.cut.data[0].data(), second.cut.data[0].size(), 200),
              Placed::Completed);
    const FrameRecord* rec2 = store.recordOf(2);
    ASSERT_NE(rec2, nullptr);
    EXPECT_EQ(rec2->hostCaptureUs, 0u);
    EXPECT_EQ(rec2->hostEncodeUs, 0u);
    EXPECT_EQ(rec2->hostQueueUs, 0u);
    EXPECT_FALSE(rec2->hdr10);
    ASSERT_TRUE(store.nextReady(ready));
    EXPECT_FALSE(ready.hdr10);
    store.giveBack(ready.slot);

    // Clamping: captureAgeUs smaller than captureUs + encodeUs clamps hostQueueUs to 0.
    const Sent third(3, 2, 1000, 0);
    VideoHeader clamped;
    clamped.frame = 3;
    clamped.refFrame = 2;
    clamped.capture10us = 0xFFFF;
    clamped.encode10us = 0xFFFF;
    clamped.frameBytes = third.cut.frameBytes;
    clamped.dataShards = 1;
    clamped.sendTimeUs = 40'000;
    clamped.captureAgeUs = 500;
    ASSERT_EQ(store.place(clamped, third.cut.data[0].data(), third.cut.data[0].size(), 300),
              Placed::Completed);
    const FrameRecord* rec3 = store.recordOf(3);
    ASSERT_NE(rec3, nullptr);
    EXPECT_EQ(rec3->hostCaptureUs, 655'350u);
    EXPECT_EQ(rec3->hostEncodeUs, 655'350u);
    EXPECT_EQ(rec3->hostQueueUs, 0u);
}

TEST(FrameStoreMemory, BoundedParityPoolKeeps4K60Under48MiBAndPreserves120FpsHeadroom) {
    // 4K60 max frame size must stay strictly <= 48 MiB (LIVE-AND-8, ERR-UX-13).
    FrameStore store60(MAX_FRAME_BYTES, 60);
    EXPECT_EQ(store60.activeSlotCount(), FrameStore::SLOTS_60FPS);
    EXPECT_LE(store60.allocatedBytes(), 48ULL * 1024ULL * 1024ULL);

    // 120 fps preserves full 16-slot headroom while still pooling parity buffers.
    FrameStore store120(300000, 120);
    EXPECT_EQ(store120.activeSlotCount(), FrameStore::SLOTS);

    // Repeated parity repairs release and reuse ParityPool entries without leaking.
    for (uint32_t frame = 1; frame <= 10; ++frame) {
        const Sent s(frame, frame == 1 ? 0 : frame - 1, 50000, 4);
        for (uint32_t idx = 0; idx < s.total(); ++idx) {
            if (idx == 0 || idx == 1) continue; // lose 2 data shards -> requires parity pool
            VideoHeader h;
            h.keyframe = frame == 1;
            h.frame = frame;
            h.refFrame = frame == 1 ? 0 : frame - 1;
            h.frameBytes = s.cut.frameBytes;
            h.dataShards = static_cast<uint16_t>(s.cut.dataShards);
            h.parityShards = static_cast<uint16_t>(s.parity);
            h.shard = static_cast<uint16_t>(idx);
            const Bytes body =
                idx < s.cut.dataShards ? s.cut.data[idx] : s.cut.parity(idx - s.cut.dataShards);
            store60.place(h, body.data(), body.size(), frame * 16'000ULL + idx);
        }
        ReadyFrame ready;
        ASSERT_TRUE(store60.nextReady(ready));
        EXPECT_EQ(ready.frame, frame);
        EXPECT_EQ(Bytes(ready.bytes, ready.bytes + ready.len), s.bytes);
        store60.giveBack(ready.slot);
    }
    EXPECT_EQ(store60.repaired(), 10u);
}

TEST(FrameStoreMemory, FourK60KeyFrameReclaimsParityFromTwoStalledPFramesWithoutStarvation) {
    // At 4K60 max frame size, parityPoolCount_ is 2. Two stalled incomplete P-frames must not
    // starve an incoming recovery IDR keyframe that also needs FEC parity repair.
    FrameStore store60(MAX_FRAME_BYTES, 60);
    auto placeOne = [&](const Sent& s, const bool isKey, const uint32_t idx, const uint64_t tUs) {
        VideoHeader h;
        h.keyframe = isKey;
        h.frame = s.frame;
        h.refFrame = s.refFrame;
        h.frameBytes = s.cut.frameBytes;
        h.dataShards = static_cast<uint16_t>(s.cut.dataShards);
        h.parityShards = static_cast<uint16_t>(s.parity);
        h.shard = static_cast<uint16_t>(idx);
        const Bytes body =
            idx < s.cut.dataShards ? s.cut.data[idx] : s.cut.parity(idx - s.cut.dataShards);
        return store60.place(h, body.data(), body.size(), tUs);
    };

    // Establish initial reference frame 1 cleanly.
    const Sent k1(1, 0, 20000, 2);
    for (uint32_t i = 0; i < k1.cut.dataShards; ++i) placeOne(k1, true, i, 1000 + i);
    ReadyFrame ready;
    ASSERT_TRUE(store60.nextReady(ready));
    store60.giveBack(ready.slot);

    // Two incomplete P-frames (frames 2 and 3) each borrow 1 of the 2 parity pool buffers.
    const Sent p2(2, 1, 20000, 2);
    const Sent p3(3, 2, 20000, 2);
    placeOne(p2, false, 0, 2000);
    placeOne(p2, false, p2.cut.dataShards, 2001); // borrows parity #0
    placeOne(p3, false, 0, 3000);
    placeOne(p3, false, p3.cut.dataShards, 3001); // borrows parity #1

    // Recovery IDR keyframe 4 arrives missing shard 0 and needing parity repair.
    const Sent k4(4, 0, 20000, 2);
    for (uint32_t idx = 1; idx < k4.total(); ++idx) { placeOne(k4, true, idx, 4000 + idx); }
    ASSERT_TRUE(store60.nextReady(ready));
    EXPECT_EQ(ready.frame, 4u);
    EXPECT_EQ(Bytes(ready.bytes, ready.bytes + ready.len), k4.bytes);
    store60.giveBack(ready.slot);
    EXPECT_EQ(store60.repaired(), 1u);

    // startOver() must also release parity held by any remaining Filling non-keyframe slots.
    store60.startOver(2);
    const Sent k5(5, 0, 20000, 2);
    for (uint32_t idx = 1; idx < k5.total(); ++idx) { placeOne(k5, true, idx, 5000 + idx); }
    ASSERT_TRUE(store60.nextReady(ready));
    EXPECT_EQ(ready.frame, 5u);
    EXPECT_EQ(Bytes(ready.bytes, ready.bytes + ready.len), k5.bytes);
    store60.giveBack(ready.slot);
}

TEST(FrameStoreMemory, ParityReclaimAfterFecBlockCompletionPreventsDoubleCompletionAndCorruption) {
    // Regression test for P2-B1: when a multi-block Filling slot finishes Block 0 via FEC and
    // later loses its parity buffer via reclaim, Block 0 must remain permanently done in
    // blockDoneMask so oldestGap reports needed[0] == 0, late Block 0 data/parity shards cannot
    // re-enter finishBlock() to prematurely complete an uninitialized Block 1, and finishing
    // Block 1 afterward delivers the exact intact frame.
    FrameStore store60(MAX_FRAME_BYTES, 60);
    auto placeOne = [&](const Sent& s, const bool isKey, const uint32_t idx, const uint64_t tUs) {
        VideoHeader h;
        h.keyframe = isKey;
        h.frame = s.frame;
        h.refFrame = s.refFrame;
        h.frameBytes = s.cut.frameBytes;
        h.dataShards = static_cast<uint16_t>(s.cut.dataShards);
        h.parityShards = static_cast<uint16_t>(s.parity);
        h.shard = static_cast<uint16_t>(idx);
        const Bytes body =
            idx < s.cut.dataShards ? s.cut.data[idx] : s.cut.parity(idx - s.cut.dataShards);
        return store60.place(h, body.data(), body.size(), tUs);
    };

    // Establish reference frame 1 cleanly.
    const Sent k1(1, 0, 20000, 2);
    for (uint32_t i = 0; i < k1.cut.dataShards; ++i) placeOne(k1, true, i, 1000 + i);
    ReadyFrame ready;
    ASSERT_TRUE(store60.nextReady(ready));
    store60.giveBack(ready.slot);

    // Multi-block P-frame 2: 200 shards -> 2 interleaved blocks (even = block 0, odd = block 1).
    const Sent p2(2, 1, 200U * SHARD_LIMIT, 6);
    ShardPlan plan;
    ASSERT_TRUE(planFrame(p2.cut.frameBytes, p2.cut.dataShards, plan));
    ASSERT_EQ(plan.blocks, 2u);

    // Deliver all Block 0 data shards except shard 0, then Block 0 parity shard 0 (row 0) so
    // Block 0 finishes via FEC while borrowing parity pool entry #0.
    for (uint32_t s = 2; s < p2.cut.dataShards; s += 2) {
        ASSERT_EQ(placeOne(p2, false, s, 2000 + s), Placed::Kept);
    }
    ASSERT_EQ(placeOne(p2, false, p2.cut.dataShards + 0U, 2500), Placed::Kept);

    // Deliver all Block 1 data shards except the last two (197 and 199) so Block 1 stays Filling.
    for (uint32_t s = 1; s + 3 < p2.cut.dataShards; s += 2) {
        ASSERT_EQ(placeOne(p2, false, s, 2600 + s), Placed::Kept);
    }

    // Stalled P-frame 3 borrows parity pool entry #1 (pool is now 2/2 full).
    const Sent p3(3, 2, 20000, 2);
    ASSERT_EQ(placeOne(p3, false, 0, 3000), Placed::Kept);
    ASSERT_EQ(placeOne(p3, false, p3.cut.dataShards, 3001), Placed::Kept);

    // Newer P-frame 5 (5 - 2 == 3 > 2) borrows parity and reclaims p2's parity via dropSlotParity.
    const Sent p5(5, 4, 20000, 2);
    ASSERT_EQ(placeOne(p5, false, 0, 5000), Placed::Kept);
    ASSERT_EQ(placeOne(p5, false, p5.cut.dataShards, 5001), Placed::Kept);

    // oldestGap() must report Block 0 as already complete (needed[0] == 0) and Block 1 needing 2.
    store60.advanceLate(10'000);
    Gap gap;
    ASSERT_TRUE(store60.oldestGap(gap));
    EXPECT_EQ(gap.frame, 2u);
    EXPECT_EQ(gap.neededCount, 2u);
    EXPECT_EQ(gap.needed[0], 0u);
    EXPECT_EQ(gap.needed[1], 2u);

    // Late missing Block 0 data shard (0) and late Block 0 parity shard (row 1 = index 2) must be
    // ignored and must NOT double-complete Block 0 or deliver an uninitialized Block 1.
    EXPECT_EQ(placeOne(p2, false, 0, 11'000), Placed::Ignored);
    EXPECT_EQ(placeOne(p2, false, p2.cut.dataShards + 2U, 11'001), Placed::Ignored);
    EXPECT_FALSE(store60.nextReady(ready));

    // Delivering the remaining two Block 1 shards completes frame 2 with exact intact bytes.
    EXPECT_EQ(placeOne(p2, false, p2.cut.dataShards - 3U, 12'000), Placed::Kept);
    EXPECT_EQ(placeOne(p2, false, p2.cut.dataShards - 1U, 12'001), Placed::Completed);
    ASSERT_TRUE(store60.nextReady(ready));
    EXPECT_EQ(ready.frame, 2u);
    EXPECT_EQ(Bytes(ready.bytes, ready.bytes + ready.len), p2.bytes);
    store60.giveBack(ready.slot);

    // startOver() must NOT strip parity from an in-flight recovery IDR keyframe.
    const Sent k6(6, 0, 200U * SHARD_LIMIT, 4);
    for (uint32_t s = 2; s < k6.cut.dataShards; s += 2) {
        ASSERT_EQ(placeOne(k6, true, s, 13'000 + s), Placed::Kept);
    }
    ASSERT_EQ(placeOne(k6, true, k6.cut.dataShards + 0U, 13'500), Placed::Kept); // Block 0 FEC done
    ASSERT_EQ(placeOne(k6, true, k6.cut.dataShards + 1U, 13'501), Placed::Kept); // Block 1 parity
    store60.startOver(3);
    // Deliver all Block 1 data shards except shard 1; Block 1 completes ONLY if startOver kept
    // k6's parity shard intact.
    for (uint32_t s = 3; s < k6.cut.dataShards; s += 2) {
        const Placed placed = placeOne(k6, true, s, 14'000 + s);
        if (s + 2 >= k6.cut.dataShards) {
            EXPECT_EQ(placed, Placed::Completed);
        } else {
            EXPECT_EQ(placed, Placed::Kept);
        }
    }
    ASSERT_TRUE(store60.nextReady(ready));
    EXPECT_EQ(ready.frame, 6u);
    EXPECT_EQ(ready.life, 3u);
    EXPECT_EQ(Bytes(ready.bytes, ready.bytes + ready.len), k6.bytes);
    store60.giveBack(ready.slot);
}

TEST_F(Frames, JumpingToNewerCompleteKeyframeDoesNotCountIntactFramesAsLost) {
    giveAll(Sent(1, 0, 3000, 0), 1);
    ASSERT_EQ(take(), 1u);
    // Frames 2..5 arrive intact alongside complete keyframe 6; jumping straight to keyframe 6 sheds
    // stale queued history without falsely reporting wire loss.
    for (uint32_t n = 2; n <= 5; ++n) giveAll(Sent(n, n - 1, 3000, 0), n);
    const Sent key6(6, 0, 3000, 0);
    giveAll(key6, 6);
    EXPECT_EQ(take(&key6), 6u);
    EXPECT_EQ(store.lost(), 0u);

    // By contrast, when frame 7 is actually missing, jumping to keyframe 10 still counts the
    // broken chain (frames 7..9) as lost.
    giveAll(Sent(7, 6, 3000, 0), 7, {0});
    giveAll(Sent(8, 7, 3000, 0), 8);
    giveAll(Sent(9, 8, 3000, 0), 9);
    const Sent key10(10, 0, 3000, 0);
    giveAll(key10, 10);
    EXPECT_EQ(take(&key10), 10u);
    EXPECT_EQ(store.lost(), 3u);
}
