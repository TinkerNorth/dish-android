// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "lane_receiver.h"

#include <gtest/gtest.h>

#include <memory>
#include <vector>

#include "screen_sender.h"

using namespace dish_screen;
using screen_sender::Bytes;
using screen_sender::pattern;
using screen_sender::ReadReport;

namespace {

constexpr uint32_t STREAM = 0x01020304;

// A receiver with the PC's end in the test's hands and the time in its pocket.
class Receiver : public ::testing::Test {
  protected:
    static void SetUpTestSuite() { ASSERT_GE(sodium_init(), 0); }

    const Bytes pairing = pattern(32, 1);
    const Bytes streamSalt = pattern(16, 2);
    const Bytes viewerSalt = pattern(16, 3);
    screen_sender::Lane lane{pairing, streamSalt, viewerSalt, STREAM, false};
    DecoderLink decoder;
    SoundLink sound;
    ViewerCounters counters;
    std::vector<Bytes> sent;
    int framesReady = 0;
    int soundsReady = 0;
    std::unique_ptr<LaneReceiver> receiver;
    uint64_t number = 0;

    void SetUp() override {
        decoder.takesKeyframe = true;
        open(1);
    }

    void open(const uint32_t reportEvery, const uint32_t maxFrameBytes = 300000) {
        StreamOffer offer;
        offer.streamId = STREAM;
        StreamKeys keys;
        fill(keys.up, 0);
        fill(keys.down, 1);
        offer.maxFrameBytes = maxFrameBytes;
        offer.reportEveryFrames = reportEvery;
        LanePort port;
        port.context = this;
        port.send = [](void* self, const uint8_t* bytes, const size_t len) {
            static_cast<Receiver*>(self)->sent.emplace_back(bytes, bytes + len);
        };
        port.frameReady = [](void* self) { ++static_cast<Receiver*>(self)->framesReady; };
        port.soundReady = [](void* self) { ++static_cast<Receiver*>(self)->soundsReady; };
        receiver = std::make_unique<LaneReceiver>(offer, keys, decoder, sound, counters, port);
        ASSERT_TRUE(receiver->isArmed());
    }

    void fill(MediaKey& key, const uint8_t direction) const {
        const Bytes bytes =
            screen_sender::Lane::deriveKey(pairing, streamSalt, viewerSalt, STREAM, direction);
        std::copy(bytes.begin(), bytes.end(), key.data());
    }

    void deliver(const Bytes& inner, const uint64_t nowUs) { deliverAs(number++, inner, nowUs); }

    void deliverAs(const uint64_t packet, const Bytes& inner, const uint64_t nowUs) {
        Bytes datagram = lane.sealDown(packet, inner);
        receiver->onDatagram(datagram.data(), datagram.size(), nowUs);
        receiver->settle(nowUs);
    }

    // One flight. The shards named in `lost` leave and never arrive.
    void frame(const uint32_t n, const uint32_t ref, const uint64_t nowUs,
               const std::vector<uint32_t>& lost = {}, const size_t bytes = 3000) {
        const screen_sender::CutFrame cut = screen_sender::cut(pattern(bytes, n), 1140);
        for (uint32_t s = 0; s < cut.dataShards; ++s) {
            const screen_sender::VideoFields f{static_cast<uint8_t>(ref == 0 ? 1 : 0), n, ref,
                                               static_cast<uint32_t>(nowUs), 700};
            const Bytes inner = video(f, cut, 0, s, cut.data[s]);
            if (std::find(lost.begin(), lost.end(), s) != lost.end()) {
                ++number;
            } else {
                deliver(inner, nowUs);
            }
        }
    }

    std::vector<Bytes> takeSent(const uint8_t kind) {
        std::vector<Bytes> out;
        for (const Bytes& datagram : sent) {
            const auto inner = lane.openUp(datagram);
            EXPECT_TRUE(inner.has_value());
            if (inner && inner->at(0) == kind) out.push_back(*inner);
        }
        sent.clear();
        return out;
    }

    std::vector<ReadReport> takeReports() {
        std::vector<ReadReport> out;
        for (const Bytes& inner : takeSent(0x82)) out.push_back(*screen_sender::readReport(inner));
        return out;
    }

    // What the decoder thread does with the next frame, at once.
    uint32_t decode(const uint64_t shownUs) {
        ReadyFrame ready;
        if (!decoder.ready.tryPop(ready)) return 0;
        decoder.givenBack.tryPush(ready.slot);
        decoder.decoded.tryPush(DecodedFrame{ready.frame, true, shownUs});
        return ready.frame;
    }

    // Lets the receiver act at each of its own deadlines until `untilUs`.
    void pass(const uint64_t untilUs) {
        while (receiver->deadlineUs() <= untilUs) receiver->settle(receiver->deadlineUs());
        receiver->settle(untilUs);
    }
};

} // namespace

TEST_F(Receiver, PingsEveryFiftyMillisecondsUntilTheFirstDatagramThenEverySecond) {
    pass(500'000);
    const std::vector<Bytes> opening = takeSent(0x81);
    ASSERT_EQ(opening.size(), 11u);
    for (uint32_t i = 0; i < opening.size(); ++i) {
        EXPECT_EQ(screen_sender::getBe(opening[i], 4, 4), i + 1);
        EXPECT_EQ(screen_sender::getBe(opening[i], 8, 8), i * 50'000u);
    }
    deliver(screen_sender::probe(0), 510'000);
    sent.clear();
    pass(3'600'000);
    EXPECT_EQ(takeSent(0x81).size(), 3u);
}

TEST_F(Receiver, SaysNothingButPingsBeforeTheStreamIsOpenAndReportsAtOnceAfter) {
    pass(400'000);
    EXPECT_TRUE(takeReports().empty());
    deliver(screen_sender::probe(0), 410'000);
    const std::vector<ReadReport> reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    EXPECT_TRUE(reports[0].needKeyframe);
    EXPECT_FALSE(reports[0].gap);
    EXPECT_EQ(reports[0].receivedPackets, 1u);
}

TEST_F(Receiver, NumbersItsDatagramsFromNoughtByOne) {
    pass(200'000);
    deliver(screen_sender::probe(3), 210'000);
    pass(900'000);
    ASSERT_GT(sent.size(), 8u);
    for (size_t i = 0; i < sent.size(); ++i) EXPECT_EQ(screen_sender::getBe(sent[i], 4, 8), i);
}

TEST_F(Receiver, AnswersEveryProbeAtOnceWithItsTokenAndTheSizeThatArrived) {
    deliver(screen_sender::probe(9, 1472, 0x0102030405060708), 10);
    const std::vector<Bytes> answers = takeSent(0x83);
    ASSERT_EQ(answers.size(), 1u);
    EXPECT_EQ(screen_sender::toHex(answers[0]), "8300000905c00102030405060708");
    for (const size_t size : {40UL, 41UL, 1200UL, 1471UL}) {
        deliver(screen_sender::probe(0, size, 7 + size), 20);
        const Bytes answer = takeSent(0x83).at(0);
        EXPECT_EQ(screen_sender::getBe(answer, 4, 2), size);
        EXPECT_EQ(screen_sender::getBe(answer, 6, 8), 7 + size);
    }
}

TEST_F(Receiver, EchoesOnlyWhatCarriesASendTimeAndSaysWhenThereIsNothingToEcho) {
    deliver(screen_sender::probe(0), 1000);
    ReadReport report = takeReports().at(0);
    EXPECT_EQ(report.holdUs, 0xFFFFu);
    EXPECT_EQ(report.echoSendTimeUs, 0u);
    deliver(screen_sender::pong(1, 0, 5, 6), 2000);
    pass(101'500);
    EXPECT_EQ(takeReports().back().holdUs, 0xFFFFu);
    deliver(screen_sender::idle(0, 0, 777), 150'000);
    deliver(screen_sender::pong(2, 0, 5, 6), 151'000);
    deliver(screen_sender::probe(1), 152'000);
    pass(201'500);
    report = takeReports().back();
    EXPECT_EQ(report.echoSendTimeUs, 777u);
    EXPECT_EQ(report.holdUs, 51'000u);
}

TEST_F(Receiver, SaysAtOnceWhenItTurnsBehindAndWhenItStops) {
    frame(1, 0, 1000);
    EXPECT_EQ(decode(1500), 1u);
    takeReports();
    decoder.behind = true;
    receiver->settle(2000);
    std::vector<ReadReport> reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    EXPECT_TRUE(reports[0].behind);
    EXPECT_TRUE(counters.behind.load());
    receiver->settle(3000);
    EXPECT_TRUE(takeReports().empty());
    pass(103'000);
    reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    EXPECT_TRUE(reports[0].behind);
    decoder.behind = false;
    receiver->settle(104'000);
    reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    EXPECT_FALSE(reports[0].behind);
    EXPECT_FALSE(counters.behind.load());
}

TEST_F(Receiver, WhileItIsBehindItReportsEachPictureThatLeft) {
    open(4);
    for (uint32_t n = 1; n <= 4; ++n) frame(n, n - 1, n * 1000);
    decoder.behind = true;
    receiver->settle(5000);
    takeReports();
    for (uint32_t n = 1; n <= 3; ++n) {
        EXPECT_EQ(decode(5000 + n * 1000), n);
        receiver->settle(5000 + n * 1000);
        const std::vector<ReadReport> reports = takeReports();
        ASSERT_EQ(reports.size(), 1u);
        EXPECT_EQ(reports[0].ackFrame, n);
        EXPECT_TRUE(reports[0].behind);
    }
    decoder.behind = false;
    EXPECT_EQ(decode(9000), 4u);
    receiver->settle(9000);
    const std::vector<ReadReport> reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    EXPECT_EQ(reports[0].ackFrame, 4u);
    EXPECT_FALSE(reports[0].behind);
}

// A window or a decoder that is not there makes every frame useless, so none of them is missed.
TEST_F(Receiver, AWhollyLostFrameIsNoGapWhileNothingCouldShowIt) {
    frame(1, 0, 1000);
    EXPECT_EQ(decode(1500), 1u);
    frame(3, 2, 2000);
    receiver->settle(3500);
    EXPECT_TRUE(takeReports().back().gap);
    decoder.takesKeyframe = false;
    decoder.life.fetch_add(1);
    receiver->settle(4000);
    frame(5, 4, 5000);
    // Not even one that would start the chain again.
    frame(6, 0, 6000, {1});
    frame(7, 6, 7000);
    pass(300'000);
    std::vector<ReadReport> reports = takeReports();
    ASSERT_GE(reports.size(), 3u);
    for (const ReadReport& r : reports) {
        EXPECT_FALSE(r.gap);
        EXPECT_FALSE(r.needKeyframe);
    }
    // With a decoder again the keyframe that began to come is worth finishing.
    decoder.takesKeyframe = true;
    receiver->settle(301'000);
    reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    EXPECT_TRUE(reports[0].needKeyframe);
    EXPECT_EQ(reports[0].gapFrame, 6u);
}

TEST_F(Receiver, SaysHowManyPicturesWereShownInTheLastSecond) {
    for (uint32_t n = 1; n <= 30; ++n) {
        frame(n, n - 1, n * 33'000);
        decode(n * 33'000 + 100);
        receiver->settle(n * 33'000 + 200);
    }
    pass(1'000'000);
    EXPECT_GE(counters.shownPerSecond.load(), 27u);
    EXPECT_LE(counters.shownPerSecond.load(), 30u);
    pass(2'100'000);
    EXPECT_EQ(counters.shownPerSecond.load(), 0u);
}

TEST_F(Receiver, TakesNoDatagramTwiceAndNoneThatWasTouched) {
    const Bytes good = lane.sealDown(5, screen_sender::end(1));
    Bytes touched = good;
    touched.back() ^= 1;
    receiver->onDatagram(touched.data(), touched.size(), 10);
    EXPECT_FALSE(counters.ended.load());
    EXPECT_EQ(counters.heardUs.load(), UNKNOWN_US);
    const Bytes probe = screen_sender::probe(1);
    deliverAs(5, probe, 20);
    deliverAs(5, probe, 30);
    deliverAs(4, probe, 40);
    EXPECT_EQ(takeSent(0x83).size(), 2u);
}

TEST_F(Receiver, HandsAFrameOnAtOnceAndReportsIt) {
    frame(1, 0, 5000);
    EXPECT_EQ(framesReady, 1);
    std::vector<ReadReport> reports = takeReports();
    ASSERT_EQ(reports.size(), 2u);
    EXPECT_TRUE(reports[0].needKeyframe);
    EXPECT_FALSE(reports[1].needKeyframe);
    EXPECT_EQ(reports[1].highestFrame, 1u);
    EXPECT_EQ(reports[1].ackFrame, 0u);
    ASSERT_EQ(reports[1].timing.size(), 1u);
    EXPECT_EQ(reports[1].timing[0].packets, 3u);

    EXPECT_EQ(decode(5900), 1u);
    frame(2, 1, 21000);
    EXPECT_EQ(decode(21400), 2u);
    frame(3, 2, 37000);
    reports = takeReports();
    ASSERT_EQ(reports.size(), 2u);
    EXPECT_EQ(reports[0].ackFrame, 1u);
    EXPECT_EQ(reports[0].ackMask, 0u);
    EXPECT_EQ(reports[0].pipelineUs, 900u);
    EXPECT_EQ(reports[1].ackFrame, 2u);
    EXPECT_EQ(reports[1].ackMask, 1u);
    EXPECT_EQ(reports[1].pipelineUs, 400u);
    EXPECT_EQ(reports[1].timing.at(0).frame, 3u);
    EXPECT_EQ(counters.framesShown.load(), 2u);
}

TEST_F(Receiver, ReportsEveryFourthFrameWhenAsked) {
    open(4);
    frame(1, 0, 1000);
    takeReports();
    for (uint32_t n = 2; n <= 9; ++n) frame(n, n - 1, n * 1000);
    EXPECT_EQ(takeReports().size(), 2u);
}

TEST_F(Receiver, ReportsAtLeastEveryHundredMilliseconds) {
    frame(1, 0, 1000);
    takeReports();
    pass(1'001'500);
    EXPECT_EQ(takeReports().size(), 10u);
}

TEST_F(Receiver, ReportsAGapOnceAFrameIsLateAndUntilItIsFilled) {
    frame(1, 0, 1000);
    frame(2, 1, 17000, {1});
    frame(3, 2, 33000, {2});
    takeReports();
    EXPECT_EQ(receiver->deadlineUs(), 34000u);
    receiver->settle(34000);
    std::vector<ReadReport> reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    ASSERT_TRUE(reports[0].gap);
    EXPECT_EQ(reports[0].gapFrame, 2u);
    EXPECT_EQ(reports[0].needed, Bytes{1});
    EXPECT_EQ(reports[0].maxLossRun, 1u);

    pass(140000);
    reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    EXPECT_EQ(reports[0].gapFrame, 2u);

    const screen_sender::CutFrame cut = screen_sender::cut(pattern(3000, 2), 1140);
    const screen_sender::VideoFields repair{2, 2, 1, 140500, 0};
    deliver(video(repair, cut, 0, cut.dataShards, cut.parity(0)), 141000);
    EXPECT_EQ(decode(141100), 1u);
    EXPECT_EQ(decode(141200), 2u);
    EXPECT_EQ(counters.framesRepaired.load(), 1u);
    reports = takeReports();
    ASSERT_FALSE(reports.empty());
    EXPECT_FALSE(reports.back().gap);
    EXPECT_EQ(reports.back().echoSendTimeUs, 140500u);
}

// The last frame before a still picture: nothing newer ever comes, only the IDLE that names it.
TEST_F(Receiver, ReportsTheLostTailOfTheLastFrameOnceAnIdleNamesIt) {
    frame(1, 0, 1000);
    frame(2, 1, 17000, {2});
    pass(33000);
    for (const ReadReport& r : takeReports()) EXPECT_FALSE(r.gap);
    deliver(screen_sender::idle(0, 2, 34000), 34000);
    EXPECT_TRUE(takeReports().empty());
    receiver->settle(34999);
    EXPECT_TRUE(takeReports().empty());
    EXPECT_EQ(receiver->deadlineUs(), 35000u);
    receiver->settle(35000);
    const std::vector<ReadReport> reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    ASSERT_TRUE(reports[0].gap);
    EXPECT_EQ(reports[0].gapFrame, 2u);
    EXPECT_EQ(reports[0].needed, Bytes{1});
}

// One data shard travels with two parity shards, and either rebuilds it.
TEST_F(Receiver, RebuildsAFrameOfOneShardFromEitherOfItsParityShards) {
    for (uint32_t row = 0; row < 2; ++row) {
        const uint32_t n = row + 1;
        const screen_sender::CutFrame cut = screen_sender::cut(pattern(700, n), 1140);
        ASSERT_EQ(cut.dataShards, 1u);
        deliver(video({1, n, 0, 0, 0}, cut, 2, 1 + row, cut.parity(row)), 1000 + row);
        EXPECT_EQ(decode(2000), n);
    }
}

TEST_F(Receiver, WithoutAWindowItAsksForNoKeyframeAndAsksAtOnceWhenThereIsOne) {
    frame(1, 0, 1000);
    EXPECT_EQ(decode(1500), 1u);
    takeReports();
    // The window goes, and the decoder's pictures with it.
    decoder.takesKeyframe = false;
    decoder.life.fetch_add(1);
    receiver->settle(2000);
    frame(2, 1, 3000);
    pass(600'000);
    std::vector<ReadReport> reports = takeReports();
    EXPECT_GE(reports.size(), 5u);
    for (const ReadReport& r : reports) EXPECT_FALSE(r.needKeyframe);

    decoder.takesKeyframe = true;
    receiver->settle(601'000);
    reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    EXPECT_TRUE(reports[0].needKeyframe);
    receiver->settle(602'000);
    EXPECT_TRUE(takeReports().empty());
}

TEST_F(Receiver, AStreamThatOpensWithNoWindowAsksForNothingUntilThereIsOne) {
    decoder.takesKeyframe = false;
    deliver(screen_sender::probe(0), 1000);
    std::vector<ReadReport> reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    EXPECT_FALSE(reports[0].needKeyframe);
    decoder.takesKeyframe = true;
    receiver->settle(2000);
    reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    EXPECT_TRUE(reports[0].needKeyframe);
}

TEST_F(Receiver, AsksForAKeyframeAtOnceWhenTheDecoderStartsOver) {
    frame(1, 0, 1000);
    EXPECT_EQ(decode(1500), 1u);
    frame(2, 1, 2000);
    takeReports();
    decoder.life.fetch_add(1);
    receiver->settle(2500);
    std::vector<ReadReport> reports = takeReports();
    ASSERT_EQ(reports.size(), 1u);
    EXPECT_TRUE(reports[0].needKeyframe);
    pass(300000);
    for (const ReadReport& r : takeReports()) EXPECT_TRUE(r.needKeyframe);
    frame(3, 0, 310000);
    reports = takeReports();
    EXPECT_FALSE(reports.back().needKeyframe);
}

TEST_F(Receiver, MeasuresTheTripAndHowOldAPictureIsWhenItShows) {
    // The PC's clock is 60 seconds ahead.
    deliver(screen_sender::pong(1, 1000, 60'001'500, 60'001'600), 2100);
    EXPECT_EQ(counters.roundTripUs.load(), 1000u);
    const screen_sender::CutFrame cut = screen_sender::cut(pattern(500, 1), 1140);
    // Captured at 60.0100 s on the PC's clock, sent 3 ms later.
    deliver(video({1, 1, 0, 60'013'000, 3000}, cut, 0, 0, cut.data[0]), 13'500);
    EXPECT_EQ(decode(16'000), 1u);
    receiver->settle(16'100);
    EXPECT_EQ(counters.latencyUs.load(), 6000u);
}

TEST_F(Receiver, SaysWhenThePcHidesItsScreenAndWhenItIsBack) {
    deliver(screen_sender::idle(1, 0, 5), 10);
    EXPECT_TRUE(counters.cannotCapture.load());
    deliver(screen_sender::idle(0, 0, 5), 20);
    EXPECT_FALSE(counters.cannotCapture.load());
}

TEST_F(Receiver, EndsWithItsReasonAndFallsSilent) {
    deliver(screen_sender::probe(0), 10);
    deliver(screen_sender::end(5), 20);
    EXPECT_TRUE(counters.ended.load());
    EXPECT_EQ(counters.endReason.load(), 5u);
    sent.clear();
    EXPECT_EQ(receiver->deadlineUs(), UINT64_MAX);
    receiver->settle(9'000'000);
    EXPECT_TRUE(sent.empty());
}

TEST_F(Receiver, PassesSoundOnWithItsCopy) {
    deliver(screen_sender::audio(41, 7, 8, pattern(96, 1), pattern(90, 3)), 10);
    EXPECT_EQ(soundsReady, 1);
    SoundPacket packet;
    ASSERT_TRUE(sound.packets.tryPop(packet));
    EXPECT_EQ(packet.seq, 41u);
    ASSERT_EQ(packet.primaryBytes, 96);
    ASSERT_EQ(packet.previousBytes, 90);
    EXPECT_EQ(Bytes(packet.bytes.begin(), packet.bytes.begin() + 96), pattern(96, 1));
    EXPECT_EQ(Bytes(packet.bytes.begin() + 96, packet.bytes.begin() + 186), pattern(90, 3));
}

TEST_F(Receiver, PlaysThePrimaryWhateverFollowsIt) {
    Bytes unflagged = screen_sender::audio(1, 7, 8, pattern(96, 1), pattern(90, 3));
    unflagged[1] = 0;
    Bytes flaggedAlone = screen_sender::audio(2, 7, 8, pattern(96, 1));
    flaggedAlone[1] = 1;
    Bytes unknownFlags = screen_sender::audio(3, 7, 8, pattern(96, 1));
    unknownFlags[1] = 0xFE;
    uint32_t seq = 0;
    for (const Bytes& inner : {unflagged, flaggedAlone, unknownFlags}) {
        deliver(inner, 10);
        SoundPacket packet;
        ASSERT_TRUE(sound.packets.tryPop(packet));
        EXPECT_EQ(packet.seq, ++seq);
        EXPECT_EQ(packet.primaryBytes, 96);
        EXPECT_EQ(packet.previousBytes, 0);
        EXPECT_EQ(Bytes(packet.bytes.begin(), packet.bytes.begin() + 96), pattern(96, 1));
    }
}

TEST_F(Receiver, TakesVideoWithFlagsItDoesNotKnow) {
    const screen_sender::CutFrame cut = screen_sender::cut(pattern(500, 1), 1140);
    deliver(video({0xFD, 1, 0, 0, 0}, cut, 0, 0, cut.data[0]), 1000);
    EXPECT_EQ(decode(1100), 1u);
}

TEST_F(Receiver, AnIdleKeepsAStreamOfSoundAliveAndSaysNothingOfFrames) {
    open(1, 0);
    for (uint64_t at = 100'000; at <= 2'000'000; at += 100'000) {
        deliver(screen_sender::idle(0, 0, static_cast<uint32_t>(at)), at);
        EXPECT_EQ(counters.heardUs.load(), at);
    }
    // Not even one that names a frame.
    deliver(screen_sender::idle(0, 9, 1), 2'010'000);
    pass(2'200'000);
    for (const ReadReport& r : takeReports()) {
        EXPECT_EQ(r.highestFrame, 0u);
        EXPECT_FALSE(r.gap);
        EXPECT_FALSE(r.needKeyframe);
    }
}

TEST_F(Receiver, ASoundOnlyStreamAsksForNoPicture) {
    open(1, 0);
    deliver(screen_sender::audio(1, 77, 0, pattern(50, 1)), 1000);
    pass(1'001'000);
    const std::vector<ReadReport> reports = takeReports();
    ASSERT_GE(reports.size(), 10u);
    for (const ReadReport& r : reports) {
        EXPECT_FALSE(r.needKeyframe);
        EXPECT_FALSE(r.gap);
        EXPECT_EQ(r.highestFrame, 0u);
        EXPECT_TRUE(r.timing.empty());
        EXPECT_EQ(r.echoSendTimeUs, 77u);
    }
}

TEST_F(Receiver, ForgetsALossRunAfterASecond) {
    frame(1, 0, 1000);
    number += 7;
    frame(2, 1, 17000);
    EXPECT_EQ(takeReports().back().maxLossRun, 7u);
    pass(900'000);
    deliver(screen_sender::idle(0, 2, 1), 901'000);
    pass(960'000);
    EXPECT_EQ(takeReports().back().maxLossRun, 7u);
    pass(1'300'000);
    EXPECT_EQ(takeReports().back().maxLossRun, 0u);
}

TEST_F(Receiver, IgnoresAKindItDoesNotKnow) {
    deliver(Bytes{0x55, 1, 2, 3}, 10);
    EXPECT_EQ(takeReports().at(0).receivedPackets, 1u);
}

TEST_F(Receiver, CountsTheBitsOfTheLastSecond) {
    for (uint32_t n = 1; n <= 60; ++n) frame(n, n - 1, n * 16'667);
    pass(1'100'000);
    // 60 frames of three datagrams: 3,000 bytes of picture and 60 around each shard.
    const uint64_t bits = counters.bitsPerSecond.load();
    EXPECT_NEAR(static_cast<double>(bits), 60.0 * (3000 + 3 * 60) * 8, 60.0 * 3180 * 8 * 0.12);
}
