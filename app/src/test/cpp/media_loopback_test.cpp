// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// The receive thread on a real socket, fed by a PC written from the contract through a path that
// loses and reorders: every rule the contract gives a viewer, observed from outside.

#include <gtest/gtest.h>
#include <sodium.h>

#include <chrono>
#include <set>

#include "screen_host.h"
#include "screen_viewer_rig.h"

using namespace dish_screen;
using namespace std::chrono_literals;
using screen_host::Host;
using screen_host::Path;
using screen_rig::eventually;
using screen_rig::Stream;
using screen_rig::Viewer;

namespace {

constexpr uint32_t MAX_FRAME = 400000;
constexpr auto INTERVAL = 8ms;

class Loopback : public ::testing::Test {
  protected:
    static void SetUpTestSuite() { ASSERT_GE(sodium_init(), 0); }

    Stream stream;
    screen_sender::Lane lane = stream.lane();
    Viewer viewer;

    // Rules 1, 2 and 4, on what the decoder was handed: whole frames, each a keyframe or one that
    // needs a frame handed over before it since the last keyframe, and never an older one.
    void expectTheRulesHeld(const Host& host) {
        std::set<uint32_t> held;
        uint32_t before = 0;
        uint32_t life = 0;
        for (size_t i = 0; i < viewer.takenCount(); ++i) {
            const screen_rig::Taken& t = viewer.taken(i);
            const auto sent = host.sent(t.frame);
            ASSERT_TRUE(sent.has_value());
            const screen_sender::Bytes whole = screen_sender::pattern(sent->bytes, t.frame);
            EXPECT_EQ(t.sum, screen_rig::sumOf(whole.data(), whole.size())) << t.frame;
            EXPECT_GT(t.frame, before);
            before = t.frame;
            if (t.keyframe || t.life != life) held.clear();
            life = t.life;
            EXPECT_EQ(t.keyframe, sent->refFrame == 0);
            if (!t.keyframe) { EXPECT_EQ(held.count(sent->refFrame), 1u) << t.frame; }
            held.insert(t.frame);
        }
    }
};

size_t sizeOf(const uint32_t n) { return n % 50 == 1 ? 250000 : 2000 + (n * 977) % 38000; }

} // namespace

TEST_F(Loopback, ACleanPathShowsEveryFrame) {
    Host host(lane, viewer.port(), Path{}, 2);
    ASSERT_TRUE(viewer.open(stream, MAX_FRAME, 1, host.address()));
    ASSERT_TRUE(host.waitForViewer());
    for (uint32_t n = 1; n <= 100; ++n) host.frame(sizeOf(n), INTERVAL);
    ASSERT_TRUE(eventually([&] { return viewer.takenCount() == 100; }));
    expectTheRulesHeld(host);
    host.idleFor(250ms);
    EXPECT_EQ(viewer.counters.framesLost.load(), 0u);
    EXPECT_EQ(viewer.counters.framesShown.load(), 100u);
    EXPECT_NE(viewer.counters.roundTripUs.load(), UNKNOWN_US);
    EXPECT_NE(viewer.counters.latencyUs.load(), UNKNOWN_US);
    EXPECT_EQ(host.reports().back().ackFrame, 100u);
    EXPECT_EQ(host.reports().back().ackMask, 0xFFFFFFFFU);
    EXPECT_FALSE(host.reports().back().gap);
    EXPECT_GT(host.probesAnswered, 0);
    for (size_t i = 0; i < host.numbers.size(); ++i) ASSERT_EQ(host.numbers[i], i);
}

TEST_F(Loopback, ALossyReorderingPathKeepsEveryRuleAndNearlyEveryFrame) {
    Host host(lane, viewer.port(), Path{0.05, 0.05}, 2);
    ASSERT_TRUE(viewer.open(stream, MAX_FRAME, 4, host.address()));
    ASSERT_TRUE(host.waitForViewer());
    for (uint32_t n = 1; n <= 400; ++n) host.frame(sizeOf(n), INTERVAL);
    host.idleFor(300ms);
    expectTheRulesHeld(host);
    EXPECT_GT(host.datagramsLost(), 100u);
    EXPECT_GT(host.repairsSent(), 0u);
    EXPECT_GT(viewer.counters.framesRepaired.load(), 20u);
    EXPECT_GT(viewer.takenCount(), 360u);
    EXPECT_EQ(viewer.counters.framesLost.load() + viewer.takenCount(),
              viewer.taken(viewer.takenCount() - 1).frame);
    const screen_sender::ReadReport& last = host.reports().back();
    EXPECT_GT(last.receivedPackets, 0u);
    EXPECT_LT(last.receivedPackets, last.highestPacket + 1);
    bool sawAGap = false;
    for (const screen_sender::ReadReport& r : host.reports()) sawAGap = sawAGap || r.gap;
    EXPECT_TRUE(sawAGap);
}

TEST_F(Loopback, AnIdleBringsBackATailThatWasLost) {
    Host host(lane, viewer.port(), Path{}, 0);
    ASSERT_TRUE(viewer.open(stream, MAX_FRAME, 1, host.address()));
    ASSERT_TRUE(host.waitForViewer());
    for (uint32_t n = 1; n <= 5; ++n) host.frame(4000, INTERVAL);
    host.loseTheNextFrame(9000);
    host.idleFor(200ms);
    EXPECT_TRUE(eventually([&] { return viewer.takenCount() == 6; }));
    expectTheRulesHeld(host);
    EXPECT_EQ(host.repairsSent(), 1u);
}

TEST_F(Loopback, ADecoderThatStartsOverGetsAKeyframeAndTheStreamGoesOn) {
    Host host(lane, viewer.port(), Path{}, 2);
    ASSERT_TRUE(viewer.open(stream, MAX_FRAME, 1, host.address()));
    ASSERT_TRUE(host.waitForViewer());
    for (uint32_t n = 1; n <= 20; ++n) host.frame(4000, INTERVAL);
    viewer.breakTheDecoder();
    for (uint32_t n = 21; n <= 60; ++n) host.frame(4000, INTERVAL);
    ASSERT_TRUE(eventually([&] {
        const size_t count = viewer.takenCount();
        return count != 0 && viewer.taken(count - 1).frame == 60;
    }));
    expectTheRulesHeld(host);
    EXPECT_GE(viewer.takenCount(), 55u);
    EXPECT_EQ(viewer.taken(viewer.takenCount() - 1).life, 1u);
}

TEST_F(Loopback, WhileADecoderPausesNoKeyframeIsSentForNothing) {
    Host host(lane, viewer.port(), Path{0.02, 0}, 2);
    ASSERT_TRUE(viewer.open(stream, MAX_FRAME, 1, host.address()));
    ASSERT_TRUE(host.waitForViewer());
    for (uint32_t n = 1; n <= 20; ++n) host.frame(4000, INTERVAL);
    viewer.breakTheDecoder(true);
    host.frame(4000, INTERVAL);
    ASSERT_TRUE(eventually([&] { return viewer.link.life.load() == 1; }));
    host.idleFor(20ms);
    const uint32_t keyframes = host.keyframesSent();
    const uint32_t repairs = host.repairsSent();
    const size_t reports = host.reports().size();
    for (uint32_t n = 1; n <= 60; ++n) host.frame(4000, INTERVAL);
    EXPECT_EQ(host.keyframesSent(), keyframes);
    EXPECT_EQ(host.repairsSent(), repairs);
    for (size_t i = reports; i < host.reports().size(); ++i) {
        EXPECT_FALSE(host.reports()[i].needKeyframe);
        EXPECT_FALSE(host.reports()[i].gap);
    }
    viewer.repairTheDecoder();
    for (uint32_t n = 1; n <= 40; ++n) host.frame(4000, INTERVAL);
    EXPECT_GT(host.keyframesSent(), keyframes);
    ASSERT_TRUE(eventually([&] {
        const size_t count = viewer.takenCount();
        return count != 0 && viewer.taken(count - 1).frame == host.newest();
    }));
    expectTheRulesHeld(host);
}

TEST_F(Loopback, TheEndIsHeardWithItsReason) {
    Host host(lane, viewer.port(), Path{}, 0);
    ASSERT_TRUE(viewer.open(stream, MAX_FRAME, 1, host.address()));
    ASSERT_TRUE(host.waitForViewer());
    host.end(12);
    EXPECT_TRUE(eventually([&] { return viewer.counters.ended.load(); }));
    EXPECT_EQ(viewer.counters.endReason.load(), 12u);
}

TEST_F(Loopback, TheSocketServesTheStreamThatReplacesAnother) {
    Host first(lane, viewer.port(), Path{}, 0);
    ASSERT_TRUE(viewer.open(stream, MAX_FRAME, 1, first.address()));
    ASSERT_TRUE(first.waitForViewer());
    first.frame(4000, INTERVAL);
    const uint16_t port = viewer.port();
    viewer.stop();

    Stream next;
    next.id = 77;
    const screen_sender::Lane nextLane = next.lane();
    Host second(nextLane, port, Path{}, 0);
    Viewer replacement;
    MediaReceiver::Wakes wakes;
    wakes.frameReady = [](void*) {};
    wakes.soundReady = [](void*) {};
    MediaReceiver receiver(viewer.socket(), second.address(), next.offer(MAX_FRAME, 1), next.keys(),
                           replacement.clock, replacement.link, replacement.sound,
                           replacement.counters, wakes);
    // What the first stream still had on its way is not the second's.
    first.frame(4000, 1ms);
    ASSERT_TRUE(receiver.start());
    ASSERT_TRUE(second.waitForViewer());
    second.frame(4000, INTERVAL);
    ReadyFrame ready;
    ASSERT_TRUE(eventually([&] { return replacement.link.ready.tryPop(ready); }));
    EXPECT_EQ(ready.frame, 1u);
    EXPECT_EQ(second.numbers.front(), 0u);
    receiver.stop();
}

TEST_F(Loopback, StopsAtOnceWithoutADatagramEverComing) {
    Host host(lane, viewer.port(), Path{}, 0);
    ASSERT_TRUE(viewer.open(stream, MAX_FRAME, 1, host.address()));
    const auto before = std::chrono::steady_clock::now();
    viewer.stop();
    EXPECT_LT(std::chrono::steady_clock::now() - before, 1s);
}

TEST(MediaSocket, IsMarkedForVideoAndNeverFragments) {
    const int sock = openMediaSocket();
    ASSERT_GE(sock, 0);
    int value = 0;
    socklen_t len = sizeof(value);
    ASSERT_EQ(getsockopt(sock, IPPROTO_IP, IP_TOS, &value, &len), 0);
    EXPECT_EQ(value, 0x88);
    len = sizeof(value);
    ASSERT_EQ(getsockopt(sock, IPPROTO_IP, IP_MTU_DISCOVER, &value, &len), 0);
    EXPECT_EQ(value, IP_PMTUDISC_DO);
    EXPECT_NE(mediaSocketPort(sock), 0);
    close(sock);
}
