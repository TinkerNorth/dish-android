// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "sound_callbacks.h"

#include <gtest/gtest.h>

#include <array>
#include <atomic>
#include <memory>
#include <thread>
#include <vector>

using namespace dish_screen;

namespace {

constexpr size_t FRAMES = 96;
using Burst = std::array<int16_t, FRAMES * SOUND_CHANNELS>;

} // namespace

TEST(SoundCallbacks, PlayTheBufferAndSayWhenTheDeviceIsLost) {
    SoundCallbacks callbacks;
    PlaybackBuffer buffer;
    dish_hot::WorkerWake wake;
    callbacks.attach(buffer, wake);
    const std::vector<int16_t> packet(PlaybackBuffer::MIN_DEPTH_FRAMES * SOUND_CHANNELS, 5);
    buffer.add(packet.data(), PlaybackBuffer::MIN_DEPTH_FRAMES);
    Burst out{};
    callbacks.onData(out.data(), FRAMES);
    EXPECT_EQ(out.front(), 5);
    EXPECT_FALSE(callbacks.isLost());
    callbacks.onError();
    EXPECT_TRUE(callbacks.isLost());
    callbacks.attach(buffer, wake);
    EXPECT_FALSE(callbacks.isLost());
}

// The platform calls after the output, its buffer and the thread that slept on the wake are gone.
TEST(SoundCallbacks, ACallbackThatComesTooLateTouchesNothingThatIsGone) {
    SoundCallbackPool pool;
    SoundCallbacks& callbacks = pool.borrow();
    {
        const auto buffer = std::make_unique<PlaybackBuffer>();
        const auto wake = std::make_unique<dish_hot::WorkerWake>();
        callbacks.attach(*buffer, *wake);
        callbacks.detach();
    }
    pool.giveBack(callbacks);
    Burst out{};
    out.fill(77);
    callbacks.onData(out.data(), FRAMES);
    EXPECT_EQ(out, Burst{});
    callbacks.onError();
}

TEST(SoundCallbacks, LettingGoWaitsForACallbackThatIsRunning) {
    SoundCallbacks callbacks;
    std::atomic<bool> stop{false};
    std::thread platform([&] {
        Burst out{};
        while (!stop.load()) {
            callbacks.onData(out.data(), FRAMES);
            callbacks.onError();
        }
    });
    for (int i = 0; i < 2000; ++i) {
        const auto buffer = std::make_unique<PlaybackBuffer>();
        const auto wake = std::make_unique<dish_hot::WorkerWake>();
        callbacks.attach(*buffer, *wake);
        callbacks.detach();
    }
    stop = true;
    platform.join();
}

TEST(SoundCallbackPool, LendsAReturnedOneAgainAndNeverOneTwice) {
    SoundCallbackPool pool;
    SoundCallbacks* const first = &pool.borrow();
    SoundCallbacks* const second = &pool.borrow();
    EXPECT_NE(first, second);
    pool.giveBack(*first);
    EXPECT_EQ(&pool.borrow(), first);
    EXPECT_EQ(pool.size(), 2u);
}

TEST(SoundCallbacks, DetachedSurroundZeroesAllChannelsAndDownmixes51ToStereo) {
    SoundCallbacks callbacks;
    PlaybackBuffer buf6(6);
    dish_hot::WorkerWake wake;

    // Native 5.1 attach then detach must zero all 6 * FRAMES samples (never leaving tail garbage).
    callbacks.attach(buf6, wake, false);
    callbacks.detach();
    std::vector<int16_t> surroundOut(FRAMES * 6, 77);
    callbacks.onData(surroundOut.data(), FRAMES);
    for (const int16_t s : surroundOut) EXPECT_EQ(s, 0);

    // Stereo fallback downmix folds Android 5.1 [FL, FR, C, LFE, RL, RR] into 2 channels cleanly.
    std::vector<int16_t> pkt(PlaybackBuffer::MIN_DEPTH_FRAMES * 6, 0);
    for (size_t f = 0; f < PlaybackBuffer::MIN_DEPTH_FRAMES; ++f) {
        pkt[f * 6 + 0] = 1000; // FL
        pkt[f * 6 + 1] = 2000; // FR
        pkt[f * 6 + 2] = 1000; // C (~707 added to both L and R)
        pkt[f * 6 + 4] = 400;  // RL (~283 added to L)
        pkt[f * 6 + 5] = 400;  // RR (~283 added to R)
    }
    buf6.add(pkt.data(), PlaybackBuffer::MIN_DEPTH_FRAMES);
    callbacks.attach(buf6, wake, true);
    Burst stereoOut{};
    callbacks.onData(stereoOut.data(), FRAMES);
    EXPECT_NEAR(stereoOut[0], 1990, 15);
    EXPECT_NEAR(stereoOut[1], 2990, 15);
    callbacks.detach();
}
