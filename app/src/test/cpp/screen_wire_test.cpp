// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "screen_wire.h"

#include <gtest/gtest.h>

#include <map>
#include <string>

#include "media_crypto.h"
#include "screen-vectors/screen_vectors.h"
#include "screen_sender.h"

using namespace dish_screen;
using screen_sender::Bytes;
using screen_sender::fromHex;
using screen_sender::pattern;
using screen_sender::toHex;

namespace {

std::map<std::string, std::string> vectorInners() {
    std::map<std::string, std::string> all;
    for (const screen_vectors::Datagram& v : screen_vectors::kDatagrams) all[v.name] = v.inner;
    return all;
}

std::string inner(const std::string& name) { return vectorInners().at(name); }

FrameTiming timing(const uint32_t frame, const uint32_t at, const uint64_t span,
                   const uint16_t packets) {
    return FrameTiming{frame, at, saturate16(span), packets};
}

} // namespace

TEST(ScreenWire, WritesThePing) {
    Bytes out(PING_BYTES);
    ASSERT_EQ(encodePing(out.data(), 1, 0x0000000102030405ULL), out.size());
    EXPECT_EQ(toHex(out), inner("ping"));
}

TEST(ScreenWire, WritesTheProbeAnswer) {
    Bytes out(PROBE_ACK_BYTES);
    ASSERT_EQ(encodeProbeAck(out.data(), 7, 1472), out.size());
    EXPECT_EQ(toHex(out), inner("probe-ack"));
}

TEST(ScreenWire, WritesEachReport) {
    Bytes out(MAX_REPORT_BYTES);
    Report r;
    r.ackFrame = 1200;
    r.ackMask = 0xFFFFFFFFU;
    r.highestFrame = 1200;
    r.highestPacket = 0x10;
    r.receivedPackets = 3;
    r.echoSendTimeUs = 5000000;
    r.holdUs = 350;
    r.pipelineUs = 4200;
    r.timingCount = 2;
    r.timings[0] = timing(1200, 20000123, 480, 34);
    r.timings[1] = timing(1199, 19983456, 70000, 31);
    EXPECT_EQ(toHex(out.data(), encodeReport(out.data(), r)), inner("report"));

    r.ackFrame = 1198;
    r.ackMask = 0x7FFFFFFFU;
    r.highestFrame = 1201;
    r.highestPacket = 70000;
    r.receivedPackets = 69990;
    r.echoSendTimeUs = 5016000;
    r.holdUs = saturate16(70000);
    r.maxLossRun = 3;
    r.pipelineUs = 5100;
    r.timingCount = 1;
    r.gapFrame = 1199;
    r.neededCount = 3;
    r.needed[0] = 2;
    r.needed[2] = 1;
    EXPECT_EQ(toHex(out.data(), encodeReport(out.data(), r)), inner("report-gap"));

    Report unseen;
    unseen.needKeyframe = true;
    unseen.highestFrame = 2;
    unseen.highestPacket = 9;
    unseen.receivedPackets = 7;
    unseen.echoSendTimeUs = 40000;
    unseen.holdUs = 20;
    unseen.maxLossRun = 2;
    unseen.gapFrame = 1;
    EXPECT_EQ(toHex(out.data(), encodeReport(out.data(), unseen)), inner("report-gap-unseen"));
}

TEST(ScreenWire, ReadsThePongTheIdleTheProbeAndTheEnd) {
    const Bytes pongBytes = fromHex(inner("pong"));
    Pong pong;
    ASSERT_TRUE(decodePong(pongBytes.data(), pongBytes.size(), pong));
    EXPECT_EQ(pong.seq, 1u);
    EXPECT_EQ(pong.clientTimeUs, 0x0000000102030405ULL);
    EXPECT_EQ(pong.hostReceiveUs, 2000001ULL);
    EXPECT_EQ(pong.hostSendUs, 2000042ULL);

    Idle idle;
    const Bytes quiet = fromHex(inner("idle"));
    ASSERT_TRUE(decodeIdle(quiet.data(), quiet.size(), idle));
    EXPECT_FALSE(idle.cannotCapture);
    EXPECT_EQ(idle.newestFrame, 1200u);
    EXPECT_EQ(idle.sendTimeUs, 0xFFFFFF00U);
    const Bytes blocked = fromHex(inner("idle-blocked"));
    ASSERT_TRUE(decodeIdle(blocked.data(), blocked.size(), idle));
    EXPECT_TRUE(idle.cannotCapture);

    uint16_t probeId = 9;
    const Bytes small = fromHex(inner("probe-small"));
    ASSERT_TRUE(decodeProbe(small.data(), small.size(), probeId));
    EXPECT_EQ(probeId, 0);
    const Bytes padded = fromHex(inner("probe-1472"));
    ASSERT_TRUE(decodeProbe(padded.data(), padded.size(), probeId));
    EXPECT_EQ(probeId, 7);

    uint8_t reason = 0;
    const Bytes end = fromHex(inner("end-app-exited"));
    ASSERT_TRUE(decodeEnd(end.data(), end.size(), reason));
    EXPECT_EQ(reason, 1);
}

TEST(ScreenWire, ReadsSoundWithAndWithoutTheCopy) {
    AudioHeader audio;
    const Bytes plain = fromHex(inner("audio"));
    ASSERT_TRUE(decodeAudio(plain.data(), plain.size(), audio));
    EXPECT_EQ(audio.seq, 41u);
    EXPECT_EQ(audio.sendTimeUs, 5000000u);
    EXPECT_EQ(audio.captureAgeUs, 1800u);
    EXPECT_EQ(toHex(audio.primary, audio.primaryBytes), toHex(pattern(96, 1)));
    EXPECT_EQ(audio.previousBytes, 0u);

    const Bytes both = fromHex(inner("audio-redundant"));
    ASSERT_TRUE(decodeAudio(both.data(), both.size(), audio));
    EXPECT_EQ(audio.seq, 42u);
    EXPECT_EQ(toHex(audio.primary, audio.primaryBytes), toHex(pattern(101, 2)));
    EXPECT_EQ(toHex(audio.previous, audio.previousBytes), toHex(pattern(96, 1)));
}

TEST(ScreenWire, RefusesSoundThatClaimsMoreThanItHolds) {
    AudioHeader audio;
    Bytes bytes = screen_sender::audio(5, 0, 0, pattern(10, 0));
    bytes[3] = 11;
    EXPECT_FALSE(decodeAudio(bytes.data(), bytes.size(), audio));
    bytes[3] = 0;
    EXPECT_FALSE(decodeAudio(bytes.data(), bytes.size(), audio));
}

TEST(ScreenWire, ReadsOnlyWholeMessagesAndIgnoresWhatFollowsThem) {
    Pong pong;
    Idle idle;
    uint8_t reason = 0;
    Bytes bytes = screen_sender::pong(1, 2, 3, 4);
    EXPECT_FALSE(decodePong(bytes.data(), bytes.size() - 1, pong));
    bytes.push_back(9);
    EXPECT_TRUE(decodePong(bytes.data(), bytes.size(), pong));
    bytes = screen_sender::idle(0, 1, 2);
    EXPECT_FALSE(decodeIdle(bytes.data(), bytes.size() - 1, idle));
    bytes.push_back(9);
    EXPECT_TRUE(decodeIdle(bytes.data(), bytes.size(), idle));
    bytes = screen_sender::end(12);
    EXPECT_FALSE(decodeEnd(bytes.data(), bytes.size() - 1, reason));
    bytes.push_back(9);
    EXPECT_TRUE(decodeEnd(bytes.data(), bytes.size(), reason));
}

TEST(ScreenWire, PlansEveryVectorFrame) {
    for (const screen_vectors::Plan& v : screen_vectors::kPlans) {
        SCOPED_TRACE(v.frameBytes);
        ShardPlan plan;
        ASSERT_TRUE(planFrame(v.frameBytes, v.dataShards, plan));
        EXPECT_EQ(plan.shardBytes, v.shardSize);
        EXPECT_EQ(plan.blocks, v.blocks);
        ASSERT_EQ(v.blockData.size(), v.blocks);
        for (uint32_t b = 0; b < v.blocks; ++b) EXPECT_EQ(plan.blockDataShards(b), v.blockData[b]);
        uint32_t sum = 0;
        for (uint32_t i = 0; i < plan.dataShards; ++i) sum += plan.dataShardBytes(i);
        EXPECT_EQ(sum, v.frameBytes);
    }
}

TEST(ScreenWire, RefusesAPlanNoSenderCouldHaveCut) {
    ShardPlan plan;
    EXPECT_FALSE(planFrame(0, 1, plan));
    EXPECT_FALSE(planFrame(100, 0, plan));
    EXPECT_FALSE(planFrame(3, 4, plan));
    EXPECT_FALSE(planFrame(5, 4, plan));
    EXPECT_FALSE(planFrame(1413, 1, plan));
    EXPECT_FALSE(planFrame(MAX_FRAME_BYTES, 4097, plan));
}

TEST(ScreenWire, ReadsEveryShardOfEveryVectorFlight) {
    ASSERT_GE(sodium_init(), 0);
    const Bytes pairing = fromHex(screen_vectors::kPairingKey);
    const Bytes salt = fromHex(screen_vectors::kStreamSalt);
    for (const screen_vectors::Flight& v : screen_vectors::kFlights) {
        const bool isAes = std::string(v.aead) == "aes256gcm";
        if (isAes && !hasHardwareAes()) continue;
        SCOPED_TRACE(v.name);
        const screen_sender::Lane lane(pairing, salt, screen_vectors::kStreamId, isAes);
        const Bytes frame = pattern(v.frameBytes, v.seed);
        const screen_sender::CutFrame cut = screen_sender::cut(frame, v.shardLimit);
        ASSERT_EQ(cut.dataShards, v.dataShards);

        MediaSeal seal;
        ASSERT_TRUE(seal.arm(isAes ? MediaCipher::Aes256Gcm : MediaCipher::ChaCha20Poly1305,
                             deriveMediaKey(pairing.data(), pairing.size(), salt.data(),
                                            Direction::Down, screen_vectors::kStreamId),
                             screen_vectors::kStreamId));
        Bytes shards;
        Bytes datagrams;
        const uint32_t total = v.dataShards + v.parityShards;
        for (uint32_t n = 0; n < total; ++n) {
            const Bytes body = n < v.dataShards ? cut.data[n] : cut.parity(n - v.dataShards);
            const screen_sender::VideoFields fields{v.flags, v.frame, v.refFrame,
                                                    v.sendTimeUsBase + n * v.sendTimeUsStep,
                                                    v.captureAgeUs};
            Bytes datagram = lane.sealDown(v.firstPacketNumber + n,
                                           video(fields, cut, v.parityShards, n, body));
            shards.insert(shards.end(), body.begin(), body.end());
            datagrams.insert(datagrams.end(), datagram.begin(), datagram.end());
            if (n == 0) {
                EXPECT_EQ(toHex(datagram), v.firstDatagram);
            }
            if (n + 1 == total) {
                EXPECT_EQ(toHex(datagram), v.lastDatagram);
            }

            const uint8_t* opened = nullptr;
            size_t openedLen = 0;
            ASSERT_TRUE(seal.open(datagram.data(), datagram.size(), opened, openedLen));
            VideoHeader header;
            const uint8_t* shard = nullptr;
            size_t shardLen = 0;
            ASSERT_TRUE(decodeVideo(opened, openedLen, header, shard, shardLen));
            EXPECT_EQ(header.keyframe, (v.flags & 1U) != 0);
            EXPECT_FALSE(header.repair);
            EXPECT_EQ(header.frame, v.frame);
            EXPECT_EQ(header.refFrame, v.refFrame);
            EXPECT_EQ(header.frameBytes, v.frameBytes);
            EXPECT_EQ(header.dataShards, v.dataShards);
            EXPECT_EQ(header.parityShards, v.parityShards);
            EXPECT_EQ(header.shard, n);
            EXPECT_EQ(header.sendTimeUs, v.sendTimeUsBase + n * v.sendTimeUsStep);
            EXPECT_EQ(header.captureAgeUs, v.captureAgeUs);
            ASSERT_EQ(Bytes(shard, shard + shardLen), body);
        }
        EXPECT_EQ(screen_sender::sha256(shards), v.shardsSha256);
        EXPECT_EQ(screen_sender::sha256(datagrams), v.datagramsSha256);
    }
}

TEST(ScreenWire, ComparesCountersAcrossTheirWrap) {
    EXPECT_TRUE(isNewer32(1, 0xFFFFFFFFU));
    EXPECT_FALSE(isNewer32(0xFFFFFFFFU, 1));
    EXPECT_FALSE(isNewer32(5, 5));
}
