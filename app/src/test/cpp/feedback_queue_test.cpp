// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "feedback_queue.h"

#include <gtest/gtest.h>

#include <array>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <mutex>
#include <thread>
#include <vector>

namespace {

struct RecordedRumble {
    int handle;
    uint8_t ctrlIdx;
    uint16_t strong;
    uint16_t weak;
    uint16_t durationMs;
};

class RecordingConsumer final : public dish_receive::FeedbackConsumer {
  public:
    void rumble(const int handle, const uint8_t ctrlIdx, const uint16_t strong, const uint16_t weak,
                const uint16_t durationMs) override {
        std::lock_guard<std::mutex> lock(mtx_);
        rumbles.push_back(RecordedRumble{handle, ctrlIdx, strong, weak, durationMs});
    }

    void lightbar(const int handle, const dish_wire::LightbarPayload& lb) override {
        std::lock_guard<std::mutex> lock(mtx_);
        lightbars.push_back({handle, lb});
    }

    void triggerEffects(const int handle, const uint8_t ctrlIdx, const uint8_t* blocks) override {
        std::lock_guard<std::mutex> lock(mtx_);
        std::array<uint8_t, dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES> copy{};
        for (size_t i = 0; i < copy.size(); ++i) copy[i] = blocks[i];
        triggerEffectsSeen.push_back({handle, ctrlIdx, copy});
    }

    void playerLeds(const int handle, const dish_wire::PlayerLedsPayload& leds) override {
        std::lock_guard<std::mutex> lock(mtx_);
        playerLedsSeen.push_back({handle, leds});
    }

    void micLed(const int handle, const dish_wire::MicLedPayload& led) override {
        std::lock_guard<std::mutex> lock(mtx_);
        micLedsSeen.push_back({handle, led});
    }

    size_t total() {
        std::lock_guard<std::mutex> lock(mtx_);
        return rumbles.size() + lightbars.size() + triggerEffectsSeen.size() +
               playerLedsSeen.size() + micLedsSeen.size();
    }

    std::vector<RecordedRumble> rumbles;
    std::vector<std::pair<int, dish_wire::LightbarPayload>> lightbars;
    std::vector<std::tuple<int, uint8_t, std::array<uint8_t, dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES>>>
        triggerEffectsSeen;
    std::vector<std::pair<int, dish_wire::PlayerLedsPayload>> playerLedsSeen;
    std::vector<std::pair<int, dish_wire::MicLedPayload>> micLedsSeen;

  private:
    std::mutex mtx_;
};

} // namespace

TEST(FeedbackQueue, DeliversEveryFeedbackKindInOrder) {
    dish_receive::FeedbackQueue queue;
    RecordingConsumer consumer;

    queue.pushRumble(7, 1, 0x1234, 0x5678, 250);
    queue.pushLightbar(7, dish_wire::LightbarPayload{2, 0x10, 0x20, 0x30});
    uint8_t blocks[dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES] = {};
    for (size_t i = 0; i < sizeof(blocks); ++i) blocks[i] = static_cast<uint8_t>(i + 1);
    queue.pushTriggerEffects(7, 3, blocks);
    queue.pushPlayerLeds(7, dish_wire::PlayerLedsPayload{4, 0x15});
    queue.pushMicLed(7, dish_wire::MicLedPayload{5, dish_wire::MIC_LED_STATE_PULSE});

    EXPECT_EQ(queue.drain(consumer), 5u);
    ASSERT_EQ(consumer.rumbles.size(), 1u);
    EXPECT_EQ(consumer.rumbles[0].handle, 7);
    EXPECT_EQ(consumer.rumbles[0].ctrlIdx, 1);
    EXPECT_EQ(consumer.rumbles[0].strong, 0x1234);
    EXPECT_EQ(consumer.rumbles[0].weak, 0x5678);
    EXPECT_EQ(consumer.rumbles[0].durationMs, 250);

    ASSERT_EQ(consumer.lightbars.size(), 1u);
    EXPECT_EQ(consumer.lightbars[0].second.ctrlIdx, 2);
    EXPECT_EQ(consumer.lightbars[0].second.b, 0x30);

    ASSERT_EQ(consumer.triggerEffectsSeen.size(), 1u);
    EXPECT_EQ(std::get<1>(consumer.triggerEffectsSeen[0]), 3);
    EXPECT_EQ(std::get<2>(consumer.triggerEffectsSeen[0])[0], 1);
    EXPECT_EQ(std::get<2>(consumer.triggerEffectsSeen[0])[21], 22);

    ASSERT_EQ(consumer.playerLedsSeen.size(), 1u);
    EXPECT_EQ(consumer.playerLedsSeen[0].second.ledMask, 0x15);

    ASSERT_EQ(consumer.micLedsSeen.size(), 1u);
    EXPECT_EQ(consumer.micLedsSeen[0].second.state, dish_wire::MIC_LED_STATE_PULSE);
}

TEST(FeedbackQueue, DropsOldestWhenRingOverflows) {
    dish_receive::FeedbackQueue queue;
    RecordingConsumer consumer;
    for (uint16_t i = 0; i < dish_receive::FeedbackQueue::CAPACITY + 5; ++i) {
        queue.pushRumble(1, 0, i, 0, 50);
    }
    EXPECT_EQ(queue.droppedItems(), 5u);
    EXPECT_EQ(queue.drain(consumer), dish_receive::FeedbackQueue::CAPACITY);
    ASSERT_EQ(consumer.rumbles.size(), dish_receive::FeedbackQueue::CAPACITY);
    EXPECT_EQ(consumer.rumbles.front().strong, 5u);
    EXPECT_EQ(consumer.rumbles.back().strong, dish_receive::FeedbackQueue::CAPACITY + 4);
}

TEST(FeedbackQueue, WorkerThreadDrainsEverythingBeforeStopping) {
    dish_receive::FeedbackQueue queue;
    RecordingConsumer consumer;
    std::thread worker([&] {
        while (queue.waitForWork()) queue.drain(consumer);
    });
    for (uint16_t i = 0; i < 32; ++i) {
        queue.pushRumble(3, 0, i, i, 40);
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    queue.stop();
    worker.join();
    EXPECT_EQ(consumer.total() + queue.droppedItems(), 32u);
    EXPECT_GT(consumer.total(), 0u);
}

TEST(FeedbackQueue, MultiProducerMpscContentionUnderWorkerDrain) {
    dish_receive::FeedbackQueue queue;
    RecordingConsumer consumer;
    std::thread worker([&] {
        while (queue.waitForWork()) queue.drain(consumer);
    });

    constexpr int kProducers = 4;
    constexpr int kItemsPerProducer = 250;
    std::vector<std::thread> producers;
    producers.reserve(kProducers);
    for (int p = 0; p < kProducers; ++p) {
        producers.emplace_back([&, p] {
            uint8_t blocks[dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES] = {};
            blocks[0] = static_cast<uint8_t>(p + 1);
            for (int i = 0; i < kItemsPerProducer; ++i) {
                switch (i % 5) {
                    case 0: queue.pushRumble(p + 1, 0, static_cast<uint16_t>(i), 100, 50); break;
                    case 1:
                        queue.pushLightbar(
                            p + 1, dish_wire::LightbarPayload{0, static_cast<uint8_t>(p),
                                                              static_cast<uint8_t>(i), 0x80});
                        break;
                    case 2: queue.pushTriggerEffects(p + 1, 0, blocks); break;
                    case 3:
                        queue.pushPlayerLeds(p + 1, dish_wire::PlayerLedsPayload{0, 0x0F});
                        break;
                    default:
                        queue.pushMicLed(
                            p + 1, dish_wire::MicLedPayload{0, dish_wire::MIC_LED_STATE_ON});
                        break;
                }
            }
        });
    }
    for (std::thread& t : producers) t.join();
    queue.stop();
    worker.join();

    constexpr size_t kTotal = static_cast<size_t>(kProducers) * kItemsPerProducer;
    EXPECT_EQ(consumer.total() + queue.droppedItems(), kTotal);
    EXPECT_GT(consumer.total(), 0u);
}
