// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// A whole viewer on loopback, with stand-ins only for the platform's decoder and its sound.

#include "screen_viewer.h"

#include <gtest/gtest.h>
#include <sodium.h>

#include <atomic>
#include <chrono>
#include <memory>
#include <utility>

#include "screen_host.h"
#include "screen_viewer_rig.h"

using namespace dish_screen;
using namespace std::chrono_literals;
using screen_host::Host;
using screen_host::Path;
using screen_rig::eventually;
using screen_rig::Stream;

namespace {

constexpr uint32_t MAX_FRAME = 100000;

ANativeWindow* windowAt(const uintptr_t n) { return reinterpret_cast<ANativeWindow*>(n * 16); }

struct Seen {
    std::atomic<ANativeWindow*> window{nullptr};
    std::atomic<int> decoders{0};
    std::atomic<int> soundStarts{0};
};

// Decodes at once: every frame that goes in comes out.
class InstantDecoder : public PictureDecoder {
  public:
    explicit InstantDecoder(Seen& seen) : seen_(seen) {}
    ~InstantDecoder() override { stop(); }
    bool start(ANativeWindow* window, DecoderEvents& events) override {
        events_ = &events;
        ++seen_.decoders;
        seen_.window = window;
        events.inputFree(0);
        return true;
    }
    bool moveTo(ANativeWindow* window) override {
        seen_.window = window;
        return true;
    }
    bool decode(const int32_t input, const ReadyFrame& frame) override {
        events_->outputReady(DecoderOutput{0, frame.frame, true});
        events_->inputFree(input);
        return true;
    }
    bool release(int32_t, bool) override { return true; }
    void stop() override { seen_.window = nullptr; }

  private:
    Seen& seen_;
    DecoderEvents* events_ = nullptr;
};

class NoSound : public SoundOutput {
  public:
    explicit NoSound(Seen& seen) : seen_(seen) {}
    bool start(PlaybackBuffer&, dish_hot::WorkerWake&) override {
        ++seen_.soundStarts;
        return true;
    }
    void stop() override {}
    bool isLost() const override { return false; }
    uint32_t burstFrames() const override { return 96; }

  private:
    Seen& seen_;
};

class WholeViewer : public ::testing::Test {
  protected:
    static void SetUpTestSuite() { ASSERT_GE(sodium_init(), 0); }

    Seen seen;
    std::unique_ptr<ScreenViewer> viewer = ScreenViewer::bind([](ANativeWindow*) {});

    ViewerParts parts() {
        return {std::make_unique<InstantDecoder>(seen), std::make_unique<NoSound>(seen)};
    }
};

} // namespace

TEST_F(WholeViewer, ShowsAStreamOnItsWindowAndCountsIt) {
    const Stream stream;
    const screen_sender::Lane lane = stream.lane();
    ASSERT_TRUE(viewer);
    Host host(lane, viewer->port(), Path{}, 2);
    viewer->setWindow(windowAt(1));
    EXPECT_EQ(viewer->read().phase, ViewerPhase::Opening);
    ASSERT_TRUE(viewer->open(stream.offer(MAX_FRAME, 1), host.address(), parts()));
    ASSERT_TRUE(host.waitForViewer());
    ASSERT_TRUE(eventually([&] { return seen.window.load() == windowAt(1); }));
    for (int n = 0; n < 20; ++n) host.frame(4000, 8ms);
    host.idleFor(150ms, 1);
    const ViewerReading reading = viewer->read();
    EXPECT_EQ(reading.phase, ViewerPhase::Streaming);
    EXPECT_EQ(reading.framesShown, 20u);
    EXPECT_TRUE(reading.decoderRunning);
    EXPECT_TRUE(reading.cannotCapture);
    EXPECT_EQ(host.reports().back().ackFrame, 20u);

    viewer->setWindow(nullptr);
    EXPECT_EQ(seen.window.load(), nullptr);
    host.listen(20ms);
    EXPECT_TRUE(eventually([&] {
        host.listen(5ms);
        return host.reports().back().needKeyframe;
    }));
}

TEST_F(WholeViewer, AReplacementArrivesOnTheSamePortAndWindow) {
    const Stream first;
    const screen_sender::Lane firstLane = first.lane();
    Host before(firstLane, viewer->port(), Path{}, 0);
    viewer->setWindow(windowAt(4));
    ASSERT_TRUE(viewer->open(first.offer(MAX_FRAME, 1), before.address(), parts()));
    ASSERT_TRUE(before.waitForViewer());
    before.end(12);
    ASSERT_TRUE(eventually([&] { return viewer->read().phase == ViewerPhase::Ended; }));
    EXPECT_EQ(viewer->read().endReason, 12u);

    Stream second;
    second.id = 9;
    const screen_sender::Lane secondLane = second.lane();
    Host after(secondLane, viewer->port(), Path{}, 0);
    ASSERT_TRUE(viewer->open(second.offer(MAX_FRAME, 1), after.address(), parts()));
    ASSERT_TRUE(after.waitForViewer());
    ASSERT_TRUE(eventually([&] { return seen.window.load() == windowAt(4); }));
    after.frame(4000, 8ms);
    ASSERT_TRUE(eventually([&] { return viewer->read().framesShown == 1; }));
    EXPECT_EQ(viewer->read().phase, ViewerPhase::Streaming);
}

TEST_F(WholeViewer, PlaysSoundOnlyWhenAskedToEvenIfAskedBeforeTheStream) {
    const Stream stream;
    const screen_sender::Lane lane = stream.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    viewer->setSound(true);
    ViewerParts soundOnly;
    soundOnly.output = std::make_unique<NoSound>(seen);
    ASSERT_TRUE(viewer->open(stream.offer(0, 1), host.address(), std::move(soundOnly)));
    ASSERT_TRUE(host.waitForViewer());
    host.sound(1, screen_sender::Bytes{0xE4, 0xFF, 0xFE});
    EXPECT_TRUE(eventually([&] { return seen.soundStarts.load() == 1; }));
}

TEST_F(WholeViewer, SaysWhenItStallsAndWhenThePcHasGoneSilent) {
    const Stream stream;
    const screen_sender::Lane lane = stream.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    ASSERT_TRUE(viewer->open(stream.offer(MAX_FRAME, 1), host.address(), parts()));
    ASSERT_TRUE(host.waitForViewer());
    EXPECT_TRUE(eventually([&] { return viewer->read().phase == ViewerPhase::Stalled; }));
    EXPECT_TRUE(eventually([&] { return viewer->read().phase == ViewerPhase::Silent; }, 7));
}

TEST_F(WholeViewer, ClosesWhileOthersAreStillCallingIt) {
    const Stream stream;
    const screen_sender::Lane lane = stream.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    std::atomic<bool> stop{false};
    std::thread reader([&] {
        while (!stop.load()) viewer->read();
    });
    std::thread turner([&] {
        while (!stop.load()) {
            viewer->setWindow(windowAt(1));
            viewer->setWindow(nullptr);
            viewer->setSound(true);
        }
    });
    for (int i = 0; i < 20; ++i) {
        ASSERT_TRUE(viewer->open(stream.offer(MAX_FRAME, 1), host.address(), parts()));
        std::this_thread::sleep_for(3ms);
        viewer->close();
    }
    stop = true;
    reader.join();
    turner.join();
    EXPECT_EQ(viewer->read().phase, ViewerPhase::Opening);
}
