// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// A viewer whose decoder is slower than the stream, and the PC that hears of it, both by the
// contract's rules. Everything runs on a clock the test moves, so minutes pass at once and nothing
// depends on the machine.

#include <gtest/gtest.h>
#include <sodium.h>

#include <algorithm>
#include <deque>
#include <memory>
#include <string>
#include <vector>

#include "decoder_load.h"
#include "lane_receiver.h"
#include "screen_pace.h"
#include "screen_sender.h"

using namespace dish_screen;
using screen_pace::SECOND;
using screen_sender::Bytes;

namespace {

constexpr uint64_t MS = 1000;
constexpr uint64_t STEP_US = 250;
constexpr uint64_t ONE_WAY_US = 2 * MS;

struct Decoder {
    uint64_t decodeUs = 5 * MS;
    // It returns a picture only when this many later frames are in.
    uint32_t holdsBack = 0;
    // What it needs besides for its first picture.
    uint64_t startUs = 0;
    size_t inputs = 8;
};

struct Shown {
    uint32_t frame;
    uint64_t atUs;
    uint64_t ageUs;
};

class Behind : public ::testing::Test {
  protected:
    static void SetUpTestSuite() { ASSERT_GE(sodium_init(), 0); }

    Decoder decoder;
    uint64_t now = 0;
    // The picture changes until then; the PC goes still after.
    uint64_t changesUntil = UINT64_MAX;
    std::vector<Shown> shown;
    std::vector<screen_sender::ReadReport> reports;
    std::vector<uint64_t> orderedAt;
    ViewerCounters counters;
    size_t mostWaiting = 0;

    void open(const uint64_t intervalUs) {
        pace = std::make_unique<screen_pace::Pace>(intervalUs);
        StreamOffer offer;
        offer.streamId = 5;
        offer.maxFrameBytes = 20000;
        offer.reportEveryFrames = 4;
        offer.fps = static_cast<uint32_t>(SECOND / intervalUs);
        StreamKeys keys;
        fill(keys.up, 0);
        fill(keys.down, 1);
        LanePort port;
        port.context = this;
        port.send = [](void* self, const uint8_t* bytes, const size_t len) {
            auto* const to = static_cast<Behind*>(self);
            to->toPc.push_back({to->now + ONE_WAY_US, Bytes(bytes, bytes + len)});
        };
        port.frameReady = [](void*) {};
        port.soundReady = [](void*) {};
        link.takesKeyframe = true;
        receiver = std::make_unique<LaneReceiver>(offer, keys, link, sound, counters, port);
    }

    void run(const uint64_t forUs) {
        for (const uint64_t end = now + forUs; now < end; now += STEP_US) {
            pcTurn();
            while (!toViewer.empty() && toViewer.front().atUs <= now) {
                receiver->onDatagram(toViewer.front().bytes.data(), toViewer.front().bytes.size(),
                                     now);
                toViewer.pop_front();
            }
            receiver->settle(now);
            decoderTurn();
            pictureTurn();
            receiver->settle(now);
        }
    }

    uint32_t newestFrame() const { return frames; }
    uint64_t oldestAgeSince(const uint64_t sinceUs) const {
        uint64_t oldest = 0;
        for (const Shown& s : shown) {
            if (s.atUs >= sinceUs) oldest = std::max(oldest, s.ageUs);
        }
        return oldest;
    }
    size_t shownSince(const uint64_t sinceUs) const {
        return static_cast<size_t>(std::count_if(
            shown.begin(), shown.end(), [&](const Shown& s) { return s.atUs >= sinceUs; }));
    }
    // Nothing was lost, refused or started again on the way.
    void expectTheChainNeverBroke() const {
        EXPECT_EQ(keyframes, 1);
        EXPECT_EQ(counters.framesLost.load(), 0u);
        for (const auto& r : reports) EXPECT_FALSE(r.gap);
        for (size_t i = 1; i < shown.size(); ++i) { EXPECT_GT(shown[i].frame, shown[i - 1].frame); }
    }

    std::unique_ptr<screen_pace::Pace> pace;

    int keyframes = 0;

  private:
    struct Datagram {
        uint64_t atUs;
        Bytes bytes;
    };
    struct Decoding {
        uint32_t frame;
        uint64_t readyAtUs;
    };

    void fill(MediaKey& key, const uint8_t direction) const {
        const Bytes bytes =
            screen_sender::Lane::deriveKey(pairing, streamSalt, viewerSalt, 5, direction);
        std::copy(bytes.begin(), bytes.end(), key.data());
    }

    void say(const Bytes& inner) {
        toViewer.push_back({now + ONE_WAY_US, lane.sealDown(number++, inner)});
    }

    void pcTurn() {
        while (!toPc.empty() && toPc.front().atUs <= now) {
            const auto inner = lane.openUp(toPc.front().bytes);
            toPc.pop_front();
            ASSERT_TRUE(inner.has_value());
            if (inner->at(0) != 0x82) continue;
            reports.push_back(*screen_sender::readReport(*inner));
            pace->onReport(reports.back(), now);
        }
        const bool changes = now < changesUntil;
        const bool isWanted =
            changes || screen_pace::Pace::repeatsAStillPicture(lastChange, pace->acked(), repeats);
        if (isWanted && pace->mayOrder(now)) {
            order(changes);
        } else if (now - lastSaid >= 100 * MS) {
            say(screen_sender::idle(0, frames, static_cast<uint32_t>(now)));
            lastSaid = now;
        }
    }

    void order(const bool changes) {
        // This PC cannot repair a frame: a gap costs a keyframe, as a repair that failed does.
        const bool isAsked = frames != 0 && (reports.back().needKeyframe || reports.back().gap) &&
                             reports.back().highestFrame >= keyframeAt;
        const bool isKey = frames == 0 || isAsked;
        const bool startsADecoder = frames == 0 || (isAsked && reports.back().needKeyframe);
        const uint32_t n = ++frames;
        if (isKey) {
            ++keyframes;
            keyframeAt = n;
        }
        if (changes) lastChange = n;
        repeats = changes ? 0 : repeats + 1;
        const screen_sender::CutFrame cut =
            screen_sender::cut(screen_sender::pattern(600, n), 1140);
        say(video({static_cast<uint8_t>(isKey ? 1 : 0), n, isKey ? 0 : n - 1,
                   static_cast<uint32_t>(now), 0},
                  cut, 0, 0, cut.data[0]));
        capturedAt.push_back(now);
        orderedAt.push_back(now);
        pace->onOrder(n, startsADecoder, now);
        lastSaid = now;
    }

    // One picture at a time, in order.
    void decoderTurn() {
        while (!decoding.empty() && decoding.front().readyAtUs <= now) {
            const uint32_t given = decoding.back().frame;
            if (given - decoding.front().frame < decoder.holdsBack) break;
            pictures.push_back(decoding.front().frame);
            decoding.pop_front();
        }
    }

    // What the picture thread does, turn by turn.
    void pictureTurn() {
        if (!pictures.empty()) {
            for (const uint32_t n : pictures) load.left(n);
            load.judge(link.ready.depth(), now);
            link.decode10us = load.decode10us(now);
            link.behind = load.isBehind();
            for (const uint32_t n : pictures) {
                const bool isLast = n == pictures.back();
                link.decoded.tryPush(DecodedFrame{n, isLast, now});
                if (isLast) shown.push_back({n, now, now - capturedAt[n - 1]});
            }
            pictures.clear();
        }
        ReadyFrame ready;
        while (decoding.size() < decoder.inputs && link.ready.tryPop(ready)) {
            const uint64_t from = std::max(now, busyUntil);
            busyUntil = from + decoder.decodeUs + (ready.frame == 1 ? decoder.startUs : 0);
            decoding.push_back({ready.frame, busyUntil});
            load.given(ready.frame, now);
            link.givenBack.tryPush(ready.slot);
        }
        load.judge(link.ready.depth(), now);
        link.decode10us = load.decode10us(now);
        link.behind = load.isBehind();
        ASSERT_FALSE(load.hasStopped(now)) << now;
        if (!shown.empty()) {
            mostWaiting = std::max(mostWaiting, decoding.size() + link.ready.depth());
        }
    }

    const Bytes pairing = screen_sender::pattern(32, 1);
    const Bytes streamSalt = screen_sender::pattern(16, 2);
    const Bytes viewerSalt = screen_sender::pattern(16, 3);
    const screen_sender::Lane lane{pairing, streamSalt, viewerSalt, 5, false};

    DecoderLink link;
    SoundLink sound;
    std::unique_ptr<LaneReceiver> receiver;
    DecoderLoad load;

    std::deque<Datagram> toPc;
    std::deque<Datagram> toViewer;
    uint64_t number = 0;
    uint32_t frames = 0;
    uint32_t lastChange = 0;
    uint32_t keyframeAt = 0;
    int repeats = 0;
    uint64_t lastSaid = 0;
    std::vector<uint64_t> capturedAt;

    std::deque<Decoding> decoding;
    std::vector<uint32_t> pictures;
    uint64_t busyUntil = 0;
};

} // namespace

TEST_F(Behind, ADecoderThatKeepsUpNeverSaysSo) {
    open(SECOND / 60);
    run(20 * SECOND);
    for (const auto& r : reports) EXPECT_FALSE(r.behind);
    EXPECT_GE(shown.size(), 1190u);
    EXPECT_EQ(pace->apartUs(), SECOND / 60);
    expectTheChainNeverBroke();
}

class SlowDecoder : public Behind, public ::testing::WithParamInterface<uint64_t> {};

TEST_P(SlowDecoder, ShowsPicturesAFewDecodesOldAndNeverLosesOne) {
    decoder.decodeUs = GetParam() * MS;
    open(SECOND / 60);
    run(3 * SECOND + 20 * decoder.decodeUs);
    const uint64_t learned = now;
    mostWaiting = 0;
    run(60 * SECOND);
    // The picture being decoded and at most three behind it.
    EXPECT_LE(mostWaiting, 4u);
    EXPECT_LE(oldestAgeSince(learned), 4 * decoder.decodeUs + 10 * MS);
    // It is shown nearly all the pictures it could decode.
    EXPECT_GE(shownSince(learned), 60 * SECOND / decoder.decodeUs * 7 / 10);
    expectTheChainNeverBroke();
    EXPECT_TRUE(
        std::any_of(reports.begin(), reports.end(), [](const auto& r) { return r.behind; }));
}

INSTANTIATE_TEST_SUITE_P(Decodes, SlowDecoder, ::testing::Values(20, 25, 40, 60, 90),
                         [](const auto& of) { return std::to_string(of.param) + "ms"; });

TEST_F(Behind, ADecoderOfATenthOfASecondComesDownToAFewDecodesAndStaysThere) {
    decoder.decodeUs = 100 * MS;
    open(SECOND / 60);
    run(10 * SECOND);
    const uint64_t drained = now;
    run(120 * SECOND);
    EXPECT_LE(oldestAgeSince(drained), 4 * decoder.decodeUs + 10 * MS);
    expectTheChainNeverBroke();
}

// The PC may not be held for longer than a tenth of a second at a time, so a pile behind such a
// decoder drains only by the tenth the PC leaves over. It gets one before its first picture and at
// each of the PC's tries of the stream's own rate.
class VerySlowDecoder : public Behind, public ::testing::WithParamInterface<uint64_t> {};

TEST_P(VerySlowDecoder, ComesDownToTheNewestPictureBetweenThePcsTriesAndLosesNone) {
    decoder.decodeUs = GetParam() * MS;
    open(SECOND / 60);
    run(200 * SECOND);
    EXPECT_LE(oldestAgeSince(0), 20 * decoder.decodeUs);
    const auto isNewest = [&](const Shown& s) { return s.ageUs <= decoder.decodeUs + 10 * MS; };
    EXPECT_GE(std::count_if(shown.begin(), shown.end(), isNewest), 60);
    expectTheChainNeverBroke();
}

INSTANTIATE_TEST_SUITE_P(Decodes, VerySlowDecoder, ::testing::Values(150, 200, 300),
                         [](const auto& of) { return std::to_string(of.param) + "ms"; });

TEST_F(Behind, OnceThePcHasLearntTheTimeAtMostTwoFramesWait) {
    decoder.decodeUs = 40 * MS;
    open(SECOND / 60);
    // Every try that failed doubled the wait, so by now there is one in half a minute.
    run(180 * SECOND);
    ASSERT_EQ(pace->waitUs(), 32 * SECOND);
    while (pace->isBehind() || pace->apartUs() < 44 * MS) run(100 * MS);
    run(SECOND);
    mostWaiting = 0;
    run(5 * SECOND);
    EXPECT_LE(mostWaiting, 1u + 2u);
}

TEST_F(Behind, ADecoderSlowForASecondShowsTheFullRateAgainWithinTwo) {
    open(SECOND / 60);
    run(5 * SECOND);
    decoder.decodeUs = 40 * MS;
    run(SECOND);
    EXPECT_TRUE(
        std::any_of(reports.begin(), reports.end(), [](const auto& r) { return r.behind; }));
    decoder.decodeUs = 5 * MS;
    run(2 * SECOND);
    const uint64_t back = now;
    run(10 * SECOND);
    EXPECT_GE(shownSince(back), 595u);
    expectTheChainNeverBroke();
}

TEST_F(Behind, ADecoderThatWasSlowForLongIsTriedAgainWithinTheLongestWait) {
    decoder.decodeUs = 40 * MS;
    open(SECOND / 60);
    run(120 * SECOND);
    decoder.decodeUs = 5 * MS;
    run(33 * SECOND);
    EXPECT_EQ(pace->apartUs(), SECOND / 60);
    const uint64_t back = now;
    run(10 * SECOND);
    EXPECT_GE(shownSince(back), 595u);
    expectTheChainNeverBroke();
}

TEST_F(Behind, ADecoderThatStartsSlowlyIsGivenAtMostFourteenFramesBeforeItsFirstPicture) {
    decoder.startUs = 400 * MS;
    decoder.decodeUs = 14 * MS;
    open(SECOND / 60);
    while (shown.empty() && now < SECOND) run(STEP_US);
    ASSERT_FALSE(shown.empty());
    EXPECT_LE(newestFrame(), 14u);
    run(5 * SECOND);
    EXPECT_LE(oldestAgeSince(SECOND), 40 * MS);
    expectTheChainNeverBroke();
}

TEST_F(Behind, ADecoderThatHoldsSixteenPicturesStillShowsItsFirstWithinASecond) {
    decoder.startUs = 60 * MS;
    decoder.holdsBack = 16;
    decoder.inputs = 24;
    open(SECOND / 60);
    run(SECOND);
    ASSERT_FALSE(shown.empty());
    run(20 * SECOND);
    EXPECT_GE(shownSince(2 * SECOND), 1100u);
    expectTheChainNeverBroke();
}

TEST_F(Behind, AStartThatIsNotSlowIsNotSpacedOut) {
    decoder.holdsBack = 4;
    decoder.startUs = 60 * MS;
    open(SECOND / 60);
    run(SECOND);
    EXPECT_GE(newestFrame(), 57u);
}

TEST_F(Behind, ADecoderThatHoldsTwoPicturesBackIsNeverBehind) {
    decoder.holdsBack = 2;
    open(SECOND / 60);
    run(30 * SECOND);
    for (const auto& r : reports) EXPECT_FALSE(r.behind);
    EXPECT_GE(shown.size(), 1780u);
    expectTheChainNeverBroke();
}

TEST_F(Behind, ADecoderThatHoldsMoreThanWasThoughtCostsATenthOfASecondOnce) {
    decoder.holdsBack = 6;
    open(SECOND / 60);
    run(30 * SECOND);
    const auto isBehind = [](const auto& r) { return r.behind; };
    EXPECT_LE(std::count_if(reports.begin(), reports.end(), isBehind), 3);
    EXPECT_GE(shown.size(), 1770u);
    expectTheChainNeverBroke();
}

TEST_F(Behind, ASlowFirstPictureIsMadeUpFor) {
    decoder.decodeUs = 200 * MS;
    open(SECOND / 60);
    run(100 * MS);
    decoder.decodeUs = 5 * MS;
    run(3 * SECOND);
    EXPECT_LE(oldestAgeSince(2 * SECOND), 20 * MS);
    expectTheChainNeverBroke();
}

TEST_F(Behind, ADecoderThatHoldsTwoPicturesBackShowsTheLastChangeOfAStillPicture) {
    decoder.holdsBack = 2;
    open(SECOND / 60);
    changesUntil = 5 * SECOND;
    run(5 * SECOND);
    const uint32_t lastChange = newestFrame();
    run(SECOND);
    EXPECT_GE(shown.back().frame, lastChange);
    EXPECT_LE(shown.back().atUs, 5 * SECOND + 100 * MS);
    // Then the PC is still.
    const uint32_t still = newestFrame();
    EXPECT_LE(still, lastChange + 16);
    run(5 * SECOND);
    EXPECT_EQ(newestFrame(), still);
}

TEST_F(Behind, SaysHowManyPicturesASecondAreShown) {
    decoder.decodeUs = 100 * MS;
    open(SECOND / 60);
    run(30 * SECOND);
    EXPECT_GE(counters.shownPerSecond.load(), 6u);
    EXPECT_LE(counters.shownPerSecond.load(), 11u);
}
