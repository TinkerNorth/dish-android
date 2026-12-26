// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "queue_output.h"

#include <gtest/gtest.h>

#include <atomic>
#include <chrono>
#include <memory>
#include <thread>
#include <utility>
#include <vector>

using namespace dish_screen;
using namespace std::chrono_literals;

namespace {

struct Added {
    const int16_t* samples;
    size_t bytes;
    int16_t first;
};

// What the test sees of a device, which outlives the device itself.
struct Device {
    BurstCallbacks* callbacks = nullptr;
    std::vector<Added> added;
    size_t addedBeforePlaying = 0;
    int plays = 0;
    int closes = 0;
    bool refusesToOpen = false;
    bool refusesBursts = false;
};

class FakeQueue final : public BurstQueue {
  public:
    explicit FakeQueue(Device& device) : device_(device) {}
    bool open(const uint32_t bursts, BurstCallbacks& callbacks) override {
        EXPECT_EQ(bursts, BurstCallbacks::BURSTS);
        device_.callbacks = &callbacks;
        return !device_.refusesToOpen;
    }
    bool add(const int16_t* samples, const size_t bytes) override {
        if (device_.refusesBursts) return false;
        device_.added.push_back({samples, bytes, samples[0]});
        return true;
    }
    bool play() override {
        device_.addedBeforePlaying = device_.added.size();
        ++device_.plays;
        return true;
    }
    void close() override { ++device_.closes; }

  private:
    Device& device_;
};

class Queue : public ::testing::Test {
  protected:
    Device device;
    PlaybackBuffer buffer;
    dish_hot::WorkerWake wake;

    std::unique_ptr<QueueOutput> outputOf(const uint32_t burst) {
        return std::make_unique<QueueOutput>(std::make_unique<FakeQueue>(device), burst);
    }
    void add(const int16_t value, const size_t frames) {
        const std::vector<int16_t> samples(frames * SOUND_CHANNELS, value);
        buffer.add(samples.data(), frames);
    }
};

} // namespace

TEST_F(Queue, StartsWithTwoSilentBurstsAndThenAnswersEachRequestWithOne) {
    const auto output = outputOf(192);
    ASSERT_TRUE(output->start(buffer, wake));
    EXPECT_EQ(device.addedBeforePlaying, 2u);
    EXPECT_EQ(device.plays, 1);
    add(5, PlaybackBuffer::MIN_DEPTH_FRAMES);
    device.callbacks->onTurn();
    device.callbacks->onTurn();
    ASSERT_EQ(device.added.size(), 4u);
    for (const Added& burst : device.added) {
        EXPECT_EQ(burst.bytes, 192 * SOUND_CHANNELS * sizeof(int16_t));
    }
    EXPECT_EQ(device.added[0].first, 0);
    EXPECT_EQ(device.added[1].first, 0);
    EXPECT_EQ(device.added[2].first, 5);
    // The one that is filled is never the one the device still plays.
    EXPECT_EQ(device.added[2].samples, device.added[0].samples);
    EXPECT_EQ(device.added[3].samples, device.added[1].samples);
    EXPECT_NE(device.added[2].samples, device.added[3].samples);
}

TEST_F(Queue, TakesTheDevicesBurstAUsualOneWhenNobodyKnowsItAndNeverMoreThanItHolds) {
    EXPECT_EQ(outputOf(96)->burstFrames(), 96u);
    EXPECT_EQ(outputOf(0)->burstFrames(), 256u);
    EXPECT_EQ(outputOf(100000)->burstFrames(), 2048u);
    const auto output = outputOf(100000);
    ASSERT_TRUE(output->start(buffer, wake));
    device.callbacks->onTurn();
    EXPECT_EQ(device.added.back().bytes, 2048 * SOUND_CHANNELS * sizeof(int16_t));
}

TEST_F(Queue, ADeviceThatTakesNoBurstIsLostUntilItIsOpenedAgain) {
    const auto output = outputOf(192);
    ASSERT_TRUE(output->start(buffer, wake));
    EXPECT_FALSE(output->isLost());
    device.refusesBursts = true;
    device.callbacks->onTurn();
    EXPECT_TRUE(output->isLost());
    output->stop();
    device.refusesBursts = false;
    ASSERT_TRUE(output->start(buffer, wake));
    EXPECT_FALSE(output->isLost());
}

TEST_F(Queue, ADeviceThatStopsAskingIsLost) {
    const auto output = outputOf(192);
    const auto began = std::chrono::steady_clock::now();
    ASSERT_TRUE(output->start(buffer, wake));
    EXPECT_FALSE(output->isLostAt(began + 1s));
    EXPECT_TRUE(output->isLostAt(std::chrono::steady_clock::now() + 2s));
    std::this_thread::sleep_for(5ms);
    const auto later = std::chrono::steady_clock::now();
    device.callbacks->onTurn();
    EXPECT_FALSE(output->isLostAt(later + 2s - 1ms));
}

TEST_F(Queue, ADeviceThatWillNotOpenIsClosedAndSaysSo) {
    device.refusesToOpen = true;
    const auto output = outputOf(192);
    EXPECT_FALSE(output->start(buffer, wake));
    EXPECT_EQ(device.closes, 1);
    EXPECT_EQ(device.plays, 0);
    device.refusesToOpen = false;
    device.refusesBursts = true;
    EXPECT_FALSE(output->start(buffer, wake));
    EXPECT_EQ(device.plays, 0);
}

// The platform calls after the output, its device and its buffer are gone.
TEST_F(Queue, ARequestThatComesTooLateTouchesNothingThatIsGone) {
    {
        const auto gone = std::make_unique<PlaybackBuffer>();
        const auto output = outputOf(192);
        ASSERT_TRUE(output->start(*gone, wake));
    }
    const size_t before = device.added.size();
    device.callbacks->onTurn();
    EXPECT_EQ(device.added.size(), before);
}

TEST_F(Queue, StoppingWaitsForARequestThatIsBeingAnswered) {
    const auto output = outputOf(192);
    ASSERT_TRUE(output->start(buffer, wake));
    std::atomic<bool> isOver{false};
    BurstCallbacks& callbacks = *device.callbacks;
    std::thread platform([&] {
        while (!isOver.load()) callbacks.onTurn();
    });
    output->stop();
    const size_t after = device.added.size();
    std::this_thread::sleep_for(2ms);
    EXPECT_EQ(device.added.size(), after);
    isOver = true;
    platform.join();
}
