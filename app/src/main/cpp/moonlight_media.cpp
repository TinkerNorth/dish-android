// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "moonlight_media.h"

#include <algorithm>
#include <cstring>
#include <mutex>
#include <utility>

#include "bits.h"
#include "gf256.h"
#include "log_port.h"

#ifdef __linux__
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>

#include "viewer_thread.h"
#endif

namespace dish_moonlight {

namespace {

constexpr uint8_t CODEC_H264 = 0;
constexpr uint8_t CODEC_HEVC = 1;
constexpr uint8_t CODEC_AV1 = 2;

bool startsWithAnnexB(const uint8_t* p, const size_t len) noexcept {
    return len >= 4 && p[0] == 0x00 && p[1] == 0x00 &&
           ((p[2] == 0x00 && p[3] == 0x01) || p[2] == 0x01);
}

bool detectAnnexBKeyframe(const uint8_t* p, const size_t len, const uint8_t codecCode) noexcept {
    size_t i = 0;
    while (i + 4 < len) {
        size_t scLen = 0;
        if (p[i] == 0x00 && p[i + 1] == 0x00 && p[i + 2] == 0x00 && p[i + 3] == 0x01) {
            scLen = 4;
        } else if (p[i] == 0x00 && p[i + 1] == 0x00 && p[i + 2] == 0x01) {
            scLen = 3;
        }
        if (scLen > 0 && i + scLen < len) {
            const uint8_t nal = p[i + scLen];
            if (codecCode == CODEC_H264) {
                const auto nalType = static_cast<uint8_t>(static_cast<uint32_t>(nal) & 0x1FU);
                if (nalType == 5U || nalType == 7U) return true;
            } else if (codecCode == CODEC_HEVC) {
                const auto nalType =
                    static_cast<uint8_t>((static_cast<uint32_t>(nal) >> 1U) & 0x3FU);
                if (nalType == 19U || nalType == 20U || nalType == 32U || nalType == 33U ||
                    nalType == 34U) {
                    return true;
                }
            }
            i += scLen;
            continue;
        }
        ++i;
    }
    return false;
}

uint8_t gfPow(const uint8_t base, const uint16_t exp) noexcept {
    if (exp == 0U) return 1;
    if (base == 0U) return 0;
    uint8_t result = 1;
    uint8_t factor = base;
    uint16_t e = exp;
    while (e > 0U) {
        if ((static_cast<uint32_t>(e) & 1U) != 0U) result = dish_gf::mul(result, factor);
        factor = dish_gf::mul(factor, factor);
        e >>= 1U;
    }
    return result;
}

} // namespace

bool buildSystematicVandermondeParity(const uint16_t dataShards, const uint16_t parityShards,
                                      uint8_t* outParity) noexcept {
    if (dataShards == 0U || parityShards == 0U || outParity == nullptr) return false;
    if (static_cast<uint32_t>(dataShards) + static_cast<uint32_t>(parityShards) > 256U) {
        return false;
    }
    if (dataShards > MAX_VIDEO_SHARDS_PER_BLOCK || parityShards > MAX_VIDEO_PARITY_SHARDS) {
        return false;
    }

    // Build top k x k Vandermonde block V_top (evaluation points 0 .. k-1) and invert it alongside
    // identity I_k via Gauss-Jordan over GF(2^8) (0x11D). Stack storage is bounded by k <= 255.
    const size_t k = dataShards;
    std::array<uint8_t, MAX_VIDEO_SHARDS_PER_BLOCK * MAX_VIDEO_SHARDS_PER_BLOCK> top{};
    std::array<uint8_t, MAX_VIDEO_SHARDS_PER_BLOCK * MAX_VIDEO_SHARDS_PER_BLOCK> inv{};
    for (size_t r = 0; r < k; ++r) {
        for (size_t c = 0; c < k; ++c) {
            top[r * k + c] = gfPow(static_cast<uint8_t>(r), static_cast<uint16_t>(c));
            inv[r * k + c] = r == c ? uint8_t{1} : uint8_t{0};
        }
    }

    for (size_t col = 0; col < k; ++col) {
        size_t pivot = col;
        while (pivot < k && top[pivot * k + col] == 0U) ++pivot;
        if (pivot == k) return false;
        if (pivot != col) {
            for (size_t c = 0; c < k; ++c) {
                std::swap(top[pivot * k + c], top[col * k + c]);
                std::swap(inv[pivot * k + c], inv[col * k + c]);
            }
        }
        const uint8_t invPivot = dish_gf::inverse(top[col * k + col]);
        if (invPivot != 1U) {
            for (size_t c = 0; c < k; ++c) {
                top[col * k + c] = dish_gf::mul(top[col * k + c], invPivot);
                inv[col * k + c] = dish_gf::mul(inv[col * k + c], invPivot);
            }
        }
        for (size_t r = 0; r < k; ++r) {
            if (r == col || top[r * k + col] == 0U) continue;
            const uint8_t factor = top[r * k + col];
            for (size_t c = 0; c < k; ++c) {
                top[r * k + c] ^= dish_gf::mul(top[col * k + c], factor);
                inv[r * k + c] ^= dish_gf::mul(inv[col * k + c], factor);
            }
        }
    }

    // Multiply bottom m x k Vandermonde block (points k .. k+m-1) by V_top^{-1}.
    for (size_t pRow = 0; pRow < parityShards; ++pRow) {
        const auto point = static_cast<uint8_t>(k + pRow);
        std::array<uint8_t, MAX_VIDEO_SHARDS_PER_BLOCK> vRow{};
        for (size_t j = 0; j < k; ++j) { vRow[j] = gfPow(point, static_cast<uint16_t>(j)); }
        for (size_t c = 0; c < k; ++c) {
            uint8_t acc = 0;
            for (size_t j = 0; j < k; ++j) { acc ^= dish_gf::mul(vRow[j], inv[j * k + c]); }
            outParity[pRow * k + c] = acc;
        }
    }
    return true;
}

bool parseVideoPacketHeader(const uint8_t* packet, const size_t len,
                            VideoPacketHeader& out) noexcept {
    if (packet == nullptr || len < RTP_BASE_HEADER_BYTES + NV_VIDEO_PACKET_BYTES) return false;
    const auto v = static_cast<uint8_t>((static_cast<uint32_t>(packet[0]) >> 6U) & 0x03U);
    if (v != 2U) return false;
    const auto csrcCount = static_cast<size_t>(static_cast<uint32_t>(packet[0]) & 0x0FU);
    size_t offset = RTP_BASE_HEADER_BYTES + csrcCount * size_t{4};
    // GameStream/Sunshine/Wolf sets the RTP extension bit (0x10) for its 4-byte fixed NV padding.
    if ((static_cast<uint32_t>(packet[0]) & 0x10U) != 0U) offset += size_t{4};
    if (offset + NV_VIDEO_PACKET_BYTES > len) return false;

    out.rtpSeq = dish_bits::loadBe16(packet + 2);
    out.nvOffset = offset;
    out.payloadOffset = offset + NV_VIDEO_PACKET_BYTES;

    const uint8_t* nv = packet + offset;
    out.streamPacketIndex = dish_bits::loadLe32(nv);
    out.frameIndex = dish_bits::loadLe32(nv + 4);
    out.flags = nv[8];
    out.multiFecFlags = nv[10];
    const uint8_t blocksByte = nv[11];
    out.blockIndex = static_cast<uint8_t>((static_cast<uint32_t>(blocksByte) >> 4U) & 0x03U);
    out.lastBlockIndex = static_cast<uint8_t>((static_cast<uint32_t>(blocksByte) >> 6U) & 0x03U);

    const uint32_t fecInfo = dish_bits::loadLe32(nv + 12);
    out.fecPercent = static_cast<uint8_t>((fecInfo >> 4U) & 0xFFU);
    out.shardIndex = static_cast<uint16_t>((fecInfo >> 12U) & 0x3FFU);
    out.dataShards = static_cast<uint16_t>((fecInfo >> 22U) & 0x3FFU);
    return true;
}

void buildNatPing(const uint8_t pingPayload[PING_PAYLOAD_BYTES], const uint32_t seq,
                  uint8_t out[PING_PAYLOAD_BYTES + 4]) noexcept {
    memcpy(out, pingPayload, PING_PAYLOAD_BYTES);
    dish_bits::storeLe32(out + PING_PAYLOAD_BYTES, seq);
}

bool detectKeyframe(const uint8_t* payload, const size_t len, const uint8_t codecCode,
                    const bool hasFrameHeader) noexcept {
    if (payload == nullptr || len == 0) return false;
    if (hasFrameHeader && len >= NV_FRAME_HEADER_BYTES && payload[3] == 2U) return true;
    const size_t scanLen = std::min<size_t>(len, 128);
    if (codecCode == CODEC_AV1) {
        // AV1 Sequence Header OBU (type 1) precedes every random-access keyframe.
        for (size_t i = 0; i < scanLen; ++i) {
            const auto obuType =
                static_cast<uint8_t>((static_cast<uint32_t>(payload[i]) >> 3U) & 0x0FU);
            if ((static_cast<uint32_t>(payload[i]) & 0x80U) == 0U && obuType == 1U) return true;
        }
        return false;
    }
    return detectAnnexBKeyframe(payload, scanLen, codecCode);
}

void MoonlightVideoReassembler::FrameSlot::clearBlocks(const uint8_t lastBlock) noexcept {
    lastBlockIndex = std::min<uint8_t>(lastBlock, MAX_VIDEO_FEC_BLOCKS - 1U);
    for (uint8_t bi = 0; bi <= lastBlockIndex; ++bi) {
        FecBlock& b = blocks[bi];
        b.dataShards = 0;
        b.dataReceived = 0;
        b.parityReceived = 0;
        b.shardLen = 0;
        b.completed = false;
        b.repaired = false;
        b.seen.fill(false);
    }
}

MoonlightVideoReassembler::MoonlightVideoReassembler(const uint8_t codecCode,
                                                     const uint32_t maxFrameBytes,
                                                     const bool allocateInternalAssembly)
    : codecCode_(codecCode), maxFrameBytes_(maxFrameBytes) {
    if (allocateInternalAssembly && maxFrameBytes_ > 0U) {
        assembled_.reset(new uint8_t[maxFrameBytes_]);
        assembledCap_ = maxFrameBytes_;
    }
    for (FrameSlot& slot : frameSlots_) {
        for (FecBlock& b : slot.blocks) {
            b.dataBuf.resize(MAX_VIDEO_SHARDS_PER_BLOCK * MAX_VIDEO_SHARD_BYTES);
            b.parityBuf.resize(MAX_VIDEO_PARITY_SHARDS * MAX_VIDEO_SHARD_BYTES);
        }
    }
    reconstructScratch_.resize(MAX_VIDEO_PARITY_SHARDS * MAX_VIDEO_SHARD_BYTES);
    parityMatrix_.resize(MAX_VIDEO_PARITY_SHARDS * MAX_VIDEO_SHARDS_PER_BLOCK);
}

void MoonlightVideoReassembler::reset() noexcept {
    haveSeenAny_ = false;
    haveCompletedAny_ = false;
    lastCompletedFrame_ = 0;
    highestSeenFrame_ = 0;
    pendingLoss_ = false;
    pendingIdr_ = false;
    for (FrameSlot& slot : frameSlots_) {
        slot.active = false;
        slot.frameIndex = 0;
        slot.clearBlocks(MAX_VIDEO_FEC_BLOCKS - 1U);
    }
}

void MoonlightVideoReassembler::recordLossRange(const uint32_t firstLost,
                                                const uint32_t lastLost) noexcept {
    if (lastLost < firstLost) return;
    framesLost_ += static_cast<uint64_t>(lastLost - firstLost) + 1ULL;
    if (!pendingLoss_) {
        pendingLoss_ = true;
        lossStartFrame_ = firstLost;
        lossEndFrame_ = lastLost;
    } else {
        lossStartFrame_ = std::min(lossStartFrame_, firstLost);
        lossEndFrame_ = std::max(lossEndFrame_, lastLost);
    }
    pendingIdr_ = true;
}

MoonlightVideoReassembler::FrameSlot*
MoonlightVideoReassembler::findOrOpenFrameSlot(const uint32_t frameIndex,
                                               const uint8_t lastBlockIndex) noexcept {
    // 1. Check if this frame is already open in our 2-slot active window (tolerates minor UDP
    //    inter-frame reordering without evicting the prior incomplete frame or sparking IDR).
    for (FrameSlot& slot : frameSlots_) {
        if (slot.active && slot.frameIndex == frameIndex) return &slot;
    }

    // Count completely unseen frames strictly between highestSeenFrame_ and frameIndex ONCE,
    // without double-counting active incomplete slots (those are counted only upon eviction).
    if (haveSeenAny_ && frameIndex > highestSeenFrame_ + 1U) {
        recordLossRange(highestSeenFrame_ + 1U, frameIndex - 1U);
    }
    if (!haveSeenAny_ || frameIndex > highestSeenFrame_) {
        highestSeenFrame_ = frameIndex;
        haveSeenAny_ = true;
    }

    // 2. Claim an inactive slot if one is available.
    for (FrameSlot& slot : frameSlots_) {
        if (!slot.active) {
            slot.active = true;
            slot.frameIndex = frameIndex;
            slot.clearBlocks(lastBlockIndex);
            return &slot;
        }
    }

    // 3. Both slots are occupied: if the incoming packet is older than both active frames, drop it.
    FrameSlot* oldest = &frameSlots_[0];
    for (size_t i = 1; i < ACTIVE_WINDOW_SLOTS; ++i) {
        if (frameSlots_[i].frameIndex < oldest->frameIndex) oldest = &frameSlots_[i];
    }
    if (frameIndex < oldest->frameIndex) return nullptr;

    // Evict the oldest incomplete slot and record it as lost exactly once.
    recordLossRange(oldest->frameIndex, oldest->frameIndex);
    oldest->active = true;
    oldest->frameIndex = frameIndex;
    oldest->clearBlocks(lastBlockIndex);
    return oldest;
}

bool MoonlightVideoReassembler::ensureParityMatrix(const uint16_t dataShards,
                                                   const uint16_t neededParityRows) noexcept {
    if (dataShards == 0U || neededParityRows == 0U || neededParityRows > MAX_VIDEO_PARITY_SHARDS) {
        return false;
    }
    if (cachedMatrixK_ == dataShards && cachedMatrixM_ >= neededParityRows) return true;
    if (!buildSystematicVandermondeParity(dataShards, neededParityRows, parityMatrix_.data())) {
        return false;
    }
    cachedMatrixK_ = dataShards;
    cachedMatrixM_ = neededParityRows;
    return true;
}

bool MoonlightVideoReassembler::reconstructBlock(FecBlock& block) noexcept {
    if (block.dataShards == 0U || block.shardLen == 0U) return false;
    std::array<uint16_t, MAX_VIDEO_SHARDS_PER_BLOCK> missing{};
    uint16_t missingCount = 0;
    for (uint16_t i = 0; i < block.dataShards; ++i) {
        if (!block.seen[i]) missing[missingCount++] = i;
    }
    if (missingCount == 0U) return true;
    if (block.parityReceived < missingCount || missingCount > MAX_VIDEO_PARITY_SHARDS) return false;

    uint16_t maxParityRow = 0;
    for (uint16_t r = 0; r < missingCount; ++r) {
        maxParityRow = std::max<uint16_t>(maxParityRow, block.parityRows[r]);
    }
    const auto neededRows = static_cast<uint16_t>(maxParityRow + 1U);
    if (!ensureParityMatrix(block.dataShards, neededRows)) return false;

    const size_t slen = block.shardLen;
    const size_t k = block.dataShards;

    // Zero-pad any short shard tails [shardLengths[i], slen) ONLY when RS reconstruction actually
    // runs (never zeroing full 1500B buffers on clean packet receipt).
    for (uint16_t col = 0; col < block.dataShards; ++col) {
        if (!block.seen[col]) continue;
        const size_t actualLen = block.shardLengths[col];
        if (actualLen < slen) {
            uint8_t* dst = block.dataBuf.data() + static_cast<size_t>(col) * MAX_VIDEO_SHARD_BYTES;
            memset(dst + actualLen, 0, slen - actualLen);
        }
    }

    // Copy parity rows into non-destructive pre-allocated scratch so block.parityBuf is never
    // mutated in place if elimination fails or more shards arrive later.
    std::array<std::array<uint8_t, MAX_VIDEO_PARITY_SHARDS>, MAX_VIDEO_PARITY_SHARDS> mat{};
    std::array<uint8_t*, MAX_VIDEO_PARITY_SHARDS> rhs{};
    for (uint16_t r = 0; r < missingCount; ++r) {
        const uint8_t pRow = block.parityRows[r];
        uint8_t* rhsRow =
            reconstructScratch_.data() + static_cast<size_t>(r) * MAX_VIDEO_SHARD_BYTES;
        const uint8_t* paritySrc =
            block.parityBuf.data() + static_cast<size_t>(r) * MAX_VIDEO_SHARD_BYTES;
        const size_t pLen = std::min<size_t>(block.parityLengths[r], slen);
        memcpy(rhsRow, paritySrc, pLen);
        if (pLen < slen) memset(rhsRow + pLen, 0, slen - pLen);
        rhs[r] = rhsRow;

        const uint8_t* coeffRow = parityMatrix_.data() + static_cast<size_t>(pRow) * k;
        for (uint16_t col = 0; col < block.dataShards; ++col) {
            if (!block.seen[col]) continue;
            const uint8_t coeff = coeffRow[col];
            if (coeff == 0U) continue;
            const uint8_t* src =
                block.dataBuf.data() + static_cast<size_t>(col) * MAX_VIDEO_SHARD_BYTES;
            dish_gf::addScaled(rhsRow, src, coeff, slen);
        }
        for (uint16_t c = 0; c < missingCount; ++c) { mat[r][c] = coeffRow[missing[c]]; }
    }

    // Gauss-Jordan elimination over GF(2^8).
    for (uint16_t col = 0; col < missingCount; ++col) {
        uint16_t pivot = col;
        while (pivot < missingCount && mat[pivot][col] == 0U) ++pivot;
        if (pivot == missingCount) return false;
        if (pivot != col) {
            std::swap(mat[pivot], mat[col]);
            std::swap(rhs[pivot], rhs[col]);
        }
        const uint8_t invPivot = dish_gf::inverse(mat[col][col]);
        if (invPivot != 1U) {
            for (uint16_t c = col; c < missingCount; ++c) {
                mat[col][c] = dish_gf::mul(mat[col][c], invPivot);
            }
            for (size_t b = 0; b < slen; ++b) rhs[col][b] = dish_gf::mul(rhs[col][b], invPivot);
        }
        for (uint16_t r = 0; r < missingCount; ++r) {
            if (r == col || mat[r][col] == 0U) continue;
            const uint8_t factor = mat[r][col];
            for (uint16_t c = col; c < missingCount; ++c) {
                mat[r][c] ^= dish_gf::mul(mat[col][c], factor);
            }
            dish_gf::addScaled(rhs[r], rhs[col], factor, slen);
        }
    }

    for (uint16_t c = 0; c < missingCount; ++c) {
        uint8_t* dst =
            block.dataBuf.data() + static_cast<size_t>(missing[c]) * MAX_VIDEO_SHARD_BYTES;
        memcpy(dst, rhs[c], slen);
        block.seen[missing[c]] = true;
        block.shardLengths[missing[c]] = static_cast<uint16_t>(slen);
    }
    block.repaired = true;
    return true;
}

bool MoonlightVideoReassembler::tryCompleteBlock(FecBlock& block) noexcept {
    if (block.completed) return true;
    if (block.dataShards == 0U) return false;
    if (block.dataReceived >= block.dataShards) {
        block.completed = true;
        return true;
    }
    if (block.dataReceived + block.parityReceived >= block.dataShards) {
        if (reconstructBlock(block)) {
            block.completed = true;
            return true;
        }
    }
    return false;
}

bool MoonlightVideoReassembler::assembleFrame(FrameSlot& slot, uint8_t* dstBuf, const size_t dstCap,
                                              VideoFrameOutput& out) noexcept {
    if (dstBuf == nullptr || dstCap == 0U) return false;
    for (uint8_t bi = 0; bi <= slot.lastBlockIndex; ++bi) {
        if (!slot.blocks[bi].completed) return false;
    }

    size_t written = 0;
    bool anyRepaired = false;
    bool isKeyframe = false;
    bool firstShard = true;

    for (uint8_t bi = 0; bi <= slot.lastBlockIndex; ++bi) {
        const FecBlock& b = slot.blocks[bi];
        if (b.repaired) anyRepaired = true;
        for (uint16_t si = 0; si < b.dataShards; ++si) {
            const uint8_t* shard =
                b.dataBuf.data() + static_cast<size_t>(si) * MAX_VIDEO_SHARD_BYTES;
            const size_t shardLen = b.shardLengths[si];
            size_t startOff = 0;
            if (firstShard) {
                firstShard = false;
                const bool hasNvHeader =
                    shardLen >= NV_FRAME_HEADER_BYTES && !startsWithAnnexB(shard, shardLen);
                isKeyframe = detectKeyframe(shard, shardLen, codecCode_, hasNvHeader);
                if (hasNvHeader) startOff = NV_FRAME_HEADER_BYTES;
            }
            if (shardLen > startOff) {
                const size_t copyLen = shardLen - startOff;
                if (written + copyLen > dstCap) return false;
                memcpy(dstBuf + written, shard + startOff, copyLen);
                written += copyLen;
            }
        }
    }

    const uint32_t finishedFrame = slot.frameIndex;
    slot.active = false;
    haveCompletedAny_ = true;
    if (finishedFrame > lastCompletedFrame_) lastCompletedFrame_ = finishedFrame;
    framesCompleted_++;
    if (anyRepaired) framesRepaired_++;

    // Retire any strictly older active slot that was never completed before this newer frame
    // completed.
    for (FrameSlot& other : frameSlots_) {
        if (other.active && other.frameIndex < finishedFrame) {
            recordLossRange(other.frameIndex, other.frameIndex);
            other.active = false;
        }
    }

    out.frameIndex = finishedFrame;
    out.keyframe = isKeyframe;
    out.repaired = anyRepaired;
    out.bytes = dstBuf;
    out.len = written;
    return written > 0U;
}

bool MoonlightVideoReassembler::pushPacket(const uint8_t* packet, const size_t len,
                                           VideoFrameOutput& out) noexcept {
    return pushPacketInto(packet, len, assembled_.get(), assembledCap_, out);
}

bool MoonlightVideoReassembler::pushPacketInto(const uint8_t* packet, const size_t len,
                                               uint8_t* dstBuf, const size_t dstCap,
                                               VideoFrameOutput& out) noexcept {
    VideoPacketHeader hdr;
    if (!parseVideoPacketHeader(packet, len, hdr)) return false;
    if (haveCompletedAny_ && hdr.frameIndex <= lastCompletedFrame_) return false;

    const uint8_t* payload = packet + hdr.payloadOffset;
    const size_t payloadLen = len - hdr.payloadOffset;
    if (payloadLen == 0U || payloadLen > MAX_VIDEO_SHARD_BYTES) return false;

    // Single-shard frame without multi-FEC metadata (`dataShards == 0`).
    const uint16_t dataShards = hdr.dataShards == 0U ? 1U : hdr.dataShards;
    if (dataShards > MAX_VIDEO_SHARDS_PER_BLOCK || hdr.blockIndex >= MAX_VIDEO_FEC_BLOCKS) {
        return false;
    }

    FrameSlot* const slot = findOrOpenFrameSlot(hdr.frameIndex, hdr.lastBlockIndex);
    if (slot == nullptr) return false;

    FecBlock& block = slot->blocks[hdr.blockIndex];
    block.dataShards = dataShards;
    if (payloadLen > block.shardLen) block.shardLen = static_cast<uint16_t>(payloadLen);

    if (hdr.shardIndex < dataShards) {
        if (!block.seen[hdr.shardIndex]) {
            uint8_t* dst =
                block.dataBuf.data() + static_cast<size_t>(hdr.shardIndex) * MAX_VIDEO_SHARD_BYTES;
            memcpy(dst, payload, payloadLen);
            block.shardLengths[hdr.shardIndex] = static_cast<uint16_t>(payloadLen);
            block.seen[hdr.shardIndex] = true;
            block.dataReceived++;
        }
    } else {
        const auto parityRow = static_cast<uint16_t>(hdr.shardIndex - dataShards);
        if (parityRow < MAX_VIDEO_PARITY_SHARDS && block.parityReceived < MAX_VIDEO_PARITY_SHARDS) {
            bool dup = false;
            for (uint16_t i = 0; i < block.parityReceived; ++i) {
                if (block.parityRows[i] == parityRow) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                uint8_t* dst = block.parityBuf.data() +
                               static_cast<size_t>(block.parityReceived) * MAX_VIDEO_SHARD_BYTES;
                memcpy(dst, payload, payloadLen);
                block.parityRows[block.parityReceived] = static_cast<uint8_t>(parityRow);
                block.parityLengths[block.parityReceived] = static_cast<uint16_t>(payloadLen);
                block.parityReceived++;
            }
        }
    }

    if (!tryCompleteBlock(block)) return false;
    return assembleFrame(*slot, dstBuf, dstCap, out);
}

LossFeedback MoonlightVideoReassembler::pollLossFeedback() noexcept {
    LossFeedback fb;
    fb.hasLoss = pendingLoss_;
    fb.needsIdr = pendingIdr_;
    fb.startFrame = lossStartFrame_;
    fb.endFrame = lossEndFrame_;
    fb.lastCompleteFrame = lastCompletedFrame_;
    fb.framesLost = static_cast<uint32_t>(framesLost_);
    fb.framesRepaired = static_cast<uint32_t>(framesRepaired_);
    pendingLoss_ = false;
    pendingIdr_ = false;
    return fb;
}

MoonlightAudioReassembler::MoonlightAudioReassembler() noexcept {
    buildSystematicVandermondeParity(static_cast<uint16_t>(AUDIO_FEC_DATA_SHARDS),
                                     static_cast<uint16_t>(AUDIO_FEC_PARITY_SHARDS),
                                     rs64Parity_.data());
}

void MoonlightAudioReassembler::configureCrypto(const bool encrypted,
                                                const uint8_t aesKey[AES128_KEY_BYTES],
                                                const uint32_t riKeyId) noexcept {
    encrypted_ = encrypted;
    riKeyId_ = riKeyId;
    if (encrypted && aesKey != nullptr) aes_.init(aesKey);
}

void MoonlightAudioReassembler::reset() noexcept {
    group_.active = false;
    group_.nextEmitIdx = 0;
    recovered_ = 0;
}

void MoonlightAudioReassembler::resetGroup(const uint16_t baseSeq) noexcept {
    group_.active = true;
    group_.baseSeq = baseSeq;
    group_.shardLen = 0;
    group_.nextEmitIdx = 0;
    group_.hasData.fill(false);
    group_.dataLens.fill(0);
    group_.hasParity.fill(false);
    group_.parityLens.fill(0);
}

bool MoonlightAudioReassembler::decryptOpus(const uint16_t rtpSeq, const uint8_t* raw,
                                            const size_t rawLen, uint8_t* out,
                                            size_t& outLen) const noexcept {
    uint8_t iv[AES128_BLOCK_BYTES];
    buildAudioIv(riKeyId_, rtpSeq, iv);
    return aes_.decryptCbc(iv, raw, rawLen, out, &outLen, true);
}

bool MoonlightAudioReassembler::reconstructMissingAudio() noexcept {
    if (group_.shardLen == 0U) return false;
    std::array<size_t, AUDIO_FEC_DATA_SHARDS> missing{};
    size_t missingCount = 0;
    for (size_t i = 0; i < AUDIO_FEC_DATA_SHARDS; ++i) {
        if (!group_.hasData[i]) missing[missingCount++] = i;
    }
    if (missingCount == 0U || missingCount > AUDIO_FEC_PARITY_SHARDS) return false;

    std::array<size_t, AUDIO_FEC_PARITY_SHARDS> availParity{};
    size_t parityCount = 0;
    for (size_t p = 0; p < AUDIO_FEC_PARITY_SHARDS; ++p) {
        if (group_.hasParity[p]) availParity[parityCount++] = p;
    }
    if (parityCount < missingCount) return false;

    const size_t slen = group_.shardLen;
    // Zero-pad tails of present data shards ONLY when reconstructing.
    for (size_t i = 0; i < AUDIO_FEC_DATA_SHARDS; ++i) {
        if (group_.hasData[i] && group_.dataLens[i] < slen) {
            memset(group_.data[i].data() + group_.dataLens[i], 0, slen - group_.dataLens[i]);
        }
    }

    // Non-destructive scratch rows for 1- or 2-shard GF(2^8) systematic Vandermonde RS(6,4) solve.
    std::array<std::array<uint8_t, MAX_AUDIO_PAYLOAD>, AUDIO_FEC_PARITY_SHARDS> rhs{};
    std::array<std::array<uint8_t, AUDIO_FEC_PARITY_SHARDS>, AUDIO_FEC_PARITY_SHARDS> mat{};
    for (size_t r = 0; r < missingCount; ++r) {
        const size_t pIdx = availParity[r];
        const size_t pLen = std::min<size_t>(group_.parityLens[pIdx], slen);
        memcpy(rhs[r].data(), group_.parity[pIdx].data(), pLen);
        if (pLen < slen) memset(rhs[r].data() + pLen, 0, slen - pLen);

        const uint8_t* rowCoeffs = rs64Parity_.data() + pIdx * AUDIO_FEC_DATA_SHARDS;
        for (size_t col = 0; col < AUDIO_FEC_DATA_SHARDS; ++col) {
            if (!group_.hasData[col] || rowCoeffs[col] == 0U) continue;
            dish_gf::addScaled(rhs[r].data(), group_.data[col].data(), rowCoeffs[col], slen);
        }
        for (size_t c = 0; c < missingCount; ++c) { mat[r][c] = rowCoeffs[missing[c]]; }
    }

    // Solve 1x1 or 2x2 linear system over GF(2^8).
    for (size_t col = 0; col < missingCount; ++col) {
        size_t pivot = col;
        while (pivot < missingCount && mat[pivot][col] == 0U) ++pivot;
        if (pivot == missingCount) return false;
        if (pivot != col) {
            std::swap(mat[pivot], mat[col]);
            std::swap(rhs[pivot], rhs[col]);
        }
        const uint8_t invPivot = dish_gf::inverse(mat[col][col]);
        if (invPivot != 1U) {
            for (size_t c = col; c < missingCount; ++c) {
                mat[col][c] = dish_gf::mul(mat[col][c], invPivot);
            }
            for (size_t b = 0; b < slen; ++b) rhs[col][b] = dish_gf::mul(rhs[col][b], invPivot);
        }
        for (size_t r = 0; r < missingCount; ++r) {
            if (r == col || mat[r][col] == 0U) continue;
            const uint8_t factor = mat[r][col];
            for (size_t c = col; c < missingCount; ++c) {
                mat[r][c] ^= dish_gf::mul(mat[col][c], factor);
            }
            dish_gf::addScaled(rhs[r].data(), rhs[col].data(), factor, slen);
        }
    }

    for (size_t c = 0; c < missingCount; ++c) {
        const size_t m = missing[c];
        memcpy(group_.data[m].data(), rhs[c].data(), slen);
        group_.hasData[m] = true;
        group_.dataLens[m] = static_cast<uint16_t>(slen);
        ++recovered_;
    }
    return true;
}

#ifdef __linux__
namespace {

int openNonBlockingUdp(const int recvBufBytes, uint16_t& boundPortOut) noexcept {
    boundPortOut = 0;
    const int fd = socket(AF_INET, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, IPPROTO_UDP);
    if (fd < 0) return -1;
    setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &recvBufBytes, sizeof(recvBufBytes));
#ifdef SO_BUSY_POLL
    const int busyPollUs = 50;
    setsockopt(fd, SOL_SOCKET, SO_BUSY_POLL, &busyPollUs, sizeof(busyPollUs));
#endif
    sockaddr_in any{};
    any.sin_family = AF_INET;
    any.sin_addr.s_addr = htonl(INADDR_ANY);
    any.sin_port = 0;
    if (bind(fd, reinterpret_cast<const sockaddr*>(&any), sizeof(any)) == 0) {
        sockaddr_in bound{};
        socklen_t len = sizeof(bound);
        if (getsockname(fd, reinterpret_cast<sockaddr*>(&bound), &len) == 0) {
            boundPortOut = ntohs(bound.sin_port);
        }
    }
    return fd;
}

void mergeLoss(LossFeedback& dst, const LossFeedback& src) noexcept {
    if (!src.hasLoss) return;
    if (!dst.hasLoss) {
        dst = src;
        return;
    }
    dst.needsIdr = dst.needsIdr || src.needsIdr;
    dst.startFrame = std::min(dst.startFrame, src.startFrame);
    dst.endFrame = std::max(dst.endFrame, src.endFrame);
    dst.lastCompleteFrame = std::max(dst.lastCompleteFrame, src.lastCompleteFrame);
    dst.framesLost = std::max(dst.framesLost, src.framesLost);
    dst.framesRepaired = std::max(dst.framesRepaired, src.framesRepaired);
}

} // namespace

MoonlightMediaViewer::Stream::Stream(const MoonlightViewerConfig& cfg)
    : config(cfg), slotCap(cfg.maxFrameBytes) {
    const bool initialHdr = cfg.hdr10 && cfg.allowHdr10;
    liveHdr10.store(initialHdr, std::memory_order_relaxed);
    counters.hdr10Active.store(initialHdr, std::memory_order_relaxed);
    counters.outputWidth.store(cfg.width, std::memory_order_relaxed);
    counters.outputHeight.store(cfg.height, std::memory_order_relaxed);
    videoSock = openNonBlockingUdp(2 * 1024 * 1024, localVideoPort);
    audioSock = openNonBlockingUdp(512 * 1024, localAudioPort);
    wakeFd = dish_screen::openWake();
    if (videoSock < 0 || audioSock < 0 || wakeFd < 0) return;

    videoRx =
        std::make_unique<MoonlightVideoReassembler>(config.codecCode, config.maxFrameBytes, false);
    audioRx.configureCrypto(config.encryptAudio, config.aesKey.data(), config.riKeyId);
    audioRx.reset();
    for (size_t i = 0; i < FRAME_SLOTS; ++i) {
        slotBuffers[i].reset(new uint8_t[slotCap]);
        slotBusy[i] = false;
    }
}

MoonlightMediaViewer::Stream::~Stream() {
    halt();
    if (videoSock >= 0) ::close(videoSock);
    if (audioSock >= 0) ::close(audioSock);
    if (wakeFd >= 0) ::close(wakeFd);
}

void MoonlightMediaViewer::Stream::halt() noexcept {
    stop.store(true, std::memory_order_release);
    if (wakeFd >= 0) dish_screen::writeWake(wakeFd);
    if (rxThread.joinable()) rxThread.join();
    if (picture) {
        picture->stop();
        picture.reset();
    }
    if (sound) {
        sound->stop();
        sound.reset();
    }
}

void MoonlightMediaViewer::Stream::sendPings(const uint32_t seq) noexcept {
    uint8_t ping[PING_PAYLOAD_BYTES + 4];
    static constexpr uint8_t kFallbackPing[4] = {'P', 'I', 'N', 'G'};
    if (videoSock >= 0 && config.videoHost.sin_port != 0) {
        if (config.hasVideoPing) {
            buildNatPing(config.videoPing.data(), seq, ping);
            sendto(videoSock, ping, sizeof(ping), MSG_DONTWAIT,
                   reinterpret_cast<const sockaddr*>(&config.videoHost), sizeof(config.videoHost));
        } else {
            sendto(videoSock, kFallbackPing, sizeof(kFallbackPing), MSG_DONTWAIT,
                   reinterpret_cast<const sockaddr*>(&config.videoHost), sizeof(config.videoHost));
        }
    }
    if (audioSock >= 0 && config.audioHost.sin_port != 0) {
        if (config.hasAudioPing) {
            buildNatPing(config.audioPing.data(), seq, ping);
            sendto(audioSock, ping, sizeof(ping), MSG_DONTWAIT,
                   reinterpret_cast<const sockaddr*>(&config.audioHost), sizeof(config.audioHost));
        } else {
            sendto(audioSock, kFallbackPing, sizeof(kFallbackPing), MSG_DONTWAIT,
                   reinterpret_cast<const sockaddr*>(&config.audioHost), sizeof(config.audioHost));
        }
    }
}

void MoonlightMediaViewer::Stream::reclaimReturnedSlots() noexcept {
    uint8_t returned = 0;
    while (frames.givenBack.tryPop(returned)) {
        if (returned < FRAME_SLOTS) slotBusy[returned] = false;
    }
    dish_screen::DecodedFrame dec;
    while (frames.decoded.tryPop(dec)) {
        if (dec.shown) {
            counters.framesShown.fetch_add(1, std::memory_order_relaxed);
            shownWindow++;
        }
        if (dec.decodeUs > 0U) counters.decodeUs.store(dec.decodeUs, std::memory_order_relaxed);
        if (dec.renderUs > 0U) counters.renderUs.store(dec.renderUs, std::memory_order_relaxed);
    }
}

void MoonlightMediaViewer::Stream::publishLossFeedback() noexcept {
    if (!videoRx) return;
    counters.framesLost.store(videoRx->framesLost(), std::memory_order_relaxed);
    counters.framesRepaired.store(videoRx->framesRepaired(), std::memory_order_relaxed);
    const LossFeedback fb = videoRx->pollLossFeedback();
    if (fb.hasLoss && !lossRing.tryPush(fb)) { overflowIdr.store(true, std::memory_order_release); }
}

void MoonlightMediaViewer::Stream::handleVideoDatagram(const uint8_t* data, const size_t len,
                                                       const uint64_t nowUs) noexcept {
    counters.heardUs.store(nowUs, std::memory_order_relaxed);
    rxBytesWindow += len;
    if (!videoRx) return;

    reclaimReturnedSlots();
    size_t chosen = FRAME_SLOTS;
    for (size_t attempt = 0; attempt < FRAME_SLOTS; ++attempt) {
        const size_t idx = (nextSlot + attempt) % FRAME_SLOTS;
        if (!slotBusy[idx]) {
            chosen = idx;
            break;
        }
    }

    VideoFrameOutput frameOut{};
    uint8_t* const targetBuf = chosen < FRAME_SLOTS ? slotBuffers[chosen].get() : nullptr;
    const size_t targetCap = chosen < FRAME_SLOTS ? slotCap : 0U;
    const bool completed = videoRx->pushPacketInto(data, len, targetBuf, targetCap, frameOut);

    // ALWAYS drain loss feedback and update lost/repaired counters even when pushPacketInto
    // returned false so burst-loss IDR/RFI requests are never starved.
    publishLossFeedback();
    if (!completed || chosen == FRAME_SLOTS) return;

    nextSlot = (chosen + 1U) % FRAME_SLOTS;
    slotBusy[chosen] = true;

    dish_screen::ReadyFrame rf;
    rf.bytes = targetBuf;
    rf.len = static_cast<uint32_t>(frameOut.len);
    rf.frame = frameOut.frameIndex;
    rf.life = frames.life.load(std::memory_order_acquire);
    rf.slot = static_cast<uint8_t>(chosen);
    rf.keyframe = frameOut.keyframe;
    rf.hdr10 = liveHdr10.load(std::memory_order_relaxed);
    if (frames.ready.tryPush(rf)) {
        if (picture) picture->wake();
    } else {
        slotBusy[chosen] = false;
    }
}

uint32_t MoonlightMediaViewer::Stream::unwrapAudioSeq(const uint16_t rtpSeq) noexcept {
    if (!hasAudioSeq) {
        hasAudioSeq = true;
        lastAudioRtpSeq = rtpSeq;
        unwrappedAudioSeq = 1U;
        return unwrappedAudioSeq;
    }
    const auto delta = static_cast<int16_t>(static_cast<uint16_t>(rtpSeq - lastAudioRtpSeq));
    if (delta > 0) {
        unwrappedAudioSeq += static_cast<uint32_t>(delta);
        if (unwrappedAudioSeq == 0U) unwrappedAudioSeq = 1U;
        lastAudioRtpSeq = rtpSeq;
    }
    return unwrappedAudioSeq;
}

void MoonlightMediaViewer::Stream::handleAudioDatagram(const uint8_t* data, const size_t len,
                                                       const uint64_t nowUs) noexcept {
    counters.heardUs.store(nowUs, std::memory_order_relaxed);
    rxBytesWindow += len;
    audioRx.pushPacket(data, len, [this](const AudioPacketOutput& pkt) {
        if (pkt.opusLen == 0U || pkt.opusLen > dish_screen::MAX_SOUND_PACKET_BYTES) return;
        dish_screen::SoundPacket sp;
        sp.seq = unwrapAudioSeq(pkt.seq);
        sp.primaryBytes = static_cast<uint16_t>(pkt.opusLen);
        sp.previousBytes = 0;
        sp.pcm16 = false;
        memcpy(sp.bytes.data(), pkt.opusBytes, pkt.opusLen);
        if (packets.packets.tryPush(sp) && sound) sound->wake();
    });
}

void MoonlightMediaViewer::Stream::runReceiveLoop() noexcept {
    dish_screen::enterViewerThread("moonlight-receive", ThreadRole::MediaReceive);
    uint32_t pingSeq = 0;
    uint64_t lastPingUs = 0;
    rxWindowStartUs = clock.nowUs();

    sendPings(++pingSeq);
    lastPingUs = rxWindowStartUs;

    while (!stop.load(std::memory_order_acquire)) {
        pollfd pfds[3] = {
            {videoSock, POLLIN, 0},
            {audioSock, POLLIN, 0},
            {wakeFd, POLLIN, 0},
        };
        const int ready = poll(pfds, 3, 10);
        const uint64_t nowUs = clock.nowUs();

        if (ready > 0) {
            if ((static_cast<unsigned int>(pfds[2].revents) & static_cast<unsigned int>(POLLIN)) !=
                0U) {
                uint64_t drain = 0;
                while (::read(wakeFd, &drain, sizeof(drain)) > 0) {}
            }
            if ((static_cast<unsigned int>(pfds[0].revents) & static_cast<unsigned int>(POLLIN)) !=
                0U) {
                for (;;) {
                    const size_t n = videoBatch.read(videoSock);
                    if (n == 0U) break;
                    for (size_t i = 0; i < n; ++i) {
                        handleVideoDatagram(videoBatch.bytes(i), videoBatch.length(i), nowUs);
                    }
                    if (n < dish_screen::DatagramBatch::MESSAGES ||
                        stop.load(std::memory_order_relaxed)) {
                        break;
                    }
                }
            }
            if ((static_cast<unsigned int>(pfds[1].revents) & static_cast<unsigned int>(POLLIN)) !=
                0U) {
                for (;;) {
                    const size_t n = audioBatch.read(audioSock);
                    if (n == 0U) break;
                    for (size_t i = 0; i < n; ++i) {
                        handleAudioDatagram(audioBatch.bytes(i), audioBatch.length(i), nowUs);
                    }
                    if (n < dish_screen::DatagramBatch::MESSAGES ||
                        stop.load(std::memory_order_relaxed)) {
                        break;
                    }
                }
            }
        }

        reclaimReturnedSlots();
        if (nowUs >= lastPingUs + 500'000ULL) {
            sendPings(++pingSeq);
            lastPingUs = nowUs;
        }
        if (nowUs >= rxWindowStartUs + 1'000'000ULL) {
            const uint64_t elapsedUs = nowUs - rxWindowStartUs;
            const uint64_t bps = (rxBytesWindow * 8ULL * 1'000'000ULL) / elapsedUs;
            counters.bitsPerSecond.store(bps, std::memory_order_relaxed);
            counters.shownPerSecond.store(shownWindow, std::memory_order_relaxed);
            rxBytesWindow = 0;
            shownWindow = 0;
            rxWindowStartUs = nowUs;
        }
    }
}

MoonlightMediaViewer::MoonlightMediaViewer(dish_screen::WindowMailbox::LetGo letGo) noexcept
    : windows_(letGo) {}

MoonlightMediaViewer::~MoonlightMediaViewer() { close(); }

std::shared_ptr<MoonlightMediaViewer::Stream> MoonlightMediaViewer::current() const {
    const std::lock_guard<TrackedMutex> lock(guard_);
    return stream_;
}

void MoonlightMediaViewer::replaceWith(std::shared_ptr<Stream> next) {
    {
        const std::lock_guard<TrackedMutex> lock(guard_);
        if (next && next->sound) next->sound->setOn(soundOn_.load(std::memory_order_acquire));
        std::swap(stream_, next);
    }
    if (next) next->halt();
}

bool MoonlightMediaViewer::start(const MoonlightViewerConfig& config,
                                 std::unique_ptr<dish_screen::PictureDecoder> decoder,
                                 std::unique_ptr<dish_screen::SoundOutput> output) {
    const std::lock_guard<TrackedMutex> turn(turn_);
    replaceWith(nullptr);

    auto next = std::make_shared<Stream>(config);
    if (next->videoSock < 0 || next->audioSock < 0 || next->wakeFd < 0) return false;

    dish_screen::PictureConfig picCfg = config_.current();
    picCfg.hdrOverride = dish_screen::HdrOverrideMode::FollowStream;
    picCfg.hasHdrStaticInfo = false;
    picCfg.targetFps = 0U;
    picCfg.hdrStaticInfo.fill(0);
    config_.publish(picCfg);

    if (decoder) {
        next->picture = std::make_unique<dish_screen::PictureThread>(
            next->frames, next->counters, next->clock, windows_, std::move(decoder), ladder_,
            config.fps, &config_);
        next->picture->start(nullptr, [](void*) {});
        next->picture->wake();
    }
    if (output) {
        next->sound = std::make_unique<dish_screen::SoundThread>(next->packets, std::move(output),
                                                                 config.audioChannels);
        if (!next->sound->start(soundOn_.load(std::memory_order_acquire))) next->sound.reset();
    }
    Stream* const raw = next.get();
    next->rxThread = std::thread([raw] { raw->runReceiveLoop(); });
    replaceWith(std::move(next));
    return true;
}

void MoonlightMediaViewer::setWindow(ANativeWindow* const window) {
    const std::lock_guard<TrackedMutex> turn(turn_);
    const uint32_t ticket = windows_.post(window);
    const auto s = current();
    if (s && s->picture) s->picture->wake();
    if (window == nullptr) windows_.waitServed(ticket, 1000);
}

void MoonlightMediaViewer::setSound(const bool on) {
    soundOn_.store(on, std::memory_order_release);
    const auto s = current();
    if (s && s->sound) s->sound->setOn(on);
}

void MoonlightMediaViewer::setPicturePacing(const dish_screen::PacingMode pacing) {
    const std::lock_guard<TrackedMutex> turn(turn_);
    dish_screen::PictureConfig next = config_.current();
    next.pacing = pacing;
    config_.publish(next);
    const auto s = current();
    if (s && s->picture) s->picture->wake();
}

void MoonlightMediaViewer::setHdrMode(const bool enabled, const uint8_t* staticInfo25,
                                      const size_t len) {
    const std::lock_guard<TrackedMutex> turn(turn_);
    const auto s = current();
    const bool allowHdr = !s || s->config.allowHdr10;
    const bool activeHdr = enabled && allowHdr;
    if (s) {
        s->liveHdr10.store(activeHdr, std::memory_order_relaxed);
        s->counters.hdr10Active.store(activeHdr, std::memory_order_relaxed);
    }
    dish_screen::PictureConfig next = config_.current();
    next.hdrOverride = activeHdr ? dish_screen::HdrOverrideMode::ForceHdr10
                                 : dish_screen::HdrOverrideMode::ForceSdr;
    if (activeHdr) {
        dish_screen::copyHdrStaticInfo(staticInfo25, len, next.hasHdrStaticInfo,
                                       next.hdrStaticInfo);
    } else {
        next.hasHdrStaticInfo = false;
        next.hdrStaticInfo.fill(0);
    }
    config_.publish(next);
    if (s && s->picture) s->picture->wake();
}

MoonlightReading MoonlightMediaViewer::read() {
    MoonlightReading r;
    const auto s = current();
    if (!s) return r;
    const uint64_t heard = s->counters.heardUs.load(std::memory_order_relaxed);
    const uint64_t now = s->clock.nowUs();
    if (s->counters.ended.load(std::memory_order_relaxed)) {
        r.phase = 4;
    } else if (heard == dish_screen::UNKNOWN_US) {
        r.phase = 0;
    } else if (now > heard + 5'000'000ULL) {
        r.phase = 3;
    } else if (now > heard + 1'000'000ULL) {
        r.phase = 2;
    } else {
        r.phase = 1;
    }
    r.decoderRunning = s->counters.decoderRunning.load(std::memory_order_relaxed);
    r.decoderSpent = s->counters.decoderSpent.load(std::memory_order_relaxed);
    r.behind = s->counters.behind.load(std::memory_order_relaxed);
    r.framesShown = s->counters.framesShown.load(std::memory_order_relaxed);
    r.framesLost = s->counters.framesLost.load(std::memory_order_relaxed);
    r.framesRepaired = s->counters.framesRepaired.load(std::memory_order_relaxed);
    r.bitsPerSecond = s->counters.bitsPerSecond.load(std::memory_order_relaxed);
    r.shownPerSecond = s->counters.shownPerSecond.load(std::memory_order_relaxed);
    r.decodeUs = s->counters.decodeUs.load(std::memory_order_relaxed);
    r.renderUs = s->counters.renderUs.load(std::memory_order_relaxed);
    r.hdr10Active = s->counters.hdr10Active.load(std::memory_order_relaxed);
    r.outputWidth = s->counters.outputWidth.load(std::memory_order_relaxed);
    r.outputHeight = s->counters.outputHeight.load(std::memory_order_relaxed);
    return r;
}

LossFeedback MoonlightMediaViewer::pollLossFeedback() {
    LossFeedback merged{};
    const auto s = current();
    if (!s) return merged;
    LossFeedback item{};
    while (s->lossRing.tryPop(item)) { mergeLoss(merged, item); }
    if (s->overflowIdr.exchange(false, std::memory_order_acq_rel)) {
        merged.hasLoss = true;
        merged.needsIdr = true;
    }
    return merged;
}

uint16_t MoonlightMediaViewer::videoPort() const {
    const auto s = current();
    return s ? s->localVideoPort : 0U;
}

uint16_t MoonlightMediaViewer::audioPort() const {
    const auto s = current();
    return s ? s->localAudioPort : 0U;
}

void MoonlightMediaViewer::close() {
    const std::lock_guard<TrackedMutex> turn(turn_);
    replaceWith(nullptr);
    const uint32_t ticket = windows_.post(nullptr);
    windows_.waitServed(ticket, 1000);
}
#endif

} // namespace dish_moonlight
