// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// Dedicated lock and heap-allocation laws for MoonlightMediaViewer and MoonlightCipherTable over
// real loopback UDP sockets with AES-128-CBC encrypted audio + RS(6,4) parity recovery, multi-shard
// RTP video + systematic Vandermonde FEC recovery, burst loss, mid-stream decoder error, HDR/pacing
// switches, and surface moves across both MediaPath::Callbacks and MediaPath::Waits.

#include <arpa/inet.h>
#include <gtest/gtest.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <memory>
#include <thread>
#include <vector>

#include "bits.h"
#include "counted_heap.h"
#include "gf256.h"
#include "media_path.h"
#include "moonlight_cipher_table.h"
#include "moonlight_media.h"
#include "queue_output.h"
#include "tracked_mutex.h"
#include "viewer_stand_ins.h"
#include "waiting_decoder.h"

#ifndef DISH_LOCK_STATS
#error "moonlight_viewer_laws_test reads thread roles: link it against dish_screen_lockstats"
#endif

namespace {

using namespace dish_moonlight;
using namespace dish_screen;
using namespace std::chrono_literals;

class PlayingSoundOutput final : public SoundOutput {
  public:
    explicit PlayingSoundOutput(std::atomic<uint64_t>& bursts) : bursts_(bursts) {}
    ~PlayingSoundOutput() override { halt(); }

    bool start(PlaybackBuffer& buffer, dish_hot::WorkerWake&) override {
        const ScopedThreadRole setup(ThreadRole::Other);
        stopping_.store(false, std::memory_order_release);
        thread_ = std::thread([this, &buffer] {
            setThreadRole(ThreadRole::SoundPlay);
            std::array<int16_t, 96 * MAX_SOUND_CHANNELS> out{};
            while (!stopping_.load(std::memory_order_acquire)) {
                buffer.play(out.data(), 96);
                bursts_.fetch_add(1, std::memory_order_relaxed);
                std::this_thread::sleep_for(2ms);
            }
        });
        return true;
    }

    void stop() override { halt(); }
    bool isLost() const override { return false; }
    uint32_t burstFrames() const override { return 96; }

  private:
    void halt() {
        stopping_.store(true, std::memory_order_release);
        if (thread_.joinable()) thread_.join();
    }

    std::atomic<uint64_t>& bursts_;
    std::atomic<bool> stopping_{false};
    std::thread thread_;
};

std::vector<uint8_t> makeVideoShardPacket(const uint16_t rtpSeq, const uint32_t frameIndex,
                                          const uint8_t flags, const uint16_t shardIndex,
                                          const uint16_t dataShards,
                                          const std::vector<uint8_t>& payload) {
    std::vector<uint8_t> pkt(16 + NV_VIDEO_PACKET_BYTES + payload.size(), 0);
    pkt[0] = 0x90;
    pkt[1] = 96;
    dish_bits::storeBe16(pkt.data() + 2, rtpSeq);
    uint8_t* nv = pkt.data() + 16;
    dish_bits::storeLe32(nv, static_cast<uint32_t>(rtpSeq) << 8U);
    dish_bits::storeLe32(nv + 4, frameIndex);
    nv[8] = flags;
    nv[10] = 0x10;
    nv[11] = 0;
    const uint32_t fecInfo = (static_cast<uint32_t>(dataShards & 0x3FFU) << 22U) |
                             (static_cast<uint32_t>(shardIndex & 0x3FFU) << 12U) |
                             (static_cast<uint32_t>(20U) << 4U);
    dish_bits::storeLe32(nv + 12, fecInfo);
    std::memcpy(pkt.data() + 16 + NV_VIDEO_PACKET_BYTES, payload.data(), payload.size());
    return pkt;
}

std::vector<uint8_t> encodeSingleParity(const std::vector<std::vector<uint8_t>>& shards) {
    const auto k = static_cast<uint16_t>(shards.size());
    const size_t slen = shards[0].size();
    std::vector<uint8_t> mat(k, 0);
    EXPECT_TRUE(buildSystematicVandermondeParity(k, 1, mat.data()));
    std::vector<uint8_t> parity(slen, 0);
    for (uint16_t c = 0; c < k; ++c) {
        if (mat[c] != 0U) dish_gf::addScaled(parity.data(), shards[c].data(), mat[c], slen);
    }
    return parity;
}

class MoonlightViewerPathLaws : public ::testing::TestWithParam<MediaPath> {
  protected:
    stand_ins::Seen seen;
    std::atomic<uint64_t> callbackBursts{0};

    std::unique_ptr<PictureDecoder> makeDecoder() {
        if (GetParam() == MediaPath::Callbacks) {
            return std::make_unique<stand_ins::InstantDecoder>(seen);
        }
        return std::make_unique<WaitingDecoder>(std::make_unique<stand_ins::InstantCodec>(seen));
    }

    std::unique_ptr<SoundOutput> makeOutput() {
        if (GetParam() == MediaPath::Callbacks) {
            return std::make_unique<PlayingSoundOutput>(callbackBursts);
        }
        return std::make_unique<QueueOutput>(std::make_unique<stand_ins::AskingQueue>(seen), 96);
    }
};

INSTANTIATE_TEST_SUITE_P(Paths, MoonlightViewerPathLaws,
                         ::testing::Values(MediaPath::Callbacks, MediaPath::Waits),
                         [](const auto& info) {
                             return info.param == MediaPath::Callbacks ? "CalledBack" : "WaitedOn";
                         });

} // namespace

TEST_P(MoonlightViewerPathLaws, AllFiveMediaRolesTakeZeroLocksAndAllocateZeroHeap) {
    const uint8_t key[AES128_KEY_BYTES] = {0x10, 0x20, 0x30, 0x40, 0x50, 0x60, 0x70, 0x80,
                                           0x90, 0xA0, 0xB0, 0xC0, 0xD0, 0xE0, 0xF0, 0x01};
    const int txFd = socket(AF_INET, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, IPPROTO_UDP);
    ASSERT_GE(txFd, 0);
    sockaddr_in txAddr{};
    txAddr.sin_family = AF_INET;
    txAddr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    txAddr.sin_port = 0;
    ASSERT_EQ(bind(txFd, reinterpret_cast<const sockaddr*>(&txAddr), sizeof(txAddr)), 0);
    socklen_t txLen = sizeof(txAddr);
    ASSERT_EQ(getsockname(txFd, reinterpret_cast<sockaddr*>(&txAddr), &txLen), 0);

    MoonlightMediaViewer viewer([](ANativeWindow*) {});
    viewer.setWindow(stand_ins::windowAt(1));
    viewer.setSound(true);

    MoonlightViewerConfig cfg{};
    cfg.videoHost = txAddr;
    cfg.audioHost = txAddr;
    cfg.codecCode = 0;
    cfg.width = 1920;
    cfg.height = 1080;
    cfg.fps = 60;
    cfg.maxFrameBytes = 65536;
    cfg.audioChannels = 2;
    cfg.allowHdr10 = true;
    cfg.encryptAudio = true;
    cfg.riKeyId = 99;
    std::memcpy(cfg.aesKey.data(), key, AES128_KEY_BYTES);

    const std::array<ThreadRole, 5> roles = {ThreadRole::MediaReceive, ThreadRole::PictureDecode,
                                             ThreadRole::PictureWait, ThreadRole::SoundDecode,
                                             ThreadRole::SoundPlay};
    std::array<uint64_t, 5> heapBefore{};
    for (size_t i = 0; i < roles.size(); ++i) heapBefore[i] = counted_heap::takenBy(roles[i]);
    lockstats::reset();

    ASSERT_TRUE(viewer.start(cfg, makeDecoder(), makeOutput()));
    ASSERT_GT(viewer.videoPort(), 0U);
    ASSERT_GT(viewer.audioPort(), 0U);

    sockaddr_in videoDst{};
    videoDst.sin_family = AF_INET;
    videoDst.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    videoDst.sin_port = htons(viewer.videoPort());
    sockaddr_in audioDst = videoDst;
    audioDst.sin_port = htons(viewer.audioPort());

    Aes128Context audioEnc(key);
    const std::array<uint8_t, 3> opusSilence = {0xE4, 0xFF, 0xFE};
    uint16_t videoRtpSeq = 1;
    uint16_t audioRtpSeq = 100;

    // Precompute RS(6,4) parity coefficients for encrypted audio recovery during the stream.
    std::array<uint8_t, AUDIO_FEC_PARITY_SHARDS * AUDIO_FEC_DATA_SHARDS> rs64{};
    ASSERT_TRUE(buildSystematicVandermondeParity(AUDIO_FEC_DATA_SHARDS, AUDIO_FEC_PARITY_SHARDS,
                                                 rs64.data()));

    for (uint32_t frame = 1; frame <= 64; ++frame) {
        if (frame == 20U) {
            // Burst drop frame 20 to exercise loss feedback publication.
        } else if (frame % 8U == 0U) {
            // Multi-shard frame with 1 lost data shard recovered via Vandermonde parity on hot
            // path.
            std::vector<std::vector<uint8_t>> shards = {
                {0x01, 0, 0, 0x02, 0, 0, 0, 0, 0x00, 0x00, 0x00, 0x01, 0x65, 0xAA, 0xBB, 0xCC},
                std::vector<uint8_t>(16, 0x22),
                std::vector<uint8_t>(16, 0x44),
            };
            const std::vector<uint8_t> parity = encodeSingleParity(shards);
            const auto p0 = makeVideoShardPacket(
                videoRtpSeq++, frame,
                static_cast<uint8_t>(uint32_t{NV_FLAG_SOF} | uint32_t{NV_FLAG_CONTAINS_PIC_DATA}),
                0, 3, shards[0]);
            const auto p2 = makeVideoShardPacket(
                videoRtpSeq++, frame,
                static_cast<uint8_t>(uint32_t{NV_FLAG_EOF} | uint32_t{NV_FLAG_CONTAINS_PIC_DATA}),
                2, 3, shards[2]);
            const auto pf =
                makeVideoShardPacket(videoRtpSeq++, frame, NV_FLAG_CONTAINS_PIC_DATA, 3, 3, parity);
            static_cast<void>(sendto(txFd, p0.data(), p0.size(), 0,
                                     reinterpret_cast<const sockaddr*>(&videoDst),
                                     sizeof(videoDst)));
            static_cast<void>(sendto(txFd, p2.data(), p2.size(), 0,
                                     reinterpret_cast<const sockaddr*>(&videoDst),
                                     sizeof(videoDst)));
            static_cast<void>(sendto(txFd, pf.data(), pf.size(), 0,
                                     reinterpret_cast<const sockaddr*>(&videoDst),
                                     sizeof(videoDst)));
        } else {
            const std::vector<uint8_t> pay = {0x01,
                                              0,
                                              0,
                                              frame == 1U ? uint8_t{2} : uint8_t{1},
                                              0,
                                              0,
                                              0,
                                              0,
                                              0x00,
                                              0x00,
                                              0x00,
                                              0x01,
                                              frame == 1U ? uint8_t{0x65} : uint8_t{0x41},
                                              0x11,
                                              0x22,
                                              0x33};
            const auto pkt = makeVideoShardPacket(
                videoRtpSeq++, frame,
                static_cast<uint8_t>(uint32_t{NV_FLAG_SOF} | uint32_t{NV_FLAG_EOF} |
                                     uint32_t{NV_FLAG_CONTAINS_PIC_DATA}),
                0, 1, pay);
            static_cast<void>(sendto(txFd, pkt.data(), pkt.size(), 0,
                                     reinterpret_cast<const sockaddr*>(&videoDst),
                                     sizeof(videoDst)));
        }

        // Send a 4-packet encrypted audio RS(6,4) group every 4th frame, dropping shard 1 and
        // recovering it with parity shard 0.
        if (frame % 4U == 1U) {
            const uint16_t base = audioRtpSeq;
            std::array<std::array<uint8_t, 16>, 4> cShards{};
            for (uint16_t i = 0; i < 4; ++i) {
                uint8_t iv[AES128_BLOCK_BYTES]{};
                buildAudioIv(cfg.riKeyId, static_cast<uint16_t>(base + i), iv);
                size_t cLen = 0;
                ASSERT_TRUE(audioEnc.encryptCbc(iv, opusSilence.data(), opusSilence.size(),
                                                cShards[i].data(), 16, &cLen, true));
                ASSERT_EQ(cLen, 16U);
            }
            for (const uint16_t i : {uint16_t{0}, uint16_t{2}, uint16_t{3}}) {
                std::array<uint8_t, RTP_BASE_HEADER_BYTES + 16> aPkt{};
                aPkt[0] = 0x80;
                aPkt[1] = RTP_PT_AUDIO_OPUS;
                dish_bits::storeBe16(aPkt.data() + 2, static_cast<uint16_t>(base + i));
                std::memcpy(aPkt.data() + RTP_BASE_HEADER_BYTES, cShards[i].data(), 16);
                static_cast<void>(sendto(txFd, aPkt.data(), aPkt.size(), 0,
                                         reinterpret_cast<const sockaddr*>(&audioDst),
                                         sizeof(audioDst)));
            }
            std::array<uint8_t, RTP_BASE_HEADER_BYTES + AUDIO_FEC_HEADER_BYTES + 16> fecPkt{};
            fecPkt[0] = 0x80;
            fecPkt[1] = RTP_PT_AUDIO_FEC;
            fecPkt[RTP_BASE_HEADER_BYTES + 0] = 0;
            fecPkt[RTP_BASE_HEADER_BYTES + 1] = RTP_PT_AUDIO_OPUS;
            dish_bits::storeBe16(fecPkt.data() + RTP_BASE_HEADER_BYTES + 2, base);
            uint8_t* const pDst = fecPkt.data() + RTP_BASE_HEADER_BYTES + AUDIO_FEC_HEADER_BYTES;
            for (size_t c = 0; c < AUDIO_FEC_DATA_SHARDS; ++c) {
                dish_gf::addScaled(pDst, cShards[c].data(), rs64[c], 16);
            }
            static_cast<void>(sendto(txFd, fecPkt.data(), fecPkt.size(), 0,
                                     reinterpret_cast<const sockaddr*>(&audioDst),
                                     sizeof(audioDst)));
            audioRtpSeq = static_cast<uint16_t>(audioRtpSeq + 4U);
        }

        if (frame == 18U) viewer.setHdrMode(true, nullptr, 0);
        if (frame == 24U) viewer.setPicturePacing(PacingMode::Smooth);
        if (frame == 32U) viewer.setWindow(stand_ins::windowAt(2));
        if (frame == 44U) viewer.setSound(false);
        if (frame == 52U) viewer.setSound(true);
        static_cast<void>(viewer.read());
        static_cast<void>(viewer.pollLossFeedback());
        std::this_thread::sleep_for(3ms);
    }

    const MoonlightReading reading = viewer.read();
    EXPECT_GT(reading.framesShown, 20U);
    EXPECT_GE(reading.framesLost, 1U);
    EXPECT_GE(reading.framesRepaired, 1U);
    if (GetParam() == MediaPath::Callbacks) {
        EXPECT_GT(callbackBursts.load(), 5U);
    } else {
        EXPECT_GE(seen.bursts.load(), 5);
    }

    viewer.close();
    ::close(txFd);

    const lockstats::Snapshot locks = lockstats::snapshot();
    for (size_t i = 0; i < roles.size(); ++i) {
        for (const lockstats::LockStats& lock : locks.locks) {
            EXPECT_FALSE(lock.role(roles[i]).touched())
                << threadRoleName(roles[i]) << " took " << lock.name;
        }
        EXPECT_EQ(counted_heap::takenBy(roles[i]), heapBefore[i]) << threadRoleName(roles[i]);
    }
}

TEST(MoonlightViewerConcurrency, ConcurrentSetSoundReadAndStartCloseAreRaceFree) {
    MoonlightMediaViewer viewer([](ANativeWindow*) {});
    MoonlightViewerConfig cfg{};
    cfg.videoHost.sin_family = AF_INET;
    cfg.videoHost.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    cfg.videoHost.sin_port = htons(47998);
    cfg.audioHost = cfg.videoHost;
    cfg.audioHost.sin_port = htons(48000);
    cfg.width = 1280;
    cfg.height = 720;
    cfg.fps = 60;
    cfg.maxFrameBytes = 65536;
    cfg.audioChannels = 2;

    std::atomic<bool> stop{false};
    std::thread soundToggler([&] {
        bool on = true;
        while (!stop.load(std::memory_order_acquire)) {
            viewer.setSound(on);
            on = !on;
            std::this_thread::yield();
        }
    });
    std::thread reader([&] {
        while (!stop.load(std::memory_order_acquire)) {
            static_cast<void>(viewer.read());
            static_cast<void>(viewer.pollLossFeedback());
            std::this_thread::yield();
        }
    });

    stand_ins::Seen seen;
    for (int i = 0; i < 25; ++i) {
        ASSERT_TRUE(viewer.start(
            cfg, std::make_unique<stand_ins::InstantDecoder>(seen),
            std::make_unique<QueueOutput>(std::make_unique<stand_ins::AskingQueue>(seen), 96)));
        std::this_thread::sleep_for(1ms);
        viewer.close();
    }

    stop.store(true, std::memory_order_release);
    soundToggler.join();
    reader.join();
}
