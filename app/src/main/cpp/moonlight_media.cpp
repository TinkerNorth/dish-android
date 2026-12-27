// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "moonlight_media.h"

#include <algorithm>
#include <cstring>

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
#ifdef __ANDROID__
#include "thread_priority.h"
#endif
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

// Cauchy GF(2^8) coefficient matching standard systematic Reed-Solomon over GF(2^8) (0x11D).
uint8_t cauchyCoeff(const uint8_t parityRow, const uint8_t dataCol,
                    const uint16_t dataShards) noexcept {
    if (parityRow == 0) return 1;
    const auto denom = static_cast<uint8_t>(
        (static_cast<uint32_t>(parityRow) + static_cast<uint32_t>(dataShards)) ^
        static_cast<uint32_t>(dataCol));
    return denom == 0 ? 1 : dish_gf::inverse(denom);
}

} // namespace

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

MoonlightVideoReassembler::MoonlightVideoReassembler(const uint8_t codecCode,
                                                     const uint32_t maxFrameBytes)
    : codecCode_(codecCode), maxFrameBytes_(maxFrameBytes) {
    assembled_.resize(maxFrameBytes_);
    for (FecBlock& b : blocks_) {
        b.dataBuf.resize(MAX_VIDEO_SHARDS_PER_BLOCK * MAX_VIDEO_SHARD_BYTES);
        b.parityBuf.resize(size_t{64} * MAX_VIDEO_SHARD_BYTES);
    }
}

void MoonlightVideoReassembler::reset() noexcept {
    hasActiveFrame_ = false;
    activeFrameIndex_ = 0;
    activeLastBlock_ = 0;
    haveCompletedAny_ = false;
    lastCompletedFrame_ = 0;
    pendingLoss_ = false;
    pendingIdr_ = false;
    assembledLen_ = 0;
    for (FecBlock& b : blocks_) {
        b.dataShards = 0;
        b.dataReceived = 0;
        b.parityReceived = 0;
        b.shardLen = 0;
        b.completed = false;
        b.repaired = false;
        b.seen.fill(false);
    }
}

void MoonlightVideoReassembler::startFrame(const uint32_t frameIndex,
                                           const uint8_t lastBlockIndex) noexcept {
    if (hasActiveFrame_) {
        // Previous frame did not complete before a newer frame started arriving.
        bool allDone = true;
        for (uint8_t bi = 0; bi <= activeLastBlock_ && bi < MAX_VIDEO_FEC_BLOCKS; ++bi) {
            if (!blocks_[bi].completed) allDone = false;
        }
        if (!allDone) {
            framesLost_++;
            if (!pendingLoss_) {
                pendingLoss_ = true;
                lossStartFrame_ = activeFrameIndex_;
            }
            lossEndFrame_ = activeFrameIndex_;
            pendingIdr_ = true;
        }
    }
    hasActiveFrame_ = true;
    activeFrameIndex_ = frameIndex;
    activeLastBlock_ = std::min<uint8_t>(lastBlockIndex, MAX_VIDEO_FEC_BLOCKS - 1);
    for (uint8_t bi = 0; bi <= activeLastBlock_; ++bi) {
        FecBlock& b = blocks_[bi];
        b.dataShards = 0;
        b.dataReceived = 0;
        b.parityReceived = 0;
        b.shardLen = 0;
        b.completed = false;
        b.repaired = false;
        b.seen.fill(false);
    }
}

bool MoonlightVideoReassembler::reconstructBlock(FecBlock& block) noexcept {
    if (block.dataShards == 0 || block.shardLen == 0) return false;
    std::array<uint16_t, MAX_VIDEO_SHARDS_PER_BLOCK> missing{};
    uint16_t missingCount = 0;
    for (uint16_t i = 0; i < block.dataShards; ++i) {
        if (!block.seen[i]) missing[missingCount++] = i;
    }
    if (missingCount == 0) return true;
    if (block.parityReceived < missingCount) return false;

    const size_t slen = block.shardLen;
    // Fast XOR path when exactly one data shard is missing and parity row 0 is present.
    if (missingCount == 1 && block.parityRows[0] == 0) {
        uint8_t* dst =
            block.dataBuf.data() + static_cast<size_t>(missing[0]) * MAX_VIDEO_SHARD_BYTES;
        memcpy(dst, block.parityBuf.data(), slen);
        for (uint16_t i = 0; i < block.dataShards; ++i) {
            if (i == missing[0]) continue;
            const uint8_t* src =
                block.dataBuf.data() + static_cast<size_t>(i) * MAX_VIDEO_SHARD_BYTES;
            dish_gf::addScaled(dst, src, 1, slen);
        }
        block.seen[missing[0]] = true;
        block.shardLengths[missing[0]] = static_cast<uint16_t>(slen);
        block.repaired = true;
        return true;
    }

    // General systematic GF(2^8) Reed-Solomon Gaussian elimination for up to 64 missing shards.
    if (missingCount > 64) return false;
    std::array<std::array<uint8_t, 64>, 64> mat{};
    std::array<uint8_t*, 64> rhs{};
    for (uint16_t r = 0; r < missingCount; ++r) {
        const uint8_t pRow = block.parityRows[r];
        uint8_t* rhsRow = block.parityBuf.data() + static_cast<size_t>(r) * MAX_VIDEO_SHARD_BYTES;
        rhs[r] = rhsRow;
        for (uint16_t col = 0; col < block.dataShards; ++col) {
            if (!block.seen[col]) continue;
            const uint8_t coeff = cauchyCoeff(pRow, static_cast<uint8_t>(col), block.dataShards);
            const uint8_t* src =
                block.dataBuf.data() + static_cast<size_t>(col) * MAX_VIDEO_SHARD_BYTES;
            dish_gf::addScaled(rhsRow, src, coeff, slen);
        }
        for (uint16_t c = 0; c < missingCount; ++c) {
            mat[r][c] = cauchyCoeff(pRow, static_cast<uint8_t>(missing[c]), block.dataShards);
        }
    }

    // Gauss-Jordan elimination over GF(2^8).
    for (uint16_t col = 0; col < missingCount; ++col) {
        uint16_t pivot = col;
        while (pivot < missingCount && mat[pivot][col] == 0) ++pivot;
        if (pivot == missingCount) return false;
        if (pivot != col) {
            std::swap(mat[pivot], mat[col]);
            std::swap(rhs[pivot], rhs[col]);
        }
        const uint8_t invPivot = dish_gf::inverse(mat[col][col]);
        if (invPivot != 1) {
            for (uint16_t c = col; c < missingCount; ++c) {
                mat[col][c] = dish_gf::mul(mat[col][c], invPivot);
            }
            for (size_t b = 0; b < slen; ++b) rhs[col][b] = dish_gf::mul(rhs[col][b], invPivot);
        }
        for (uint16_t r = 0; r < missingCount; ++r) {
            if (r == col || mat[r][col] == 0) continue;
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
    if (block.dataShards == 0) return false;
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

bool MoonlightVideoReassembler::assembleCurrentFrame(VideoFrameOutput& out) noexcept {
    for (uint8_t bi = 0; bi <= activeLastBlock_; ++bi) {
        if (!blocks_[bi].completed) return false;
    }
    assembledLen_ = 0;
    bool anyRepaired = false;
    bool isKeyframe = false;
    bool firstShard = true;

    for (uint8_t bi = 0; bi <= activeLastBlock_; ++bi) {
        const FecBlock& b = blocks_[bi];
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
                if (assembledLen_ + copyLen > assembled_.size()) return false;
                memcpy(assembled_.data() + assembledLen_, shard + startOff, copyLen);
                assembledLen_ += copyLen;
            }
        }
    }

    hasActiveFrame_ = false;
    haveCompletedAny_ = true;
    lastCompletedFrame_ = activeFrameIndex_;
    framesCompleted_++;
    if (anyRepaired) framesRepaired_++;

    out.frameIndex = activeFrameIndex_;
    out.keyframe = isKeyframe;
    out.repaired = anyRepaired;
    out.bytes = assembled_.data();
    out.len = assembledLen_;
    return assembledLen_ > 0U;
}

bool MoonlightVideoReassembler::pushPacket(const uint8_t* packet, const size_t len,
                                           VideoFrameOutput& out) noexcept {
    VideoPacketHeader hdr;
    if (!parseVideoPacketHeader(packet, len, hdr)) return false;
    if (haveCompletedAny_ && hdr.frameIndex <= lastCompletedFrame_) return false;

    const uint8_t* payload = packet + hdr.payloadOffset;
    const size_t payloadLen = len - hdr.payloadOffset;
    if (payloadLen == 0 || payloadLen > MAX_VIDEO_SHARD_BYTES) return false;

    // Single-shard frame without multi-FEC metadata (`dataShards == 0`).
    const uint16_t dataShards = hdr.dataShards == 0 ? 1U : hdr.dataShards;
    if (dataShards > MAX_VIDEO_SHARDS_PER_BLOCK || hdr.blockIndex >= MAX_VIDEO_FEC_BLOCKS) {
        return false;
    }

    if (!hasActiveFrame_ || hdr.frameIndex > activeFrameIndex_) {
        if (haveCompletedAny_ && hdr.frameIndex > lastCompletedFrame_ + 1U) {
            const uint32_t skipped = hdr.frameIndex - lastCompletedFrame_ - 1U;
            framesLost_ += skipped;
            if (!pendingLoss_) {
                pendingLoss_ = true;
                lossStartFrame_ = lastCompletedFrame_ + 1U;
            }
            lossEndFrame_ = hdr.frameIndex - 1U;
            pendingIdr_ = true;
        }
        startFrame(hdr.frameIndex, hdr.lastBlockIndex);
    } else if (hdr.frameIndex < activeFrameIndex_) {
        return false;
    }

    FecBlock& block = blocks_[hdr.blockIndex];
    block.dataShards = dataShards;
    if (payloadLen > block.shardLen) block.shardLen = static_cast<uint16_t>(payloadLen);

    if (hdr.shardIndex < dataShards) {
        if (!block.seen[hdr.shardIndex]) {
            uint8_t* dst =
                block.dataBuf.data() + static_cast<size_t>(hdr.shardIndex) * MAX_VIDEO_SHARD_BYTES;
            memset(dst, 0, MAX_VIDEO_SHARD_BYTES);
            memcpy(dst, payload, payloadLen);
            block.shardLengths[hdr.shardIndex] = static_cast<uint16_t>(payloadLen);
            block.seen[hdr.shardIndex] = true;
            block.dataReceived++;
        }
    } else {
        const auto parityRow = static_cast<uint16_t>(hdr.shardIndex - dataShards);
        if (parityRow < 64 && block.parityReceived < 64) {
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
                memset(dst, 0, MAX_VIDEO_SHARD_BYTES);
                memcpy(dst, payload, payloadLen);
                block.parityRows[block.parityReceived] = static_cast<uint8_t>(parityRow);
                block.parityReceived++;
            }
        }
    }

    if (!tryCompleteBlock(block)) return false;
    return assembleCurrentFrame(out);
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

void MoonlightAudioReassembler::configureCrypto(const bool encrypted,
                                                const uint8_t aesKey[AES128_KEY_BYTES],
                                                const uint32_t riKeyId) noexcept {
    encrypted_ = encrypted;
    riKeyId_ = riKeyId;
    if (encrypted && aesKey != nullptr) aes_.init(aesKey);
}

void MoonlightAudioReassembler::reset() noexcept {
    group_.active = false;
    recovered_ = 0;
}

void MoonlightAudioReassembler::resetGroup(const uint16_t baseSeq) noexcept {
    group_.active = true;
    group_.baseSeq = baseSeq;
    group_.shardLen = 0;
    group_.hasData.fill(false);
    group_.dataLens.fill(0);
    group_.hasParity.fill(false);
}

bool MoonlightAudioReassembler::decryptOpus(const uint16_t rtpSeq, const uint8_t* raw,
                                            const size_t rawLen, uint8_t* out,
                                            size_t& outLen) const noexcept {
    uint8_t iv[AES128_BLOCK_BYTES];
    buildAudioIv(riKeyId_, rtpSeq, iv);
    return aes_.decryptCbc(iv, raw, rawLen, out, &outLen, true);
}

#ifdef __linux__
namespace {

int openNonBlockingUdp(const int recvBufBytes) noexcept {
    const int fd = socket(AF_INET, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, IPPROTO_UDP);
    if (fd < 0) return -1;
    setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &recvBufBytes, sizeof(recvBufBytes));
#ifdef SO_BUSY_POLL
    const int busyPollUs = 50;
    setsockopt(fd, SOL_SOCKET, SO_BUSY_POLL, &busyPollUs, sizeof(busyPollUs));
#endif
    return fd;
}

} // namespace

MoonlightMediaViewer::MoonlightMediaViewer(dish_screen::WindowMailbox::LetGo letGo) noexcept
    : windows_(letGo) {}

MoonlightMediaViewer::~MoonlightMediaViewer() { close(); }

bool MoonlightMediaViewer::start(const MoonlightViewerConfig& config,
                                 std::unique_ptr<dish_screen::PictureDecoder> decoder,
                                 std::unique_ptr<dish_screen::SoundOutput> output) {
    close();
    config_ = config;
    stop_.store(false, std::memory_order_release);

    videoSock_ = openNonBlockingUdp(2 * 1024 * 1024);
    audioSock_ = openNonBlockingUdp(512 * 1024);
    if (videoSock_ < 0 || audioSock_ < 0) {
        close();
        return false;
    }

    videoRx_ =
        std::make_unique<MoonlightVideoReassembler>(config_.codecCode, config_.maxFrameBytes);
    audioRx_.configureCrypto(config_.encryptAudio, config_.aesKey.data(), config_.riKeyId);
    audioRx_.reset();
    for (size_t i = 0; i < FRAME_SLOTS; ++i) {
        slotBuffers_[i].resize(config_.maxFrameBytes);
        slotBusy_[i] = false;
    }
    nextSlot_ = 0;

    if (decoder) {
        picture_ = std::make_unique<dish_screen::PictureThread>(
            frames_, counters_, clock_, windows_, std::move(decoder), ladder_);
        picture_->start(nullptr, [](void*) {});
        picture_->wake();
    }
    if (output) {
        sound_ = std::make_unique<dish_screen::SoundThread>(packets_, std::move(output),
                                                            config_.audioChannels);
        if (!sound_->start(soundOn_)) sound_.reset();
    }

    rxThread_ = std::thread(&MoonlightMediaViewer::runReceiveLoop, this);
    return true;
}

void MoonlightMediaViewer::setWindow(ANativeWindow* const window) {
    const uint32_t ticket = windows_.post(window);
    if (picture_) picture_->wake();
    if (window == nullptr) windows_.waitServed(ticket, 1000);
}

void MoonlightMediaViewer::setSound(const bool on) {
    soundOn_ = on;
    if (sound_) sound_->setOn(on);
}

MoonlightReading MoonlightMediaViewer::read() {
    MoonlightReading r;
    const uint64_t heard = counters_.heardUs.load(std::memory_order_relaxed);
    const uint64_t now = clock_.nowUs();
    if (counters_.ended.load(std::memory_order_relaxed)) {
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
    r.decoderRunning = counters_.decoderRunning.load(std::memory_order_relaxed);
    r.decoderSpent = counters_.decoderSpent.load(std::memory_order_relaxed);
    r.behind = counters_.behind.load(std::memory_order_relaxed);
    r.framesShown = counters_.framesShown.load(std::memory_order_relaxed);
    r.framesLost = counters_.framesLost.load(std::memory_order_relaxed);
    r.framesRepaired = counters_.framesRepaired.load(std::memory_order_relaxed);
    r.bitsPerSecond = counters_.bitsPerSecond.load(std::memory_order_relaxed);
    r.shownPerSecond = counters_.shownPerSecond.load(std::memory_order_relaxed);
    r.decodeUs = counters_.decodeUs.load(std::memory_order_relaxed);
    r.renderUs = counters_.renderUs.load(std::memory_order_relaxed);
    r.hdr10Active = config_.hdr10 && config_.allowHdr10;
    return r;
}

LossFeedback MoonlightMediaViewer::pollLossFeedback() noexcept {
    const std::lock_guard<TrackedMutex> lock(lossMtx_);
    const LossFeedback copy = pendingLoss_;
    pendingLoss_.hasLoss = false;
    pendingLoss_.needsIdr = false;
    return copy;
}

void MoonlightMediaViewer::close() {
    stop_.store(true, std::memory_order_release);
    if (rxThread_.joinable()) rxThread_.join();
    if (picture_) {
        picture_->stop();
        picture_.reset();
    }
    if (sound_) {
        sound_->stop();
        sound_.reset();
    }
    if (videoSock_ >= 0) {
        ::close(videoSock_);
        videoSock_ = -1;
    }
    if (audioSock_ >= 0) {
        ::close(audioSock_);
        audioSock_ = -1;
    }
    const uint32_t ticket = windows_.post(nullptr);
    windows_.waitServed(ticket, 1000);
}

void MoonlightMediaViewer::sendPings(const uint32_t seq) noexcept {
    uint8_t ping[PING_PAYLOAD_BYTES + 4];
    static constexpr uint8_t kFallbackPing[4] = {'P', 'I', 'N', 'G'};
    if (videoSock_ >= 0 && config_.videoHost.sin_port != 0) {
        if (config_.hasVideoPing) {
            buildNatPing(config_.videoPing.data(), seq, ping);
            sendto(videoSock_, ping, sizeof(ping), 0,
                   reinterpret_cast<const sockaddr*>(&config_.videoHost),
                   sizeof(config_.videoHost));
        } else {
            sendto(videoSock_, kFallbackPing, sizeof(kFallbackPing), 0,
                   reinterpret_cast<const sockaddr*>(&config_.videoHost),
                   sizeof(config_.videoHost));
        }
    }
    if (audioSock_ >= 0 && config_.audioHost.sin_port != 0) {
        if (config_.hasAudioPing) {
            buildNatPing(config_.audioPing.data(), seq, ping);
            sendto(audioSock_, ping, sizeof(ping), 0,
                   reinterpret_cast<const sockaddr*>(&config_.audioHost),
                   sizeof(config_.audioHost));
        } else {
            sendto(audioSock_, kFallbackPing, sizeof(kFallbackPing), 0,
                   reinterpret_cast<const sockaddr*>(&config_.audioHost),
                   sizeof(config_.audioHost));
        }
    }
}

void MoonlightMediaViewer::reclaimReturnedSlots() noexcept {
    uint8_t returned = 0;
    while (frames_.givenBack.tryPop(returned)) {
        if (returned < FRAME_SLOTS) slotBusy_[returned] = false;
    }
    dish_screen::DecodedFrame dec;
    while (frames_.decoded.tryPop(dec)) {
        if (dec.shown) {
            counters_.framesShown.fetch_add(1, std::memory_order_relaxed);
            shownWindow_++;
        }
        if (dec.decodeUs > 0) counters_.decodeUs.store(dec.decodeUs, std::memory_order_relaxed);
        if (dec.renderUs > 0) counters_.renderUs.store(dec.renderUs, std::memory_order_relaxed);
    }
}

void MoonlightMediaViewer::handleVideoDatagram(const uint8_t* data, const size_t len,
                                               const uint64_t nowUs) {
    counters_.heardUs.store(nowUs, std::memory_order_relaxed);
    rxBytesWindow_ += len;
    if (!videoRx_) return;
    VideoFrameOutput frameOut;
    if (!videoRx_->pushPacket(data, len, frameOut)) return;

    reclaimReturnedSlots();
    size_t chosen = FRAME_SLOTS;
    for (size_t attempt = 0; attempt < FRAME_SLOTS; ++attempt) {
        const size_t idx = (nextSlot_ + attempt) % FRAME_SLOTS;
        if (!slotBusy_[idx]) {
            chosen = idx;
            nextSlot_ = (idx + 1) % FRAME_SLOTS;
            break;
        }
    }
    if (chosen == FRAME_SLOTS) return;

    std::vector<uint8_t>& buf = slotBuffers_[chosen];
    if (frameOut.len > buf.size()) return;
    memcpy(buf.data(), frameOut.bytes, frameOut.len);
    slotBusy_[chosen] = true;

    dish_screen::ReadyFrame rf;
    rf.bytes = buf.data();
    rf.len = static_cast<uint32_t>(frameOut.len);
    rf.frame = frameOut.frameIndex;
    rf.life = frames_.life.load(std::memory_order_acquire);
    rf.slot = static_cast<uint8_t>(chosen);
    rf.keyframe = frameOut.keyframe;
    rf.hdr10 = config_.hdr10;
    if (frames_.ready.tryPush(rf)) {
        if (picture_) picture_->wake();
    } else {
        slotBusy_[chosen] = false;
    }

    counters_.framesLost.store(videoRx_->framesLost(), std::memory_order_relaxed);
    counters_.framesRepaired.store(videoRx_->framesRepaired(), std::memory_order_relaxed);
    const LossFeedback fb = videoRx_->pollLossFeedback();
    if (fb.hasLoss) {
        const std::lock_guard<TrackedMutex> lock(lossMtx_);
        if (!pendingLoss_.hasLoss) pendingLoss_.startFrame = fb.startFrame;
        pendingLoss_.hasLoss = true;
        pendingLoss_.needsIdr = pendingLoss_.needsIdr || fb.needsIdr;
        pendingLoss_.endFrame = fb.endFrame;
        pendingLoss_.lastCompleteFrame = fb.lastCompleteFrame;
        pendingLoss_.framesLost = fb.framesLost;
        pendingLoss_.framesRepaired = fb.framesRepaired;
    }
}

void MoonlightMediaViewer::handleAudioDatagram(const uint8_t* data, const size_t len,
                                               const uint64_t nowUs) noexcept {
    counters_.heardUs.store(nowUs, std::memory_order_relaxed);
    rxBytesWindow_ += len;
    audioRx_.pushPacket(data, len, [this](const AudioPacketOutput& pkt) {
        if (pkt.opusLen == 0 || pkt.opusLen > dish_screen::MAX_SOUND_PACKET_BYTES) return;
        dish_screen::SoundPacket sp;
        sp.seq = ++soundSeq_;
        sp.primaryBytes = static_cast<uint16_t>(pkt.opusLen);
        sp.previousBytes = 0;
        sp.pcm16 = false;
        memcpy(sp.bytes.data(), pkt.opusBytes, pkt.opusLen);
        if (packets_.packets.tryPush(sp) && sound_) sound_->wake();
    });
}

void MoonlightMediaViewer::runReceiveLoop() {
#ifdef __ANDROID__
    dish::elevateCurrentThreadToInputPriority();
#endif
    uint32_t pingSeq = 0;
    uint64_t lastPingUs = 0;
    rxWindowStartUs_ = clock_.nowUs();
    std::array<uint8_t, 2048> buf{};

    sendPings(++pingSeq);
    lastPingUs = rxWindowStartUs_;

    while (!stop_.load(std::memory_order_acquire)) {
        pollfd pfds[2] = {
            {videoSock_, POLLIN, 0},
            {audioSock_, POLLIN, 0},
        };
        const int ready = poll(pfds, 2, 10);
        const uint64_t nowUs = clock_.nowUs();

        if (ready > 0) {
            if ((static_cast<unsigned int>(pfds[0].revents) & static_cast<unsigned int>(POLLIN)) !=
                0U) {
                for (;;) {
                    const ssize_t n = recv(videoSock_, buf.data(), buf.size(), 0);
                    if (n <= 0) break;
                    handleVideoDatagram(buf.data(), static_cast<size_t>(n), nowUs);
                }
            }
            if ((static_cast<unsigned int>(pfds[1].revents) & static_cast<unsigned int>(POLLIN)) !=
                0U) {
                for (;;) {
                    const ssize_t n = recv(audioSock_, buf.data(), buf.size(), 0);
                    if (n <= 0) break;
                    handleAudioDatagram(buf.data(), static_cast<size_t>(n), nowUs);
                }
            }
        }

        reclaimReturnedSlots();
        if (nowUs >= lastPingUs + 500'000ULL) {
            sendPings(++pingSeq);
            lastPingUs = nowUs;
        }
        if (nowUs >= rxWindowStartUs_ + 1'000'000ULL) {
            const uint64_t elapsedUs = nowUs - rxWindowStartUs_;
            const uint64_t bps = (rxBytesWindow_ * 8ULL * 1'000'000ULL) / elapsedUs;
            counters_.bitsPerSecond.store(bps, std::memory_order_relaxed);
            counters_.shownPerSecond.store(shownWindow_, std::memory_order_relaxed);
            rxBytesWindow_ = 0;
            shownWindow_ = 0;
            rxWindowStartUs_ = nowUs;
        }
    }
}
#endif

} // namespace dish_moonlight
