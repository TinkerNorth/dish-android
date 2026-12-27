// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <type_traits>

#include "mpmc_ring.h"
#include "wire_encoders.h"
#include "worker_wake.h"

// The inbound feedback hand-off from the session receive threads to a dedicated JNI dispatch
// thread: rumble, lightbar, trigger effects, player LEDs and mic-mute LED. Copy-in on the receive
// thread is lock-free and allocation-free so JNI, Binder IPC and ART safepoints never run on the
// URGENT_AUDIO UDP receive thread.
namespace dish_receive {

struct FeedbackItem {
    enum class Kind : uint8_t { Rumble, Lightbar, TriggerEffects, PlayerLeds, MicLed };

    Kind kind = Kind::Rumble;
    int32_t handle = 0;
    uint8_t ctrlIdx = 0;
    uint8_t b0 = 0;
    uint8_t b1 = 0;
    uint8_t b2 = 0;
    uint16_t strong = 0;
    uint16_t weak = 0;
    uint16_t durationMs = 0;
    uint8_t triggerBlocks[dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES] = {};
};
static_assert(std::is_trivially_copyable_v<FeedbackItem>,
              "feedback items copy whole through the lock-free ring");

class FeedbackConsumer {
  public:
    virtual void rumble(int handle, uint8_t ctrlIdx, uint16_t strong, uint16_t weak,
                        uint16_t durationMs) = 0;
    virtual void lightbar(int handle, const dish_wire::LightbarPayload& lb) = 0;
    virtual void triggerEffects(int handle, uint8_t ctrlIdx, const uint8_t* blocks) = 0;
    virtual void playerLeds(int handle, const dish_wire::PlayerLedsPayload& leds) = 0;
    virtual void micLed(int handle, const dish_wire::MicLedPayload& led) = 0;

  protected:
    ~FeedbackConsumer() = default;
};

class FeedbackQueue {
  public:
    static constexpr size_t CAPACITY = 64;

    FeedbackQueue() = default;
    FeedbackQueue(const FeedbackQueue&) = delete;
    FeedbackQueue& operator=(const FeedbackQueue&) = delete;

    void pushRumble(int handle, uint8_t ctrlIdx, uint16_t strong, uint16_t weak,
                    uint16_t durationMs);
    void pushLightbar(int handle, const dish_wire::LightbarPayload& lb);
    void pushTriggerEffects(int handle, uint8_t ctrlIdx, const uint8_t* blocks);
    void pushPlayerLeds(int handle, const dish_wire::PlayerLedsPayload& leds);
    void pushMicLed(int handle, const dish_wire::MicLedPayload& led);

    bool waitForWork();
    size_t drain(FeedbackConsumer& consumer);
    void stop();

    uint64_t droppedItems() const { return dropped_.load(std::memory_order_relaxed); }

  private:
    void push(const FeedbackItem& item);
    bool hasWork() const;

    dish_hot::MpmcRing<FeedbackItem, CAPACITY> items_;
    dish_hot::WorkerWake wake_;
    std::atomic<bool> stopping_{false};
    std::atomic<uint64_t> dropped_{0};
};

} // namespace dish_receive
