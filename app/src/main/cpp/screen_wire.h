// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.
//
// The media lane's bytes, as the satellite's contract writes them (docs/contract.md, "Screen, sound
// and apps"): what travels inside a sealed datagram, and how a frame is cut into shards. Pure and
// big-endian throughout. A decoder here answers false for bytes that cannot be the message, and
// ignores what follows the fields it knows where the contract says to.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

#include "bits.h"

namespace dish_screen {

inline constexpr uint8_t KIND_VIDEO = 0x01;
inline constexpr uint8_t KIND_AUDIO = 0x02;
inline constexpr uint8_t KIND_PROBE = 0x03;
inline constexpr uint8_t KIND_PONG = 0x04;
inline constexpr uint8_t KIND_IDLE = 0x05;
inline constexpr uint8_t KIND_END = 0x06;
inline constexpr uint8_t KIND_PING = 0x81;
inline constexpr uint8_t KIND_REPORT = 0x82;
inline constexpr uint8_t KIND_PROBE_ACK = 0x83;

inline constexpr uint8_t VIDEO_KEYFRAME = 0x01;
inline constexpr uint8_t VIDEO_REPAIR = 0x02;
inline constexpr uint8_t AUDIO_REDUNDANT = 0x01;
inline constexpr uint8_t REPORT_GAP = 0x01;
inline constexpr uint8_t REPORT_NEED_KEYFRAME = 0x02;
inline constexpr uint8_t REPORT_BEHIND = 0x04;
inline constexpr uint8_t IDLE_CANNOT_CAPTURE = 0x01;

inline constexpr size_t CLEAR_HEADER_BYTES = 12;
inline constexpr size_t TAG_BYTES = 16;
inline constexpr size_t MAX_DATAGRAM_BYTES = 1472;
inline constexpr size_t MIN_DATAGRAM_BYTES = CLEAR_HEADER_BYTES + TAG_BYTES + 1;
inline constexpr size_t MAX_INNER_BYTES = MAX_DATAGRAM_BYTES - CLEAR_HEADER_BYTES - TAG_BYTES;

inline constexpr size_t VIDEO_HEADER_BYTES = 32;
inline constexpr size_t AUDIO_HEADER_BYTES = 16;
inline constexpr size_t MAX_SHARD_BYTES = MAX_INNER_BYTES - VIDEO_HEADER_BYTES;
inline constexpr size_t MAX_SOUND_PACKET_BYTES = MAX_INNER_BYTES - AUDIO_HEADER_BYTES;
inline constexpr size_t PROBE_HEADER_BYTES = 12;
inline constexpr size_t PONG_BYTES = 32;
inline constexpr size_t IDLE_BYTES = 12;
inline constexpr size_t END_BYTES = 4;
inline constexpr size_t PING_BYTES = 16;
inline constexpr size_t PROBE_ACK_BYTES = 14;

inline constexpr uint32_t MAX_DATA_SHARDS = 4096;
inline constexpr uint32_t MAX_BLOCK_DATA_SHARDS = 128;
inline constexpr uint32_t MAX_BLOCKS = MAX_DATA_SHARDS / MAX_BLOCK_DATA_SHARDS;
// Every row of a block of one data shard: the last row number is 255 - k.
inline constexpr uint32_t MAX_PARITY_ROWS = 255;
// 4096 shards of 1,140 bytes, the size a frame starts out cut to.
inline constexpr uint32_t MAX_FRAME_BYTES = 4669440;

inline constexpr size_t MAX_TIMINGS = 4;
inline constexpr size_t REPORT_FIXED_BYTES = 40;
inline constexpr size_t REPORT_TIMING_BYTES = 12;
inline constexpr size_t MAX_REPORT_BYTES =
    REPORT_FIXED_BYTES + MAX_TIMINGS * REPORT_TIMING_BYTES + 4 + MAX_BLOCKS;

// How a frame is cut. Shard s of `dataShards` belongs to block s mod blocks at position s div
// blocks; parity shard p follows the same walk as row p div blocks.
struct ShardPlan {
    uint32_t frameBytes = 0;
    uint32_t dataShards = 0;
    uint32_t shardBytes = 0;
    uint32_t blocks = 0;

    constexpr uint32_t blockDataShards(const uint32_t block) const noexcept {
        return dataShards / blocks + (block < dataShards % blocks ? 1U : 0U);
    }
    // Only the last data shard may be short.
    constexpr uint32_t dataShardBytes(const uint32_t shard) const noexcept {
        const bool isLast = shard + 1U == dataShards;
        return isLast ? frameBytes - shard * shardBytes : shardBytes;
    }
};

constexpr uint32_t ceilDiv(const uint32_t a, const uint32_t b) noexcept {
    return a / b + (a % b != 0U ? 1U : 0U);
}

// The plan a frame of this size has once its number of data shards is known, which a datagram says.
// False for a pair no sender could have cut.
constexpr bool planFrame(const uint32_t frameBytes, const uint32_t dataShards,
                         ShardPlan& out) noexcept {
    if (dataShards == 0U || dataShards > MAX_DATA_SHARDS || frameBytes < dataShards) return false;
    const uint32_t shardBytes = ceilDiv(frameBytes, dataShards);
    // A cut that leaves its last shard empty is no cut: ceil(frameBytes / shardBytes) names fewer.
    if (shardBytes > MAX_SHARD_BYTES || ceilDiv(frameBytes, shardBytes) != dataShards) return false;
    out = ShardPlan{frameBytes, dataShards, shardBytes, ceilDiv(dataShards, MAX_BLOCK_DATA_SHARDS)};
    return true;
}

struct VideoHeader {
    bool keyframe = false;
    bool repair = false;
    uint32_t frame = 0;
    uint32_t refFrame = 0;
    uint32_t frameBytes = 0;
    uint16_t dataShards = 0;
    uint16_t parityShards = 0;
    uint16_t shard = 0;
    uint32_t sendTimeUs = 0;
    uint32_t captureAgeUs = 0;
};

// `body` receives the shard, the rest of the datagram.
inline bool decodeVideo(const uint8_t* inner, const size_t len, VideoHeader& out,
                        const uint8_t*& body, size_t& bodyLen) noexcept {
    namespace b = dish_bits;
    if (len <= VIDEO_HEADER_BYTES || inner[0] != KIND_VIDEO) return false;
    out.keyframe = b::anyBit(inner[1], VIDEO_KEYFRAME);
    out.repair = b::anyBit(inner[1], VIDEO_REPAIR);
    out.frame = b::loadBe32(inner + 4);
    out.refFrame = b::loadBe32(inner + 8);
    out.frameBytes = b::loadBe32(inner + 12);
    out.dataShards = b::loadBe16(inner + 16);
    out.parityShards = b::loadBe16(inner + 18);
    out.shard = b::loadBe16(inner + 20);
    out.sendTimeUs = b::loadBe32(inner + 24);
    out.captureAgeUs = b::loadBe32(inner + 28);
    body = inner + VIDEO_HEADER_BYTES;
    bodyLen = len - VIDEO_HEADER_BYTES;
    return out.frame != 0U;
}

struct AudioHeader {
    uint32_t seq = 0;
    uint32_t sendTimeUs = 0;
    uint32_t captureAgeUs = 0;
    const uint8_t* primary = nullptr;
    size_t primaryBytes = 0;
    // The packet of seq - 1; empty when the datagram carries no copy.
    const uint8_t* previous = nullptr;
    size_t previousBytes = 0;
};

inline bool decodeAudio(const uint8_t* inner, const size_t len, AudioHeader& out) noexcept {
    namespace b = dish_bits;
    if (len <= AUDIO_HEADER_BYTES || inner[0] != KIND_AUDIO) return false;
    const size_t primaryBytes = b::loadBe16(inner + 2);
    const size_t packets = len - AUDIO_HEADER_BYTES;
    if (primaryBytes == 0 || primaryBytes > packets) return false;
    out.seq = b::loadBe32(inner + 4);
    out.sendTimeUs = b::loadBe32(inner + 8);
    out.captureAgeUs = b::loadBe32(inner + 12);
    out.primary = inner + AUDIO_HEADER_BYTES;
    out.primaryBytes = primaryBytes;
    const bool hasCopy = b::anyBit(inner[1], AUDIO_REDUNDANT) && packets > primaryBytes;
    out.previous = hasCopy ? out.primary + primaryBytes : nullptr;
    out.previousBytes = hasCopy ? packets - primaryBytes : 0;
    return out.seq != 0U;
}

struct Pong {
    uint32_t seq = 0;
    uint64_t clientTimeUs = 0;
    uint64_t hostReceiveUs = 0;
    uint64_t hostSendUs = 0;
};

inline bool decodePong(const uint8_t* inner, const size_t len, Pong& out) noexcept {
    if (len < PONG_BYTES || inner[0] != KIND_PONG) return false;
    out.seq = dish_bits::loadBe32(inner + 4);
    out.clientTimeUs = dish_bits::loadBe64(inner + 8);
    out.hostReceiveUs = dish_bits::loadBe64(inner + 16);
    out.hostSendUs = dish_bits::loadBe64(inner + 24);
    return true;
}

struct Idle {
    bool cannotCapture = false;
    uint32_t newestFrame = 0;
    uint32_t sendTimeUs = 0;
};

inline bool decodeIdle(const uint8_t* inner, const size_t len, Idle& out) noexcept {
    if (len < IDLE_BYTES || inner[0] != KIND_IDLE) return false;
    out.cannotCapture = inner[1] == IDLE_CANNOT_CAPTURE;
    out.newestFrame = dish_bits::loadBe32(inner + 4);
    out.sendTimeUs = dish_bits::loadBe32(inner + 8);
    return true;
}

struct Probe {
    uint16_t probeId = 0;
    // Given back as it came: it is how the PC knows that this address hears it.
    uint64_t token = 0;
};

inline bool decodeProbe(const uint8_t* inner, const size_t len, Probe& out) noexcept {
    if (len < PROBE_HEADER_BYTES || inner[0] != KIND_PROBE) return false;
    out.probeId = dish_bits::loadBe16(inner + 2);
    out.token = dish_bits::loadBe64(inner + 4);
    return true;
}

inline bool decodeEnd(const uint8_t* inner, const size_t len, uint8_t& reason) noexcept {
    if (len < END_BYTES || inner[0] != KIND_END) return false;
    reason = inner[1];
    return true;
}

inline size_t encodePing(uint8_t* out, const uint32_t seq, const uint64_t clientTimeUs) noexcept {
    out[0] = KIND_PING;
    out[1] = out[2] = out[3] = 0;
    dish_bits::storeBe32(out + 4, seq);
    dish_bits::storeBe64(out + 8, clientTimeUs);
    return PING_BYTES;
}

inline size_t encodeProbeAck(uint8_t* out, const Probe& probe,
                             const uint16_t datagramBytes) noexcept {
    out[0] = KIND_PROBE_ACK;
    out[1] = 0;
    dish_bits::storeBe16(out + 2, probe.probeId);
    dish_bits::storeBe16(out + 4, datagramBytes);
    dish_bits::storeBe64(out + 6, probe.token);
    return PROBE_ACK_BYTES;
}

struct FrameTiming {
    uint32_t frame = 0;
    uint32_t firstArrivalUs = 0;
    uint16_t spanUs = 0;
    uint16_t packets = 0;
};

// A 16-bit time or count at its largest says "at least this much", and in holdUs "none".
inline constexpr uint16_t AT_LEAST = 0xFFFF;

struct Report {
    bool needKeyframe = false;
    bool behind = false;
    uint32_t ackFrame = 0;
    uint32_t ackMask = 0;
    uint32_t highestFrame = 0;
    uint32_t highestPacket = 0;
    uint32_t receivedPackets = 0;
    uint32_t echoSendTimeUs = 0;
    uint32_t echoArrivalUs = 0;
    uint16_t holdUs = AT_LEAST;
    uint16_t maxLossRun = 0;
    uint16_t pipelineUs = 0;
    uint16_t decode10us = 0;
    uint8_t timingCount = 0;
    std::array<FrameTiming, MAX_TIMINGS> timings{};
    // 0 for none. `needed` holds how many more shards each block wants; neededCount 0 beside a gap
    // says nothing of that frame ever arrived.
    uint32_t gapFrame = 0;
    uint8_t neededCount = 0;
    std::array<uint8_t, MAX_BLOCKS> needed{};
};

// `out` holds at least MAX_REPORT_BYTES. Returns the length.
inline size_t encodeReport(uint8_t* out, const Report& r) noexcept {
    namespace b = dish_bits;
    const bool hasGap = r.gapFrame != 0U;
    const uint32_t flags = (hasGap ? b::u32(REPORT_GAP) : 0U) |
                           (r.needKeyframe ? b::u32(REPORT_NEED_KEYFRAME) : 0U) |
                           (r.behind ? b::u32(REPORT_BEHIND) : 0U);
    out[0] = KIND_REPORT;
    out[1] = b::lowByte(flags);
    out[2] = r.timingCount;
    out[3] = hasGap ? r.neededCount : uint8_t{0};
    b::storeBe32(out + 4, r.ackFrame);
    b::storeBe32(out + 8, r.ackMask);
    b::storeBe32(out + 12, r.highestFrame);
    b::storeBe32(out + 16, r.highestPacket);
    b::storeBe32(out + 20, r.receivedPackets);
    b::storeBe32(out + 24, r.echoSendTimeUs);
    b::storeBe32(out + 28, r.echoArrivalUs);
    b::storeBe16(out + 32, r.holdUs);
    b::storeBe16(out + 34, r.maxLossRun);
    b::storeBe16(out + 36, r.pipelineUs);
    b::storeBe16(out + 38, r.decode10us);
    size_t at = REPORT_FIXED_BYTES;
    for (size_t i = 0; i < r.timingCount; ++i) {
        b::storeBe32(out + at, r.timings[i].frame);
        b::storeBe32(out + at + 4, r.timings[i].firstArrivalUs);
        b::storeBe16(out + at + 8, r.timings[i].spanUs);
        b::storeBe16(out + at + 10, r.timings[i].packets);
        at += REPORT_TIMING_BYTES;
    }
    if (!hasGap) return at;
    b::storeBe32(out + at, r.gapFrame);
    at += 4;
    for (size_t i = 0; i < r.neededCount; ++i) out[at++] = r.needed[i];
    return at;
}

// The report's 16-bit times and counts stop at their largest value rather than wrapping.
constexpr uint16_t saturate16(const uint64_t v) noexcept {
    return v > AT_LEAST ? AT_LEAST : static_cast<uint16_t>(v);
}

// Whether `a` is newer than `b`, both counted modulo 2^32.
constexpr bool isNewer32(const uint32_t a, const uint32_t b) noexcept {
    return a != b && a - b < 0x80000000U;
}

} // namespace dish_screen
