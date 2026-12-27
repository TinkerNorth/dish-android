// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// A whole viewer on loopback, with stand-ins only for the platform's decoder and its sound.

#include "screen_viewer.h"

#include <gtest/gtest.h>
#include <sodium.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <memory>
#include <thread>
#include <utility>

#include "screen_host.h"
#include "screen_viewer_rig.h"
#include "viewer_stand_ins.h"

using namespace dish_screen;
using namespace std::chrono_literals;
using screen_host::Host;
using screen_host::Path;
using screen_rig::eventually;
using screen_rig::Stream;
using stand_ins::InstantDecoder;
using stand_ins::NoSound;
using stand_ins::Seen;
using stand_ins::windowAt;

namespace {

constexpr uint32_t MAX_FRAME = 100000;

class WholeViewer : public ::testing::Test {
  protected:
    static void SetUpTestSuite() { ASSERT_GE(sodium_init(), 0); }

    Seen seen;
    std::chrono::steady_clock::duration longest{};
    std::unique_ptr<ScreenViewer> viewer = ScreenViewer::bind([](ANativeWindow*) {});

    // A stream the PC makes for this viewer.
    Stream streamFor(const uint32_t id = 5) const { return {id, viewer->salt()}; }

    ViewerParts parts() {
        return {std::make_unique<InstantDecoder>(seen), std::make_unique<NoSound>(seen)};
    }
};

} // namespace

TEST_F(WholeViewer, ShowsAStreamOnItsWindowAndCountsIt) {
    ASSERT_TRUE(viewer);
    const Stream stream = streamFor();
    const screen_sender::Lane lane = stream.lane();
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
    const size_t before = host.reports().size();
    host.idleFor(500ms);
    ASSERT_GT(host.reports().size(), before + 2);
    for (size_t i = before; i < host.reports().size(); ++i) {
        EXPECT_FALSE(host.reports()[i].needKeyframe);
    }
    viewer->setWindow(windowAt(2));
    EXPECT_TRUE(eventually([&] {
        host.listen(5ms);
        return host.reports().back().needKeyframe;
    }));
}

TEST_F(WholeViewer, AReplacementArrivesOnTheSamePortAndWindow) {
    const Stream first = streamFor();
    const screen_sender::Lane firstLane = first.lane();
    Host before(firstLane, viewer->port(), Path{}, 0);
    viewer->setWindow(windowAt(4));
    ASSERT_TRUE(viewer->open(first.offer(MAX_FRAME, 1), before.address(), parts()));
    ASSERT_TRUE(before.waitForViewer());
    before.end(12);
    ASSERT_TRUE(eventually([&] { return viewer->read().phase == ViewerPhase::Ended; }));
    EXPECT_EQ(viewer->read().endReason, 12u);

    const Stream second = streamFor(9);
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
    const Stream stream = streamFor();
    const screen_sender::Lane lane = stream.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    viewer->setSound(true);
    ViewerParts soundOnly;
    soundOnly.output = std::make_unique<NoSound>(seen);
    ASSERT_TRUE(viewer->open(stream.offer(0, 1), host.address(), std::move(soundOnly)));
    ASSERT_TRUE(host.waitForViewer());
    EXPECT_FALSE(viewer->holdsFrameBuffers());
    host.sound(1, screen_sender::Bytes{0xE4, 0xFF, 0xFE});
    EXPECT_TRUE(eventually([&] { return seen.soundStarts.load() == 1; }));
}

TEST_F(WholeViewer, DroppingPictureFreesFrameBuffersWhileSoundContinues) {
    const Stream stream = streamFor();
    const screen_sender::Lane lane = stream.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    viewer->setWindow(windowAt(1));
    viewer->setSound(true);
    ASSERT_TRUE(viewer->open(stream.offer(MAX_FRAME, 1), host.address(), parts()));
    ASSERT_TRUE(host.waitForViewer());
    ASSERT_TRUE(eventually([&] { return seen.window.load() == windowAt(1); }));
    EXPECT_TRUE(viewer->holdsFrameBuffers());
    host.frame(4000, 8ms);
    ASSERT_TRUE(eventually([&] { return viewer->read().framesShown == 1; }));

    viewer->dropPicture();
    EXPECT_FALSE(viewer->holdsFrameBuffers());
    EXPECT_FALSE(viewer->read().decoderRunning);
    // Sound keeps playing on the same stream after the picture is dropped.
    host.sound(1, screen_sender::Bytes{0xE4, 0xFF, 0xFE});
    EXPECT_TRUE(eventually([&] { return seen.soundStarts.load() == 1; }));
}

TEST_F(WholeViewer, SaysWhenItStallsAndWhenThePcHasGoneSilent) {
    const Stream stream = streamFor();
    const screen_sender::Lane lane = stream.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    ASSERT_TRUE(viewer->open(stream.offer(MAX_FRAME, 1), host.address(), parts()));
    ASSERT_TRUE(host.waitForViewer());
    EXPECT_TRUE(eventually([&] { return viewer->read().phase == ViewerPhase::Stalled; }));
    EXPECT_TRUE(eventually([&] { return viewer->read().phase == ViewerPhase::Silent; }, 7));
}

TEST_F(WholeViewer, OpensOnlyAStreamMadeForItAndEachOnce) {
    const Stream stream = streamFor();
    const screen_sender::Lane lane = stream.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    viewer->setWindow(windowAt(1));
    // One that was offered to an earlier process of the app.
    const auto earlier = ScreenViewer::bind([](ANativeWindow*) {});
    const Stream others(5, earlier->salt());
    EXPECT_FALSE(viewer->open(others.offer(MAX_FRAME, 1), host.address(), parts()));
    ASSERT_TRUE(viewer->open(stream.offer(MAX_FRAME, 1), host.address(), parts()));
    ASSERT_TRUE(host.waitForViewer());
    EXPECT_FALSE(viewer->open(stream.offer(MAX_FRAME, 1), host.address(), parts()));
    // The refusal left the stream that is open alone.
    host.frame(4000, 8ms);
    EXPECT_TRUE(eventually([&] { return viewer->read().framesShown == 1; }));
    viewer->close();
    EXPECT_FALSE(viewer->open(streamFor(6).offer(MAX_FRAME, 1), host.address(), parts()));
}

TEST_F(WholeViewer, ASlowDecoderShowsFewerPicturesAndLosesNone) {
    const Stream stream = streamFor();
    const screen_sender::Lane lane = stream.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    viewer->setWindow(windowAt(1));
    ViewerParts slow;
    slow.decoder = std::make_unique<stand_ins::SlowDecoder>(30ms, 0);
    ASSERT_TRUE(viewer->open(stream.offer(MAX_FRAME, 1), host.address(), std::move(slow)));
    ASSERT_TRUE(host.waitForViewer());
    // Until the first picture is acknowledged this PC has nothing else to predict from.
    host.frame(2000, 100ms);
    ASSERT_TRUE(eventually([&] {
        host.listen(1ms);
        return host.reports().back().ackFrame == 1;
    }));
    host.playFor(3000ms, 2000, 8ms);
    EXPECT_EQ(viewer->read().framesLost, 0u);
    EXPECT_EQ(host.keyframesSent(), 1u);
    bool wasBehind = false;
    for (const auto& report : host.reports()) {
        wasBehind = wasBehind || report.behind;
        EXPECT_FALSE(report.gap);
    }
    EXPECT_TRUE(wasBehind);
}

TEST_F(WholeViewer, ADecoderThatHoldsPicturesBackShowsTheLastOneOfAStillScreen) {
    const Stream stream = streamFor();
    const screen_sender::Lane lane = stream.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    viewer->setWindow(windowAt(1));
    ViewerParts holding;
    holding.decoder = std::make_unique<stand_ins::SlowDecoder>(1ms, 2);
    ASSERT_TRUE(viewer->open(stream.offer(MAX_FRAME, 1), host.address(), std::move(holding)));
    ASSERT_TRUE(host.waitForViewer());
    for (int n = 0; n < 20; ++n) host.frame(4000, 8ms);
    host.listen(20ms);
    EXPECT_LT(host.reports().back().ackFrame, 20u);
    EXPECT_GE(host.goStill(8ms), 2);
    EXPECT_GE(host.reports().back().ackFrame, 20u);
}

// Whatever becomes of the stream meanwhile: when the call that takes the window away returns, no
// decoder has it.
TEST_F(WholeViewer, ATakenWindowIsFreeAlsoWhileAStreamIsReplacedOrCloses) {
    const Stream first = streamFor(1);
    const screen_sender::Lane lane = first.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    seen.stopTakesMs = 30;
    for (uint32_t id = 2; id < 12; ++id) {
        viewer = ScreenViewer::bind([](ANativeWindow*) {});
        ASSERT_TRUE(viewer->open(streamFor(1).offer(MAX_FRAME, 1), host.address(), parts()));
        viewer->setWindow(windowAt(1));
        ASSERT_TRUE(eventually([&] { return seen.window.load() == windowAt(1); }));
        std::atomic<bool> isBusy{false};
        std::thread interrupter([&] {
            isBusy = true;
            if (id % 2 == 0) {
                viewer->close();
            } else {
                EXPECT_TRUE(
                    viewer->open(streamFor(id).offer(MAX_FRAME, 1), host.address(), parts()));
            }
        });
        while (!isBusy.load()) std::this_thread::yield();
        std::this_thread::sleep_for(std::chrono::milliseconds(id));
        viewer->setWindow(nullptr);
        EXPECT_EQ(seen.window.load(), nullptr) << id;
        interrupter.join();
        EXPECT_EQ(seen.window.load(), nullptr) << id;
    }
}

TEST_F(WholeViewer, AWindowThatComesWhileAStreamOpensIsShownOnAtOnce) {
    const Stream first = streamFor(1);
    const screen_sender::Lane lane = first.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    for (int round = 0; round < 40; ++round) {
        viewer = ScreenViewer::bind([](ANativeWindow*) {});
        std::thread opener([&] {
            EXPECT_TRUE(viewer->open(streamFor(1).offer(MAX_FRAME, 1), host.address(), parts()));
        });
        std::this_thread::sleep_for(std::chrono::microseconds(round * 10));
        viewer->setWindow(windowAt(7));
        opener.join();
        const auto opened = std::chrono::steady_clock::now();
        ASSERT_TRUE(eventually([&] { return seen.window.load() == windowAt(7); }));
        const auto took = std::chrono::steady_clock::now() - opened;
        longest = std::max(longest, took);
        viewer->close();
    }
    // A thread that was not woken would have slept a whole second.
    EXPECT_LT(longest, 900ms);
}

TEST_F(WholeViewer, ClosesWhileOthersAreStillCallingIt) {
    const Stream first = streamFor(1);
    const screen_sender::Lane lane = first.lane();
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
    for (uint32_t id = 1; id <= 20; ++id) {
        ASSERT_TRUE(viewer->open(streamFor(id).offer(MAX_FRAME, 1), host.address(), parts()));
        std::this_thread::sleep_for(3ms);
    }
    viewer->close();
    stop = true;
    reader.join();
    turner.join();
    EXPECT_EQ(viewer->read().phase, ViewerPhase::Opening);
}

TEST_F(WholeViewer, ExposesAdditiveTelemetryAndResetsOnLegacyZeroFrames) {
    ASSERT_TRUE(viewer);
    const Stream stream = streamFor(11);
    const screen_sender::Lane lane = stream.lane();
    Host host(lane, viewer->port(), Path{}, 0);
    viewer->setWindow(windowAt(1));
    host.setVideoTelemetry(62, 115, 2000, true);
    ASSERT_TRUE(viewer->open(stream.offer(MAX_FRAME, 1), host.address(), parts()));
    ASSERT_TRUE(host.waitForViewer());
    ASSERT_TRUE(eventually([&] { return seen.window.load() == windowAt(1); }));

    for (int n = 0; n < 5; ++n) host.frame(4000, 8ms);
    ASSERT_TRUE(eventually([&] { return viewer->read().framesShown >= 5u; }));
    const ViewerReading hdrReading = viewer->read();
    EXPECT_EQ(hdrReading.captureUs, 620u);
    EXPECT_EQ(hdrReading.encodeUs, 1150u);
    EXPECT_EQ(hdrReading.hostQueueUs, 230u);
    EXPECT_TRUE(hdrReading.hdr10Active);
    EXPECT_EQ(hdrReading.lossPerMillion, 0u);

    // Switch to legacy 0/0 SDR frames and verify counters reset unconditionally.
    host.setVideoTelemetry(0, 0, 500, false);
    for (int n = 0; n < 5; ++n) host.frame(4000, 8ms);
    ASSERT_TRUE(eventually([&] { return viewer->read().framesShown >= 10u; }));
    const ViewerReading legacyReading = viewer->read();
    EXPECT_EQ(legacyReading.captureUs, 0u);
    EXPECT_EQ(legacyReading.encodeUs, 0u);
    EXPECT_EQ(legacyReading.hostQueueUs, 0u);
    EXPECT_FALSE(legacyReading.hdr10Active);
}
