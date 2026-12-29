// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// The laws of the viewer's threads, over a real stream with loss, sound and a broken decoder: which
// named locks they take, and what they take from the heap once the stream is open. Both lists are
// empty and are to stay so.

#include <arpa/inet.h>
#include <gtest/gtest.h>
#include <netinet/in.h>
#include <opus.h>
#include <sodium.h>
#include <sys/socket.h>
#include <unistd.h>

#include <array>
#include <atomic>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <set>
#include <string>
#include <vector>

#include "bits.h"
#include "counted_heap.h"
#include "media_path.h"
#include "moonlight_cipher_table.h"
#include "moonlight_media.h"
#include "queue_output.h"
#include "screen_host.h"
#include "screen_viewer.h"
#include "screen_viewer_rig.h"
#include "sound_thread.h"
#include "tracked_mutex.h"
#include "viewer_stand_ins.h"
#include "waiting_decoder.h"

#ifndef DISH_LOCK_STATS
#error "viewer_laws_test reads thread roles: link it against dish_screen_lockstats"
#endif

namespace {

using namespace dish_screen;
using namespace std::chrono_literals;

const std::set<std::string> MEDIA_RECEIVE_MAY_ACQUIRE = {};
const std::set<std::string> PICTURE_DECODE_MAY_ACQUIRE = {};
const std::set<std::string> SOUND_DECODE_MAY_ACQUIRE = {};
const std::set<std::string> SOUND_PLAY_MAY_ACQUIRE = {};

// Plays the buffer from a thread of its own, as the device's callback does.
class PlayingOutput : public SoundOutput {
  public:
    explicit PlayingOutput(std::atomic<uint64_t>& bursts) : bursts_(bursts) {}
    ~PlayingOutput() override { halt(); }
    bool start(PlaybackBuffer& buffer, dish_hot::WorkerWake&) override {
        const ScopedThreadRole setup(ThreadRole::Other);
        stopping_ = false;
        thread_ = std::thread([this, &buffer] {
            setThreadRole(ThreadRole::SoundPlay);
            // Sized for MAX_SOUND_CHANNELS (7.1 = 8 ch) so live 8<->6<->2 switches never overflow
            // the callback stack buffer (ERR-WIRE-17).
            std::array<int16_t, 96 * MAX_SOUND_CHANNELS> out{};
            while (!stopping_.load()) {
                buffer.play(out.data(), 96);
                bursts_.fetch_add(1);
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
        stopping_ = true;
        if (thread_.joinable()) thread_.join();
    }
    std::atomic<uint64_t>& bursts_;
    std::atomic<bool> stopping_{false};
    std::thread thread_;
};

class ViewerLaws : public ::testing::Test {
  protected:
    struct Run {
        lockstats::Snapshot locks;
        std::array<uint64_t, THREAD_ROLE_COUNT> allocated{};
        size_t framesTaken = 0;
        uint64_t repaired = 0;
        uint64_t bursts = 0;
    };

    static void SetUpTestSuite() {
        ASSERT_GE(sodium_init(), 0);
        run = std::make_unique<Run>();
        const screen_rig::Stream stream;
        const screen_sender::Lane lane = stream.lane();
        const auto viewer = std::make_unique<screen_rig::Viewer>();
        std::atomic<uint64_t> bursts{0};
        screen_host::Host host(lane, viewer->port(), screen_host::Path{0.05, 0.05}, 2);
        SoundThread sound(viewer->sound, std::make_unique<PlayingOutput>(bursts));
        ASSERT_TRUE(sound.start(true));
        lockstats::reset();
        ASSERT_TRUE(viewer->open(stream, 400000, 1, host.address()));
        ASSERT_TRUE(host.waitForViewer());
        // Two bytes of Opus silence, a whole 5 ms frame of it.
        const screen_sender::Bytes silence = {0xE4, 0xFF, 0xFE};
        for (uint32_t n = 1; n <= 150; ++n) {
            host.sound(n, silence);
            sound.wake();
            host.frame(n == 1 ? 300000 : 20000, 8ms);
            if (n == 75) viewer->breakTheDecoder();
        }
        viewer->stop();
        sound.stop();
        run->locks = lockstats::snapshot();
        for (size_t r = 0; r < THREAD_ROLE_COUNT; ++r) {
            run->allocated[r] = counted_heap::takenBy(static_cast<ThreadRole>(r));
        }
        run->framesTaken = viewer->takenCount();
        run->repaired = viewer->counters.framesRepaired.load();
        run->bursts = bursts.load();
    }
    static void TearDownTestSuite() { run.reset(); }

    static std::set<std::string> locksTakenBy(const ThreadRole role) {
        std::set<std::string> names;
        for (const lockstats::LockStats& lock : run->locks.locks) {
            if (lock.role(role).touched()) names.insert(lock.name);
        }
        return names;
    }

    static std::unique_ptr<Run> run;
};

std::unique_ptr<ViewerLaws::Run> ViewerLaws::run;

} // namespace

TEST_F(ViewerLaws, TheRunReachedEveryThreadAndPath) {
    EXPECT_GT(run->framesTaken, 100u);
    EXPECT_GT(run->repaired, 0u);
    EXPECT_GT(run->bursts, 10u);
}

// The counter itself works, for every way there is to the heap.
TEST(CountedHeap, SeesEveryAllocation) {
    struct alignas(64) Wide {
        std::array<char, 64> bytes;
    };
    const auto countOf = [](const auto& allocate) {
        const uint64_t before = counted_heap::takenBy(ThreadRole::Other);
        allocate();
        return counted_heap::takenBy(ThreadRole::Other) - before;
    };
    const auto keep = [](void* volatile at) { return at; };
    EXPECT_EQ(countOf([&] { operator delete(keep(operator new(8))); }), 1u);
    EXPECT_EQ(countOf([&] { delete static_cast<Wide*>(keep(new Wide)); }), 1u);
    if (!counted_heap::seesMalloc()) return;
    EXPECT_EQ(countOf([&] { std::free(keep(std::malloc(8))); }), 1u);
    EXPECT_EQ(countOf([&] { std::free(keep(std::calloc(8, 1))); }), 1u);
    int error = 0;
    EXPECT_GE(countOf([&] { opus_decoder_destroy(opus_decoder_create(48000, 2, &error)); }), 1u);
}

TEST_F(ViewerLaws, TheViewersThreadsTakeOnlyTheLocksOnTheirLists) {
    EXPECT_EQ(locksTakenBy(ThreadRole::MediaReceive), MEDIA_RECEIVE_MAY_ACQUIRE);
    EXPECT_EQ(locksTakenBy(ThreadRole::PictureDecode), PICTURE_DECODE_MAY_ACQUIRE);
    EXPECT_EQ(locksTakenBy(ThreadRole::SoundDecode), SOUND_DECODE_MAY_ACQUIRE);
    EXPECT_EQ(locksTakenBy(ThreadRole::SoundPlay), SOUND_PLAY_MAY_ACQUIRE);
}

TEST_F(ViewerLaws, TheViewersThreadsAllocateNothingOnceTheStreamIsOpen) {
    for (const ThreadRole role : {ThreadRole::MediaReceive, ThreadRole::PictureDecode,
                                  ThreadRole::SoundDecode, ThreadRole::SoundPlay}) {
        EXPECT_EQ(run->allocated[static_cast<size_t>(role)], 0u) << threadRoleName(role);
    }
}

// The same laws over a whole viewer: the picture thread itself, its window coming, moving and going
// while the stream runs, and the interface reading the numbers.
class WholeViewerLaws : public ::testing::TestWithParam<MediaPath> {
  protected:
    stand_ins::Seen seen;

    ViewerParts parts() {
        if (GetParam() == MediaPath::Callbacks) {
            return {std::make_unique<stand_ins::InstantDecoder>(seen),
                    std::make_unique<stand_ins::NoSound>(seen)};
        }
        return {std::make_unique<WaitingDecoder>(std::make_unique<stand_ins::InstantCodec>(seen)),
                std::make_unique<QueueOutput>(std::make_unique<stand_ins::AskingQueue>(seen), 96)};
    }
};

INSTANTIATE_TEST_SUITE_P(Paths, WholeViewerLaws,
                         ::testing::Values(MediaPath::Callbacks, MediaPath::Waits),
                         [](const auto& of) {
                             return of.param == MediaPath::Callbacks ? "CalledBack" : "WaitedOn";
                         });

TEST_P(WholeViewerLaws, ItsThreadsTakeNoLockAndAllocateNothing) {
    ASSERT_GE(sodium_init(), 0);
    const auto viewer = ScreenViewer::bind([](ANativeWindow*) {});
    ASSERT_TRUE(viewer);
    const screen_rig::Stream stream(5, viewer->salt());
    const screen_sender::Lane lane = stream.lane();
    screen_host::Host host(lane, viewer->port(), screen_host::Path{0.05, 0}, 2);
    viewer->setWindow(stand_ins::windowAt(1));
    viewer->setSound(true);
    const std::array<ThreadRole, 5> roles = {ThreadRole::MediaReceive, ThreadRole::PictureDecode,
                                             ThreadRole::PictureWait, ThreadRole::SoundDecode,
                                             ThreadRole::SoundPlay};
    std::array<uint64_t, 5> before{};
    for (size_t i = 0; i < roles.size(); ++i) before[i] = counted_heap::takenBy(roles[i]);
    lockstats::reset();
    host.setVideoTelemetry(62, 115, 2000, true);
    ASSERT_TRUE(viewer->open(stream.offer(400000, 1), host.address(), parts()));
    ASSERT_TRUE(host.waitForViewer());
    for (uint32_t n = 1; n <= 90; ++n) {
        host.sound(n, {0xE4, 0xFF, 0xFE});
        if (n % 5 == 0) host.cursor(true, static_cast<uint16_t>(n), static_cast<int16_t>(n), 100);
        if (n == 45) host.setVideoTelemetry(0, 0, 500, false);
        host.frame(20000, 8ms);
        if (n == 30) viewer->setWindow(stand_ins::windowAt(2));
        if (n == 50) viewer->setWindow(nullptr);
        if (n == 60) viewer->setWindow(stand_ins::windowAt(3));
        viewer->read();
    }
    EXPECT_GT(viewer->read().framesShown, 40u);
    EXPECT_EQ(seen.decoders.load(), 2);
    EXPECT_EQ(seen.soundStarts.load(), 1);
    EXPECT_GE(seen.bursts.load(), GetParam() == MediaPath::Waits ? 10 : 0);
    viewer->close();
    const lockstats::Snapshot locks = lockstats::snapshot();
    for (size_t i = 0; i < roles.size(); ++i) {
        for (const lockstats::LockStats& lock : locks.locks) {
            EXPECT_FALSE(lock.role(roles[i]).touched())
                << threadRoleName(roles[i]) << " took " << lock.name;
        }
        EXPECT_EQ(counted_heap::takenBy(roles[i]), before[i]) << threadRoleName(roles[i]);
    }
}

// The same lock and allocation laws over MoonlightMediaViewer (UDP RTP video + encrypted Opus
// audio + loss feedback + window moves) and MoonlightCipherTable control-plane sealing/opening.
TEST(MoonlightViewerLaws, MediaThreadsAndCipherTableTakeNoLockAndAllocateNothing) {
    using namespace dish_moonlight;

    // 1. Lock-free & alloc-free MoonlightCipherTable steady-state seal/open.
    MoonlightCipherTable ciphers;
    const uint8_t key[AES128_KEY_BYTES] = {0x10, 0x20, 0x30, 0x40, 0x50, 0x60, 0x70, 0x80,
                                           0x90, 0xA0, 0xB0, 0xC0, 0xD0, 0xE0, 0xF0, 0x01};
    const int32_t cipherHandle = ciphers.create(key);
    ASSERT_GT(cipherHandle, 0);
    {
        const ScopedThreadRole hot(ThreadRole::MediaReceive);
        lockstats::reset();
        const uint64_t heapBefore = counted_heap::takenBy(ThreadRole::MediaReceive);
        uint8_t iv[GCM_IV_BYTES]{};
        const uint8_t plain[24] = {1,  2,  3,  4,  5,  6,  7,  8,  9,  10, 11, 12,
                                   13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24};
        uint8_t ct[24]{};
        uint8_t tag[GCM_TAG_BYTES]{};
        uint8_t opened[24]{};
        for (uint32_t seq = 1; seq <= 200; ++seq) {
            buildControlIvV2(seq, true, iv);
            const bool sealed = ciphers.use(cipherHandle, false, [&](const Aes128Context& ctx) {
                return ctx.sealGcm(iv, nullptr, 0, plain, sizeof(plain), ct, tag);
            });
            ASSERT_TRUE(sealed);
            const bool ok = ciphers.use(cipherHandle, false, [&](const Aes128Context& ctx) {
                return ctx.openGcm(iv, nullptr, 0, ct, sizeof(ct), tag, opened);
            });
            ASSERT_TRUE(ok);
        }
        EXPECT_EQ(counted_heap::takenBy(ThreadRole::MediaReceive), heapBefore);
        const lockstats::Snapshot snap = lockstats::snapshot();
        for (const lockstats::LockStats& lock : snap.locks) {
            EXPECT_FALSE(lock.role(ThreadRole::MediaReceive).touched())
                << "CipherTable took " << lock.name;
        }
    }
    ciphers.destroy(cipherHandle);

    // 2. Full MoonlightMediaViewer loopback stream with video, encrypted audio, packet loss, and
    //    surface swaps.
    const int txFd = socket(AF_INET, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, IPPROTO_UDP);
    ASSERT_GE(txFd, 0);
    sockaddr_in txAddr{};
    txAddr.sin_family = AF_INET;
    txAddr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    txAddr.sin_port = 0;
    ASSERT_EQ(bind(txFd, reinterpret_cast<const sockaddr*>(&txAddr), sizeof(txAddr)), 0);
    socklen_t txLen = sizeof(txAddr);
    ASSERT_EQ(getsockname(txFd, reinterpret_cast<sockaddr*>(&txAddr), &txLen), 0);

    stand_ins::Seen seen;
    MoonlightMediaViewer viewer([](ANativeWindow*) {});
    viewer.setWindow(stand_ins::windowAt(1));
    viewer.setSound(true);

    MoonlightViewerConfig cfg{};
    cfg.videoHost = txAddr;
    cfg.audioHost = txAddr;
    cfg.codecCode = 0;
    cfg.width = 1280;
    cfg.height = 720;
    cfg.fps = 60;
    cfg.maxFrameBytes = 65536;
    cfg.audioChannels = 2;
    cfg.encryptAudio = true;
    cfg.riKeyId = 42;
    std::memcpy(cfg.aesKey.data(), key, AES128_KEY_BYTES);

    const std::array<ThreadRole, 4> roles = {ThreadRole::MediaReceive, ThreadRole::PictureDecode,
                                             ThreadRole::SoundDecode, ThreadRole::SoundPlay};
    std::array<uint64_t, 4> before{};
    for (size_t i = 0; i < roles.size(); ++i) before[i] = counted_heap::takenBy(roles[i]);
    lockstats::reset();

    ASSERT_TRUE(viewer.start(
        cfg, std::make_unique<stand_ins::InstantDecoder>(seen),
        std::make_unique<QueueOutput>(std::make_unique<stand_ins::AskingQueue>(seen), 96)));
    const uint16_t videoPort = viewer.videoPort();
    const uint16_t audioPort = viewer.audioPort();
    ASSERT_GT(videoPort, 0U);
    ASSERT_GT(audioPort, 0U);

    sockaddr_in videoDst{};
    videoDst.sin_family = AF_INET;
    videoDst.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    videoDst.sin_port = htons(videoPort);

    sockaddr_in audioDst = videoDst;
    audioDst.sin_port = htons(audioPort);

    Aes128Context audioEnc(key);
    const std::array<uint8_t, 3> opusSilence = {0xE4, 0xFF, 0xFE};
    uint16_t videoRtpSeq = 1;
    uint16_t audioRtpSeq = 100;
    for (uint32_t frame = 1; frame <= 60; ++frame) {
        // Deliberately drop frame 20 to exercise loss feedback publication on MediaReceive.
        if (frame != 20U) {
            std::array<uint8_t, 16 + NV_VIDEO_PACKET_BYTES + 24> pkt{};
            pkt[0] = 0x90;
            pkt[1] = 96;
            dish_bits::storeBe16(pkt.data() + 2, videoRtpSeq++);
            uint8_t* nv = pkt.data() + 16;
            dish_bits::storeLe32(nv, static_cast<uint32_t>(videoRtpSeq) << 8U);
            dish_bits::storeLe32(nv + 4, frame);
            nv[8] = static_cast<uint8_t>(uint32_t{NV_FLAG_SOF} | uint32_t{NV_FLAG_EOF} |
                                         uint32_t{NV_FLAG_CONTAINS_PIC_DATA});
            nv[10] = 0x10;
            nv[11] = 0;
            const uint32_t fecInfo = (uint32_t{1} << 22U) | (uint32_t{20} << 4U);
            dish_bits::storeLe32(nv + 12, fecInfo);
            uint8_t* pay = pkt.data() + 16 + NV_VIDEO_PACKET_BYTES;
            pay[3] = frame == 1U ? 2U : 1U;
            pay[8] = 0x00;
            pay[9] = 0x00;
            pay[10] = 0x00;
            pay[11] = 0x01;
            pay[12] = frame == 1U ? 0x65 : 0x41;
            static_cast<void>(sendto(txFd, pkt.data(), pkt.size(), 0,
                                     reinterpret_cast<const sockaddr*>(&videoDst),
                                     sizeof(videoDst)));
        }

        // Send encrypted 5 ms Opus silence packet.
        uint8_t iv[AES128_BLOCK_BYTES]{};
        buildAudioIv(cfg.riKeyId, audioRtpSeq, iv);
        std::array<uint8_t, RTP_BASE_HEADER_BYTES + 16> aPkt{};
        aPkt[0] = 0x80;
        aPkt[1] = RTP_PT_AUDIO_OPUS;
        dish_bits::storeBe16(aPkt.data() + 2, audioRtpSeq++);
        size_t cLen = 0;
        ASSERT_TRUE(audioEnc.encryptCbc(iv, opusSilence.data(), opusSilence.size(),
                                        aPkt.data() + RTP_BASE_HEADER_BYTES, 16, &cLen, true));
        static_cast<void>(sendto(txFd, aPkt.data(), RTP_BASE_HEADER_BYTES + cLen, 0,
                                 reinterpret_cast<const sockaddr*>(&audioDst), sizeof(audioDst)));

        if (frame == 25U) viewer.setWindow(stand_ins::windowAt(2));
        if (frame == 40U) viewer.setSound(false);
        if (frame == 50U) viewer.setSound(true);
        static_cast<void>(viewer.read());
        static_cast<void>(viewer.pollLossFeedback());
        std::this_thread::sleep_for(3ms);
    }

    const MoonlightReading reading = viewer.read();
    EXPECT_GT(reading.framesShown, 20u);
    EXPECT_GE(reading.framesLost, 1u);
    EXPECT_GE(seen.bursts.load(), 5);

    viewer.close();
    ::close(txFd);

    const lockstats::Snapshot locks = lockstats::snapshot();
    for (size_t i = 0; i < roles.size(); ++i) {
        for (const lockstats::LockStats& lock : locks.locks) {
            EXPECT_FALSE(lock.role(roles[i]).touched())
                << threadRoleName(roles[i]) << " took " << lock.name;
        }
        EXPECT_EQ(counted_heap::takenBy(roles[i]), before[i]) << threadRoleName(roles[i]);
    }
}

TEST(SoundSwitchLaws, LiveChannelSwitch8To6To2To8TakesNoLockAndAllocatesNothing) {
    SoundLink link;
    std::atomic<uint64_t> bursts{0};
    SoundThread sound(link, std::make_unique<PlayingOutput>(bursts), 8);
    ASSERT_TRUE(sound.start(true));
    const std::array<ThreadRole, 2> roles = {ThreadRole::SoundDecode, ThreadRole::SoundPlay};
    std::array<uint64_t, 2> before{};
    for (size_t i = 0; i < roles.size(); ++i) before[i] = counted_heap::takenBy(roles[i]);
    lockstats::reset();

    uint32_t seq = 1;
    for (const uint8_t ch : {uint8_t{8}, uint8_t{6}, uint8_t{2}, uint8_t{8}}) {
        sound.setChannels(ch);
        for (int k = 0; k < 5; ++k) {
            SoundPacket p;
            p.seq = seq++;
            p.sendTimeUs = p.seq * 5000U;
            p.channels = ch;
            p.primaryBytes = 3;
            p.bytes[0] = 0xE4;
            p.bytes[1] = 0xFF;
            p.bytes[2] = 0xFE;
            link.packets.tryPush(p);
            sound.wake();
            std::this_thread::sleep_for(3ms);
        }
    }
    sound.stop();
    const lockstats::Snapshot locks = lockstats::snapshot();
    for (size_t i = 0; i < roles.size(); ++i) {
        for (const lockstats::LockStats& lock : locks.locks) {
            EXPECT_FALSE(lock.role(roles[i]).touched())
                << threadRoleName(roles[i]) << " took " << lock.name;
        }
        EXPECT_EQ(counted_heap::takenBy(roles[i]), before[i]) << threadRoleName(roles[i]);
    }
}
