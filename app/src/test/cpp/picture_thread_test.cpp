// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "picture_thread.h"

#include <gtest/gtest.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstring>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <utility>
#include <vector>

#include "media_path.h"
#include "waiting_decoder.h"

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
    std::vector<int32_t> inputsUsed;
    std::vector<uint32_t> stepsTried;
    std::set<uint32_t> stepsRefused;
    int starts = 0;
    int stops = 0;
    int moves = 0;
    bool refusesToMove = false;
    bool refusesToDecode = false;
    bool hdr10 = false;
    int32_t lastTargetFps = 60;
    int windowFrameRateApplies = 0;
    std::vector<bool> startedWithHdr10;
    std::array<uint8_t, HDR_STATIC_INFO_BYTES> lastHdrStaticInfo{};
    bool hasHdrStaticInfo = false;
    int initialInputs = 4;
    bool holdInputs = false;
    std::condition_variable gateCv;
    int32_t holdReleaseOutput = -1;
    bool releaseHeld = false;
    bool releaseGateOpen = false;
    std::atomic<int> waitedOutputsDelivered{0};

    void openReleaseGate() {
        {
            const std::lock_guard<std::mutex> lock(mutex);
            releaseGateOpen = true;
        }
        gateCv.notify_all();
    }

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
    std::vector<uint32_t> steps() const {
        const std::lock_guard<std::mutex> lock(mutex);
        return stepsTried;
    }
    std::vector<uint32_t> decodedFrames() const {
        const std::lock_guard<std::mutex> lock(mutex);
        return decoded;
    }
    std::vector<std::pair<int32_t, bool>> releases() const {
        const std::lock_guard<std::mutex> lock(mutex);
        return released;
    }
};

class FakePort : public PictureDecoder {
  public:
    explicit FakePort(FakeDecoder& fake) : fake_(fake) {}
    const std::string& name() const override { return name_; }
    uint32_t steps() const override { return 3; }
    bool start(const uint32_t step, ANativeWindow* window, DecoderEvents& events) override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        ++fake_.starts;
        fake_.stepsTried.push_back(step);
        fake_.startedWithHdr10.push_back(fake_.hdr10);
        if (fake_.stepsRefused.count(step) != 0) {
            // One that fails while it starts has already said things.
            events.inputFree(99);
            events.outputReady(DecoderOutput{98, 1, true});
            events.failed();
            return false;
        }
        fake_.window = window;
        fake_.events = &events;
        for (int32_t i = 0; i < fake_.initialInputs; ++i) events.inputFree(i);
        return true;
    }
    bool moveTo(ANativeWindow* window) override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        ++fake_.moves;
        if (fake_.refusesToMove) return false;
        fake_.window = window;
        return true;
    }
    bool setHdr10(const bool hdr10) noexcept override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        if (fake_.hdr10 == hdr10) return false;
        fake_.hdr10 = hdr10;
        return true;
    }
    bool setHdrStaticInfo(const uint8_t* data, const size_t len) noexcept override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        const bool nextHas = data != nullptr && len >= HDR_STATIC_INFO_BYTES;
        if (!nextHas) {
            const bool changed = fake_.hasHdrStaticInfo;
            fake_.hasHdrStaticInfo = false;
            fake_.lastHdrStaticInfo.fill(0);
            return changed && fake_.hdr10;
        }
        const bool same = fake_.hasHdrStaticInfo && std::memcmp(fake_.lastHdrStaticInfo.data(),
                                                                data, HDR_STATIC_INFO_BYTES) == 0;
        std::memcpy(fake_.lastHdrStaticInfo.data(), data, HDR_STATIC_INFO_BYTES);
        fake_.hasHdrStaticInfo = true;
        return !same && fake_.hdr10;
    }
    void setFrameRate(const int32_t fps) noexcept override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        fake_.lastTargetFps = fps;
    }
    void applyWindowFrameRate(ANativeWindow* /*window*/) noexcept override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        ++fake_.windowFrameRateApplies;
    }
    bool decode(const int32_t input, const ReadyFrame& frame) override {
        const std::lock_guard<std::mutex> lock(fake_.mutex);
        if (fake_.refusesToDecode) return false;
        fake_.decoded.push_back(frame.frame);
        fake_.inputsUsed.push_back(input);
        if (!fake_.holdInputs) fake_.events->inputFree(input);
        return true;
    }
    bool release(const int32_t output, const bool show) override {
        std::unique_lock<std::mutex> lock(fake_.mutex);
        if (output == fake_.holdReleaseOutput) {
            fake_.releaseHeld = true;
            fake_.gateCv.notify_all();
            fake_.gateCv.wait(lock, [&] { return fake_.releaseGateOpen; });
        }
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
    std::string name_ = "fake";
};

// The same decoder, waited on as those of Android 7 and 8 are.
class FakeWaitingPort final : public WaitingCodec {
  public:
    explicit FakeWaitingPort(FakeDecoder& fake) : fake_(fake), port_(fake) {}
    const std::string& name() const override { return port_.name(); }
    uint32_t steps() const override { return port_.steps(); }
    bool start(const uint32_t step, ANativeWindow* window) override {
        // A codec is made anew for each run and knows nothing of the one before.
        said_ = std::make_unique<DecoderEvents>();
        halted_ = false;
        hadOutput_ = false;
        return port_.start(step, window, *said_);
    }
    int32_t waitForInput() override {
        int32_t input = NONE;
        waitFor([&] { return said_->inputs.tryPop(input); });
        return input;
    }
    DecoderOutput waitForOutput() override {
        // The next waitForOutput() call runs strictly after WaitingDecoder::takeOutput() finished
        // forwarding the previous output into PictureThread's queue.
        if (hadOutput_) {
            fake_.waitedOutputsDelivered.fetch_add(1, std::memory_order_release);
            hadOutput_ = false;
        }
        DecoderOutput output{NONE, 0, false};
        waitFor([&] { return said_->outputs.tryPop(output); });
        hadOutput_ = output.index != NONE;
        return output;
    }
    bool moveTo(ANativeWindow* window) override { return port_.moveTo(window); }
    bool setHdr10(const bool hdr10) noexcept override { return port_.setHdr10(hdr10); }
    bool decode(const int32_t input, const ReadyFrame& frame) override {
        return port_.decode(input, frame);
    }
    bool release(const int32_t output, const bool show) override {
        return port_.release(output, show);
    }
    void halt() override { halted_ = true; }
    void discard() override { port_.stop(); }

  private:
    void waitFor(const std::function<bool()>& comes) const {
        while (!halted_.load() && !said_->hasFailed.load() && !comes()) {
            std::this_thread::sleep_for(100us);
        }
    }

    FakeDecoder& fake_;
    FakePort port_;
    std::unique_ptr<DecoderEvents> said_;
    std::atomic<bool> halted_{true};
    bool hadOutput_ = false;
};

// Everything below is held to both drivers.
class Pictures : public ::testing::TestWithParam<MediaPath> {
  protected:
    DecoderLink link;
    ViewerCounters counters;
    StreamClock clock;
    WindowMailbox windows{[](ANativeWindow*) { ++letGo; }};
    FakeDecoder fake;
    DecoderLadder ladder;
    // What the lane reads each time it is told that there is news, in the thread that tells it.
    struct News {
        uint32_t life;
        bool takesKeyframe;
        bool behind;
    };
    std::mutex newsMutex;
    std::vector<News> allNews;
    std::unique_ptr<PictureThread> thread;
    uint8_t nextSlot = 0;

    void SetUp() override {
        letGo = 0;
        begin();
    }

    void TearDown() override { fake.openReleaseGate(); }

    void begin() {
        thread = std::make_unique<PictureThread>(link, counters, clock, windows, driver(), ladder);
        thread->start(this, [](void* self) { static_cast<Pictures*>(self)->noteNews(); });
    }

    std::unique_ptr<PictureDecoder> driver() {
        if (GetParam() == MediaPath::Callbacks) return std::make_unique<FakePort>(fake);
        return std::make_unique<WaitingDecoder>(std::make_unique<FakeWaitingPort>(fake));
    }

    void noteNews() {
        const std::lock_guard<std::mutex> lock(newsMutex);
        allNews.push_back({link.life.load(), link.takesKeyframe.load(), link.behind.load()});
    }
    std::vector<News> news() {
        const std::lock_guard<std::mutex> lock(newsMutex);
        return allNews;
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
        const auto until = std::chrono::steady_clock::now() + 20s;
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

    // One frame in and its picture out, so this way of starting it has shown something.
    // Wait until PictureThread has finished judging the output and pushed it to link.decoded so
    // subsequent frames never race ahead of load_.judge() for this picture.
    void showOnePicture(const uint32_t n) {
        const size_t before = fake.releases().size();
        frame(n, link.life.load());
        ASSERT_TRUE(eventually(
            [&] { return !fake.decodedFrames().empty() && fake.decodedFrames().back() == n; }));
        outputs({n});
        ASSERT_TRUE(eventually([&] { return fake.releases().size() == before + 1; }));
        ASSERT_TRUE(eventually([&] {
            DecodedFrame d;
            return link.decoded.tryPop(d) && d.frame == n;
        }));
    }

    void failTheDecoder() {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        fake.events->failed();
    }
};

} // namespace

TEST_P(Pictures, FeedsEveryFrameInOrderAndGivesItsSlotBack) {
    show(windowAt(1));
    for (uint32_t n = 1; n <= 10; ++n) frame(n);
    ASSERT_TRUE(eventually([&] { return fake.decodedCount() == 10; }));
    ASSERT_TRUE(eventually([&] { return link.givenBack.depth() == 10; }));
    for (uint32_t n = 1; n <= 10; ++n) EXPECT_EQ(fake.decoded[n - 1], n);
    EXPECT_TRUE(counters.decoderRunning.load());
    EXPECT_EQ(link.life.load(), 0u);
}

TEST_P(Pictures, ShowsTheNewestOfThoseReadyAndNeverQueues) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    // Hold the picture thread inside release(0) while outputs {1, 2, 3} all arrive in its queue so
    // the test deterministically exercises draining multiple ready pictures under both drivers.
    {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        fake.holdReleaseOutput = 0;
    }
    outputs({0});
    ASSERT_TRUE(eventually(
        [&] { return fake.read<bool>([](const FakeDecoder& d) { return d.releaseHeld; }); }));
    outputs({1, 2, 3});
    if (GetParam() == MediaPath::Waits) {
        ASSERT_TRUE(eventually(
            [&] { return fake.waitedOutputsDelivered.load(std::memory_order_acquire) >= 4; }));
    }
    fake.openReleaseGate();
    ASSERT_TRUE(eventually([&] { return fake.releases().size() == 4; }));
    const auto released = fake.releases();
    EXPECT_EQ(released[0], (std::pair<int32_t, bool>{0, true}));
    EXPECT_EQ(released[1], (std::pair<int32_t, bool>{1, false}));
    EXPECT_EQ(released[2], (std::pair<int32_t, bool>{2, false}));
    EXPECT_EQ(released[3], (std::pair<int32_t, bool>{3, true}));
    DecodedFrame decoded;
    for (uint32_t n = 0; n <= 3; ++n) {
        ASSERT_TRUE(eventually([&] { return link.decoded.tryPop(decoded); }));
        EXPECT_EQ(decoded.frame, n);
        EXPECT_EQ(decoded.shown, n == 0 || n == 3);
    }
}

TEST_P(Pictures, SaysWhetherAKeyframeCouldBeUsedAndTellsTheLaneWhenOneCan) {
    EXPECT_FALSE(link.takesKeyframe.load());
    show(windowAt(1));
    EXPECT_TRUE(link.takesKeyframe.load());
    ASSERT_EQ(news().size(), 1u);
    EXPECT_TRUE(news()[0].takesKeyframe);
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    // Another window in its place is no news to the lane.
    show(windowAt(2));
    EXPECT_TRUE(link.takesKeyframe.load());
    ASSERT_EQ(news().size(), 1u);
    show(nullptr);
    EXPECT_FALSE(link.takesKeyframe.load());
    ASSERT_EQ(news().size(), 2u);
    EXPECT_FALSE(news()[1].takesKeyframe);
    EXPECT_EQ(news()[1].life, 1u);
    show(windowAt(1));
    EXPECT_TRUE(link.takesKeyframe.load());
    ASSERT_EQ(news().size(), 3u);
}

TEST_P(Pictures, TheFirstRestartIsImmediateAndTheKeyframeItAsksForIsUsed) {
    show(windowAt(1));
    showOnePicture(1);
    failTheDecoder();
    ASSERT_TRUE(eventually([&] { return link.life.load() == 1; }));
    // It never said that it could not use one.
    for (const News& n : news()) EXPECT_TRUE(n.takesKeyframe);
    frame(2, 1);
    ASSERT_TRUE(eventually([&] { return fake.decodedCount() == 2; }));
    EXPECT_EQ(link.life.load(), 1u);
    EXPECT_EQ(fake.steps(), (std::vector<uint32_t>{0, 0}));
}

TEST_P(Pictures, DuringALaterPauseNoKeyframeIsAskedForUntilADecoderIsThere) {
    show(windowAt(1));
    showOnePicture(1);
    failTheDecoder();
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 2; }));
    showOnePicture(2);
    failTheDecoder();
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 3; }));
    ASSERT_TRUE(eventually([&] { return link.takesKeyframe.load(); }));
    const std::vector<News> said = news();
    const auto lost =
        std::find_if(said.begin(), said.end(), [](const News& n) { return n.life == 2; });
    ASSERT_NE(lost, said.end());
    EXPECT_FALSE(lost->takesKeyframe);
    EXPECT_TRUE(said.back().takesKeyframe);
    EXPECT_EQ(said.back().life, 2u);
}

TEST_P(Pictures, WithoutAWindowItHoldsNoSlotAndSaysTheFramesAreGone) {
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

TEST_P(Pictures, AFailingDecoderIsMadeAnewAndOldFramesAreLeftOut) {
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

TEST_P(Pictures, ADecoderThatRefusesAFrameIsMadeAnew) {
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

TEST_P(Pictures, AWayOfStartingThatEndsWithoutAPictureIsNotTriedAgain) {
    show(windowAt(1));
    for (int run = 1; run <= 3; ++run) {
        ASSERT_TRUE(eventually([&] { return fake.startCount() == run; }));
        failTheDecoder();
    }
    ASSERT_TRUE(eventually([&] { return counters.decoderSpent.load(); }));
    EXPECT_EQ(fake.steps(), (std::vector<uint32_t>{0, 1, 2}));
}

TEST_P(Pictures, WhenEveryWayIsSpentNothingIsAskedForAndNothingIsHeld) {
    fake.stepsRefused = {0, 1, 2};
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return counters.decoderSpent.load(); }));
    EXPECT_FALSE(link.takesKeyframe.load());
    EXPECT_FALSE(counters.decoderRunning.load());
    frame(1);
    ASSERT_TRUE(eventually([&] { return link.givenBack.depth() == 1; }));
    show(windowAt(2));
    EXPECT_FALSE(link.takesKeyframe.load());
    EXPECT_EQ(fake.startCount(), 3);
}

TEST_P(Pictures, WhatAFailedStartSaidDoesNotReachTheNext) {
    fake.stepsRefused = {0};
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return counters.decoderRunning.load(); }));
    for (uint32_t n = 1; n <= 6; ++n) frame(n, link.life.load());
    ASSERT_TRUE(eventually([&] { return fake.decodedCount() == 6; }));
    for (const int32_t input : fake.inputsUsed) EXPECT_LT(input, 4);
    EXPECT_TRUE(fake.releases().empty());
    EXPECT_EQ(fake.steps(), (std::vector<uint32_t>{0, 1}));
}

TEST_P(Pictures, ThreeShortRunsWithPicturesEndAWayOfStarting) {
    show(windowAt(1));
    for (uint32_t run = 1; run <= 3; ++run) {
        ASSERT_TRUE(eventually([&] { return fake.startCount() == static_cast<int>(run); }));
        showOnePicture(run);
        failTheDecoder();
    }
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 4; }));
    EXPECT_EQ(fake.steps(), (std::vector<uint32_t>{0, 0, 0, 1}));
}

TEST_P(Pictures, ADecoderThatTakesFramesAndShowsNothingIsMadeAnewOneStepDown) {
    show(windowAt(1));
    showOnePicture(1);
    frame(2);
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 2; }));
    EXPECT_EQ(fake.steps(), (std::vector<uint32_t>{0, 1}));
    EXPECT_EQ(link.life.load(), 1u);
    EXPECT_TRUE(link.takesKeyframe.load());
    EXPECT_FALSE(link.behind.load());
}

TEST_P(Pictures, TheNextStreamGoesOnFromTheSameStep) {
    fake.stepsRefused = {0};
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return counters.decoderRunning.load(); }));
    thread->stop();
    begin();
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 3; }));
    EXPECT_EQ(fake.steps(), (std::vector<uint32_t>{0, 1, 1}));
}

TEST_P(Pictures, SaysWhenFramesWaitAndTellsTheLaneOfEachPictureMeanwhile) {
    show(windowAt(1));
    showOnePicture(1);
    const size_t before = news().size();
    for (uint32_t n = 2; n <= 6; ++n) frame(n);
    ASSERT_TRUE(eventually([&] { return news().size() > before; }));
    EXPECT_TRUE(news()[before].behind);
    // No picture for a tenth of a second: the decoder holds what it holds.
    ASSERT_TRUE(eventually([&] { return !link.behind.load(); }));
    const std::vector<News> said = news();
    ASSERT_EQ(said.size(), before + 2);
    EXPECT_FALSE(said.back().behind);
}

TEST_P(Pictures, PublishesDecodeTimeWhenFramesWaitAndClearsItOnStop) {
    show(windowAt(1));
    showOnePicture(1);
    for (uint32_t n = 2; n <= 5; ++n) frame(n);
    ASSERT_TRUE(eventually([&] { return fake.decodedCount() == 5; }));
    outputs({2});
    // Wait until frame 2 has been judged and pushed to link.decoded before measuring the interval.
    ASSERT_TRUE(eventually([&] {
        DecodedFrame d;
        return link.decoded.tryPop(d) && d.frame == 2;
    }));
    std::this_thread::sleep_for(20ms);
    outputs({3});
    ASSERT_TRUE(eventually([&] {
        DecodedFrame d;
        return link.decoded.tryPop(d) && d.frame == 3;
    }));
    EXPECT_GE(link.decode10us.load(), 1500u);
    show(nullptr);
    EXPECT_EQ(link.decode10us.load(), 0u);
}

TEST_P(Pictures, WakesToReportBehindWhenAllInputsAreBusyAndReadyQueueGrows) {
    {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        fake.initialInputs = 2;
    }
    show(windowAt(1));
    showOnePicture(1);
    ASSERT_TRUE(eventually([&] { return link.behindAtReady.load() == 4u; }));
    {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        fake.holdInputs = true;
    }
    // Fill both decoder inputs without returning them; behindAtReady drops to 2.
    frame(2);
    frame(3);
    ASSERT_TRUE(eventually([&] { return fake.decodedCount() == 3; }));
    ASSERT_TRUE(eventually([&] { return link.behindAtReady.load() == 2u; }));
    EXPECT_FALSE(link.behind.load());
    // Push two more frames into link.ready while inputs stay empty; PictureThread must wake and
    // publish behind promptly without sleeping for LONG_SLEEP_MS.
    const auto began = std::chrono::steady_clock::now();
    frame(4);
    frame(5);
    ASSERT_TRUE(eventually([&] { return link.behind.load(); }));
    EXPECT_LT(std::chrono::steady_clock::now() - began, 500ms);
    EXPECT_EQ(link.behindAtReady.load(), SIZE_MAX);
}

TEST_P(Pictures, AnotherWindowLosesNothing) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    show(windowAt(2));
    EXPECT_EQ(fake.read<ANativeWindow*>([](const FakeDecoder& d) { return d.window; }),
              windowAt(2));
    EXPECT_EQ(letGo.load(), 1);
    EXPECT_EQ(link.life.load(), 0u);
    EXPECT_EQ(fake.startCount(), 1);
}

TEST_P(Pictures, PostingTheSameWindowAgainSkipsMoveAndRestart) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    show(windowAt(1));
    EXPECT_EQ(fake.read<int>([](const FakeDecoder& d) { return d.moves; }), 0);
    EXPECT_EQ(fake.startCount(), 1);
    EXPECT_EQ(link.life.load(), 0u);
    EXPECT_EQ(letGo.load(), 1);
}

TEST_P(Pictures, AWindowTheDecoderCannotMoveToGetsADecoderOfItsOwn) {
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

TEST_P(Pictures, TakingTheWindowAwayStopsTheDecoderBeforeItIsServed) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    show(nullptr);
    EXPECT_EQ(fake.read<int>([](const FakeDecoder& d) { return d.stops; }), 1);
    EXPECT_EQ(letGo.load(), 1);
    EXPECT_EQ(link.life.load(), 1u);
    show(windowAt(3));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 2; }));
}

TEST_P(Pictures, TheWindowPassesToTheThreadOfTheNextStream) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    thread->stop();
    EXPECT_EQ(letGo.load(), 0);
    begin();
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 2; }));
    EXPECT_EQ(fake.read<ANativeWindow*>([](const FakeDecoder& d) { return d.window; }),
              windowAt(1));
}

TEST_P(Pictures, MidStreamHdr10TransitionReconfiguresCleanlyWithoutSteppingDownLadder) {
    show(windowAt(1));
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 1; }));
    const uint8_t payload = 0x42;

    // Frame 1: SDR decodes normally on life 0.
    ReadyFrame sdrFrame{&payload, 1, 1, 0, 0, true, false};
    ASSERT_TRUE(link.ready.tryPush(sdrFrame));
    thread->wake();
    ASSERT_TRUE(eventually([&] { return fake.decodedCount() == 1; }));

    // Frame 2: transitions to HDR10 -> stops, restarts immediately at step 0 with hdr10=true,
    // raises life to 1, and does not advance the ladder.
    ReadyFrame hdrTrigger{&payload, 1, 2, 0, 1, true, true};
    ASSERT_TRUE(link.ready.tryPush(hdrTrigger));
    thread->wake();
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 2; }));
    EXPECT_EQ(link.life.load(), 1u);
    EXPECT_EQ(ladder.step, 0u);
    EXPECT_EQ(fake.read<std::vector<bool>>([](const FakeDecoder& d) { return d.startedWithHdr10; }),
              (std::vector<bool>{false, true}));

    // Frame 3: HDR10 on life 1 decodes cleanly on the reconfigured decoder.
    ReadyFrame hdrFrame{&payload, 1, 3, 1, 2, true, true};
    ASSERT_TRUE(link.ready.tryPush(hdrFrame));
    thread->wake();
    ASSERT_TRUE(eventually([&] { return fake.decodedCount() == 2; }));

    // Frame 4: transitions back to SDR -> restarts cleanly at step 0 with hdr10=false, life 2.
    ReadyFrame backToSdr{&payload, 1, 4, 1, 3, true, false};
    ASSERT_TRUE(link.ready.tryPush(backToSdr));
    thread->wake();
    ASSERT_TRUE(eventually([&] { return fake.startCount() == 3; }));
    EXPECT_EQ(link.life.load(), 2u);
    EXPECT_EQ(ladder.step, 0u);
    EXPECT_EQ(fake.read<std::vector<bool>>([](const FakeDecoder& d) { return d.startedWithHdr10; }),
              (std::vector<bool>{false, true, false}));
}

INSTANTIATE_TEST_SUITE_P(Drivers, Pictures,
                         ::testing::Values(MediaPath::Callbacks, MediaPath::Waits),
                         [](const auto& of) {
                             return of.param == MediaPath::Callbacks ? "CalledBack" : "WaitedOn";
                         });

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

TEST(PictureConfigMailboxTest, LockFreePublishAndReadRoundTrip) {
    PictureConfigMailbox mailbox;
    uint32_t seenSeq = 0;
    PictureConfig out{};
    EXPECT_FALSE(mailbox.tryRead(seenSeq, out));

    PictureConfig next{};
    next.pacing = PacingMode::Smooth;
    next.hdrOverride = HdrOverrideMode::ForceHdr10;
    next.targetFps = 144;
    std::array<uint8_t, HDR_STATIC_INFO_BYTES> meta{};
    meta[0] = 0x00;
    meta[1] = 0x7A;
    meta[24] = 0x55;
    copyHdrStaticInfo(meta.data(), meta.size(), next.hasHdrStaticInfo, next.hdrStaticInfo);
    mailbox.publish(next);

    EXPECT_TRUE(mailbox.hasNews(seenSeq));
    ASSERT_TRUE(mailbox.tryRead(seenSeq, out));
    EXPECT_EQ(out.pacing, PacingMode::Smooth);
    EXPECT_EQ(out.hdrOverride, HdrOverrideMode::ForceHdr10);
    EXPECT_EQ(out.targetFps, 144U);
    EXPECT_TRUE(out.hasHdrStaticInfo);
    EXPECT_EQ(out.hdrStaticInfo[1], 0x7A);
    EXPECT_EQ(out.hdrStaticInfo[24], 0x55);
    EXPECT_FALSE(mailbox.tryRead(seenSeq, out));
}

TEST(PictureConfigMailboxTest, ConcurrentPublishAndReadNeverTearsUnderTsan) {
    PictureConfigMailbox mailbox;
    // Default-constructed mailbox starts at Balanced / FollowStream / 0 fps.
    const PictureConfig initial = mailbox.current();
    EXPECT_EQ(initial.pacing, PacingMode::Balanced);
    EXPECT_EQ(initial.hdrOverride, HdrOverrideMode::FollowStream);
    EXPECT_EQ(initial.targetFps, 0U);
    EXPECT_FALSE(initial.hasHdrStaticInfo);

    constexpr uint32_t ITERATIONS = 40'000U;
    std::atomic<bool> done{false};
    std::atomic<uint64_t> reads{0};
    std::atomic<bool> torn{false};

    auto verifyConsistent = [&](const PictureConfig& cfg) {
        if (cfg.targetFps == 0U && !cfg.hasHdrStaticInfo) return;
        const uint8_t tag = static_cast<uint8_t>(cfg.targetFps & 0xFFU);
        const PacingMode expectedPacing = static_cast<PacingMode>(tag % 3U);
        const HdrOverrideMode expectedHdr = static_cast<HdrOverrideMode>(tag % 3U);
        if (cfg.pacing != expectedPacing || cfg.hdrOverride != expectedHdr ||
            cfg.hasHdrStaticInfo != ((tag & 1U) != 0U)) {
            torn.store(true, std::memory_order_relaxed);
            return;
        }
        if (cfg.hasHdrStaticInfo) {
            for (size_t i = 0; i < HDR_STATIC_INFO_BYTES; ++i) {
                if (cfg.hdrStaticInfo[i] != static_cast<uint8_t>(tag + i)) {
                    torn.store(true, std::memory_order_relaxed);
                    return;
                }
            }
        }
    };

    std::thread tryReader([&] {
        uint32_t seenSeq = 0;
        PictureConfig snap{};
        while (!done.load(std::memory_order_acquire)) {
            if (mailbox.tryRead(seenSeq, snap)) {
                verifyConsistent(snap);
                reads.fetch_add(1U, std::memory_order_relaxed);
            }
        }
        if (mailbox.tryRead(seenSeq, snap)) {
            verifyConsistent(snap);
            reads.fetch_add(1U, std::memory_order_relaxed);
        }
    });

    std::thread currentReader([&] {
        while (!done.load(std::memory_order_acquire)) {
            const PictureConfig snap = mailbox.current();
            verifyConsistent(snap);
            reads.fetch_add(1U, std::memory_order_relaxed);
        }
    });

    for (uint32_t i = 1U; i <= ITERATIONS; ++i) {
        const uint8_t tag = static_cast<uint8_t>((i % 200U) + 1U);
        PictureConfig cfg{};
        cfg.pacing = static_cast<PacingMode>(tag % 3U);
        cfg.hdrOverride = static_cast<HdrOverrideMode>(tag % 3U);
        cfg.targetFps = static_cast<uint16_t>(256U + tag);
        cfg.hasHdrStaticInfo = (tag & 1U) != 0U;
        if (cfg.hasHdrStaticInfo) {
            for (size_t b = 0; b < HDR_STATIC_INFO_BYTES; ++b) {
                cfg.hdrStaticInfo[b] = static_cast<uint8_t>(tag + b);
            }
        }
        mailbox.publish(cfg);
    }
    done.store(true, std::memory_order_release);
    tryReader.join();
    currentReader.join();

    EXPECT_FALSE(torn.load());
    EXPECT_GT(reads.load(), 0U);
}

TEST(PictureThreadConfigAndFormat, LiveHdrOverrideRevertsToSdrAndPropagatesFormatDimensions) {
    DecoderLink link;
    ViewerCounters counters;
    StreamClock clock;
    WindowMailbox windows([](ANativeWindow*) {});
    FakeDecoder fake;
    DecoderLadder ladder;
    PictureConfigMailbox config;
    auto thread = std::make_unique<PictureThread>(
        link, counters, clock, windows, std::make_unique<FakePort>(fake), ladder, 60, &config);
    thread->start(nullptr, [](void*) {});

    windows.post(windowAt(1));
    thread->wake();
    const auto deadlineStart = std::chrono::steady_clock::now() + 2s;
    while (fake.startCount() < 1 && std::chrono::steady_clock::now() < deadlineStart) {
        std::this_thread::sleep_for(2ms);
    }
    ASSERT_EQ(fake.startCount(), 1);

    // Format callback updates outputWidth, outputHeight, and hdr10Active lock-free.
    {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        ASSERT_NE(fake.events, nullptr);
        fake.events->formatChanged(3840, 2160, true, true);
    }
    const auto deadlineFmt = std::chrono::steady_clock::now() + 2s;
    while (counters.outputWidth.load() != 3840U && std::chrono::steady_clock::now() < deadlineFmt) {
        std::this_thread::sleep_for(2ms);
    }
    EXPECT_EQ(counters.outputWidth.load(), 3840U);
    EXPECT_EQ(counters.outputHeight.load(), 2160U);
    EXPECT_TRUE(counters.hdr10Active.load());

    // Live HdrOverrideMode::ForceHdr10 + metadata restarts decoder with HDR10, then ForceSdr
    // reverts cleanly.
    PictureConfig hdrCfg{};
    hdrCfg.pacing = PacingMode::Balanced;
    hdrCfg.hdrOverride = HdrOverrideMode::ForceHdr10;
    hdrCfg.targetFps = 120;
    std::array<uint8_t, HDR_STATIC_INFO_BYTES> meta{};
    meta[0] = 0;
    meta[17] = 0xE8;
    copyHdrStaticInfo(meta.data(), meta.size(), hdrCfg.hasHdrStaticInfo, hdrCfg.hdrStaticInfo);
    config.publish(hdrCfg);
    thread->wake();
    const auto deadlineHdr = std::chrono::steady_clock::now() + 2s;
    while (fake.startCount() < 2 && std::chrono::steady_clock::now() < deadlineHdr) {
        std::this_thread::sleep_for(2ms);
    }
    EXPECT_EQ(fake.startCount(), 2);
    EXPECT_TRUE(
        fake.read<bool>([](const FakeDecoder& d) { return d.hdr10 && d.hasHdrStaticInfo; }));
    EXPECT_EQ(fake.read<int32_t>([](const FakeDecoder& d) { return d.lastTargetFps; }), 120);

    // ForceHdr10 without static metadata must clear stale hdrStaticInfo and preserve 120 fps.
    PictureConfig hdrNoMetaCfg{};
    hdrNoMetaCfg.pacing = PacingMode::Balanced;
    hdrNoMetaCfg.hdrOverride = HdrOverrideMode::ForceHdr10;
    hdrNoMetaCfg.hasHdrStaticInfo = false;
    config.publish(hdrNoMetaCfg);
    thread->wake();
    const auto deadlineHdrNoMeta = std::chrono::steady_clock::now() + 2s;
    while (fake.startCount() < 3 && std::chrono::steady_clock::now() < deadlineHdrNoMeta) {
        std::this_thread::sleep_for(2ms);
    }
    EXPECT_EQ(fake.startCount(), 3);
    EXPECT_TRUE(
        fake.read<bool>([](const FakeDecoder& d) { return d.hdr10 && !d.hasHdrStaticInfo; }));
    EXPECT_EQ(fake.read<int32_t>([](const FakeDecoder& d) { return d.lastTargetFps; }), 120);

    PictureConfig sdrCfg{};
    sdrCfg.pacing = PacingMode::LowestLatency;
    sdrCfg.hdrOverride = HdrOverrideMode::ForceSdr;
    config.publish(sdrCfg);
    thread->wake();
    const auto deadlineSdr = std::chrono::steady_clock::now() + 2s;
    while (fake.startCount() < 4 && std::chrono::steady_clock::now() < deadlineSdr) {
        std::this_thread::sleep_for(2ms);
    }
    EXPECT_EQ(fake.startCount(), 4);
    EXPECT_FALSE(fake.read<bool>([](const FakeDecoder& d) { return d.hdr10; }));
    EXPECT_FALSE(counters.hdr10Active.load());
    EXPECT_EQ(fake.read<int32_t>([](const FakeDecoder& d) { return d.lastTargetFps; }), 120);

    // Mid-session FPS change applies ANativeWindow_setFrameRate live WITHOUT restarting decoder
    // (AND-P1-2).
    const int beforeApplies =
        fake.read<int>([](const FakeDecoder& d) { return d.windowFrameRateApplies; });
    PictureConfig fpsOnlyCfg{};
    fpsOnlyCfg.pacing = PacingMode::LowestLatency;
    fpsOnlyCfg.hdrOverride = HdrOverrideMode::ForceSdr;
    fpsOnlyCfg.targetFps = 90;
    config.publish(fpsOnlyCfg);
    thread->wake();
    const auto deadlineFps = std::chrono::steady_clock::now() + 2s;
    while (fake.read<int>([](const FakeDecoder& d) { return d.windowFrameRateApplies; }) <=
               beforeApplies &&
           std::chrono::steady_clock::now() < deadlineFps) {
        std::this_thread::sleep_for(2ms);
    }
    EXPECT_EQ(fake.startCount(), 4);
    EXPECT_EQ(fake.read<int32_t>([](const FakeDecoder& d) { return d.lastTargetFps; }), 90);
    EXPECT_EQ(fake.read<int>([](const FakeDecoder& d) { return d.windowFrameRateApplies; }),
              beforeApplies + 1);
    thread->stop();
}

TEST(PictureThreadBurstDrain, BalancedPacingDropsCompressedBurstIntermediateFrames) {
    DecoderLink link;
    ViewerCounters counters;
    StreamClock clock;
    WindowMailbox windows([](ANativeWindow*) {});
    FakeDecoder fake;
    DecoderLadder ladder;
    PictureConfigMailbox config;
    PictureConfig balanced{};
    balanced.pacing = PacingMode::Balanced;
    balanced.targetFps = 60;
    config.publish(balanced);
    auto thread = std::make_unique<PictureThread>(
        link, counters, clock, windows, std::make_unique<FakePort>(fake), ladder, 60, &config);
    thread->start(nullptr, [](void*) {});
    const uint32_t ticket = windows.post(windowAt(1));
    thread->wake();
    const auto deadline = std::chrono::steady_clock::now() + 2s;
    while (!windows.isServed(ticket) && std::chrono::steady_clock::now() < deadline) {
        std::this_thread::sleep_for(1ms);
    }
    ASSERT_TRUE(windows.isServed(ticket));
    while (fake.startCount() < 1 && std::chrono::steady_clock::now() < deadline) {
        std::this_thread::sleep_for(1ms);
    }
    // Show frame 0 cleanly (sets lastShowUs_).
    {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        fake.holdReleaseOutput = 0;
        fake.events->outputs.tryPush(DecoderOutput{0, 0, true});
        fake.events->wake.notify();
    }
    while (!fake.read<bool>([](const FakeDecoder& d) { return d.releaseHeld; }) &&
           std::chrono::steady_clock::now() < deadline) {
        std::this_thread::sleep_for(1ms);
    }
    // Immediately push 2 back-to-back burst outputs (< 9.1 ms after frame 0). Frame 1 must be
    // dropped (show = false) and only the freshest frame 2 presented (show = true) (LIVE-AND-4).
    {
        const std::lock_guard<std::mutex> lock(fake.mutex);
        fake.events->outputs.tryPush(DecoderOutput{1, 1, true});
        fake.events->outputs.tryPush(DecoderOutput{2, 2, true});
        fake.events->wake.notify();
    }
    fake.openReleaseGate();
    while (fake.releases().size() < 3 && std::chrono::steady_clock::now() < deadline) {
        std::this_thread::sleep_for(1ms);
    }
    const auto rel = fake.releases();
    ASSERT_EQ(rel.size(), 3u);
    EXPECT_EQ(rel[0], (std::pair<int32_t, bool>{0, true}));
    EXPECT_EQ(rel[1], (std::pair<int32_t, bool>{1, false}));
    EXPECT_EQ(rel[2], (std::pair<int32_t, bool>{2, true}));
    thread->stop();
}
