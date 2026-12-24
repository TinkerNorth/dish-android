// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "picture_thread.h"

#include <gtest/gtest.h>

#include <atomic>
#include <chrono>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <thread>
#include <utility>
#include <vector>

using namespace dish_screen;
using namespace std::chrono_literals;

namespace {

std::atomic<int> letGo{0};

ANativeWindow* windowAt(const uintptr_t n) { return reinterpret_cast<ANativeWindow*>(n * 16); }

// A decoder as the platform's behaves: it hands out input buffers, answers from a thread of its own
// when the test says so, and refuses to be touched once stopped.
struct FakeDecoder {
    mutable std::mutex mutex;
    DecoderEvents* events = nullptr;
    ANativeWindow* window = nullptr;
    std::vector<uint32_t> decoded;
    std::vector<std::pair<int32_t, bool>> released;
    int starts = 0;
    int stops = 0;
    int moves = 0;
    bool refusesToStart = false;
    bool refusesToMove = false;
    bool refusesToDecode = false;

    template <typename T> T read(const std::function<T(const FakeDecoder&)>& what) const {
        const std::lock_guard<std::mutex> lock(mutex);
        return what(*this);
    }
    size_t decodedCount() const {
        return read<size_t>([](const FakeDecoder& d) { return d.decoded.size(); });
    }
    int startCount() const {
        return read<int>([](const FakeDecoder& d) { return d.starts; });
    }
    std::vector<std::pair<int32_t, bool>> releases() const {
        const std::lock_guard<std::mutex> lock(mutex);
        return released;
    }
};

class FakePort : public PictureDecoder {
  public:
    explicit FakePort(FakeDecoder& fake) : fake_(fake) {}
    bool start(ANativeWindow* window, DecoderEvents& events) override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        ++fake_.starts;
        if (fake_.refusesToStart) return false;
        fake_.window = window;
        fake_.events = &events;
        for (int32_t i = 0; i < 4; ++i) events.inputFree(i);
        return true;
    }
    bool moveTo(ANativeWindow* window) override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        ++fake_.moves;
        if (fake_.refusesToMove) return false;
        fake_.window = window;
        return true;
    }
    bool decode(const int32_t input, const ReadyFrame& frame) override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        if (fake_.refusesToDecode) return false;
        fake_.decoded.push_back(frame.frame);
        fake_.events->inputFree(input);
        return true;
    }
    bool release(const int32_t output, const bool show) override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        fake_.released.emplace_back(output, show);
        return true;
    }
    void stop() override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        if (fake_.events != nullptr) ++fake_.stops;
        fake_.events = nullptr;
        fake_.window = nullptr;
    }

  private:
    FakeDecoder& fake_;
};

class Pictures : public ::testing::Test {
  protected:
    DecoderLink link;
    ViewerCounters counters;
    StreamClock clock;
    WindowMailbox windows{[](ANativeWindow*) { ++letGo; }};
    FakeDecoder fake;
    std::atomic<int> laneWakes{0};
    std::unique_ptr<PictureThread> thread;
    uint8_t nextSlot = 0;

    void SetUp() override {
        letGo = 0;
        begin();
    }

    void begin() {
        thread = std::make_unique<PictureThread>(link, counters, clock, windows,
                                                 std::make_unique<FakePort>(fake));
        thread->start(&laneWakes, [](void* count) { ++*static_cast<std::atomic<int>*>(count); });
    }

    uint32_t show(ANativeWindow* window) {
        const uint32_t ticket = windows.post(window);
        thread->wake();
        EXPECT_TRUE(eventually([&] { return windows.isServed(ticket); }));
        return ticket;
    }

    void frame(const uint32_t n, const uint32_t life = 0) {
        ReadyFrame ready;
        ready.frame = n;
        ready.life = life;
        ready.slot = nextSlot++;
        ASSERT_TRUE(link.ready.tryPush(ready));
        thread->wake();
    }

    static bool eventually(const std::function<bool()>& holds) {
        const auto until = std::chrono::steady_clock::now() + 5s;
        while (std::chrono::steady_clock::now() < until) {
            if (holds()) return true;
            std::this_thread::sleep_for(1ms);
        }
        return false;
    }

    // Tells the picture thread of several outputs before it can look at the first.
    void outputs(const std::vector<uint32_t>& frames) {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        for (const uint32_t n : frames) {
            fake.events->outputs.tryPush(DecoderOutput{static_cast<int32_t>(n), n, true});
        }
        fake.events->wake.notify();
    }

    void failTheDecoder() {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        fake.events->failed();
    }
};

} // namespace

TEST_F(Pictures, FeedsEveryFrameInOrderAndGivesItsSlotBack) {
    show(windowAt(1));
    for (uint32_t n = 1; n <= 10; ++n) frame(n);
    ASSERT_TRUE(eventually([&] { return fake.decodedCount() == 10; }));
    ASSERT_TRUE(eventually([&] { return link.givenBack.depth() == 10; }));
    for (uint32_t n = 1; n <= 10; ++n) EXPECT_EQ(fake.decoded[n - 1], n);
    EXPECT_TRUE(counters.decoderRunning.load());
    EXPECT_EQ(link.life.load(), 0u);
}

TEST_F(Pictures, ShowsTheNewestOfThoseReadyAndNeverQueues) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    outputs({1, 2, 3});
    ASSERT_TRUE(eventually([&] { return fake.releases().size() == 3; }));
    const auto released = fake.releases();
    EXPECT_EQ(released[2], (std::pair<int32_t, bool>{3, true}));
    int shown = 0;
    for (const auto& [index, isShown] : released) shown += isShown ? 1 : 0;
    // The thread may have been awake for the first of them, never for a queue.
    EXPECT_LE(shown, 2);
    DecodedFrame decoded;
    for (uint32_t n = 1; n <= 3; ++n) {
        ASSERT_TRUE(eventually([&] { return link.decoded.tryPop(decoded); }));
        EXPECT_EQ(decoded.frame, n);
    }
    EXPECT_TRUE(decoded.shown);
}

TEST_F(Pictures, SaysWhetherThereIsAWindowAndWakesTheLaneWhenOneComes) {
    EXPECT_FALSE(link.hasWindow.load());
    show(windowAt(1));
    EXPECT_TRUE(link.hasWindow.load());
    ASSERT_TRUE(eventually([&] { return laneWakes.load() == 1; }));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    EXPECT_EQ(link.life.load(), 0u);
    // Another window in its place is no news to the lane.
    show(windowAt(2));
    EXPECT_TRUE(link.hasWindow.load());
    show(nullptr);
    EXPECT_FALSE(link.hasWindow.load());
    ASSERT_TRUE(eventually([&] { return laneWakes.load() == 2; }));
    EXPECT_EQ(link.life.load(), 1u);
    show(windowAt(1));
    EXPECT_TRUE(link.hasWindow.load());
    ASSERT_TRUE(eventually([&] { return laneWakes.load() == 3; }));
}

TEST_F(Pictures, ADecoderThatFailedStillHasItsWindow) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    failTheDecoder();
    ASSERT_TRUE(eventually([&] { return link.life.load() == 1; }));
    EXPECT_TRUE(link.hasWindow.load());
}

TEST_F(Pictures, WithoutAWindowItHoldsNoSlotAndSaysTheFramesAreGone) {
    frame(1);
    ASSERT_TRUE(eventually([&] { return link.givenBack.depth() == 1; }));
    ASSERT_TRUE(eventually([&] { return link.life.load() == 1u; }));
    EXPECT_EQ(link.life.load(), 1u);
    // A frame of the old life says nothing new.
    frame(2, 0);
    ASSERT_TRUE(eventually([&] { return link.givenBack.depth() == 2; }));
    EXPECT_EQ(link.life.load(), 1u);
    EXPECT_EQ(fake.startCount(), 0);
}

TEST_F(Pictures, AFailingDecoderIsMadeAnewAndOldFramesAreLeftOut) {
    show(windowAt(1));
    frame(1);
    ASSERT_TRUE(eventually([&] { return fake.decodedCount() == 1; }));
    failTheDecoder();
    ASSERT_TRUE(eventually([&] { return link.life.load() == 1u; }));
    frame(2, 0);
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 2; }));
    frame(3, 1);
    ASSERT_TRUE(eventually([&] { return fake.decodedCount() == 2; }));
    EXPECT_EQ(fake.decoded[1], 3u);
}

TEST_F(Pictures, ADecoderThatRefusesAFrameIsMadeAnew) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        fake.refusesToDecode = true;
    }
    frame(1);
    ASSERT_TRUE(eventually([&] { return link.life.load() == 1u; }));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 2; }));
}

TEST_F(Pictures, ADecoderThatWillNotStartIsTriedMoreAndMoreSeldom) {
    {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        fake.refusesToStart = true;
    }
    show(windowAt(1));
    std::this_thread::sleep_for(500ms);
    EXPECT_GE(fake.startCount(), 2);
    EXPECT_LE(fake.startCount(), 5);
    EXPECT_FALSE(counters.decoderRunning.load());
}

TEST_F(Pictures, AnotherWindowLosesNothing) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    show(windowAt(2));
    EXPECT_EQ(fake.read<ANativeWindow*>([](const FakeDecoder& d) { return d.window; }),
              windowAt(2));
    EXPECT_EQ(letGo.load(), 1);
    EXPECT_EQ(link.life.load(), 0u);
    EXPECT_EQ(fake.startCount(), 1);
}

TEST_F(Pictures, AWindowTheDecoderCannotMoveToGetsADecoderOfItsOwn) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        fake.refusesToMove = true;
    }
    show(windowAt(2));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 2; }));
    EXPECT_EQ(link.life.load(), 1u);
    EXPECT_EQ(fake.read<ANativeWindow*>([](const FakeDecoder& d) { return d.window; }),
              windowAt(2));
}

TEST_F(Pictures, TakingTheWindowAwayStopsTheDecoderBeforeItIsServed) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    show(nullptr);
    EXPECT_EQ(fake.read<int>([](const FakeDecoder& d) { return d.stops; }), 1);
    EXPECT_EQ(letGo.load(), 1);
    EXPECT_EQ(link.life.load(), 1u);
    show(windowAt(3));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 2; }));
}

TEST_F(Pictures, TheWindowPassesToTheThreadOfTheNextStream) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    thread->stop();
    EXPECT_EQ(letGo.load(), 0);
    begin();
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 2; }));
    EXPECT_EQ(fake.read<ANativeWindow*>([](const FakeDecoder& d) { return d.window; }),
              windowAt(1));
}

TEST(WindowMailbox, NobodyWaitsWhenNoThreadReads) {
    letGo = 0;
    {
        WindowMailbox windows([](ANativeWindow*) { ++letGo; });
        EXPECT_TRUE(windows.isServed(windows.post(windowAt(1))));
        EXPECT_TRUE(windows.isServed(windows.post(windowAt(2))));
        EXPECT_EQ(letGo.load(), 1);
        EXPECT_TRUE(windows.isServed(windows.post(nullptr)));
        EXPECT_EQ(letGo.load(), 2);
        windows.post(windowAt(3));
    }
    EXPECT_EQ(letGo.load(), 3);
}
