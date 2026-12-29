// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "moonlight_audio_reassembler.h"

#include <algorithm>
#include <cstring>
#include <utility>

#include "gf256.h"

namespace dish_moonlight {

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

bool MoonlightAudioReassembler::isNewerGroup(const uint16_t candidateBase,
                                             const uint16_t currentBase) noexcept {
    const auto diff = static_cast<uint16_t>(candidateBase - currentBase);
    return diff != 0U && diff < 0x8000U;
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

bool MoonlightAudioReassembler::decryptOpus(const uint16_t rtpSeq, const uint8_t* const raw,
                                            const size_t rawLen, uint8_t* const out,
                                            size_t& outLen) const noexcept {
    uint8_t iv[AES128_BLOCK_BYTES];
    buildAudioIv(riKeyId_, rtpSeq, iv);
    return aes_.decryptCbc(iv, raw, rawLen, out, &outLen, true);
}

void MoonlightAudioReassembler::emitOpus(const uint16_t seq, const uint8_t* const raw,
                                         const size_t rawLen, const AudioEmitFn onFrame,
                                         void* const ctx) const noexcept {
    if (onFrame == nullptr || rawLen == 0 || rawLen > MAX_AUDIO_PAYLOAD) return;
    if (encrypted_) {
        uint8_t plain[MAX_AUDIO_PAYLOAD];
        size_t plainLen = 0;
        if (!decryptOpus(seq, raw, rawLen, plain, plainLen)) return;
        onFrame(ctx, AudioPacketOutput{seq, plain, plainLen});
        return;
    }
    onFrame(ctx, AudioPacketOutput{seq, raw, rawLen});
}

void MoonlightAudioReassembler::emitContiguousReady(const AudioEmitFn onFrame,
                                                    void* const ctx) noexcept {
    while (group_.nextEmitIdx < AUDIO_FEC_DATA_SHARDS && group_.hasData[group_.nextEmitIdx]) {
        const size_t i = group_.nextEmitIdx;
        ++group_.nextEmitIdx;
        emitOpus(static_cast<uint16_t>(group_.baseSeq + i), group_.data[i].data(),
                 group_.dataLens[i], onFrame, ctx);
    }
}

void MoonlightAudioReassembler::flushRemainingInOrder(const AudioEmitFn onFrame,
                                                      void* const ctx) noexcept {
    for (size_t i = group_.nextEmitIdx; i < AUDIO_FEC_DATA_SHARDS; ++i) {
        if (group_.hasData[i]) {
            emitOpus(static_cast<uint16_t>(group_.baseSeq + i), group_.data[i].data(),
                     group_.dataLens[i], onFrame, ctx);
        }
    }
    group_.nextEmitIdx = static_cast<uint8_t>(AUDIO_FEC_DATA_SHARDS);
}

void MoonlightAudioReassembler::handleDataPacket(const uint8_t* const packet, const size_t len,
                                                 const AudioEmitFn onFrame,
                                                 void* const ctx) noexcept {
    const auto seq = static_cast<uint16_t>((static_cast<uint32_t>(packet[2]) << 8U) |
                                           static_cast<uint32_t>(packet[3]));
    const uint8_t* const payload = packet + RTP_BASE_HEADER_BYTES;
    const size_t payloadLen = len - RTP_BASE_HEADER_BYTES;
    if (payloadLen == 0 || payloadLen > MAX_AUDIO_PAYLOAD) return;

    const auto baseSeq = static_cast<uint16_t>(static_cast<uint32_t>(seq) & ~uint32_t{3U});
    if (!group_.active) {
        resetGroup(baseSeq);
    } else if (group_.baseSeq != baseSeq) {
        if (!isNewerGroup(baseSeq, group_.baseSeq)) return;
        flushRemainingInOrder(onFrame, ctx);
        resetGroup(baseSeq);
    }
    const auto idx = static_cast<size_t>(seq - baseSeq);
    if (idx < AUDIO_FEC_DATA_SHARDS && !group_.hasData[idx]) {
        group_.hasData[idx] = true;
        group_.dataLens[idx] = static_cast<uint16_t>(payloadLen);
        if (payloadLen > group_.shardLen) group_.shardLen = static_cast<uint16_t>(payloadLen);
        std::memcpy(group_.data[idx].data(), payload, payloadLen);
    }
    emitContiguousReady(onFrame, ctx);
    // If parity arrived before this data shard and we now have enough shards, recover the rest.
    if (group_.nextEmitIdx < AUDIO_FEC_DATA_SHARDS &&
        (group_.hasParity[0] || group_.hasParity[1])) {
        if (reconstructMissingAudio()) emitContiguousReady(onFrame, ctx);
    }
}

void MoonlightAudioReassembler::handleFecPacket(const uint8_t* const packet, const size_t len,
                                                const AudioEmitFn onFrame,
                                                void* const ctx) noexcept {
    if (len <= RTP_BASE_HEADER_BYTES + AUDIO_FEC_HEADER_BYTES) return;
    const uint8_t* const hdr = packet + RTP_BASE_HEADER_BYTES;
    const uint8_t fecIdx = hdr[0];
    const auto baseSeq = static_cast<uint16_t>((static_cast<uint32_t>(hdr[2]) << 8U) |
                                               static_cast<uint32_t>(hdr[3]));
    const uint8_t* const parity = hdr + AUDIO_FEC_HEADER_BYTES;
    const size_t parityLen = len - RTP_BASE_HEADER_BYTES - AUDIO_FEC_HEADER_BYTES;
    if (fecIdx >= AUDIO_FEC_PARITY_SHARDS || parityLen == 0 || parityLen > MAX_AUDIO_PAYLOAD) {
        return;
    }
    if (!group_.active) {
        resetGroup(baseSeq);
    } else if (group_.baseSeq != baseSeq) {
        if (!isNewerGroup(baseSeq, group_.baseSeq)) return;
        flushRemainingInOrder(onFrame, ctx);
        resetGroup(baseSeq);
    }
    group_.hasParity[fecIdx] = true;
    group_.parityLens[fecIdx] = static_cast<uint16_t>(parityLen);
    if (parityLen > group_.shardLen) group_.shardLen = static_cast<uint16_t>(parityLen);
    std::memcpy(group_.parity[fecIdx].data(), parity, parityLen);
    if (reconstructMissingAudio()) emitContiguousReady(onFrame, ctx);
}

void MoonlightAudioReassembler::pushPacket(const uint8_t* const packet, const size_t len,
                                           const AudioEmitFn onFrame, void* const ctx) noexcept {
    if (packet == nullptr || len < RTP_BASE_HEADER_BYTES) return;
    const auto pt = static_cast<uint8_t>(static_cast<uint32_t>(packet[1]) & 0x7FU);
    if (pt == RTP_PT_AUDIO_OPUS) {
        handleDataPacket(packet, len, onFrame, ctx);
    } else if (pt == RTP_PT_AUDIO_FEC) {
        handleFecPacket(packet, len, onFrame, ctx);
    }
}

void MoonlightAudioReassembler::flush(const AudioEmitFn onFrame, void* const ctx) noexcept {
    if (!group_.active) return;
    flushRemainingInOrder(onFrame, ctx);
    group_.active = false;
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
            std::memset(group_.data[i].data() + group_.dataLens[i], 0, slen - group_.dataLens[i]);
        }
    }

    // Non-destructive scratch rows for 1- or 2-shard GF(2^8) systematic Vandermonde RS(6,4) solve.
    std::array<std::array<uint8_t, MAX_AUDIO_PAYLOAD>, AUDIO_FEC_PARITY_SHARDS> rhs{};
    std::array<std::array<uint8_t, AUDIO_FEC_PARITY_SHARDS>, AUDIO_FEC_PARITY_SHARDS> mat{};
    for (size_t r = 0; r < missingCount; ++r) {
        const size_t pIdx = availParity[r];
        const size_t pLen = std::min<size_t>(group_.parityLens[pIdx], slen);
        std::memcpy(rhs[r].data(), group_.parity[pIdx].data(), pLen);
        if (pLen < slen) std::memset(rhs[r].data() + pLen, 0, slen - pLen);

        const uint8_t* const rowCoeffs = rs64Parity_.data() + pIdx * AUDIO_FEC_DATA_SHARDS;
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
        std::memcpy(group_.data[m].data(), rhs[c].data(), slen);
        group_.hasData[m] = true;
        group_.dataLens[m] = static_cast<uint16_t>(slen);
        ++recovered_;
    }
    return true;
}

} // namespace dish_moonlight
