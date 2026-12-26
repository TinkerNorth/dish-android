// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "queue_output.h"

#include <algorithm>
#include <utility>

#include "log_port.h"
#include "tracked_mutex.h"

namespace dish_screen {

namespace {

// Never destroyed, as what it lends is not: a callback may come after everything else has gone.
CallbackPool<BurstCallbacks>& callbackPool() {
    static auto* const pool = new CallbackPool<BurstCallbacks>();
    return *pool;
}

} // namespace

void BurstCallbacks::onTurn() noexcept {
    setThreadRole(ThreadRole::SoundPlay);
    const Visitors::Visit visit(visitors_);
    BurstQueue* const queue = queue_.load(std::memory_order_seq_cst);
    if (queue == nullptr) return;
    noteTurn();
    std::array<int16_t, MOST_FRAMES * SOUND_CHANNELS>& burst = bursts_[next_];
    next_ = (next_ + 1) % BURSTS;
    sound_.onData(burst.data(), frames_);
    // An empty queue asks for nothing any more, so one that takes no burst is as good as gone.
    if (!queue->add(burst.data(), frames_ * SOUND_CHANNELS * sizeof(int16_t))) sound_.onError();
}

void BurstCallbacks::attach(PlaybackBuffer& buffer, dish_hot::WorkerWake& onLost, BurstQueue& queue,
                            const uint32_t frames) noexcept {
    frames_ = frames;
    next_ = 0;
    noteTurn();
    sound_.attach(buffer, onLost);
    queue_.store(&queue, std::memory_order_seq_cst);
}

void BurstCallbacks::detach() noexcept {
    queue_.store(nullptr, std::memory_order_seq_cst);
    visitors_.waitUntilNone();
    sound_.detach();
}

bool BurstCallbacks::prime() noexcept {
    BurstQueue* const queue = queue_.load(std::memory_order_seq_cst);
    return std::all_of(bursts_.begin(), bursts_.end(), [&](auto& burst) {
        burst.fill(0);
        return queue->add(burst.data(), frames_ * SOUND_CHANNELS * sizeof(int16_t));
    });
}

QueueOutput::QueueOutput(std::unique_ptr<BurstQueue> queue, const uint32_t deviceBurst)
    : callbacks_(callbackPool().borrow()), queue_(std::move(queue)),
      burstFrames_(deviceBurst == 0 ? USUAL_BURST
                                    : std::min(deviceBurst, BurstCallbacks::MOST_FRAMES)) {}

QueueOutput::~QueueOutput() {
    stop();
    callbackPool().giveBack(callbacks_);
}

bool QueueOutput::start(PlaybackBuffer& buffer, dish_hot::WorkerWake& onLost) {
    callbacks_.attach(buffer, onLost, *queue_, burstFrames_);
    const bool isPlaying =
        queue_->open(BurstCallbacks::BURSTS, callbacks_) && callbacks_.prime() && queue_->play();
    if (isPlaying) return true;
    dish_log::error("sound output: no device plays now");
    stop();
    return false;
}

// No callback may add a burst to a device that is being closed.
void QueueOutput::stop() {
    callbacks_.detach();
    queue_->close();
}

} // namespace dish_screen
