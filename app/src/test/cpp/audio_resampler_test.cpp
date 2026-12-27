// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "audio_resampler.h"
#include "playback_buffer.h"
#include "sound_decoder.h"

#include <gtest/gtest.h>
#include <opus_multistream.h>

#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

using namespace dish_screen;

TEST(AudioResampler, UnityRatioCopiesExactSamples) {
    DriftResampler resampler(2);
    std::array<int16_t, 240 * 2> in{};
    for (size_t i = 0; i < 240; ++i) {
        in[i * 2] = static_cast<int16_t>(i * 10 - 1200);
        in[i * 2 + 1] = static_cast<int16_t>(1200 - i * 10);
    }
    std::array<int16_t, 260 * 2> out{};
    const size_t produced = resampler.process(in.data(), 240, out.data(), 260);
    EXPECT_EQ(produced, 240U);
    for (size_t i = 0; i < 240 * 2; ++i) {
        EXPECT_EQ(out[i], in[i]);
    }
}

TEST(AudioResampler, PiControllerSpeedsUpOnHighFillAndSlowsDownOnLowFill) {
    DriftResampler high(2);
    for (int i = 0; i < 20; ++i) high.updateServo(960.0, 480.0);
    EXPECT_GT(high.currentRatio(), 1.0);
    EXPECT_LE(high.currentRatio(), DriftResampler::MAX_RATIO);

    DriftResampler low(2);
    for (int i = 0; i < 20; ++i) low.updateServo(120.0, 480.0);
    EXPECT_LT(low.currentRatio(), 1.0);
    EXPECT_GE(low.currentRatio(), DriftResampler::MIN_RATIO);

    std::array<int16_t, 240 * 2> sine{};
    std::array<int16_t, 260 * 2> fastOut{};
    std::array<int16_t, 260 * 2> slowOut{};
    size_t fastTotal = 0;
    size_t slowTotal = 0;
    double prevFastSample = 0.0;
    double maxEdgeJump = 0.0;
    for (int p = 0; p < 5; ++p) {
        for (size_t i = 0; i < 240; ++i) {
            const size_t n = static_cast<size_t>(p) * 240U + i;
            const auto s =
                static_cast<int16_t>(10000.0 * std::sin(2.0 * 3.141592653589793 * n / 48.0));
            sine[i * 2] = s;
            sine[i * 2 + 1] = s;
        }
        const size_t fN = high.process(sine.data(), 240, fastOut.data(), 260);
        const size_t sN = low.process(sine.data(), 240, slowOut.data(), 260);
        if (p > 0 && fN > 0) {
            const double jump = std::abs(static_cast<double>(fastOut[0]) - prevFastSample);
            maxEdgeJump = std::max(maxEdgeJump, jump);
        }
        if (fN > 0) prevFastSample = static_cast<double>(fastOut[(fN - 1) * 2]);
        fastTotal += fN;
        slowTotal += sN;
    }
    EXPECT_LT(fastTotal, 1200U);
    EXPECT_GT(slowTotal, 1200U);
    // 1 kHz sine at 48 kHz has max step ~1309; 2-frame lookahead keeps packet boundaries smooth.
    EXPECT_LT(maxEdgeJump, 1500.0);
}

TEST(AudioResampler, RemapsVorbis51And71ToAndroidChannelOrder) {
    // 5.1 Vorbis: FL(1), C(2), FR(3), RL(4), RR(5), LFE(6) -> Android: FL(1), FR(3), C(2), LFE(6), RL(4), RR(5)
    std::array<int16_t, 6> f51 = {1, 2, 3, 4, 5, 6};
    remapVorbisSurroundToAndroid(f51.data(), 1, 6);
    EXPECT_EQ(f51, (std::array<int16_t, 6>{1, 3, 2, 6, 4, 5}));

    // 7.1 Vorbis: FL(1), C(2), FR(3), SL(4), SR(5), RL(6), RR(7), LFE(8)
    //          -> Android: FL(1), FR(3), C(2), LFE(8), RL(6), RR(7), SL(4), SR(5)
    std::array<int16_t, 8> f71 = {1, 2, 3, 4, 5, 6, 7, 8};
    remapVorbisSurroundToAndroid(f71.data(), 1, 8);
    EXPECT_EQ(f71, (std::array<int16_t, 8>{1, 3, 2, 8, 6, 7, 4, 5}));
}

TEST(AudioResampler, SoundDecoderDecodes51OpusMultistreamAndPcm16) {
    PlaybackBuffer buf6(6);
    SoundDecoder dec6(buf6);
    ASSERT_TRUE(dec6.isReady());

    // Encode a 5 ms 5.1 Opus Multistream frame (4 streams, 2 coupled, mapping {0,4,1,2,3,5}).
    const unsigned char mapping[6] = {0, 4, 1, 2, 3, 5};
    int err = OPUS_OK;
    OpusMSEncoder* enc = opus_multistream_encoder_create(
        48000, 6, 4, 2, mapping, OPUS_APPLICATION_RESTRICTED_LOWDELAY, &err);
    ASSERT_EQ(err, OPUS_OK);
    ASSERT_NE(enc, nullptr);

    std::vector<int16_t> inPcm(SOUND_PACKET_FRAMES * 6, 0);
    for (size_t i = 0; i < SOUND_PACKET_FRAMES; ++i) {
        inPcm[i * 6] = static_cast<int16_t>(5000.0 * std::sin(2.0 * 3.14159 * i / 48.0));
    }
    SoundPacket pkt{};
    pkt.seq = 1;
    pkt.sendTimeUs = 5000;
    const int encoded = opus_multistream_encode(
        enc, inPcm.data(), SOUND_PACKET_FRAMES, pkt.bytes.data(),
        static_cast<opus_int32>(pkt.bytes.size()));
    opus_multistream_encoder_destroy(enc);
    ASSERT_GT(encoded, 0);
    pkt.primaryBytes = static_cast<uint16_t>(encoded);

    dec6.take(pkt);
    EXPECT_EQ(buf6.waitingFrames(), SOUND_PACKET_FRAMES);

    // Verify PCM16 uncompressed path for 2ch as well.
    PlaybackBuffer buf2(2);
    SoundDecoder dec2(buf2);
    ASSERT_TRUE(dec2.isReady());
    SoundPacket pcmPkt{};
    pcmPkt.seq = 1;
    pcmPkt.sendTimeUs = 5000;
    pcmPkt.pcm16 = true;
    std::array<int16_t, SOUND_PACKET_FRAMES * 2> rawPcm{};
    rawPcm[0] = 1234;
    rawPcm[1] = -5678;
    const size_t rawBytes = rawPcm.size() * sizeof(int16_t);
    ASSERT_LE(rawBytes, pcmPkt.bytes.size());
    memcpy(pcmPkt.bytes.data(), rawPcm.data(), rawBytes);
    pcmPkt.primaryBytes = static_cast<uint16_t>(rawBytes);
    dec2.take(pcmPkt);
    EXPECT_EQ(buf2.waitingFrames(), SOUND_PACKET_FRAMES);
}
