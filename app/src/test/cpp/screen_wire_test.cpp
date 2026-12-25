// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "screen_wire.h"

#include <gtest/gtest.h>

#include <algorithm>
#include <map>
#include <set>
#include <stdexcept>
#include <string>

#include "frame_store.h"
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

screen_sender::Lane vectorLane(const bool isAes) {
    return {fromHex(screen_vectors::kPairingKey), fromHex(screen_vectors::kStreamSalt),
            fromHex(screen_vectors::kViewerSalt), screen_vectors::kStreamId, isAes};
}

MediaKey vectorKey(const Direction direction) {
    PairingKey pairing;
    StreamSalt streamSalt{};
    ViewerSalt viewerSalt;
    const Bytes key = fromHex(screen_vectors::kPairingKey);
    const Bytes hosts = fromHex(screen_vectors::kStreamSalt);
    const Bytes viewers = fromHex(screen_vectors::kViewerSalt);
    std::copy(key.begin(), key.end(), pairing.data());
    std::copy(hosts.begin(), hosts.end(), streamSalt.begin());
    std::copy(viewers.begin(), viewers.end(), viewerSalt.data());
    return deriveMediaKey(pairing, streamSalt, viewerSalt, direction, screen_vectors::kStreamId);
}

const screen_vectors::Flight& flightOf(const screen_vectors::Repair& repair) {
    for (const screen_vectors::Flight& flight : screen_vectors::kFlights) {
        if (std::string(flight.name) == repair.flight) return flight;
    }
    throw std::out_of_range(repair.flight);
}

} // namespace

TEST(ScreenWire, WritesThePing) {
    Bytes out(PING_BYTES);
    ASSERT_EQ(encodePing(out.data(), 1, 0x0000000102030405ULL), out.size());
    EXPECT_EQ(toHex(out), inner("ping"));
}

TEST(ScreenWire, WritesTheProbeAnswer) {
    Bytes out(PROBE_ACK_BYTES);
    ASSERT_EQ(encodeProbeAck(out.data(), Probe{7, 0xE0E1E2E3E4E5E6E7ULL}, 1472), out.size());
    EXPECT_EQ(toHex(out), inner("probe-ack"));
    ASSERT_EQ(encodeProbeAck(out.data(), Probe{0, 0xD0D1D2D3D4D5D6D7ULL}, 40), out.size());
    EXPECT_EQ(toHex(out), inner("probe-ack-small"));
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
    r.echoArrivalUs = 20000603;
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
    r.echoArrivalUs = 0x00000203U;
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
    unseen.echoArrivalUs = 15041200;
    unseen.holdUs = 20;
    unseen.maxLossRun = 2;
    unseen.gapFrame = 1;
    EXPECT_EQ(toHex(out.data(), encodeReport(out.data(), unseen)), inner("report-gap-unseen"));

    // What a report says of an echo when nobody set one.
    Report nothingToEcho;
    nothingToEcho.needKeyframe = true;
    nothingToEcho.highestPacket = 1;
    nothingToEcho.receivedPackets = 2;
    EXPECT_EQ(toHex(out.data(), encodeReport(out.data(), nothingToEcho)),
              inner("report-nothing-to-echo"));

    Report behind;
    behind.behind = true;
    behind.ackFrame = 1196;
    behind.ackMask = 0xFFFFFFFFU;
    behind.highestFrame = 1200;
    behind.highestPacket = 71000;
    behind.receivedPackets = 70990;
    behind.echoSendTimeUs = 5033000;
    behind.echoArrivalUs = 20034000;
    behind.holdUs = 900;
    behind.pipelineUs = 41000;
    behind.decode10us = 2150;
    behind.timingCount = 2;
    behind.timings[0] = timing(1200, 20000123, 480, 34);
    behind.timings[1] = timing(1199, 19983456, 70000, 31);
    EXPECT_EQ(toHex(out.data(), encodeReport(out.data(), behind)), inner("report-behind"));

    Report slowest;
    slowest.behind = true;
    slowest.ackFrame = 1190;
    slowest.ackMask = 0xFFFFFFFFU;
    slowest.highestFrame = 1200;
    slowest.highestPacket = 72000;
    slowest.receivedPackets = 71990;
    slowest.echoSendTimeUs = 5049000;
    slowest.echoArrivalUs = 20050100;
    slowest.holdUs = 40;
    slowest.pipelineUs = saturate16(70000);
    slowest.decode10us = saturate16(70000);
    EXPECT_EQ(toHex(out.data(), encodeReport(out.data(), slowest)), inner("report-slowest-decode"));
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

    Probe probe{9, 0};
    const Bytes small = fromHex(inner("probe-small"));
    ASSERT_TRUE(decodeProbe(small.data(), small.size(), probe));
    EXPECT_EQ(probe.probeId, 0);
    EXPECT_EQ(probe.token, 0xD0D1D2D3D4D5D6D7ULL);
    const Bytes padded = fromHex(inner("probe-1472"));
    ASSERT_TRUE(decodeProbe(padded.data(), padded.size(), probe));
    EXPECT_EQ(probe.probeId, 7);
    EXPECT_EQ(probe.token, 0xE0E1E2E3E4E5E6E7ULL);
    EXPECT_FALSE(decodeProbe(small.data(), small.size() - 1, probe));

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
    for (const screen_vectors::Flight& v : screen_vectors::kFlights) {
        const bool isAes = std::string(v.aead) == "aes256gcm";
        if (isAes && !hasHardwareAes()) continue;
        SCOPED_TRACE(v.name);
        const screen_sender::Lane lane = vectorLane(isAes);
        const Bytes frame = pattern(v.frameBytes, v.seed);
        const screen_sender::CutFrame cut = screen_sender::cut(frame, v.shardLimit);
        ASSERT_EQ(cut.dataShards, v.dataShards);

        MediaSeal seal;
        ASSERT_TRUE(seal.arm(isAes ? MediaCipher::Aes256Gcm : MediaCipher::ChaCha20Poly1305,
                             vectorKey(Direction::Down), screen_vectors::kStreamId));
        Bytes shards;
        Bytes datagrams;
        const uint32_t total = v.dataShards + v.parityShards;
        for (uint32_t n = 0; n < total; ++n) {
            const Bytes body = n < v.dataShards ? cut.data[n] : cut.parity(n - v.dataShards);
            const screen_sender::VideoFields fields{v.flags, v.frame, v.refFrame,
                                                    v.sendTimeUsBase + n * v.sendTimeUsStep,
                                                    v.captureAgeUs};
            Bytes datagram =
                lane.sealDown(v.firstPacketNumber + n, video(fields, cut, v.parityShards, n, body));
            shards.insert(shards.end(), body.begin(), body.end());
            datagrams.insert(datagrams.end(), datagram.begin(), datagram.end());
            if (n == 0) { EXPECT_EQ(toHex(datagram), v.firstDatagram); }
            if (n + 1 == total) { EXPECT_EQ(toHex(datagram), v.lastDatagram); }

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

// The report asks for what each block lacks, and the shards that answer it finish the frame.
TEST(ScreenWire, TheShardsThatAnswerAReportFinishTheFrame) {
    ASSERT_GE(sodium_init(), 0);
    for (const screen_vectors::Repair& v : screen_vectors::kRepairs) {
        SCOPED_TRACE(v.name);
        const bool isAes = std::string(v.aead) == "aes256gcm";
        if (isAes && !hasHardwareAes()) continue;
        const screen_vectors::Flight& flight = flightOf(v);
        const auto report = screen_sender::readReport(fromHex(v.report));
        ASSERT_TRUE(report && report->gap);
        EXPECT_EQ(report->gapFrame, flight.frame);
        EXPECT_EQ(toHex(vectorLane(isAes).sealUp(v.reportPacketNumber, fromHex(v.report))),
                  v.reportDatagram);

        const Bytes frame = pattern(flight.frameBytes, flight.seed);
        const screen_sender::CutFrame cut = screen_sender::cut(frame, flight.shardLimit);
        FrameStore store(MAX_FRAME_BYTES);
        if (flight.refFrame != 0) {
            const Bytes key = pattern(100, 0);
            VideoHeader header;
            header.keyframe = true;
            header.frame = flight.refFrame;
            header.frameBytes = 100;
            header.dataShards = 1;
            ASSERT_EQ(store.place(header, key.data(), key.size(), 0), Placed::Completed);
            ReadyFrame ready;
            ASSERT_TRUE(store.nextReady(ready));
        }
        const auto place = [&](const screen_sender::Bytes& datagram) {
            Bytes bytes = datagram;
            MediaSeal seal;
            EXPECT_TRUE(seal.arm(isAes ? MediaCipher::Aes256Gcm : MediaCipher::ChaCha20Poly1305,
                                 vectorKey(Direction::Down), screen_vectors::kStreamId));
            const uint8_t* opened = nullptr;
            size_t openedLen = 0;
            EXPECT_TRUE(seal.open(bytes.data(), bytes.size(), opened, openedLen));
            VideoHeader header;
            const uint8_t* shard = nullptr;
            size_t shardLen = 0;
            EXPECT_TRUE(decodeVideo(opened, openedLen, header, shard, shardLen));
            EXPECT_EQ(header.parityShards, flight.parityShards);
            return store.place(header, shard, shardLen, 1);
        };
        // As much of the flight as leaves each block short of what the report says. A report that
        // names no block saw nothing of the frame.
        std::map<uint32_t, uint32_t> toLose;
        for (uint32_t b = 0; b < report->needed.size(); ++b) toLose[b] = report->needed[b];
        const bool sawNothing = report->needed.empty();
        for (uint32_t s = 0; s < cut.dataShards && !sawNothing; ++s) {
            uint32_t& lose = toLose[s % cut.blocks];
            if (lose != 0) {
                --lose;
                continue;
            }
            const screen_sender::VideoFields fields{flight.flags, flight.frame, flight.refFrame, 0,
                                                    0};
            place(vectorLane(isAes).sealDown(
                1000 + s, video(fields, cut, flight.parityShards, s, cut.data[s])));
        }
        Placed last = Placed::Ignored;
        for (const screen_vectors::RepairShard& shard : v.shards) {
            EXPECT_EQ(shard.shard, cut.dataShards + shard.row * cut.blocks + shard.block);
            last = place(fromHex(shard.datagram));
        }
        EXPECT_EQ(last, Placed::Completed);
        ReadyFrame ready;
        ASSERT_TRUE(store.nextReady(ready));
        EXPECT_EQ(Bytes(ready.bytes, ready.bytes + ready.len), frame);
    }
}

TEST(ScreenWire, ComparesCountersAcrossTheirWrap) {
    EXPECT_TRUE(isNewer32(1, 0xFFFFFFFFU));
    EXPECT_FALSE(isNewer32(0xFFFFFFFFU, 1));
    EXPECT_FALSE(isNewer32(5, 5));
}
