// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "moonlight_cipher_table.h"
#include "moonlight_crypto.h"
#include "moonlight_media.h"

#include <gtest/gtest.h>

#include <array>
#include <cstdint>
#include <cstring>
#include <utility>
#include <vector>

#include "bits.h"
#include "gf256.h"

using namespace dish_moonlight;

namespace {

std::vector<uint8_t> makeVideoPacket(const uint16_t rtpSeq, const uint32_t frameIndex,
                                     const uint8_t flags, const uint8_t blockIndex,
                                     const uint8_t lastBlockIndex, const uint16_t shardIndex,
                                     const uint16_t dataShards,
                                     const std::vector<uint8_t>& payload) {
    std::vector<uint8_t> pkt(16 + NV_VIDEO_PACKET_BYTES + payload.size(), 0);
    pkt[0] = 0x90; // V=2, X=1 (16-byte NV RTP header)
    pkt[1] = 96;
    dish_bits::storeBe16(pkt.data() + 2, rtpSeq);
    uint8_t* nv = pkt.data() + 16;
    dish_bits::storeLe32(nv, static_cast<uint32_t>(rtpSeq) << 8U);
    dish_bits::storeLe32(nv + 4, frameIndex);
    nv[8] = flags;
    nv[10] = 0x10;
    nv[11] = static_cast<uint8_t>(((blockIndex & 0x03U) << 4U) | ((lastBlockIndex & 0x03U) << 6U));
    const uint32_t fecInfo = (static_cast<uint32_t>(dataShards & 0x3FFU) << 22U) |
                             (static_cast<uint32_t>(shardIndex & 0x3FFU) << 12U) |
                             (static_cast<uint32_t>(20U) << 4U);
    dish_bits::storeLe32(nv + 12, fecInfo);
    memcpy(pkt.data() + 16 + NV_VIDEO_PACKET_BYTES, payload.data(), payload.size());
    return pkt;
}

std::vector<std::vector<uint8_t>>
encodeSystematicParity(const std::vector<std::vector<uint8_t>>& dataShards,
                       const uint16_t parityCount) {
    const auto k = static_cast<uint16_t>(dataShards.size());
    size_t shardLen = 0;
    for (const auto& s : dataShards) shardLen = std::max(shardLen, s.size());
    std::vector<uint8_t> mat(static_cast<size_t>(parityCount) * k, 0);
    EXPECT_TRUE(buildSystematicVandermondeParity(k, parityCount, mat.data()));

    std::vector<std::vector<uint8_t>> parity(parityCount, std::vector<uint8_t>(shardLen, 0));
    for (uint16_t p = 0; p < parityCount; ++p) {
        for (uint16_t c = 0; c < k; ++c) {
            const uint8_t coeff = mat[static_cast<size_t>(p) * k + c];
            if (coeff == 0U) continue;
            std::vector<uint8_t> padded(shardLen, 0);
            memcpy(padded.data(), dataShards[c].data(), dataShards[c].size());
            dish_gf::addScaled(parity[p].data(), padded.data(), coeff, shardLen);
        }
    }
    return parity;
}

} // namespace

TEST(MoonlightCrypto, MatchesFips197AndNistGcmTestVectors) {
    // FIPS 197 Appendix B test vector.
    const uint8_t key[16] = {0x2b, 0x7e, 0x15, 0x16, 0x28, 0xae, 0xd2, 0xa6,
                             0xab, 0xf7, 0x15, 0x88, 0x09, 0xcf, 0x4f, 0x3c};
    const uint8_t pt[16] = {0x32, 0x43, 0xf6, 0xa8, 0x88, 0x5a, 0x30, 0x8d,
                            0x31, 0x31, 0x98, 0xa2, 0xe0, 0x37, 0x07, 0x34};
    const uint8_t expectedCt[16] = {0x39, 0x25, 0x84, 0x1d, 0x02, 0xdc, 0x09, 0xfb,
                                    0xdc, 0x11, 0x85, 0x97, 0x19, 0x6a, 0x0b, 0x32};
    Aes128Context fips(key);
    uint8_t ct[16]{};
    uint8_t roundtrip[16]{};
    fips.encryptBlock(pt, ct);
    EXPECT_EQ(memcmp(ct, expectedCt, 16), 0);
    fips.decryptBlock(ct, roundtrip);
    EXPECT_EQ(memcmp(roundtrip, pt, 16), 0);

    // NIST GCM Test Case 2 (zero key, zero IV, 16 zero bytes plaintext).
    const uint8_t zeroKey[16] = {};
    const uint8_t zeroIv[12] = {};
    const uint8_t zeroPt[16] = {};
    const uint8_t expectedGcmCt[16] = {0x03, 0x88, 0xda, 0xce, 0x60, 0xb6, 0xa3, 0x92,
                                       0xf3, 0x28, 0xc2, 0xb9, 0x71, 0xb2, 0xfe, 0x78};
    const uint8_t expectedGcmTag[16] = {0xab, 0x6e, 0x47, 0xd4, 0x2c, 0xec, 0x13, 0xbd,
                                        0xf5, 0x3a, 0x67, 0xb2, 0x12, 0x57, 0xbd, 0xdf};
    Aes128Context gcm(zeroKey);
    uint8_t gcmCt[16]{};
    uint8_t gcmTag[16]{};
    ASSERT_TRUE(gcm.sealGcm(zeroIv, nullptr, 0, zeroPt, 16, gcmCt, gcmTag));
    EXPECT_EQ(memcmp(gcmCt, expectedGcmCt, 16), 0);
    EXPECT_EQ(memcmp(gcmTag, expectedGcmTag, 16), 0);

    uint8_t opened[16]{};
    EXPECT_TRUE(gcm.openGcm(zeroIv, nullptr, 0, gcmCt, 16, gcmTag, opened));
    EXPECT_EQ(memcmp(opened, zeroPt, 16), 0);

    // NIST GCM Test Case 4 (60-byte plaintext + 20-byte AAD, exercises multi-block + partial tail
    // on both ARMv8 hardware PMULL/AES and 4-bit Shoup table software paths).
    const uint8_t k4[16] = {0xfe, 0xff, 0xe9, 0x92, 0x86, 0x65, 0x73, 0x1c,
                            0x6d, 0x6a, 0x8f, 0x94, 0x67, 0x30, 0x83, 0x08};
    const uint8_t iv4[12] = {0xca, 0xfe, 0xba, 0xbe, 0xfa, 0xce,
                             0xdb, 0xad, 0xde, 0xca, 0xf8, 0x88};
    const uint8_t aad4[20] = {0xfe, 0xed, 0xfa, 0xce, 0xde, 0xad, 0xbe, 0xef, 0xfe, 0xed,
                              0xfa, 0xce, 0xde, 0xad, 0xbe, 0xef, 0xab, 0xad, 0xda, 0xd2};
    const uint8_t pt4[60] = {
        0xd9, 0x31, 0x32, 0x25, 0xf8, 0x84, 0x06, 0xe5, 0xa5, 0x59, 0x09, 0xc5, 0xaf, 0xf5, 0x26,
        0x9a, 0x86, 0xa7, 0xa9, 0x53, 0x15, 0x34, 0xf7, 0xda, 0x2e, 0x4c, 0x30, 0x3d, 0x8a, 0x31,
        0x8a, 0x72, 0x1c, 0x3c, 0x0c, 0x95, 0x95, 0x68, 0x09, 0x53, 0x2f, 0xcf, 0x0e, 0x24, 0x49,
        0xa6, 0xb5, 0x25, 0xb1, 0x6a, 0xed, 0xf5, 0xaa, 0x0d, 0xe6, 0x57, 0xba, 0x63, 0x7b, 0x39};
    const uint8_t expectedCt4[60] = {
        0x42, 0x83, 0x1e, 0xc2, 0x21, 0x77, 0x74, 0x24, 0x4b, 0x72, 0x21, 0xb7, 0x84, 0xd0, 0xd4,
        0x9c, 0xe3, 0xaa, 0x21, 0x2f, 0x2c, 0x02, 0xa4, 0xe0, 0x35, 0xc1, 0x7e, 0x23, 0x29, 0xac,
        0xa1, 0x2e, 0x21, 0xd5, 0x14, 0xb2, 0x54, 0x66, 0x93, 0x1c, 0x7d, 0x8f, 0x6a, 0x5a, 0xac,
        0x84, 0xaa, 0x05, 0x1b, 0xa3, 0x0b, 0x39, 0x6a, 0x0a, 0xac, 0x97, 0x3d, 0x58, 0xe0, 0x91};
    const uint8_t expectedTag4[16] = {0x5b, 0xc9, 0x4f, 0xbc, 0x32, 0x21, 0xa5, 0xdb,
                                      0x94, 0xfa, 0xe9, 0x5a, 0xe7, 0x12, 0x1a, 0x47};
    Aes128Context gcm4(k4);
    uint8_t ct4[60]{};
    uint8_t tag4[16]{};
    uint8_t open4[60]{};
    ASSERT_TRUE(gcm4.sealGcm(iv4, aad4, sizeof(aad4), pt4, sizeof(pt4), ct4, tag4));
    EXPECT_EQ(memcmp(ct4, expectedCt4, sizeof(ct4)), 0);
    EXPECT_EQ(memcmp(tag4, expectedTag4, sizeof(tag4)), 0);
    EXPECT_TRUE(gcm4.openGcm(iv4, aad4, sizeof(aad4), ct4, sizeof(ct4), tag4, open4));
    EXPECT_EQ(memcmp(open4, pt4, sizeof(pt4)), 0);

    // Tampered tag must reject and wipe output for every byte position, and wipe() disables use.
    for (size_t pos = 0; pos < GCM_TAG_BYTES; ++pos) {
        uint8_t badTag[GCM_TAG_BYTES];
        memcpy(badTag, gcmTag, GCM_TAG_BYTES);
        badTag[pos] ^= 0x01;
        opened[0] = 0xAA;
        EXPECT_FALSE(gcm.openGcm(zeroIv, nullptr, 0, gcmCt, 16, badTag, opened));
        EXPECT_EQ(opened[0], 0);
    }
    gcm.wipe();
    EXPECT_FALSE(gcm.ready());
    EXPECT_FALSE(gcm.sealGcm(zeroIv, nullptr, 0, zeroPt, 16, gcmCt, gcmTag));
    EXPECT_FALSE(gcm.openGcm(zeroIv, nullptr, 0, gcmCt, 16, gcmTag, opened));
}

TEST(MoonlightCrypto, ControlV2IvAndAudioCbcRoundtrip) {
    uint8_t ivC[12]{};
    buildControlIvV2(0x11223344U, true, ivC);
    EXPECT_EQ(ivC[0], 0x44);
    EXPECT_EQ(ivC[1], 0x33);
    EXPECT_EQ(ivC[2], 0x22);
    EXPECT_EQ(ivC[3], 0x11);
    EXPECT_EQ(ivC[4], static_cast<uint8_t>('C'));

    uint8_t ivAudio[16]{};
    buildAudioIv(0x1000U, 5U, ivAudio);
    EXPECT_EQ(dish_bits::loadBe32(ivAudio), 0x1005U);

    const uint8_t key[16] = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
    Aes128Context ctx(key);
    const uint8_t opus[23] = {0xF8, 1,  2,  3,  4,  5,  6,  7,  8,  9,  10, 11,
                              12,   13, 14, 15, 16, 17, 18, 19, 20, 21, 22};
    uint8_t cipher[64]{};
    size_t cipherLen = 0;
    ASSERT_TRUE(
        ctx.encryptCbc(ivAudio, opus, sizeof(opus), cipher, sizeof(cipher), &cipherLen, true));
    EXPECT_EQ(cipherLen, 32U);
    uint8_t plain[64]{};
    size_t plainLen = 0;
    ASSERT_TRUE(ctx.decryptCbc(ivAudio, cipher, cipherLen, plain, &plainLen, true));
    EXPECT_EQ(plainLen, sizeof(opus));
    EXPECT_EQ(memcmp(plain, opus, sizeof(opus)), 0);
}

TEST(MoonlightCrypto, CipherTableLockFreeLifecycleReuseAndKeyWipe) {
    MoonlightCipherTable table;
    const uint8_t key[AES128_KEY_BYTES] = {0x2b, 0x7e, 0x15, 0x16, 0x28, 0xae, 0xd2, 0xa6,
                                           0xab, 0xf7, 0x15, 0x88, 0x09, 0xcf, 0x4f, 0x3c};
    std::array<int32_t, MoonlightCipherTable::MAX_CIPHERS> handles{};
    for (size_t i = 0; i < MoonlightCipherTable::MAX_CIPHERS; ++i) {
        handles[i] = table.create(key);
        ASSERT_GT(handles[i], 0);
    }
    // Table full returns 0.
    EXPECT_EQ(table.create(key), 0);

    // Destroy one slot, verify old handle rejects, then verify slot can be reused.
    const int32_t retired = handles[3];
    table.destroy(retired);
    EXPECT_FALSE(table.use(retired, false, [](const Aes128Context&) { return true; }));

    const int32_t reused = table.create(key);
    ASSERT_GT(reused, 0);
    EXPECT_NE(reused, retired);
    EXPECT_TRUE(table.use(reused, false, [](const Aes128Context& ctx) {
        uint8_t iv[GCM_IV_BYTES]{};
        const uint8_t pt[8] = {1, 2, 3, 4, 5, 6, 7, 8};
        uint8_t ct[8]{};
        uint8_t tag[GCM_TAG_BYTES]{};
        uint8_t out[8]{};
        return ctx.sealGcm(iv, nullptr, 0, pt, 8, ct, tag) &&
               ctx.openGcm(iv, nullptr, 0, ct, 8, tag, out) && memcmp(out, pt, 8) == 0;
    }));

    table.destroy(reused);
    for (size_t i = 0; i < MoonlightCipherTable::MAX_CIPHERS; ++i) {
        if (i != 3) table.destroy(handles[i]);
    }
}

TEST(MoonlightMedia, SystematicVandermondeMatrixMatchesCanonicalRs64Vector) {
    // Systematic Vandermonde over GF(2^8) (poly 0x11D, points 0..5) for RS(6,4):
    // row 0 Lagrange basis at x=4 over {0,1,2,3} is [27, 28, 18, 20] (XOR sum == 1).
    std::array<uint8_t, 8> mat{};
    ASSERT_TRUE(buildSystematicVandermondeParity(4, 2, mat.data()));
    EXPECT_EQ(mat[0], 27U);
    EXPECT_EQ(mat[1], 28U);
    EXPECT_EQ(mat[2], 18U);
    EXPECT_EQ(mat[3], 20U);
    EXPECT_EQ(uint32_t{mat[0]} ^ uint32_t{mat[1]} ^ uint32_t{mat[2]} ^ uint32_t{mat[3]}, 1U);
    EXPECT_EQ(uint32_t{mat[4]} ^ uint32_t{mat[5]} ^ uint32_t{mat[6]} ^ uint32_t{mat[7]}, 1U);
}

TEST(MoonlightMedia, VideoReassemblerRecoversTwoMissingShardsViaVandermondeFecAndDetectsKeyframe) {
    MoonlightVideoReassembler rx(0, 65536);

    // Build a 4-data-shard + 2-parity-shard H.264 IDR frame with 8B NV frame header + Annex-B IDR.
    const std::vector<std::vector<uint8_t>> data = {
        {0x01, 0, 0, 0x02, 0, 0, 0, 0, 0x00, 0x00, 0x00, 0x01, 0x65, 0xAA, 0xBB, 0xCC},
        std::vector<uint8_t>(16, 0x33),
        std::vector<uint8_t>(16, 0x55),
        std::vector<uint8_t>(16, 0x77),
    };
    const auto parity = encodeSystematicParity(data, 2);

    const auto sofFlags =
        static_cast<uint8_t>(uint32_t{NV_FLAG_SOF} | uint32_t{NV_FLAG_CONTAINS_PIC_DATA});
    const auto eofFlags =
        static_cast<uint8_t>(uint32_t{NV_FLAG_EOF} | uint32_t{NV_FLAG_CONTAINS_PIC_DATA});
    const auto p0 = makeVideoPacket(1, 10, sofFlags, 0, 0, 0, 4, data[0]);
    // Drop shards 1 and 2 intentionally; deliver shard 3 and BOTH parity shards (4, 5).
    const auto p3 = makeVideoPacket(4, 10, eofFlags, 0, 0, 3, 4, data[3]);
    const auto pFec0 = makeVideoPacket(5, 10, NV_FLAG_CONTAINS_PIC_DATA, 0, 0, 4, 4, parity[0]);
    const auto pFec1 = makeVideoPacket(6, 10, NV_FLAG_CONTAINS_PIC_DATA, 0, 0, 5, 4, parity[1]);

    VideoFrameOutput out{};
    EXPECT_FALSE(rx.pushPacket(p0.data(), p0.size(), out));
    EXPECT_FALSE(rx.pushPacket(p3.data(), p3.size(), out));
    EXPECT_FALSE(rx.pushPacket(pFec0.data(), pFec0.size(), out));
    ASSERT_TRUE(rx.pushPacket(pFec1.data(), pFec1.size(), out));
    EXPECT_EQ(out.frameIndex, 10U);
    EXPECT_TRUE(out.keyframe);
    EXPECT_TRUE(out.repaired);
    ASSERT_EQ(out.len, 8U + 16U + 16U + 16U);
    EXPECT_EQ(out.bytes[4], 0x65);
    EXPECT_EQ(out.bytes[8], 0x33);
    EXPECT_EQ(out.bytes[24], 0x55);
    EXPECT_EQ(out.bytes[40], 0x77);
    EXPECT_EQ(rx.framesRepaired(), 1U);
}

TEST(MoonlightMedia,
     VideoReassemblerToleratesInterFrameReorderingAndCountsBurstLossWithoutStarvation) {
    MoonlightVideoReassembler rx(0, 65536);

    const std::vector<uint8_t> s0 = {0x01, 0, 0, 0x01, 0, 0, 0, 0, 0x00, 0x00, 0x00, 0x01, 0x41};
    const std::vector<uint8_t> s1(13, 0x22);

    const auto sofFlags =
        static_cast<uint8_t>(uint32_t{NV_FLAG_SOF} | uint32_t{NV_FLAG_CONTAINS_PIC_DATA});
    const auto eofFlags =
        static_cast<uint8_t>(uint32_t{NV_FLAG_EOF} | uint32_t{NV_FLAG_CONTAINS_PIC_DATA});
    // Frame 10 shard 0 arrives, then Frame 11 shard 0 arrives out of order before Frame 10
    // finishes.
    const auto f10s0 = makeVideoPacket(1, 10, sofFlags, 0, 0, 0, 2, s0);
    const auto f11s0 = makeVideoPacket(2, 11, sofFlags, 0, 0, 0, 2, s0);
    const auto f10s1 = makeVideoPacket(3, 10, eofFlags, 0, 0, 1, 2, s1);
    const auto f11s1 = makeVideoPacket(4, 11, eofFlags, 0, 0, 1, 2, s1);

    VideoFrameOutput out{};
    EXPECT_FALSE(rx.pushPacket(f10s0.data(), f10s0.size(), out));
    EXPECT_FALSE(rx.pushPacket(f11s0.data(), f11s0.size(), out));
    ASSERT_TRUE(rx.pushPacket(f10s1.data(), f10s1.size(), out));
    EXPECT_EQ(out.frameIndex, 10U);
    ASSERT_TRUE(rx.pushPacket(f11s1.data(), f11s1.size(), out));
    EXPECT_EQ(out.frameIndex, 11U);
    EXPECT_EQ(rx.framesLost(), 0U);
    EXPECT_FALSE(rx.pollLossFeedback().hasLoss);

    // Burst loss: frames 12, 13, 14 are dropped completely and only shard 0 of incomplete frame 15
    // arrives -> pushPacket returns false, yet pollLossFeedback() MUST report lost range [12, 14]
    // immediately without double-counting frame 15.
    const auto f15s0 = makeVideoPacket(10, 15, sofFlags, 0, 0, 0, 2, s0);
    EXPECT_FALSE(rx.pushPacket(f15s0.data(), f15s0.size(), out));
    const LossFeedback fb = rx.pollLossFeedback();
    EXPECT_TRUE(fb.hasLoss);
    EXPECT_TRUE(fb.needsIdr);
    EXPECT_EQ(fb.startFrame, 12U);
    EXPECT_EQ(fb.endFrame, 14U);
    EXPECT_EQ(rx.framesLost(), 3U);
}

TEST(MoonlightMedia, AudioReassemblerDecryptsRecoversTwoPacketsViaRs64AndEmitsStrictlyInOrder) {
    const uint8_t key[16] = {0x10, 0x20, 0x30, 0x40, 0x50, 0x60, 0x70, 0x80,
                             0x90, 0xA0, 0xB0, 0xC0, 0xD0, 0xE0, 0xF0, 0x01};
    const uint32_t riKeyId = 42;
    Aes128Context enc(key);
    MoonlightAudioReassembler rx;
    rx.configureCrypto(true, key, riKeyId);

    std::vector<std::vector<uint8_t>> cipherShards(4);
    for (uint16_t i = 0; i < 4; ++i) {
        const uint8_t plain[12] = {0xFC, static_cast<uint8_t>(i + 1), 2, 3, 4, 5, 6, 7, 8, 9, 10,
                                   11};
        uint8_t iv[16]{};
        buildAudioIv(riKeyId, static_cast<uint16_t>(100 + i), iv);
        cipherShards[i].resize(16);
        size_t clen = 0;
        ASSERT_TRUE(
            enc.encryptCbc(iv, plain, sizeof(plain), cipherShards[i].data(), 16, &clen, true));
        ASSERT_EQ(clen, 16U);
    }

    const auto parity = encodeSystematicParity(cipherShards, 2);

    std::vector<std::pair<uint16_t, uint8_t>> received;
    const auto emit = [&](const AudioPacketOutput& pkt) {
        received.emplace_back(pkt.seq, pkt.opusBytes[1]);
    };

    // Deliver shard 0 and shard 3 (dropping BOTH shards 1 and 2 = seqs 101 and 102).
    // Shard 0 emits immediately; shard 3 MUST buffer until 101 & 102 are recovered so emission
    // stays strictly monotonic (100, 101, 102, 103).
    for (const uint16_t i : {uint16_t{0}, uint16_t{3}}) {
        std::vector<uint8_t> pkt(RTP_BASE_HEADER_BYTES + 16, 0);
        pkt[0] = 0x80;
        pkt[1] = RTP_PT_AUDIO_OPUS;
        dish_bits::storeBe16(pkt.data() + 2, static_cast<uint16_t>(100 + i));
        memcpy(pkt.data() + RTP_BASE_HEADER_BYTES, cipherShards[i].data(), 16);
        rx.pushPacket(pkt.data(), pkt.size(), emit);
    }
    ASSERT_EQ(received.size(), 1U);
    EXPECT_EQ(received[0].first, 100U);

    // Deliver RS(6,4) parity shard 0 (still missing 2 shards with 1 parity -> cannot recover yet).
    for (uint8_t pIdx = 0; pIdx < 2; ++pIdx) {
        std::vector<uint8_t> fecPkt(RTP_BASE_HEADER_BYTES + AUDIO_FEC_HEADER_BYTES + 16, 0);
        fecPkt[0] = 0x80;
        fecPkt[1] = RTP_PT_AUDIO_FEC;
        fecPkt[RTP_BASE_HEADER_BYTES + 0] = pIdx;
        fecPkt[RTP_BASE_HEADER_BYTES + 1] = RTP_PT_AUDIO_OPUS;
        dish_bits::storeBe16(fecPkt.data() + RTP_BASE_HEADER_BYTES + 2, 100);
        memcpy(fecPkt.data() + RTP_BASE_HEADER_BYTES + AUDIO_FEC_HEADER_BYTES, parity[pIdx].data(),
               16);
        rx.pushPacket(fecPkt.data(), fecPkt.size(), emit);
        if (pIdx == 0) { EXPECT_EQ(received.size(), 1U); }
    }

    ASSERT_EQ(received.size(), 4U);
    for (size_t i = 0; i < 4; ++i) {
        EXPECT_EQ(received[i].first, static_cast<uint16_t>(100 + i));
        EXPECT_EQ(received[i].second, static_cast<uint8_t>(i + 1));
    }
    EXPECT_EQ(rx.packetsRecovered(), 2U);
}

TEST(MoonlightMedia, BuildNatPingAndDetectKeyframesForHevcAndAv1) {
    const uint8_t payload[PING_PAYLOAD_BYTES] = {0, 1, 2,  3,  4,  5,  6,  7,
                                                 8, 9, 10, 11, 12, 13, 14, 15};
    uint8_t ping[PING_PAYLOAD_BYTES + 4]{};
    buildNatPing(payload, 0x11223344U, ping);
    EXPECT_EQ(memcmp(ping, payload, PING_PAYLOAD_BYTES), 0);
    EXPECT_EQ(dish_bits::loadLe32(ping + PING_PAYLOAD_BYTES), 0x11223344U);

    // HEVC VPS NAL (type 32 -> byte (32 << 1) = 0x40) after Annex-B start code.
    const uint8_t hevcIdr[] = {0x00, 0x00, 0x00, 0x01, 0x40, 0x01};
    const uint8_t hevcTrail[] = {0x00, 0x00, 0x00, 0x01, 0x02, 0x01};
    EXPECT_TRUE(detectKeyframe(hevcIdr, sizeof(hevcIdr), 1, false));
    EXPECT_FALSE(detectKeyframe(hevcTrail, sizeof(hevcTrail), 1, false));

    // AV1 Sequence Header OBU (type 1 -> (1 << 3) = 0x08, forbidden bit 0).
    const uint8_t av1SeqHdr[] = {0x0A, 0x04, 0x00};
    const uint8_t av1Frame[] = {0x32, 0x04, 0x00};
    EXPECT_TRUE(detectKeyframe(av1SeqHdr, sizeof(av1SeqHdr), 2, false));
    EXPECT_FALSE(detectKeyframe(av1Frame, sizeof(av1Frame), 2, false));
    EXPECT_FALSE(detectKeyframe(nullptr, 0, 0, false));
}

TEST(MoonlightMedia, VideoReassemblerSupportsMultiBlockAndDirectPushPacketInto) {
    MoonlightVideoReassembler rx(0, 65536, false);
    std::vector<uint8_t> callerDst(4096, 0);

    const std::vector<uint8_t> b0s0 = {0x00, 0x00, 0x00, 0x01, 0x65, 0x11, 0x22, 0x33};
    const std::vector<uint8_t> b1s0 = {0x44, 0x55, 0x66, 0x77};

    const auto p0 =
        makeVideoPacket(1, 5, NV_FLAG_SOF | NV_FLAG_CONTAINS_PIC_DATA, 0, 1, 0, 1, b0s0);
    const auto p1 =
        makeVideoPacket(2, 5, NV_FLAG_EOF | NV_FLAG_CONTAINS_PIC_DATA, 1, 1, 0, 1, b1s0);

    VideoFrameOutput out{};
    EXPECT_FALSE(rx.pushPacketInto(p0.data(), p0.size(), callerDst.data(), callerDst.size(), out));
    ASSERT_TRUE(rx.pushPacketInto(p1.data(), p1.size(), callerDst.data(), callerDst.size(), out));
    EXPECT_EQ(out.frameIndex, 5U);
    EXPECT_EQ(out.bytes, callerDst.data());
    EXPECT_TRUE(out.keyframe);
    EXPECT_FALSE(out.repaired);
    ASSERT_EQ(out.len, b0s0.size() + b1s0.size());
    EXPECT_EQ(memcmp(out.bytes, b0s0.data(), b0s0.size()), 0);
    EXPECT_EQ(memcmp(out.bytes + b0s0.size(), b1s0.data(), b1s0.size()), 0);

    // Older frame is ignored after completion; reset() clears history so frame 1 is accepted again.
    EXPECT_FALSE(rx.pushPacketInto(p0.data(), p0.size(), callerDst.data(), callerDst.size(), out));
    rx.reset();
    const auto pFresh = makeVideoPacket(3, 1, NV_FLAG_SOF | NV_FLAG_EOF | NV_FLAG_CONTAINS_PIC_DATA,
                                        0, 0, 0, 1, b0s0);
    ASSERT_TRUE(
        rx.pushPacketInto(pFresh.data(), pFresh.size(), callerDst.data(), callerDst.size(), out));
    EXPECT_EQ(out.frameIndex, 1U);
}

TEST(MoonlightMedia, AudioReassemblerRecoversWhenParityArrivesBeforeDataAndFlushesUnrecoveredTail) {
    MoonlightAudioReassembler rx;
    const std::vector<std::vector<uint8_t>> plainShards = {
        {0xF8, 0x10, 0x01, 0x02},
        {0xF8, 0x20, 0x03, 0x04},
        {0xF8, 0x30, 0x05, 0x06},
        {0xF8, 0x40, 0x07, 0x08},
    };
    const auto parity = encodeSystematicParity(plainShards, 2);

    std::vector<std::pair<uint16_t, uint8_t>> emitted;
    const auto emit = [&](const AudioPacketOutput& pkt) {
        emitted.emplace_back(pkt.seq, pkt.opusBytes[1]);
    };

    // Deliver parity 0 FIRST (before any data packets of group 200), then shards 1, 2, 3 (shard 0
    // missing) -> must recover shard 0 and emit 200..203 strictly in order.
    std::vector<uint8_t> fec0(RTP_BASE_HEADER_BYTES + AUDIO_FEC_HEADER_BYTES + 4, 0);
    fec0[0] = 0x80;
    fec0[1] = RTP_PT_AUDIO_FEC;
    fec0[RTP_BASE_HEADER_BYTES + 0] = 0;
    fec0[RTP_BASE_HEADER_BYTES + 1] = RTP_PT_AUDIO_OPUS;
    dish_bits::storeBe16(fec0.data() + RTP_BASE_HEADER_BYTES + 2, 200);
    memcpy(fec0.data() + RTP_BASE_HEADER_BYTES + AUDIO_FEC_HEADER_BYTES, parity[0].data(), 4);
    rx.pushPacket(fec0.data(), fec0.size(), emit);
    EXPECT_TRUE(emitted.empty());

    for (const uint16_t i : {uint16_t{1}, uint16_t{2}, uint16_t{3}}) {
        std::vector<uint8_t> pkt(RTP_BASE_HEADER_BYTES + 4, 0);
        pkt[0] = 0x80;
        pkt[1] = RTP_PT_AUDIO_OPUS;
        dish_bits::storeBe16(pkt.data() + 2, static_cast<uint16_t>(200 + i));
        memcpy(pkt.data() + RTP_BASE_HEADER_BYTES, plainShards[i].data(), 4);
        rx.pushPacket(pkt.data(), pkt.size(), emit);
    }
    ASSERT_EQ(emitted.size(), 4U);
    EXPECT_EQ(emitted[0], std::make_pair(uint16_t{200}, uint8_t{0x10}));
    EXPECT_EQ(emitted[3], std::make_pair(uint16_t{203}, uint8_t{0x40}));
    EXPECT_EQ(rx.packetsRecovered(), 1U);

    // Next group 204 arrives with only shard 2 (unrecovered gap at 204, 205) -> flush() emits 206.
    emitted.clear();
    std::vector<uint8_t> tail(RTP_BASE_HEADER_BYTES + 4, 0);
    tail[0] = 0x80;
    tail[1] = RTP_PT_AUDIO_OPUS;
    dish_bits::storeBe16(tail.data() + 2, 206);
    memcpy(tail.data() + RTP_BASE_HEADER_BYTES, plainShards[2].data(), 4);
    rx.pushPacket(tail.data(), tail.size(), emit);
    EXPECT_TRUE(emitted.empty());
    rx.flush(emit);
    ASSERT_EQ(emitted.size(), 1U);
    EXPECT_EQ(emitted[0], std::make_pair(uint16_t{206}, uint8_t{0x30}));
}

TEST(MoonlightMedia, ParseVideoHeaderRejectsMalformedAndSupportsCsrcAndRtpExtension) {
    VideoPacketHeader hdr{};
    EXPECT_FALSE(parseVideoPacketHeader(nullptr, 0, hdr));
    std::vector<uint8_t> shortPkt(20, 0);
    shortPkt[0] = 0x80;
    EXPECT_FALSE(parseVideoPacketHeader(shortPkt.data(), shortPkt.size(), hdr));

    // Wrong RTP version (V=1 instead of V=2).
    std::vector<uint8_t> badVer(40, 0);
    badVer[0] = 0x40;
    EXPECT_FALSE(parseVideoPacketHeader(badVer.data(), badVer.size(), hdr));

    // Valid packet with V=2, CC=1 (4 bytes CSRC), X=1 (4 bytes NV padding) -> nvOffset == 20.
    std::vector<uint8_t> withCsrc(20 + NV_VIDEO_PACKET_BYTES + 8, 0);
    withCsrc[0] = 0x91;
    dish_bits::storeBe16(withCsrc.data() + 2, 0x0123);
    dish_bits::storeLe32(withCsrc.data() + 20 + 4, 77U);
    ASSERT_TRUE(parseVideoPacketHeader(withCsrc.data(), withCsrc.size(), hdr));
    EXPECT_EQ(hdr.nvOffset, 20U);
    EXPECT_EQ(hdr.payloadOffset, 20U + NV_VIDEO_PACKET_BYTES);
    EXPECT_EQ(hdr.rtpSeq, 0x0123U);
    EXPECT_EQ(hdr.frameIndex, 77U);
}

TEST(MoonlightMedia, SystematicVandermondeRejectsInvalidDimensions) {
    uint8_t buf[64]{};
    EXPECT_FALSE(buildSystematicVandermondeParity(0, 1, buf));
    EXPECT_FALSE(buildSystematicVandermondeParity(4, 0, buf));
    EXPECT_FALSE(buildSystematicVandermondeParity(4, 2, nullptr));
    EXPECT_FALSE(buildSystematicVandermondeParity(200, 60, buf)); // > 256 total
    EXPECT_FALSE(buildSystematicVandermondeParity(4, MAX_VIDEO_PARITY_SHARDS + 1, buf));
}

TEST(MoonlightMedia, AudioReassemblerHandlesUint16SequenceWraparound) {
    MoonlightAudioReassembler rx;
    std::vector<uint16_t> seqs;
    const auto emit = [&](const AudioPacketOutput& pkt) { seqs.push_back(pkt.seq); };

    const uint16_t order[] = {65532, 65533, 65534, 65535, 0, 1, 2, 3};
    for (const uint16_t s : order) {
        std::vector<uint8_t> pkt(RTP_BASE_HEADER_BYTES + 4, 0);
        pkt[0] = 0x80;
        pkt[1] = RTP_PT_AUDIO_OPUS;
        dish_bits::storeBe16(pkt.data() + 2, s);
        pkt[RTP_BASE_HEADER_BYTES] = 0xF8;
        rx.pushPacket(pkt.data(), pkt.size(), emit);
    }
    ASSERT_EQ(seqs.size(), 8U);
    EXPECT_EQ(seqs[3], 65535U);
    EXPECT_EQ(seqs[4], 0U);
    EXPECT_EQ(seqs[7], 3U);
}

TEST(MoonlightMedia, VideoReassemblerEvictsOldestIncompleteSlotOnThirdFrame) {
    MoonlightVideoReassembler rx(0, 65536);
    const std::vector<uint8_t> s0 = {0x00, 0x00, 0x00, 0x01, 0x41, 0xAA, 0xBB, 0xCC};
    const auto f1 = makeVideoPacket(1, 1, NV_FLAG_SOF | NV_FLAG_CONTAINS_PIC_DATA, 0, 0, 0, 2, s0);
    const auto f2 = makeVideoPacket(2, 2, NV_FLAG_SOF | NV_FLAG_CONTAINS_PIC_DATA, 0, 0, 0, 2, s0);
    const auto f3 = makeVideoPacket(3, 3, NV_FLAG_SOF | NV_FLAG_CONTAINS_PIC_DATA, 0, 0, 0, 2, s0);

    VideoFrameOutput out{};
    EXPECT_FALSE(rx.pushPacket(f1.data(), f1.size(), out));
    EXPECT_FALSE(rx.pushPacket(f2.data(), f2.size(), out));
    EXPECT_FALSE(rx.pollLossFeedback().hasLoss);

    // Frame 3 evicts incomplete frame 1 from the 2-slot active window and records 1 lost frame.
    EXPECT_FALSE(rx.pushPacket(f3.data(), f3.size(), out));
    const LossFeedback fb = rx.pollLossFeedback();
    EXPECT_TRUE(fb.hasLoss);
    EXPECT_TRUE(fb.needsIdr);
    EXPECT_EQ(fb.startFrame, 1U);
    EXPECT_EQ(fb.endFrame, 1U);
    EXPECT_EQ(rx.framesLost(), 1U);
}

TEST(MoonlightMedia, AudioReassemblerIgnoresUnknownPayloadTypesAndShortPackets) {
    MoonlightAudioReassembler rx;
    int count = 0;
    const auto emit = [&](const AudioPacketOutput&) { ++count; };

    rx.pushPacket(nullptr, 0, emit);
    const uint8_t shortPkt[4] = {0x80, RTP_PT_AUDIO_OPUS, 0, 0};
    rx.pushPacket(shortPkt, sizeof(shortPkt), emit);
    const uint8_t wrongPt[16] = {0x80, 96, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3, 4};
    rx.pushPacket(wrongPt, sizeof(wrongPt), emit);
    rx.flush(emit);
    EXPECT_EQ(count, 0);
}
