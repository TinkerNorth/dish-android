// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.
//
// Most cases play a second thread on the first one: they call the queue again from inside an item's
// removal or its writing, which is where that thread would arrive. The queue never waits for the
// turn, so the inner call returns; a queue that waited would hang there.

#include "turn_queue.h"

#include <gtest/gtest.h>

#include <array>
#include <atomic>
#include <chrono>
#include <cstddef>
#include <deque>
#include <functional>
#include <thread>
#include <utility>
#include <vector>

namespace {

using dish_hot::HandoverSemaphore;
using dish_hot::MpscRing;
using dish_hot::TurnQueue;
using namespace std::chrono_literals;

constexpr size_t kCapacity = 8;
constexpr size_t kNoLimit = 1000;

using Queue = TurnQueue<MpscRing<int, kCapacity>>;

auto writing(const int value) {
    return [value](int& item) noexcept { item = value; };
}

auto into(std::vector<int>& out) {
    return [&out](const int& item) { out.push_back(item); };
}

struct ItemWithAFollower {
    int value = 0;
    std::function<void()> followedBy;
};

// A ring that runs an item's `followedBy` in the first look that finds nothing after it: the one
// moment, between that look and the turn given back, at which no real thread can be made to arrive.
class RingWithALateArrival {
  public:
    template <typename Fill> bool push(Fill&& fill) {
        fill(items_.emplace_back());
        return true;
    }

    template <typename Use> bool consume(Use&& use) {
        if (items_.empty()) {
            if (const auto arrival = std::exchange(next_, nullptr)) arrival();
            return false;
        }
        use(items_.front());
        next_ = std::move(items_.front().followedBy);
        items_.pop_front();
        return true;
    }

    bool empty() const { return items_.empty(); }

  private:
    std::deque<ItemWithAFollower> items_;
    std::function<void()> next_;
};

} // namespace

TEST(TurnQueue, ItemLeftWhileIdleIsTakenOutByCallingThread) {
    Queue queue;
    std::vector<int> out;
    ASSERT_TRUE(queue.leave(writing(1)));
    EXPECT_TRUE(queue.takeTurn(kNoLimit, into(out)));
    EXPECT_EQ(out, (std::vector<int>{1}));
}

TEST(TurnQueue, ContendedThreadReturnsImmediatelyAndHolderTakesItsItemOut) {
    Queue queue;
    std::vector<int> out;
    std::vector<int> outByTheSecond;
    const auto takeOut = [&](const int& item) {
        out.push_back(item);
        if (item != 1) return;
        EXPECT_TRUE(queue.leave(writing(2)));
        EXPECT_TRUE(queue.takeTurn(kNoLimit, into(outByTheSecond)));
    };
    ASSERT_TRUE(queue.leave(writing(1)));
    EXPECT_TRUE(queue.takeTurn(kNoLimit, takeOut));
    EXPECT_EQ(out, (std::vector<int>{1, 2}));
    EXPECT_TRUE(outByTheSecond.empty());
}

TEST(TurnQueue, ItemLeftAfterLastLookAndBeforeReleaseIsTakenOutToo) {
    TurnQueue<RingWithALateArrival> queue;
    std::vector<int> out;
    std::vector<int> outByTheSecond;
    const auto theSecondThread = [&] {
        EXPECT_TRUE(queue.leave([](ItemWithAFollower& item) { item.value = 2; }));
        EXPECT_TRUE(queue.takeTurn(kNoLimit, [&](const ItemWithAFollower& item) {
            outByTheSecond.push_back(item.value);
        }));
    };
    ASSERT_TRUE(queue.leave([&](ItemWithAFollower& item) { item = {1, theSecondThread}; }));
    EXPECT_TRUE(queue.takeTurn(kNoLimit,
                               [&](const ItemWithAFollower& item) { out.push_back(item.value); }));
    EXPECT_TRUE(outByTheSecond.empty());
    EXPECT_EQ(out, (std::vector<int>{1, 2}));
}

TEST(TurnQueue, HalfWrittenCellKeepsNobodyWaiting) {
    Queue queue;
    std::vector<int> out;
    ASSERT_TRUE(queue.leave([&](int& item) {
        EXPECT_TRUE(queue.leave(writing(2)));
        EXPECT_TRUE(queue.takeTurn(kNoLimit, into(out)));
        EXPECT_TRUE(out.empty());
        item = 1;
    }));
    EXPECT_TRUE(queue.takeTurn(kNoLimit, into(out)));
    EXPECT_EQ(out, (std::vector<int>{1, 2}));
}

TEST(TurnQueue, TakeTurnStopsAtMostAndReportsRemaining) {
    {
        Queue queue;
        for (int i = 1; i <= 5; ++i) ASSERT_TRUE(queue.leave(writing(i)));
        std::vector<int> out;
        EXPECT_FALSE(queue.takeTurn(3, into(out)));
        EXPECT_EQ(out, (std::vector<int>{1, 2, 3}));
        EXPECT_TRUE(queue.takeTurn(3, into(out)));
        EXPECT_EQ(out, (std::vector<int>{1, 2, 3, 4, 5}));
    }
    {
        Queue queue;
        for (int i = 1; i <= 5; ++i) ASSERT_TRUE(queue.leave(writing(i)));
        std::vector<int> out;
        EXPECT_FALSE(queue.takeTurn(3, into(out)));
        // Taking out the exact number left leaves nothing to hand off.
        EXPECT_TRUE(queue.takeTurn(2, into(out)));
        EXPECT_EQ(out, (std::vector<int>{1, 2, 3, 4, 5}));
    }
}

TEST(TurnQueue, LimitHoldsOverItemsArrivingDuringTurn) {
    Queue queue;
    int taken = 0;
    const auto takeOut = [&](const int&) {
        ++taken;
        EXPECT_TRUE(queue.leave(writing(0)));
    };
    ASSERT_TRUE(queue.leave(writing(0)));
    EXPECT_FALSE(queue.takeTurn(4, takeOut));
    EXPECT_EQ(taken, 4);
}

TEST(TurnQueue, LimitHoldsAcrossAllTurnsReacquiredByOneCall) {
    TurnQueue<RingWithALateArrival> queue;
    int left = 0;
    int taken = 0;
    const auto takeOut = [&](const ItemWithAFollower&) { ++taken; };
    std::function<void()> another = [&] {
        if (++left > 10) return;
        EXPECT_TRUE(queue.leave([&](ItemWithAFollower& item) { item.followedBy = another; }));
        EXPECT_TRUE(queue.takeTurn(kNoLimit, takeOut));
    };
    ASSERT_TRUE(queue.leave([&](ItemWithAFollower& item) { item.followedBy = another; }));
    EXPECT_TRUE(queue.takeTurn(3, takeOut));
    EXPECT_EQ(taken, 3);
}

TEST(TurnQueue, FullRingRefusesItemAndPreservesExistingItems) {
    Queue queue;
    for (int i = 0; i < static_cast<int>(kCapacity); ++i) ASSERT_TRUE(queue.leave(writing(i)));
    EXPECT_FALSE(queue.leave(writing(99)));
    std::vector<int> out;
    EXPECT_TRUE(queue.takeTurn(kNoLimit, into(out)));
    EXPECT_EQ(out, (std::vector<int>{0, 1, 2, 3, 4, 5, 6, 7}));
}

TEST(TurnQueue, AloneHasExclusiveRingAccessAndDrainsItemsLeftMeanwhile) {
    Queue queue;
    std::vector<int> out;
    ASSERT_TRUE(queue.leave(writing(1)));
    EXPECT_TRUE(queue.alone(
        [&](auto& ring) {
            EXPECT_TRUE(queue.leave(writing(2)));
            EXPECT_TRUE(queue.takeTurn(kNoLimit, into(out)));
            EXPECT_TRUE(out.empty());
            EXPECT_TRUE(ring.consume(into(out)));
            EXPECT_EQ(out, (std::vector<int>{1}));
        },
        kNoLimit, into(out)));
    EXPECT_EQ(out, (std::vector<int>{1, 2}));
}

TEST(TurnQueue, AloneEnforcesTrailingDrainBoundAndReportsRemaining) {
    Queue queue;
    std::vector<int> out;
    EXPECT_FALSE(queue.alone(
        [&](auto&) {
            for (int i = 1; i <= 5; ++i) EXPECT_TRUE(queue.leave(writing(i)));
        },
        3, into(out)));
    EXPECT_EQ(out, (std::vector<int>{1, 2, 3}));
    EXPECT_TRUE(queue.takeTurn(kNoLimit, into(out)));
    EXPECT_EQ(out, (std::vector<int>{1, 2, 3, 4, 5}));
}

TEST(TurnQueue, AloneWaitsForCurrentTurnHolder) {
    Queue queue;
    std::vector<int> out;
    std::vector<int> outByOwner;
    std::atomic<bool> changed{false};
    bool changedTooEarly = false;
    std::thread owner;
    const auto takeOut = [&](const int& item) {
        owner = std::thread([&] {
            EXPECT_TRUE(
                queue.alone([&](auto&) { changed.store(true); }, kNoLimit, into(outByOwner)));
        });
        std::this_thread::sleep_for(20ms);
        changedTooEarly = changed.load();
        out.push_back(item);
    };
    ASSERT_TRUE(queue.leave(writing(1)));
    EXPECT_TRUE(queue.takeTurn(kNoLimit, takeOut));
    owner.join();
    EXPECT_FALSE(changedTooEarly);
    EXPECT_TRUE(changed.load());
    EXPECT_EQ(out, (std::vector<int>{1}));
    EXPECT_TRUE(outByOwner.empty());
}

TEST(TurnQueue, FinishRunsOncePerConsumedTurnAndWeightsCountAgainstBound) {
    Queue queue;
    int flushes = 0;
    std::vector<int> out;

    // Empty ring: finish does not run.
    EXPECT_TRUE(queue.takeTurn(kNoLimit, into(out), [&flushes]() noexcept { ++flushes; }));
    EXPECT_EQ(flushes, 0);

    // Weighted batches (e.g. Android 3-datagram USB URBs) count their datagram weight against most.
    ASSERT_TRUE(queue.leave(writing(3)));
    ASSERT_TRUE(queue.leave(writing(3)));
    ASSERT_TRUE(queue.leave(writing(3)));
    ASSERT_TRUE(queue.leave(writing(1)));

    // Bound of 8: 3 + 3 + 3 = 9 >= 8 stops after 3 items (9 datagrams) and leaves the 4th item.
    EXPECT_FALSE(queue.takeTurn(
        8,
        [&out](const int& weight) noexcept -> size_t {
            out.push_back(weight);
            return static_cast<size_t>(weight);
        },
        [&flushes]() noexcept { ++flushes; }));
    EXPECT_EQ(flushes, 1);
    EXPECT_EQ(out, (std::vector<int>{3, 3, 3}));

    EXPECT_TRUE(queue.takeTurn(
        8,
        [&out](const int& weight) noexcept -> size_t {
            out.push_back(weight);
            return static_cast<size_t>(weight);
        },
        [&flushes]() noexcept { ++flushes; }));
    EXPECT_EQ(flushes, 2);
    EXPECT_EQ(out, (std::vector<int>{3, 3, 3, 1}));
}

TEST(TurnQueue, TakenFlagAndRingOccupyDisjointCacheLines) {
    using SmallRing = MpscRing<int, 4>;
    using SmallQueue = TurnQueue<SmallRing>;
    static_assert(alignof(SmallQueue) >= dish_hot::CACHE_LINE_BYTES);
    static_assert(sizeof(SmallQueue) >= sizeof(SmallRing) + dish_hot::CACHE_LINE_BYTES);
    static_assert(sizeof(SmallQueue) % dish_hot::CACHE_LINE_BYTES == 0);
    EXPECT_GE(sizeof(SmallQueue), 7 * dish_hot::CACHE_LINE_BYTES);
}

TEST(TurnQueue, HandoverSemaphoreAcquireAndTryAcquireDrainCleanly) {
    HandoverSemaphore sem;
    EXPECT_FALSE(sem.tryAcquire());
    sem.release();
    sem.release();
    sem.acquire();
    EXPECT_TRUE(sem.tryAcquire());
    EXPECT_FALSE(sem.tryAcquire());
}

namespace {

constexpr int kStressRounds = 200'000;

struct Numbered {
    size_t thread = 0;
    int number = 0;
};

// Two threads that meet once a round: each leaves an item and takes its turn, and the round is over
// when both calls have returned. What the one with the turn writes is plain memory, so only the
// queue's own ordering keeps the two apart, and ThreadSanitizer says so if it does not.
class TwoThreads {
  public:
    void run() {
        std::thread second([this] {
            for (int n = 0; n < kStressRounds; ++n) {
                await(firstAt_, n + 1);
                call(1, n);
                secondAt_.store(n + 1, std::memory_order_release);
            }
        });
        for (int n = 0; n < kStressRounds; ++n) {
            firstAt_.store(n + 1, std::memory_order_release);
            call(0, n);
            await(secondAt_, n + 1);
            if (out_[0] != n + 1 || out_[1] != n + 1) ++roundsWithAnItemLeft_;
        }
        second.join();
    }

    int roundsWithAnItemLeft() const { return roundsWithAnItemLeft_; }
    bool eachInItsOwnOrder() const { return inOrder_; }

  private:
    static void await(const std::atomic<int>& at, const int round) {
        while (at.load(std::memory_order_acquire) != round) std::this_thread::yield();
    }

    void call(const size_t thread, const int number) {
        const bool left = queue_.leave([=](Numbered& item) noexcept { item = {thread, number}; });
        if (!left) {
            inOrder_ = false;
            return;
        }
        if (!queue_.takeTurn(kNoLimit, [this](const Numbered& item) {
                inOrder_ = inOrder_ && item.number == out_[item.thread];
                ++out_[item.thread];
            })) {
            inOrder_ = false;
        }
    }

    TurnQueue<MpscRing<Numbered, kCapacity>> queue_;
    std::array<int, 2> out_{};
    bool inOrder_ = true;
    std::atomic<int> firstAt_{0};
    std::atomic<int> secondAt_{0};
    int roundsWithAnItemLeft_ = 0;
};

} // namespace

// An item still in the ring once both calls have returned would lie there until the next one, which
// may never come. An optimised build finds a turn given back by a plain store within a few hundred
// rounds, on x86 too.
TEST(TurnQueue, NothingIsLeftLyingOnceEveryCallHasReturned) {
    TwoThreads threads;
    threads.run();
    EXPECT_EQ(threads.roundsWithAnItemLeft(), 0);
    EXPECT_TRUE(threads.eachInItsOwnOrder());
}
