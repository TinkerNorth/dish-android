// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// The laws of the viewer's threads, over a real stream with loss, sound and a broken decoder: which
// named locks they take, and what they take from the heap once the stream is open. Both lists are
// empty and are to stay so.

#include <gtest/gtest.h>
#include <opus.h>
#include <sodium.h>

#include <array>
#include <atomic>
#include <chrono>
#include <cstdlib>
#include <memory>
#include <set>
#include <string>

#include "counted_heap.h"
#include "media_path.h"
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
            std::array<int16_t, 192> out{};
            while (!stopping_.load()) {
                buffer.play(out.data(), out.size() / SOUND_CHANNELS);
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
