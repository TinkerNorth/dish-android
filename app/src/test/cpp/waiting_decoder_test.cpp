// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "waiting_decoder.h"

#include <gtest/gtest.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <thread>

#include "codec_output.h"

using namespace dish_screen;
using namespace std::chrono_literals;

namespace {

// A codec as Android 7's behaves in its waits: each returns when there is something, when the codec
// fails and when it is stopped, and at once from then on.
struct Script {
    std::mutex mutex;
    std::condition_variable news;
    std::deque<int32_t> inputs;
    std::deque<DecoderOutput> outputs;
    std::set<std::thread::id> waiters;
    int entered = 0;
    int inside = 0;
    int insideWhenDiscarded = 0;
    int discards = 0;
    bool runs = false;
    bool refusesToStart = false;

    void say(const std::function<void(Script&)>& what) {
        const std::lock_guard<std::mutex> lock(mutex);
        what(*this);
        news.notify_all();
    }
    int waitsEntered() {
        const std::lock_guard<std::mutex> lock(mutex);
        return entered;
    }
    template <typename Item> Item waitFor(std::deque<Item>& from, const Item& none) {
        std::unique_lock<std::mutex> lock(mutex);
        waiters.insert(std::this_thread::get_id());
        ++entered;
        ++inside;
        news.wait(lock, [&] { return !runs || !from.empty(); });
        --inside;
        if (!runs) return none;
        const Item item = from.front();
        from.pop_front();
        return item;
    }
};

class ScriptedCodec final : public WaitingCodec {
  public:
    explicit ScriptedCodec(Script& script) : script_(script) {}
    const std::string& name() const override { return name_; }
    uint32_t steps() const override { return 2; }
    bool start(uint32_t, ANativeWindow*) override {
        script_.say([](Script& s) {
            s.inputs.clear();
            s.outputs.clear();
            s.runs = !s.refusesToStart;
        });
        return !script_.refusesToStart;
    }
    int32_t waitForInput() override { return script_.waitFor(script_.inputs, NONE); }
    DecoderOutput waitForOutput() override {
        return script_.waitFor(script_.outputs, DecoderOutput{NONE, 0, false});
    }
    bool moveTo(ANativeWindow*) override { return true; }
    bool decode(int32_t, const ReadyFrame&) override { return true; }
    bool release(int32_t, bool) override { return true; }
    void halt() override {
        script_.say([](Script& s) { s.runs = false; });
    }
    void discard() override {
        script_.say([](Script& s) {
            s.insideWhenDiscarded = std::max(s.insideWhenDiscarded, s.inside);
            ++s.discards;
        });
    }

  private:
    Script& script_;
    std::string name_ = "scripted";
};

bool eventually(const std::function<bool()>& holds) {
    const auto until = std::chrono::steady_clock::now() + 20s;
    while (std::chrono::steady_clock::now() < until) {
        if (holds()) return true;
        std::this_thread::sleep_for(1ms);
    }
    return false;
}

class Waiting : public ::testing::Test {
  protected:
    Script script;
    DecoderEvents events;
    WaitingDecoder decoder{std::make_unique<ScriptedCodec>(script)};
};

} // namespace

TEST_F(Waiting, TellsOfInputsAndOutputsAsTheyCome) {
    ASSERT_TRUE(decoder.start(0, nullptr, events));
    script.say([](Script& s) {
        s.inputs = {4, 5};
        s.outputs = {DecoderOutput{7, 41, true}};
    });
    ASSERT_TRUE(eventually([&] { return events.inputs.depth() == 2; }));
    ASSERT_TRUE(eventually([&] { return events.outputs.depth() == 1; }));
    int32_t input = 0;
    events.inputs.tryPop(input);
    EXPECT_EQ(input, 4);
    DecoderOutput output;
    events.outputs.tryPop(output);
    EXPECT_EQ(output.index, 7);
    EXPECT_EQ(output.frame, 41u);
    EXPECT_FALSE(events.hasFailed.load());
}

TEST_F(Waiting, ADecoderThatReturnsNoPictureStillOffersAnInputTheMomentItIsFree) {
    ASSERT_TRUE(decoder.start(0, nullptr, events));
    for (int32_t n = 1; n <= 5; ++n) {
        script.say([n](Script& s) { s.inputs.push_back(n); });
        ASSERT_TRUE(eventually([&] { return events.inputs.depth() == static_cast<size_t>(n); }));
    }
}

// Two waits begin with the run and one more after each thing a wait returned, however long nothing
// happens.
TEST_F(Waiting, NobodyWakesWhileNothingHappens) {
    ASSERT_TRUE(decoder.start(0, nullptr, events));
    script.say([](Script& s) { s.inputs = {0, 1, 2}; });
    ASSERT_TRUE(eventually([&] { return script.waitsEntered() == 5; }));
    std::this_thread::sleep_for(300ms);
    EXPECT_EQ(script.waitsEntered(), 5);
}

TEST_F(Waiting, ACodecThatFailsSaysSoAndOneThatIsStoppedDoesNot) {
    ASSERT_TRUE(decoder.start(0, nullptr, events));
    decoder.stop();
    EXPECT_FALSE(events.hasFailed.load());
    ASSERT_TRUE(decoder.start(0, nullptr, events));
    script.say([](Script& s) { s.runs = false; });
    EXPECT_TRUE(eventually([&] { return events.hasFailed.load(); }));
}

TEST_F(Waiting, AfterAStopNoEventComesAndTheCodecIsDiscardedWithNobodyInIt) {
    std::atomic<bool> isOver{false};
    std::thread codec([&] {
        while (!isOver.load()) {
            script.say([](Script& s) {
                if (!s.runs || s.inputs.size() > 4) return;
                s.inputs.push_back(1);
                s.outputs.push_back(DecoderOutput{1, 1, true});
            });
        }
    });
    for (int run = 0; run < 300; ++run) {
        DecoderEvents mine;
        ASSERT_TRUE(decoder.start(0, nullptr, mine));
        if (run % 3 == 0) std::this_thread::sleep_for(100us);
        decoder.stop();
        const size_t told = mine.inputs.depth() + mine.outputs.depth();
        std::this_thread::yield();
        ASSERT_EQ(mine.inputs.depth() + mine.outputs.depth(), told);
    }
    isOver = true;
    codec.join();
    EXPECT_EQ(script.insideWhenDiscarded, 0);
}

TEST_F(Waiting, ARunStartsNoThreadAndARefusedOneHasNoWaiter) {
    for (int run = 0; run < 4; ++run) {
        const int before = script.waitsEntered();
        ASSERT_TRUE(decoder.start(0, nullptr, events));
        ASSERT_TRUE(eventually([&] { return script.waitsEntered() == before + 2; }));
        decoder.stop();
    }
    EXPECT_EQ(script.waiters.size(), 2u);
    script.refusesToStart = true;
    const int before = script.waitsEntered();
    EXPECT_FALSE(decoder.start(0, nullptr, events));
    decoder.stop();
    EXPECT_EQ(script.waitsEntered(), before);
    EXPECT_FALSE(events.hasFailed.load());
}

TEST(CodecOutput, ItsTimeSaysWhichFrameItIs) {
    EXPECT_EQ(ptsStepUsForFps(60), 16666u);
    EXPECT_EQ(ptsStepUsForFps(120), 8333u);
    EXPECT_EQ(ptsStepUsForFps(0), 16666u);
    for (const int32_t fps : {60, 120, 240, 480}) {
        const uint32_t step = ptsStepUsForFps(fps);
        for (const uint32_t frame : {1u, 77u, 5'000'000u}) {
            const auto time = static_cast<int64_t>(timeOfFrame(frame, step));
            EXPECT_EQ(outputOf(3, time, 100, false, false, step).frame, frame);
        }
    }
    EXPECT_TRUE(outputOf(3, 16667, 100, false).isPicture);
    // Surface-mode decoders may report size == 0 on valid rendered frames.
    EXPECT_TRUE(outputOf(3, 16667, 0, false).isPicture);
    EXPECT_FALSE(outputOf(3, 16667, 100, true).isPicture);
    EXPECT_FALSE(outputOf(3, 16667, 0, false, true).isPicture);
    EXPECT_FALSE(outputOf(-1, 16667, 0, false, false).isPicture);
}

TEST(WaitingDequeue, BoundedRetriesExitWhenHaltedWithoutDeadlocking) {
    constexpr int32_t RETRY = -1;
    std::atomic<bool> halted{false};
    int calls = 0;
    const auto isRetry = [](const int32_t answer) { return answer == RETRY; };

    // Returns buffer index after transient retries.
    const int32_t got = dequeueIndex(
        halted,
        [&calls] {
            ++calls;
            return calls < 3 ? RETRY : 5;
        },
        isRetry);
    EXPECT_EQ(got, 5);
    EXPECT_EQ(calls, 3);

    // Exits cleanly once halted is raised during retries (simulating a HAL whose dequeue ignores
    // AMediaCodec_stop).
    calls = 0;
    const int32_t stopped = dequeueIndex(
        halted,
        [&] {
            if (++calls == 4) halted.store(true, std::memory_order_release);
            return RETRY;
        },
        isRetry);
    EXPECT_EQ(stopped, WaitingCodec::NONE);
    EXPECT_EQ(calls, 4);
    EXPECT_EQ(WAITING_DEQUEUE_STEP_US, 20'000);
}
