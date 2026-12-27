// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "moonlight_crypto.h"
#include "moonlight_media.h"

#include <gtest/gtest.h>

#include <array>
#include <cstdint>
#include <cstring>
#include <vector>

#include "bits.h"
#include "gf256.h"

using namespace dish_moonlight;

namespace {

std::vector<uint8_t> makeVideoPacket(const uint16_t rtpSeq, const uint32_t frameIndex,
                                     const uint8_t flags, const uint8_t blockIndex,
                                     const uint8_t lastBlockIndex, const uint16_t shardIndex,
                                     const uint16_t dataShards, const std::vector<uint8_t>& payload) {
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

    // Tampered tag must reject and wipe output.
    gcmTag[0] ^= 0x01;
    opened[0] = 0xAA;
    EXPECT_FALSE(gcm.openGcm(zeroIv, nullptr, 0, gcmCt, 16, gcmTag, opened));
    EXPECT_EQ(opened[0], 0);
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
    const uint8_t opus[23] = {0xF8, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11,
                              12,   13, 14, 15, 16, 17, 18, 19, 20, 21, 22};
    uint8_t cipher[64]{};
    size_t cipherLen = 0;
    ASSERT_TRUE(ctx.encryptCbc(ivAudio, opus, sizeof(opus), cipher, sizeof(cipher), &cipherLen, true));
    EXPECT_EQ(cipherLen, 32U);
    uint8_t plain[64]{};
    size_t plainLen = 0;
    ASSERT_TRUE(ctx.decryptCbc(ivAudio, cipher, cipherLen, plain, &plainLen, true));
    EXPECT_EQ(plainLen, sizeof(opus));
    EXPECT_EQ(memcmp(plain, opus, sizeof(opus)), 0);
}

TEST(MoonlightMedia, VideoReassemblerRecoversMissingShardWithXorFecAndDetectsKeyframe) {
    MoonlightVideoReassembler rx(0, 65536);

    // Build a 3-data-shard H.264 IDR frame with 8B NV frame header + Annex-B IDR NAL.
    std::vector<uint8_t> s0 = {0x01, 0, 0, 0x02, 0, 0, 0, 0, 0x00, 0x00, 0x00, 0x01, 0x65, 0xAA, 0xBB, 0xCC};
    std::vector<uint8_t> s1(16, 0x33);
    std::vector<uint8_t> s2(16, 0x55);
    std::vector<uint8_t> parity(16, 0);
    for (size_t i = 0; i < 16; ++i) parity[i] = static_cast<uint8_t>(s0[i] ^ s1[i] ^ s2[i]);

    const auto p0 = makeVideoPacket(1, 10, NV_FLAG_SOF | NV_FLAG_CONTAINS_PIC_DATA, 0, 0, 0, 3, s0);
    // Drop shard 1 intentionally and supply parity shard (index = 3 = dataShards + 0).
    const auto p2 = makeVideoPacket(3, 10, NV_FLAG_EOF | NV_FLAG_CONTAINS_PIC_DATA, 0, 0, 2, 3, s2);
    const auto pFec = makeVideoPacket(4, 10, NV_FLAG_CONTAINS_PIC_DATA, 0, 0, 3, 3, parity);

    VideoFrameOutput out{};
    EXPECT_FALSE(rx.pushPacket(p0.data(), p0.size(), out));
    EXPECT_FALSE(rx.pushPacket(p2.data(), p2.size(), out));
    ASSERT_TRUE(rx.pushPacket(pFec.data(), pFec.size(), out));
    EXPECT_EQ(out.frameIndex, 10U);
    EXPECT_TRUE(out.keyframe);
    EXPECT_TRUE(out.repaired);
    ASSERT_EQ(out.len, 8U + 16U + 16U);
    EXPECT_EQ(out.bytes[4], 0x65);
    EXPECT_EQ(out.bytes[8], 0x33);
    EXPECT_EQ(out.bytes[24], 0x55);
    EXPECT_EQ(rx.framesRepaired(), 1U);
}

TEST(MoonlightMedia, AudioReassemblerDecryptsAndRecoversMissingPacketViaRs64Xor) {
    const uint8_t key[16] = {0x10, 0x20, 0x30, 0x40, 0x50, 0x60, 0x70, 0x80,
                             0x90, 0xA0, 0xB0, 0xC0, 0xD0, 0xE0, 0xF0, 0x01};
    const uint32_t riKeyId = 42;
    Aes128Context enc(key);
    MoonlightAudioReassembler rx;
    rx.configureCrypto(true, key, riKeyId);

    std::array<std::vector<uint8_t>, 4> cipherShards;
    for (uint16_t i = 0; i < 4; ++i) {
        const uint8_t plain[12] = {0xFC, static_cast<uint8_t>(i + 1), 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};
        uint8_t iv[16]{};
        buildAudioIv(riKeyId, static_cast<uint16_t>(100 + i), iv);
        cipherShards[i].resize(16);
        size_t clen = 0;
        ASSERT_TRUE(enc.encryptCbc(iv, plain, sizeof(plain), cipherShards[i].data(), 16, &clen, true));
        ASSERT_EQ(clen, 16U);
    }

    // Build XOR parity shard 0 over the 4 encrypted audio shards.
    std::vector<uint8_t> parity(16, 0);
    for (size_t i = 0; i < 4; ++i) {
        for (size_t b = 0; b < 16; ++b) parity[b] ^= cipherShards[i][b];
    }

    std::vector<std::pair<uint16_t, uint8_t>> received;
    const auto emit = [&](const AudioPacketOutput& pkt) {
        received.emplace_back(pkt.seq, pkt.opusBytes[1]);
    };

    // Deliver shards 0, 1, 3 (drop shard 2 = seq 102).
    for (uint16_t i : {uint16_t{0}, uint16_t{1}, uint16_t{3}}) {
        std::vector<uint8_t> pkt(RTP_BASE_HEADER_BYTES + 16, 0);
        pkt[0] = 0x80;
        pkt[1] = RTP_PT_AUDIO_OPUS;
        dish_bits::storeBe16(pkt.data() + 2, static_cast<uint16_t>(100 + i));
        memcpy(pkt.data() + RTP_BASE_HEADER_BYTES, cipherShards[i].data(), 16);
        rx.pushPacket(pkt.data(), pkt.size(), emit);
    }
    EXPECT_EQ(received.size(), 3U);

    // Deliver RS(6,4) parity shard 0 -> must recover seq 102 and decrypt byte[1] == 3.
    std::vector<uint8_t> fecPkt(RTP_BASE_HEADER_BYTES + AUDIO_FEC_HEADER_BYTES + 16, 0);
    fecPkt[0] = 0x80;
    fecPkt[1] = RTP_PT_AUDIO_FEC;
    fecPkt[RTP_BASE_HEADER_BYTES + 0] = 0; // fecShardIndex 0
    fecPkt[RTP_BASE_HEADER_BYTES + 1] = RTP_PT_AUDIO_OPUS;
    dish_bits::storeBe16(fecPkt.data() + RTP_BASE_HEADER_BYTES + 2, 100);
    memcpy(fecPkt.data() + RTP_BASE_HEADER_BYTES + AUDIO_FEC_HEADER_BYTES, parity.data(), 16);
    rx.pushPacket(fecPkt.data(), fecPkt.size(), emit);

    ASSERT_EQ(received.size(), 4U);
    EXPECT_EQ(received[3].first, 102U);
    EXPECT_EQ(received[3].second, 3U);
    EXPECT_EQ(rx.packetsRecovered(), 1U);
}
