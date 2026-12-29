// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <vector>

// Pure host-testable GameStream / Sunshine / Apollo / Wolf RTP video packet parser, systematic
// Vandermonde GF(2^8) Reed-Solomon parity builder, and zero-alloc-steady-state video reassembler.
namespace dish_moonlight {

inline constexpr size_t RTP_BASE_HEADER_BYTES = 12;
inline constexpr size_t NV_VIDEO_PACKET_BYTES = 16;
inline constexpr size_t NV_FRAME_HEADER_BYTES = 8;
inline constexpr size_t MAX_VIDEO_FEC_BLOCKS = 4;
inline constexpr size_t MAX_VIDEO_SHARDS_PER_BLOCK = 255;
inline constexpr size_t MAX_VIDEO_PARITY_SHARDS = 64;
inline constexpr size_t MAX_VIDEO_SHARD_BYTES = 1500;
inline constexpr size_t PING_PAYLOAD_BYTES = 16;

inline constexpr uint8_t NV_FLAG_CONTAINS_PIC_DATA = 0x01;
inline constexpr uint8_t NV_FLAG_EOF = 0x02;
inline constexpr uint8_t NV_FLAG_SOF = 0x04;

struct VideoPacketHeader {
    uint16_t rtpSeq = 0;
    uint32_t streamPacketIndex = 0;
    uint32_t frameIndex = 0;
    uint8_t flags = 0;
    uint8_t multiFecFlags = 0;
    uint8_t blockIndex = 0;
    uint8_t lastBlockIndex = 0;
    uint16_t shardIndex = 0;
    uint16_t dataShards = 0;
    uint8_t fecPercent = 0;
    size_t nvOffset = 0;
    size_t payloadOffset = 0;
};

// Parses RTP + 16-byte NV_VIDEO_PACKET header. Returns false if packet is malformed or too short.
bool parseVideoPacketHeader(const uint8_t* packet, size_t len, VideoPacketHeader& out) noexcept;

// Builds a 20-byte Sunshine/Wolf NAT hole-punch ping ([16B pingPayload][u32 LE seq]).
void buildNatPing(const uint8_t pingPayload[PING_PAYLOAD_BYTES], uint32_t seq,
                  uint8_t out[PING_PAYLOAD_BYTES + 4]) noexcept;

// Detects keyframe bit from NV 8-byte frame header or H.264/HEVC/AV1 bitstream prefix.
bool detectKeyframe(const uint8_t* payload, size_t len, uint8_t codecCode,
                    bool hasFrameHeader) noexcept;

// Computes the systematic Vandermonde parity submatrix `P = V_bot * V_top^{-1}` over GF(2^8)
// (primitive polynomial 0x11D, evaluation points 0 .. dataShards + parityShards - 1).
// Writes `parityShards * dataShards` bytes into `outParity` (row-major: row `r` at `r * k + c`).
bool buildSystematicVandermondeParity(uint16_t dataShards, uint16_t parityShards,
                                      uint8_t* outParity) noexcept;

struct VideoFrameOutput {
    uint32_t frameIndex = 0;
    bool keyframe = false;
    bool repaired = false;
    const uint8_t* bytes = nullptr;
    size_t len = 0;
};

struct LossFeedback {
    bool hasLoss = false;
    bool needsIdr = false;
    uint32_t startFrame = 0;
    uint32_t endFrame = 0;
    uint32_t lastCompleteFrame = 0;
    uint32_t framesLost = 0;
    uint32_t framesRepaired = 0;
};

// Reassembles GameStream / Sunshine / Apollo / Wolf multi-FEC video frames over GF(2^8) using
// systematic Vandermonde Reed-Solomon, a 2-slot active-frame window to tolerate minor inter-frame
// UDP reordering, non-destructive scratch buffers, and optional direct-into-caller assembly.
// Pure host-testable C++; all shard buffers allocated once up front.
class MoonlightVideoReassembler {
  public:
    // When `allocateInternalAssembly` is false, callers supply their own destination buffer via
    // `pushPacketInto(...)`, avoiding redundant frame-size allocations and copies.
    explicit MoonlightVideoReassembler(uint8_t codecCode = 0,
                                       uint32_t maxFrameBytes = 1024U * 1024U,
                                       bool allocateInternalAssembly = true);

    void setCodec(uint8_t codecCode) noexcept { codecCode_ = codecCode; }
    void reset() noexcept;

    // Feeds one UDP datagram from port 47998 and assembles completed frames into internal storage.
    bool pushPacket(const uint8_t* packet, size_t len, VideoFrameOutput& out) noexcept;

    // Feeds one UDP datagram and assembles completed frames directly into `dstBuf[0..dstCap)` with
    // zero intermediate copy.
    bool pushPacketInto(const uint8_t* packet, size_t len, uint8_t* dstBuf, size_t dstCap,
                        VideoFrameOutput& out) noexcept;

    LossFeedback pollLossFeedback() noexcept;

    uint64_t framesCompleted() const noexcept { return framesCompleted_; }
    uint64_t framesLost() const noexcept { return framesLost_; }
    uint64_t framesRepaired() const noexcept { return framesRepaired_; }

  private:
    static constexpr size_t ACTIVE_WINDOW_SLOTS = 2;

    struct FecBlock {
        uint16_t dataShards = 0;
        uint16_t dataReceived = 0;
        uint16_t parityReceived = 0;
        uint16_t shardLen = 0;
        bool completed = false;
        bool repaired = false;
        std::array<bool, MAX_VIDEO_SHARDS_PER_BLOCK> seen{};
        std::array<uint16_t, MAX_VIDEO_SHARDS_PER_BLOCK> shardLengths{};
        std::array<uint8_t, MAX_VIDEO_PARITY_SHARDS> parityRows{};
        std::array<uint16_t, MAX_VIDEO_PARITY_SHARDS> parityLengths{};
        std::vector<uint8_t> dataBuf;
        std::vector<uint8_t> parityBuf;
    };

    struct FrameSlot {
        bool active = false;
        uint32_t frameIndex = 0;
        uint8_t lastBlockIndex = 0;
        std::array<FecBlock, MAX_VIDEO_FEC_BLOCKS> blocks;

        void clearBlocks(uint8_t lastBlock) noexcept;
    };

    void recordLossRange(uint32_t firstLost, uint32_t lastLost) noexcept;
    FrameSlot* findOrOpenFrameSlot(uint32_t frameIndex, uint8_t lastBlockIndex) noexcept;
    bool ensureParityMatrix(uint16_t dataShards, uint16_t neededParityRows) noexcept;
    bool tryCompleteBlock(FecBlock& block) noexcept;
    bool reconstructBlock(FecBlock& block) noexcept;
    bool assembleFrame(FrameSlot& slot, uint8_t* dstBuf, size_t dstCap,
                       VideoFrameOutput& out) noexcept;

    uint8_t codecCode_ = 0;
    uint32_t maxFrameBytes_ = 1024U * 1024U;
    uint32_t lastCompletedFrame_ = 0;
    uint32_t highestSeenFrame_ = 0;
    bool haveSeenAny_ = false;
    bool haveCompletedAny_ = false;
    bool pendingLoss_ = false;
    bool pendingIdr_ = false;
    uint32_t lossStartFrame_ = 0;
    uint32_t lossEndFrame_ = 0;
    uint64_t framesCompleted_ = 0;
    uint64_t framesLost_ = 0;
    uint64_t framesRepaired_ = 0;
    std::array<FrameSlot, ACTIVE_WINDOW_SLOTS> frameSlots_;
    std::unique_ptr<uint8_t[]> assembled_;
    size_t assembledCap_ = 0;

    // Pre-allocated non-destructive RS reconstruction workspace and cached Vandermonde parity
    // matrix (allocated once in ctor; zero allocations on hot path).
    std::vector<uint8_t> reconstructScratch_;
    std::vector<uint8_t> parityMatrix_;
    uint16_t cachedMatrixK_ = 0;
    uint16_t cachedMatrixM_ = 0;
};

} // namespace dish_moonlight
