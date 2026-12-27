// SPDX-License-Identifier: LGPL-3.0-or-later

#include "bridge_queue.h"

namespace dish_bridge {

void BridgeQueue::push(const dish_slots::BridgeReport& report) {
    const uint32_t dropped = reports_.pushDroppingOldest(report);
    if (dropped > 0) dropped_.fetch_add(dropped, std::memory_order_relaxed);
    wake_.notify();
}

void BridgeQueue::pushMicMute(const int32_t deviceId, const bool muted) {
    (void)mutes_.pushDroppingOldest(MicMuteEdge{deviceId, muted});
    wake_.notify();
}

void BridgeQueue::pushPointerRefused(const int32_t handle, const bool refused) {
    (void)pointerRefused_.pushDroppingOldest(PointerRefusedEdge{handle, refused});
    wake_.notify();
}

void BridgeQueue::pushScreenState(const int32_t handle, const uint32_t epoch) {
    (void)screenStates_.pushDroppingOldest(ScreenStateNotice{handle, epoch});
    wake_.notify();
}

bool BridgeQueue::hasItems() const {
    return !mutes_.empty() || !pointerRefused_.empty() || !screenStates_.empty() ||
           !reports_.empty();
}

bool BridgeQueue::hasWork() const {
    return stopping_.load(std::memory_order_seq_cst) || hasItems();
}

bool BridgeQueue::waitForWork() {
    wake_.sleepUnless([this] { return hasWork(); });
    const bool drained = !hasItems();
    return !(stopping_.load(std::memory_order_seq_cst) && drained);
}

size_t BridgeQueue::drain(BridgeConsumer& consumer) {
    size_t handed = 0;
    for (;;) {
        MicMuteEdge edge;
        if (mutes_.tryPop(edge)) {
            consumer.micMute(edge.deviceId, edge.muted);
            handed++;
            continue;
        }
        PointerRefusedEdge refused;
        if (pointerRefused_.tryPop(refused)) {
            consumer.pointerRefused(refused.handle, refused.refused);
            handed++;
            continue;
        }
        ScreenStateNotice notice;
        if (screenStates_.tryPop(notice)) {
            consumer.screenState(notice.handle, notice.epoch);
            handed++;
            continue;
        }
        dish_slots::BridgeReport report;
        if (!reports_.tryPop(report)) return handed;
        consumer.report(report);
        handed++;
    }
}

void BridgeQueue::stop() {
    stopping_.store(true, std::memory_order_seq_cst);
    wake_.notify();
}

} // namespace dish_bridge
