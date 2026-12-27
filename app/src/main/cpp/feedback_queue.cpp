// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "feedback_queue.h"

#include <cstring>

namespace dish_receive {

void FeedbackQueue::push(const FeedbackItem& item) {
    const uint32_t dropped = items_.pushDroppingOldest(item);
    if (dropped > 0) dropped_.fetch_add(dropped, std::memory_order_relaxed);
    wake_.notify();
}

void FeedbackQueue::pushRumble(const int handle, const uint8_t ctrlIdx, const uint16_t strong,
                               const uint16_t weak, const uint16_t durationMs) {
    FeedbackItem item;
    item.kind = FeedbackItem::Kind::Rumble;
    item.handle = handle;
    item.ctrlIdx = ctrlIdx;
    item.strong = strong;
    item.weak = weak;
    item.durationMs = durationMs;
    push(item);
}

void FeedbackQueue::pushLightbar(const int handle, const dish_wire::LightbarPayload& lb) {
    FeedbackItem item;
    item.kind = FeedbackItem::Kind::Lightbar;
    item.handle = handle;
    item.ctrlIdx = lb.ctrlIdx;
    item.b0 = lb.r;
    item.b1 = lb.g;
    item.b2 = lb.b;
    push(item);
}

void FeedbackQueue::pushTriggerEffects(const int handle, const uint8_t ctrlIdx,
                                       const uint8_t* blocks) {
    if (blocks == nullptr) return;
    FeedbackItem item;
    item.kind = FeedbackItem::Kind::TriggerEffects;
    item.handle = handle;
    item.ctrlIdx = ctrlIdx;
    std::memcpy(item.triggerBlocks, blocks, sizeof(item.triggerBlocks));
    push(item);
}

void FeedbackQueue::pushPlayerLeds(const int handle, const dish_wire::PlayerLedsPayload& leds) {
    FeedbackItem item;
    item.kind = FeedbackItem::Kind::PlayerLeds;
    item.handle = handle;
    item.ctrlIdx = leds.ctrlIdx;
    item.b0 = leds.ledMask;
    push(item);
}

void FeedbackQueue::pushMicLed(const int handle, const dish_wire::MicLedPayload& led) {
    FeedbackItem item;
    item.kind = FeedbackItem::Kind::MicLed;
    item.handle = handle;
    item.ctrlIdx = led.ctrlIdx;
    item.b0 = led.state;
    push(item);
}

bool FeedbackQueue::hasWork() const {
    return stopping_.load(std::memory_order_seq_cst) || !items_.empty();
}

bool FeedbackQueue::waitForWork() {
    wake_.sleepUnless([this] { return hasWork(); });
    return !(stopping_.load(std::memory_order_seq_cst) && items_.empty());
}

size_t FeedbackQueue::drain(FeedbackConsumer& consumer) {
    size_t handed = 0;
    FeedbackItem item;
    while (items_.tryPop(item)) {
        switch (item.kind) {
        case FeedbackItem::Kind::Rumble:
            consumer.rumble(item.handle, item.ctrlIdx, item.strong, item.weak, item.durationMs);
            break;
        case FeedbackItem::Kind::Lightbar:
            consumer.lightbar(item.handle,
                              dish_wire::LightbarPayload{item.ctrlIdx, item.b0, item.b1, item.b2});
            break;
        case FeedbackItem::Kind::TriggerEffects:
            consumer.triggerEffects(item.handle, item.ctrlIdx, item.triggerBlocks);
            break;
        case FeedbackItem::Kind::PlayerLeds:
            consumer.playerLeds(item.handle, dish_wire::PlayerLedsPayload{item.ctrlIdx, item.b0});
            break;
        case FeedbackItem::Kind::MicLed:
            consumer.micLed(item.handle, dish_wire::MicLedPayload{item.ctrlIdx, item.b0});
            break;
        }
        handed++;
    }
    return handed;
}

void FeedbackQueue::stop() {
    stopping_.store(true, std::memory_order_seq_cst);
    wake_.notify();
}

} // namespace dish_receive
