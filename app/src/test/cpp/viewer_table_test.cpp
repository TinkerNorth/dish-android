// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "viewer_table.h"

#include <gtest/gtest.h>

#include <array>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <memory>
#include <stdexcept>
#include <thread>
#include <vector>

#include "tracked_mutex.h"

namespace {

using dish_screen::ViewerTable;

struct DummyViewer {
    explicit DummyViewer(const int32_t idVal, std::atomic<int>& liveCounter)
        : id(idVal), live(&liveCounter) {
        live->fetch_add(1, std::memory_order_relaxed);
    }
    ~DummyViewer() { live->fetch_sub(1, std::memory_order_relaxed); }

    int32_t readId() const noexcept { return id; }

    int32_t id = 0;
    std::atomic<int>* live = nullptr;
};

} // namespace

TEST(ViewerTable, AddFindReadWithAndRemoveLifecycle) {
    std::atomic<int> live{0};
    ViewerTable<DummyViewer, 4> table("test.viewers");

    EXPECT_EQ(table.add(std::shared_ptr<DummyViewer>{}), 0);
    EXPECT_EQ(table.find(0), nullptr);
    EXPECT_EQ(table.find(-1), nullptr);
    EXPECT_EQ(table.find(99), nullptr);
    EXPECT_EQ(table.readWith<int32_t>(0, -1, [](const DummyViewer& v) { return v.readId(); }), -1);

    const int32_t h1 = table.add(std::make_unique<DummyViewer>(101, live));
    const int32_t h2 = table.add(std::make_shared<DummyViewer>(202, live));
    ASSERT_GT(h1, 0);
    ASSERT_GT(h2, 0);
    EXPECT_NE(h1, h2);
    EXPECT_EQ(live.load(), 2);

    const auto f1 = table.find(h1);
    ASSERT_NE(f1, nullptr);
    EXPECT_EQ(f1->id, 101);
    EXPECT_EQ(table.readWith<int32_t>(h2, -1, [](const DummyViewer& v) { return v.readId(); }),
              202);

    table.remove(h1);
    EXPECT_EQ(table.find(h1), nullptr);
    EXPECT_EQ(table.readWith<int32_t>(h1, -1, [](const DummyViewer& v) { return v.readId(); }), -1);
    // f1 still keeps DummyViewer(101) alive until dropped outside table.
    EXPECT_EQ(live.load(), 2);

    table.remove(h2);
    EXPECT_EQ(live.load(), 1);
}

TEST(ViewerTable, EnforcesMaxCapacityAndReusesVacatedSlotsWithFreshHandles) {
    std::atomic<int> live{0};
    ViewerTable<DummyViewer, 4> table("test.cap");

    std::array<int32_t, 4> handles{};
    for (size_t i = 0; i < 4; ++i) {
        handles[i] = table.add(std::make_unique<DummyViewer>(static_cast<int32_t>(i + 1), live));
        ASSERT_GT(handles[i], 0);
    }
    EXPECT_EQ(live.load(), 4);
    // Full table rejects additional viewer without leaking it.
    EXPECT_EQ(table.add(std::make_unique<DummyViewer>(99, live)), 0);
    EXPECT_EQ(live.load(), 4);

    // Vacating one slot allows a fresh handle that never collides with the retired handle.
    const int32_t retired = handles[2];
    table.remove(retired);
    EXPECT_EQ(live.load(), 3);

    const int32_t fresh = table.add(std::make_unique<DummyViewer>(55, live));
    ASSERT_GT(fresh, 0);
    EXPECT_NE(fresh, retired);
    EXPECT_EQ(table.readWith<int32_t>(retired, -1, [](const DummyViewer& v) { return v.readId(); }),
              -1);
    EXPECT_EQ(table.readWith<int32_t>(fresh, -1, [](const DummyViewer& v) { return v.readId(); }),
              55);

    table.remove(fresh);
    for (size_t i = 0; i < 4; ++i) {
        if (i != 2) table.remove(handles[i]);
    }
    EXPECT_EQ(live.load(), 0);
}

TEST(ViewerTable, RemoveWaitsForInFlightLockFreeReaderBeforeDestroyingViewer) {
    std::atomic<int> live{0};
    ViewerTable<DummyViewer, 4> table("test.barrier");
    const int32_t h = table.add(std::make_unique<DummyViewer>(777, live));
    ASSERT_GT(h, 0);

    std::atomic<bool> inReader{false};
    std::atomic<bool> releaseReader{false};
    std::atomic<bool> removeFinished{false};

    std::thread reader([&] {
        const int32_t got = table.readWith<int32_t>(h, -1, [&](const DummyViewer& v) {
            inReader.store(true, std::memory_order_release);
            while (!releaseReader.load(std::memory_order_acquire)) { std::this_thread::yield(); }
            return v.readId();
        });
        EXPECT_EQ(got, 777);
    });

    while (!inReader.load(std::memory_order_acquire)) { std::this_thread::yield(); }

    std::thread remover([&] {
        table.remove(h);
        removeFinished.store(true, std::memory_order_release);
    });

    // Give remover time to hit the active-users barrier; viewer MUST stay alive while reader runs.
    std::this_thread::sleep_for(std::chrono::milliseconds(15));
    EXPECT_FALSE(removeFinished.load(std::memory_order_acquire));
    EXPECT_EQ(live.load(), 1);

    releaseReader.store(true, std::memory_order_release);
    reader.join();
    remover.join();

    EXPECT_TRUE(removeFinished.load(std::memory_order_acquire));
    EXPECT_EQ(live.load(), 0);
}

TEST(ViewerTable, ReadWithAcquiresZeroTrackedLocks) {
    std::atomic<int> live{0};
    ViewerTable<DummyViewer, 4> table("viewer.table.law");
    const int32_t h = table.add(std::make_unique<DummyViewer>(42, live));
    ASSERT_GT(h, 0);

    lockstats::reset();
    {
        const ScopedThreadRole hot(ThreadRole::UiInput);
        for (int i = 0; i < 500; ++i) {
            EXPECT_EQ(
                table.readWith<int32_t>(h, -1, [](const DummyViewer& v) { return v.readId(); }),
                42);
        }
    }
    const lockstats::Snapshot snap = lockstats::snapshot();
    for (const lockstats::LockStats& lock : snap.locks) {
        EXPECT_FALSE(lock.role(ThreadRole::UiInput).touched())
            << "readWith acquired tracked lock " << lock.name;
    }

    table.remove(h);
    EXPECT_EQ(live.load(), 0);
}

TEST(ViewerTable, ConcurrentEightReadersAndTwoChurnWritersAreRaceFree) {
    std::atomic<int> live{0};
    ViewerTable<DummyViewer, 8> table("test.tsan");
    std::array<std::atomic<int32_t>, 4> published{};
    std::atomic<bool> stop{false};

    std::vector<std::thread> writers;
    for (size_t w = 0; w < 2; ++w) {
        writers.emplace_back([&, w] {
            for (int iter = 0; iter < 400; ++iter) {
                const size_t slotIdx = w * 2U + static_cast<size_t>(iter & 1);
                const int32_t idVal = static_cast<int32_t>((w + 1U) * 10000U + iter);
                const int32_t h = table.add(std::make_unique<DummyViewer>(idVal, live));
                if (h > 0) {
                    const int32_t prev = published[slotIdx].exchange(h, std::memory_order_acq_rel);
                    if (prev > 0) table.remove(prev);
                }
            }
        });
    }

    std::vector<std::thread> readers;
    std::atomic<uint64_t> successfulReads{0};
    for (int r = 0; r < 8; ++r) {
        readers.emplace_back([&, r] {
            uint64_t okCount = 0;
            uint32_t step = static_cast<uint32_t>(r);
            while (!stop.load(std::memory_order_acquire)) {
                const int32_t h = published[step & 3U].load(std::memory_order_acquire);
                const int32_t val =
                    table.readWith<int32_t>(h, -1, [](const DummyViewer& v) { return v.readId(); });
                if (val > 0) ++okCount;
                ++step;
            }
            successfulReads.fetch_add(okCount, std::memory_order_relaxed);
        });
    }

    for (std::thread& w : writers) w.join();
    stop.store(true, std::memory_order_release);
    for (std::thread& r : readers) r.join();

    for (auto& slot : published) {
        const int32_t remaining = slot.exchange(0, std::memory_order_acq_rel);
        if (remaining > 0) table.remove(remaining);
    }
    EXPECT_EQ(live.load(), 0);
    EXPECT_GT(successfulReads.load(), 0U);
}

TEST(ViewerTable, RemoveIgnoresInvalidOrAlreadyRemovedHandles) {
    std::atomic<int> live{0};
    ViewerTable<DummyViewer, 4> table("test.invalid");
    table.remove(0);
    table.remove(-7);
    table.remove(999);
    const int32_t h = table.add(std::make_unique<DummyViewer>(11, live));
    ASSERT_GT(h, 0);
    table.remove(h);
    table.remove(h);
    EXPECT_EQ(live.load(), 0);
}

TEST(ViewerTable, ReadWithPropagatesFallbackWhenSlotIsEmptyOrStale) {
    std::atomic<int> live{0};
    ViewerTable<DummyViewer, 2> table("test.fallback");
    const int32_t h = table.add(std::make_unique<DummyViewer>(88, live));
    ASSERT_GT(h, 0);
    EXPECT_EQ(table.readWith<int32_t>(h, -99, [](const DummyViewer& v) { return v.id; }), 88);
    table.remove(h);
    EXPECT_EQ(table.readWith<int32_t>(h, -99, [](const DummyViewer& v) { return v.id; }), -99);
    EXPECT_EQ(table.readWith<int32_t>(-1, -99, [](const DummyViewer& v) { return v.id; }), -99);
}

TEST(ViewerTable, HandlesStayStrictlyMonotonicAcrossRepeatedAddRemoveCycles) {
    std::atomic<int> live{0};
    ViewerTable<DummyViewer, 2> table("test.mono");
    int32_t prev = 0;
    for (int i = 0; i < 64; ++i) {
        const int32_t h = table.add(std::make_unique<DummyViewer>(i, live));
        ASSERT_GT(h, prev);
        prev = h;
        EXPECT_EQ(table.find(h)->id, i);
        table.remove(h);
    }
    EXPECT_EQ(live.load(), 0);
}

TEST(ViewerTable, ReadWithPropagatesExceptionsAndReleasesUserPin) {
    std::atomic<int> live{0};
    ViewerTable<DummyViewer, 2> table("test.noexcept");
    const int32_t h = table.add(std::make_unique<DummyViewer>(55, live));
    ASSERT_GT(h, 0);

    const auto noexceptReader = [](const DummyViewer& v) noexcept { return v.readId(); };
    const auto throwingReader = [](const DummyViewer&) -> int32_t {
        throw std::runtime_error("reader boom");
    };
    static_assert(noexcept(table.readWith<int32_t>(h, -1, noexceptReader)),
                  "readWith must stay noexcept for noexcept callbacks");
    static_assert(!noexcept(table.readWith<int32_t>(h, -1, throwingReader)),
                  "readWith must not be noexcept for throwing callbacks");

    EXPECT_THROW(static_cast<void>(table.readWith<int32_t>(h, -1, throwingReader)),
                 std::runtime_error);
    // If UserPin failed to unwind users_, remove() would spin forever.
    table.remove(h);
    EXPECT_EQ(live.load(), 0);
}

TEST(ViewerTable, SingleSlotGenerationReuseRejectsStaleHandlesWithZeroLocks) {
    std::atomic<int> live{0};
    ViewerTable<DummyViewer, 1> table("test.aba");
    std::vector<int32_t> retired;
    retired.reserve(64);

    lockstats::reset();
    for (int i = 0; i < 64; ++i) {
        const int32_t h = table.add(std::make_unique<DummyViewer>(i + 1, live));
        ASSERT_GT(h, 0);
        {
            const ScopedThreadRole hot(ThreadRole::UiInput);
            EXPECT_EQ(
                table.readWith<int32_t>(h, -1, [](const DummyViewer& v) noexcept { return v.id; }),
                i + 1);
            for (const int32_t stale : retired) {
                EXPECT_EQ(table.readWith<int32_t>(
                              stale, -1, [](const DummyViewer& v) noexcept { return v.id; }),
                          -1);
            }
        }
        table.remove(h);
        retired.push_back(h);
    }

    const lockstats::Snapshot snap = lockstats::snapshot();
    for (const lockstats::LockStats& lock : snap.locks) {
        EXPECT_FALSE(lock.role(ThreadRole::UiInput).touched())
            << "readWith acquired tracked lock " << lock.name;
    }
    EXPECT_EQ(live.load(), 0);
}
