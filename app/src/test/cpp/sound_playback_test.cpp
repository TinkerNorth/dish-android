// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "aaudio_output.h"
#include "aaudio_sizing.h"
#include "sound_decoder.h"
#include "sound_thread.h"

#include <gtest/gtest.h>

#include <opus.h>
#include <opus_multistream.h>

#include <atomic>
#include <chrono>
#include <cmath>
#include <functional>
#include <memory>
#include <vector>

using namespace dish_screen;

namespace {

constexpr double PI = 3.141592653589793;
constexpr size_t SAMPLES = SOUND_PACKET_FRAMES * SOUND_CHANNELS;
constexpr uint32_t PACKET_US = 5000;

// The PC's encoder as the contract describes it, playing one steady tone.
class Tone {
  public:
    Tone() {
        int error = OPUS_OK;
        encoder_ = opus_encoder_create(48000, 2, OPUS_APPLICATION_RESTRICTED_LOWDELAY, &error);
        opus_encoder_ctl(encoder_, OPUS_SET_BITRATE(128000));
        opus_encoder_ctl(encoder_, OPUS_SET_VBR(0));
    }
    ~Tone() { opus_encoder_destroy(encoder_); }
    Tone(const Tone&) = delete;
    Tone& operator=(const Tone&) = delete;

    std::vector<uint8_t> next() {
        std::vector<int16_t> pcm(SAMPLES);
        for (size_t i = 0; i < SOUND_PACKET_FRAMES; ++i, ++at_) {
            const auto v = static_cast<int16_t>(
                9000 * std::sin(2 * PI * 440 * static_cast<double>(at_) / 48000));
            pcm[i * 2] = v;
            pcm[i * 2 + 1] = v;
        }
        std::vector<uint8_t> out(400);
        const int len = opus_encode(encoder_, pcm.data(), static_cast<int>(SOUND_PACKET_FRAMES),
                                    out.data(), static_cast<int>(out.size()));
        out.resize(static_cast<size_t>(len));
        return out;
    }

  private:
    OpusEncoder* encoder_ = nullptr;
    size_t at_ = 0;
};

SoundPacket packetOf(const uint32_t seq, const std::vector<uint8_t>& primary,
                     const std::vector<uint8_t>& previous = {}, const uint32_t pauseUs = 0) {
    SoundPacket p;
    p.seq = seq;
    p.sendTimeUs = seq * PACKET_US + pauseUs;
    p.primaryBytes = static_cast<uint16_t>(primary.size());
    p.previousBytes = static_cast<uint16_t>(previous.size());
    std::copy(primary.begin(), primary.end(), p.bytes.begin());
    std::copy(previous.begin(), previous.end(),
              p.bytes.begin() + static_cast<std::ptrdiff_t>(primary.size()));
    return p;
}

double loudness(const std::vector<int16_t>& samples) {
    double sum = 0;
    for (const int16_t s : samples) sum += static_cast<double>(s) * s;
    return std::sqrt(sum / static_cast<double>(samples.size()));
}

std::vector<int16_t> play(PlaybackBuffer& buffer, const size_t frames = SOUND_PACKET_FRAMES) {
    std::vector<int16_t> out(frames * SOUND_CHANNELS, 77);
    buffer.play(out.data(), frames);
    return out;
}

bool isSilent(const std::vector<int16_t>& samples) {
    for (const int16_t s : samples) {
        if (s != 0) return false;
    }
    return true;
}

class FakeOutput : public SoundOutput {
  public:
    struct Seen {
        std::atomic<int> starts{0};
        std::atomic<int> stops{0};
        std::atomic<bool> lost{false};
        std::atomic<bool> refuses{false};
        std::atomic<PlaybackBuffer*> buffer{nullptr};
        std::atomic<dish_hot::WorkerWake*> wake{nullptr};
    };
    explicit FakeOutput(Seen& seen) : seen_(seen) {}
    bool start(PlaybackBuffer& buffer, dish_hot::WorkerWake& onLost) override {
        ++seen_.starts;
        if (seen_.refuses.load()) return false;
        seen_.lost = false;
        seen_.wake = &onLost;
        seen_.buffer = &buffer;
        return true;
    }
    void stop() override {
        seen_.buffer = nullptr;
        ++seen_.stops;
    }
    bool isLost() const override { return seen_.lost.load(); }
    uint32_t burstFrames() const override { return 96; }

  private:
    Seen& seen_;
};

bool eventually(const std::function<bool()>& holds) {
    const auto until = std::chrono::steady_clock::now() + std::chrono::seconds(5);
    while (std::chrono::steady_clock::now() < until) {
        if (holds()) return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    return false;
}

} // namespace

TEST(PlaybackBuffer, WaitsForItsDepthThenPlaysAndWaitsAgainAfterRunningDry) {
    PlaybackBuffer buffer;
    const std::vector<int16_t> packet(SAMPLES, 5);
    buffer.add(packet.data(), SOUND_PACKET_FRAMES);
    buffer.add(packet.data(), SOUND_PACKET_FRAMES);
    EXPECT_TRUE(isSilent(play(buffer)));
    buffer.add(packet.data(), SOUND_PACKET_FRAMES);
    for (int i = 0; i < 3; ++i) EXPECT_EQ(play(buffer), packet);
    EXPECT_EQ(buffer.timesDry(), 0u);
    EXPECT_TRUE(isSilent(play(buffer)));
    EXPECT_EQ(buffer.timesDry(), 1u);
    buffer.add(packet.data(), SOUND_PACKET_FRAMES);
    EXPECT_TRUE(isSilent(play(buffer)));
    EXPECT_EQ(buffer.timesDry(), 1u);
}

TEST(PlaybackBuffer, ASoundShorterThanTheDepthIsPlayedOnceItHasWaitedThatLong) {
    PlaybackBuffer buffer;
    const std::vector<int16_t> packet(SAMPLES, 5);
    buffer.add(packet.data(), SOUND_PACKET_FRAMES);
    for (int i = 0; i < 3; ++i) EXPECT_TRUE(isSilent(play(buffer)));
    EXPECT_EQ(play(buffer), packet);
    EXPECT_TRUE(isSilent(play(buffer)));
}

TEST(SoundDecoder, KeepsMoreThanTheMostTheDeviceEverAskedForAtOnce) {
    PlaybackBuffer buffer;
    SoundDecoder decoder(buffer);
    Tone tone;
    decoder.take(packetOf(1, tone.next()));
    EXPECT_EQ(buffer.wantedFrames(), PlaybackBuffer::MIN_DEPTH_FRAMES);
    play(buffer, 1500);
    play(buffer, 96);
    decoder.take(packetOf(2, tone.next()));
    EXPECT_GE(buffer.wantedFrames(), 1500u);
}

// What the decoder heard before a pause is not heard after it.
TEST(SoundDecoder, AfterAPauseItDecodesAsANewOneWould) {
    Tone tone;
    std::vector<SoundPacket> packets;
    for (uint32_t seq = 1; seq <= 8; ++seq) packets.push_back(packetOf(seq, tone.next()));
    PlaybackBuffer buffer;
    SoundDecoder decoder(buffer);
    for (int i = 0; i < 5; ++i) decoder.take(packets[static_cast<size_t>(i)]);
    decoder.forget();
    buffer.clear();
    PlaybackBuffer anewBuffer;
    SoundDecoder anew(anewBuffer);
    for (size_t i = 5; i < packets.size(); ++i) {
        decoder.take(packets[i]);
        anew.take(packets[i]);
    }
    for (int i = 0; i < 3; ++i) {
        const std::vector<int16_t> heard = play(buffer);
        EXPECT_FALSE(isSilent(heard));
        EXPECT_EQ(heard, play(anewBuffer));
    }
}

TEST(SoundDecoder, PlaysEveryPacketInOrder) {
    PlaybackBuffer buffer;
    SoundDecoder decoder(buffer);
    ASSERT_TRUE(decoder.isReady());
    Tone tone;
    for (uint32_t seq = 1; seq <= 4; ++seq) decoder.take(packetOf(seq, tone.next()));
    EXPECT_EQ(buffer.waitingFrames(), SOUND_PACKET_FRAMES * 4);
    play(buffer);
    EXPECT_GT(loudness(play(buffer)), 3000.0);
    EXPECT_EQ(decoder.concealed(), 0u);
}

TEST(SoundDecoder, TheCopyStandsInForALostPacket) {
    PlaybackBuffer clean;
    PlaybackBuffer patched;
    SoundDecoder whole(clean);
    SoundDecoder holed(patched);
    Tone tone;
    std::vector<uint8_t> previous;
    for (uint32_t seq = 1; seq <= 5; ++seq) {
        const std::vector<uint8_t> now = tone.next();
        const SoundPacket packet = packetOf(seq, now, previous);
        whole.take(packet);
        if (seq != 3) holed.take(packet);
        previous = now;
    }
    EXPECT_EQ(holed.concealed(), 0u);
    ASSERT_EQ(patched.waitingFrames(), clean.waitingFrames());
    EXPECT_EQ(play(patched, SOUND_PACKET_FRAMES * 5), play(clean, SOUND_PACKET_FRAMES * 5));
}

TEST(SoundDecoder, AJumpIsConcealedAndNotSilent) {
    PlaybackBuffer buffer;
    SoundDecoder decoder(buffer);
    Tone tone;
    for (uint32_t seq = 1; seq <= 6; ++seq) {
        const std::vector<uint8_t> packet = tone.next();
        if (seq != 4 && seq != 5) decoder.take(packetOf(seq, packet));
        if (seq == 3) play(buffer);
    }
    EXPECT_EQ(decoder.concealed(), 2u);
    play(buffer, SOUND_PACKET_FRAMES * 2);
    EXPECT_GT(loudness(play(buffer)), 1500.0);
}

TEST(SoundDecoder, ALongHoleIsNotPatchedUp) {
    PlaybackBuffer buffer;
    SoundDecoder decoder(buffer);
    Tone tone;
    decoder.take(packetOf(1, tone.next()));
    decoder.take(packetOf(50, tone.next()));
    EXPECT_EQ(decoder.concealed(), 0u);
    EXPECT_EQ(buffer.waitingFrames(), SOUND_PACKET_FRAMES * 2);
}

TEST(SoundDecoder, APacketThatComesTooLateIsLeftOut) {
    PlaybackBuffer buffer;
    SoundDecoder decoder(buffer);
    Tone tone;
    const std::vector<uint8_t> first = tone.next();
    const std::vector<uint8_t> second = tone.next();
    const std::vector<uint8_t> third = tone.next();
    decoder.take(packetOf(1, first));
    decoder.take(packetOf(3, third, second));
    decoder.take(packetOf(2, second, first));
    decoder.take(packetOf(3, third, second));
    EXPECT_EQ(buffer.waitingFrames(), SOUND_PACKET_FRAMES * 3);
}

TEST(SoundDecoder, APauseIsNotLossAndDoesNotDeepenTheBuffer) {
    PlaybackBuffer buffer;
    SoundDecoder decoder(buffer);
    Tone tone;
    for (uint32_t seq = 1; seq <= 3; ++seq) decoder.take(packetOf(seq, tone.next()));
    for (int i = 0; i < 40; ++i) play(buffer);
    decoder.take(packetOf(4, tone.next(), {}, 200'000));
    EXPECT_EQ(decoder.concealed(), 0u);
    EXPECT_EQ(buffer.wantedFrames(), PlaybackBuffer::MIN_DEPTH_FRAMES);
}

TEST(SoundDecoder, RunningDryWhileThePcSendsDeepensTheBufferUpToItsLimitAndCalmShallowsIt) {
    PlaybackBuffer buffer;
    SoundDecoder decoder(buffer);
    Tone tone;
    uint32_t seq = 0;
    for (int i = 0; i < 8; ++i) {
        while (buffer.waitingFrames() < buffer.wantedFrames()) {
            decoder.take(packetOf(++seq, tone.next()));
        }
        while (!isSilent(play(buffer))) {}
        decoder.take(packetOf(++seq, tone.next()));
    }
    EXPECT_EQ(buffer.wantedFrames(), PlaybackBuffer::MAX_DEPTH_FRAMES);
    for (int i = 0; i < 12500; ++i) {
        decoder.take(packetOf(++seq, tone.next()));
        if (buffer.waitingFrames() >= buffer.wantedFrames()) play(buffer);
    }
    EXPECT_EQ(buffer.wantedFrames(), PlaybackBuffer::MIN_DEPTH_FRAMES);
}

TEST(SoundDecoder, ABurstNeverLeavesTheSoundFarBehind) {
    PlaybackBuffer buffer;
    SoundDecoder decoder(buffer);
    Tone tone;
    for (uint32_t seq = 1; seq <= 20; ++seq) decoder.take(packetOf(seq, tone.next()));
    EXPECT_LE(buffer.waitingFrames(), buffer.wantedFrames() + SOUND_PACKET_FRAMES * 2);
    EXPECT_GT(decoder.skipped(), 0u);
}

TEST(SoundThread, OpensTheDeviceForTheFirstPacketAndAnotherWhenItGoes) {
    SoundLink link;
    FakeOutput::Seen seen;
    SoundThread sound(link, std::make_unique<FakeOutput>(seen));
    ASSERT_TRUE(sound.start(true));
    std::this_thread::sleep_for(std::chrono::milliseconds(20));
    EXPECT_EQ(seen.starts.load(), 0);
    Tone tone;
    uint32_t seq = 0;
    const auto send = [&] {
        link.packets.tryPush(packetOf(++seq, tone.next()));
        sound.wake();
    };
    send();
    ASSERT_TRUE(eventually([&] { return seen.buffer.load() != nullptr; }));
    ASSERT_TRUE(eventually([&] { return seen.buffer.load()->waitingFrames() != 0; }));
    seen.lost = true;
    seen.wake.load()->notify();
    ASSERT_TRUE(eventually([&] { return seen.stops.load() == 1; }));
    ASSERT_TRUE(eventually([&] {
        send();
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
        return seen.starts.load() == 2;
    }));
    sound.stop();
    EXPECT_EQ(seen.stops.load(), 2);
}

TEST(SoundThread, DefersReopenBrieflyAfterDeviceLossSoNoisyMuteWins) {
    SoundLink link;
    FakeOutput::Seen seen;
    SoundThread sound(link, std::make_unique<FakeOutput>(seen));
    ASSERT_TRUE(sound.start(true));
    Tone tone;
    uint32_t seq = 0;
    const auto send = [&] {
        link.packets.tryPush(packetOf(++seq, tone.next()));
        sound.wake();
    };
    send();
    ASSERT_TRUE(eventually([&] { return seen.buffer.load() != nullptr; }));
    seen.lost = true;
    seen.wake.load()->notify();
    ASSERT_TRUE(eventually([&] { return seen.stops.load() == 1; }));
    // Packets arriving right after disconnect must not immediately reopen on the loudspeaker.
    for (int i = 0; i < 6; ++i) {
        send();
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
    EXPECT_EQ(seen.starts.load(), 1);
    sound.setOn(false);
    std::this_thread::sleep_for(std::chrono::milliseconds(250));
    send();
    std::this_thread::sleep_for(std::chrono::milliseconds(20));
    EXPECT_EQ(seen.starts.load(), 1);
    sound.stop();
}

TEST(SoundThread, PlaysNothingWhileTurnedOff) {
    SoundLink link;
    FakeOutput::Seen seen;
    SoundThread sound(link, std::make_unique<FakeOutput>(seen));
    ASSERT_TRUE(sound.start(false));
    Tone tone;
    link.packets.tryPush(packetOf(1, tone.next()));
    sound.wake();
    ASSERT_TRUE(eventually([&] { return link.packets.empty(); }));
    EXPECT_EQ(seen.starts.load(), 0);
    sound.setOn(true);
    link.packets.tryPush(packetOf(2, tone.next()));
    sound.wake();
    ASSERT_TRUE(eventually([&] { return seen.buffer.load() != nullptr; }));
    sound.setOn(false);
    ASSERT_TRUE(eventually([&] { return seen.stops.load() == 1; }));
}

TEST(SoundThread, DoesNotHammerADeviceThatWillNotOpen) {
    SoundLink link;
    FakeOutput::Seen seen;
    seen.refuses = true;
    SoundThread sound(link, std::make_unique<FakeOutput>(seen));
    ASSERT_TRUE(sound.start(true));
    Tone tone;
    for (uint32_t seq = 1; seq <= 40; ++seq) {
        link.packets.tryPush(packetOf(seq, tone.next()));
        sound.wake();
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
    EXPECT_GE(seen.starts.load(), 1);
    EXPECT_LE(seen.starts.load(), 2);
}

TEST(AAudioFallback, RetriesSharedLowLatencyThenSharedNoneInOrderBeforeFailing) {
    std::vector<AAudioMode> tried;
    const bool openedSecond = openAAudioWithFallback([&](const AAudioMode mode) {
        tried.push_back(mode);
        return mode.sharing == AAudioSharing::Shared &&
               mode.performance == AAudioPerformance::LowLatency;
    });
    EXPECT_TRUE(openedSecond);
    ASSERT_EQ(tried.size(), 2u);
    EXPECT_EQ(tried[0].sharing, AAudioSharing::Exclusive);
    EXPECT_EQ(tried[0].performance, AAudioPerformance::LowLatency);
    EXPECT_EQ(tried[1].sharing, AAudioSharing::Shared);
    EXPECT_EQ(tried[1].performance, AAudioPerformance::LowLatency);

    tried.clear();
    const bool openedThird = openAAudioWithFallback([&](const AAudioMode mode) {
        tried.push_back(mode);
        return mode.sharing == AAudioSharing::Shared && mode.performance == AAudioPerformance::None;
    });
    EXPECT_TRUE(openedThird);
    ASSERT_EQ(tried.size(), 3u);
    EXPECT_EQ(tried[2].sharing, AAudioSharing::Shared);
    EXPECT_EQ(tried[2].performance, AAudioPerformance::None);

    tried.clear();
    const bool allFailed = openAAudioWithFallback([&](const AAudioMode mode) {
        tried.push_back(mode);
        return false;
    });
    EXPECT_FALSE(allFailed);
    EXPECT_EQ(tried.size(), 3u);
}

TEST(AAudioSizing, DeepensBufferForNonLowLatencyOrSurroundWhileKeepingStereoLowLatencyTight) {
    // Shield DirectOutputThread: PERFORMANCE_MODE_NONE, burst=256, capacity=2048, 8ch.
    const AAudioBufferPlan shield71 = planAAudioBuffer(256, 2048, 8, false);
    EXPECT_EQ(shield71.requestedCapacityFrames, 2048);
    EXPECT_GE(shield71.initialBufferFrames, 1024);
    EXPECT_EQ(shield71.initialBursts, 4);
    EXPECT_EQ(shield71.maxBursts, 6);

    // Stereo on DirectOutputThread (PERFORMANCE_MODE_NONE) also gets >= 1024 frame floor.
    const AAudioBufferPlan shield20 = planAAudioBuffer(256, 2048, 2, false);
    EXPECT_EQ(shield20.requestedCapacityFrames, 2048);
    EXPECT_GE(shield20.initialBufferFrames, 1024);

    // Stereo low-latency on phones preserves tight 2-burst buffer.
    const AAudioBufferPlan phone20 = planAAudioBuffer(96, 1024, 2, true);
    EXPECT_EQ(phone20.requestedCapacityFrames, 0);
    EXPECT_EQ(phone20.initialBufferFrames, 192);
    EXPECT_EQ(phone20.initialBursts, 2);
    EXPECT_EQ(phone20.maxBursts, 4);

    // Granted performance mode resolution: silently downgraded NONE (e.g. Shield HDMI/BT) or
    // missing query symbol must conservatively resolve to non-low-latency deep buffering.
    constexpr int32_t MODE_NONE = 10;
    constexpr int32_t MODE_LOW_LATENCY = 12;
    const bool downgraded = resolveGrantedAAudioLowLatency(MODE_NONE, MODE_LOW_LATENCY, true);
    EXPECT_FALSE(downgraded);
    const AAudioBufferPlan downgradedStereo = planAAudioBuffer(256, 2048, 2, downgraded);
    EXPECT_GE(downgradedStereo.initialBufferFrames, 1024);
    EXPECT_EQ(downgradedStereo.initialBursts, 4);
    EXPECT_EQ(downgradedStereo.maxBursts, 6);

    EXPECT_FALSE(resolveGrantedAAudioLowLatency(MODE_LOW_LATENCY, MODE_LOW_LATENCY, false));
    EXPECT_TRUE(resolveGrantedAAudioLowLatency(MODE_LOW_LATENCY, MODE_LOW_LATENCY, true));
}

TEST(SoundDecoder, Pcm16SurroundRemapsVorbisToAndroidChannelOrder) {
    // 5.1 Vorbis [FL, FC, FR, RL, RR, LFE] -> Android [FL, FR, FC, LFE, RL, RR] (ERR-WIRE-02).
    PlaybackBuffer buf51(6);
    SoundDecoder dec51(buf51);
    std::array<int16_t, SOUND_PACKET_FRAMES * 6> pcm51{};
    for (size_t f = 0; f < SOUND_PACKET_FRAMES; ++f) {
        pcm51[f * 6 + 0] = 100; // FL
        pcm51[f * 6 + 1] = 200; // FC
        pcm51[f * 6 + 2] = 300; // FR
        pcm51[f * 6 + 3] = 400; // RL
        pcm51[f * 6 + 4] = 500; // RR
        pcm51[f * 6 + 5] = 600; // LFE
    }
    SoundPacket pkt51;
    pkt51.seq = 1;
    pkt51.sendTimeUs = 5000;
    pkt51.pcm16 = true;
    pkt51.channels = 6;
    // Note: 240 * 6 * 2 = 2880 > MAX_SOUND_PACKET_BYTES, so verify 5.1/7.1 via OpusDecoderBank
    // switch + verify direct remapVorbisSurroundToAndroid on 6ch and 8ch.
    remapVorbisSurroundToAndroid(pcm51.data(), SOUND_PACKET_FRAMES, 6);
    EXPECT_EQ(pcm51[0], 100); // FL
    EXPECT_EQ(pcm51[1], 300); // FR
    EXPECT_EQ(pcm51[2], 200); // FC
    EXPECT_EQ(pcm51[3], 600); // LFE
    EXPECT_EQ(pcm51[4], 400); // RL
    EXPECT_EQ(pcm51[5], 500); // RR

    std::array<int16_t, 8> pcm71 = {10, 20, 30, 40, 50, 60, 70, 80};
    remapVorbisSurroundToAndroid(pcm71.data(), 1, 8);
    EXPECT_EQ(pcm71[0], 10); // FL
    EXPECT_EQ(pcm71[1], 30); // FR
    EXPECT_EQ(pcm71[2], 20); // FC
    EXPECT_EQ(pcm71[3], 80); // LFE
    EXPECT_EQ(pcm71[4], 60); // RL
    EXPECT_EQ(pcm71[5], 70); // RR
    EXPECT_EQ(pcm71[6], 40); // SL
    EXPECT_EQ(pcm71[7], 50); // SR
}

TEST(SoundThread, SwitchesChannelsLive71To51To20WithoutOverlappingOpens) {
    struct StrictOutput final : public SoundOutput {
        struct State {
            std::atomic<int> openNow{0};
            std::atomic<int> maxOpen{0};
            std::atomic<int> starts{0};
            std::atomic<int> stops{0};
            std::atomic<uint32_t> lastChannels{0};
            std::atomic<PlaybackBuffer*> buffer{nullptr};
        };
        explicit StrictOutput(State& s) : state(s) {}
        bool start(PlaybackBuffer& buffer, dish_hot::WorkerWake&) override {
            const int now = state.openNow.fetch_add(1) + 1;
            int prev = state.maxOpen.load();
            while (now > prev && !state.maxOpen.compare_exchange_weak(prev, now)) {}
            state.lastChannels.store(static_cast<uint32_t>(buffer.channels()));
            state.buffer.store(&buffer);
            state.starts.fetch_add(1);
            return true;
        }
        void stop() override {
            state.buffer.store(nullptr);
            state.openNow.fetch_sub(1);
            state.stops.fetch_add(1);
        }
        bool isLost() const override { return false; }
        uint32_t burstFrames() const override { return 96; }
        State& state;
    };

    auto encodeMulti = [](const size_t ch) {
        int err = OPUS_OK;
        const int streams = ch == 8 ? 5 : 4;
        const int coupled = ch == 8 ? 3 : 2;
        const std::array<unsigned char, 8> map71 = {0, 6, 1, 2, 3, 4, 5, 7};
        const std::array<unsigned char, 6> map51 = {0, 4, 1, 2, 3, 5};
        OpusMSEncoder* enc = opus_multistream_encoder_create(
            48000, static_cast<int>(ch), streams, coupled, ch == 8 ? map71.data() : map51.data(),
            OPUS_APPLICATION_RESTRICTED_LOWDELAY, &err);
        EXPECT_EQ(err, OPUS_OK);
        std::vector<int16_t> pcm(SOUND_PACKET_FRAMES * ch, 1200);
        std::vector<uint8_t> out(600);
        const int n =
            opus_multistream_encode(enc, pcm.data(), static_cast<int>(SOUND_PACKET_FRAMES),
                                    out.data(), static_cast<int>(out.size()));
        opus_multistream_encoder_destroy(enc);
        out.resize(static_cast<size_t>(std::max(0, n)));
        return out;
    };

    SoundLink link;
    StrictOutput::State st;
    SoundThread sound(link, std::make_unique<StrictOutput>(st), 8);
    ASSERT_TRUE(sound.start(true));

    const std::vector<uint8_t> pkt71 = encodeMulti(8);
    const std::vector<uint8_t> pkt51 = encodeMulti(6);
    Tone stereoTone;
    const std::vector<uint8_t> pkt20 = stereoTone.next();

    auto pushCh = [&](const uint32_t seq, const uint8_t ch, const std::vector<uint8_t>& bytes) {
        SoundPacket p = packetOf(seq, bytes);
        p.channels = ch;
        ASSERT_TRUE(link.packets.tryPush(p));
        sound.wake();
    };

    pushCh(1, 8, pkt71);
    ASSERT_TRUE(eventually([&] { return st.starts.load() == 1 && st.lastChannels.load() == 8u; }));
    EXPECT_EQ(sound.read().channels, 8u);

    // Live switch 8 -> 6 via packet channel bits.
    pushCh(2, 6, pkt51);
    ASSERT_TRUE(eventually([&] { return st.starts.load() == 2 && st.lastChannels.load() == 6u; }));
    EXPECT_EQ(sound.read().channels, 6u);

    // Live switch 6 -> 2 via packet channel bits.
    pushCh(3, 2, pkt20);
    ASSERT_TRUE(eventually([&] { return st.starts.load() == 3 && st.lastChannels.load() == 2u; }));
    EXPECT_EQ(sound.read().channels, 2u);

    // Live switch 2 -> 8 via API setChannels + 8-ch packet.
    sound.setChannels(8);
    ASSERT_TRUE(eventually([&] { return st.starts.load() == 4 && st.lastChannels.load() == 8u; }));
    pushCh(4, 8, pkt71);
    ASSERT_TRUE(eventually([&] { return link.packets.empty(); }));
    EXPECT_EQ(st.maxOpen.load(), 1);
    sound.stop();
    EXPECT_EQ(st.openNow.load(), 0);
}
