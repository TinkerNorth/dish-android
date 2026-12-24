// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "picture_thread.h"

#include <algorithm>
#include <utility>

#include "viewer_thread.h"

namespace dish_screen {

PictureThread::PictureThread(DecoderLink& link, ViewerCounters& counters, const StreamClock& clock,
                             WindowMailbox& windows, std::unique_ptr<PictureDecoder> decoder)
    : link_(link), counters_(counters), clock_(clock), windows_(windows),
      decoder_(std::move(decoder)) {}

PictureThread::~PictureThread() { stop(); }

void PictureThread::start(void* context, void (*laneHasNews)(void*)) {
    context_ = context;
    laneHasNews_ = laneHasNews;
    windows_.beginReading();
    thread_ = std::thread([this] { run(); });
}

void PictureThread::stop() {
    stopping_.store(true, std::memory_order_seq_cst);
    wake();
    if (thread_.joinable()) thread_.join();
}

bool PictureThread::hasWork() const noexcept {
    if (stopping_.load(std::memory_order_seq_cst) || windows_.hasNews()) return true;
    if (events_.hasFailed.load(std::memory_order_seq_cst) || !events_.outputs.empty()) return true;
    const bool hasFrame = isHolding_ || !link_.ready.empty();
    if (running_) return hasFrame && !events_.inputs.empty();
    return hasFrame;
}

uint32_t PictureThread::sleepMs() const noexcept {
    if (running_ || window_ == nullptr) return LONG_SLEEP_MS;
    const auto left =
        std::chrono::duration_cast<std::chrono::milliseconds>(retryAt_ - Clock::now()).count();
    return static_cast<uint32_t>(std::clamp<int64_t>(left + 1, 1, LONG_SLEEP_MS));
}

void PictureThread::run() noexcept {
    enterViewerThread("media-picture", ThreadRole::PictureDecode);
    life_ = link_.life.load(std::memory_order_relaxed);
    while (!stopping_.load(std::memory_order_seq_cst)) {
        takeWindow();
        if (events_.hasFailed.load(std::memory_order_seq_cst)) fail();
        showNewest();
        if (window_ != nullptr && !running_ && mayRetry()) startDecoder();
        if (!running_) discardAll();
        feed();
        events_.wake.sleepUnlessFor([this] { return hasWork(); }, sleepMs());
    }
    stopDecoder();
    windows_.endReading(window_);
}

void PictureThread::takeWindow() noexcept {
    if (!windows_.hasNews()) return;
    ANativeWindow* next = nullptr;
    uint32_t ticket = 0;
    const bool isNew = windows_.take(next, ticket);
    if (isNew) {
        const bool isFirst = window_ == nullptr && next != nullptr;
        link_.hasWindow.store(next != nullptr, std::memory_order_release);
        if (isFirst) laneHasNews_(context_);
        const bool moved = running_ && next != nullptr && decoder_->moveTo(next);
        if (running_ && !moved) {
            stopDecoder();
            raiseLife();
        }
        windows_.letGo(window_);
        window_ = next;
        retryAt_ = Clock::now();
        retryAfter_ = FIRST_RETRY;
    }
    windows_.served(ticket);
}

void PictureThread::showNewest() noexcept {
    DecoderOutput output;
    if (!events_.outputs.tryPop(output)) return;
    bool isFine = true;
    bool isLast = false;
    while (!isLast) {
        DecoderOutput next;
        isLast = !events_.outputs.tryPop(next);
        const bool show = isLast && output.isPicture;
        isFine = decoder_->release(output.index, show) && isFine;
        if (output.isPicture) {
            link_.decoded.tryPush(DecodedFrame{output.frame, show, clock_.nowUs()});
            retryAfter_ = FIRST_RETRY;
        }
        output = next;
    }
    if (!isFine) fail();
}

void PictureThread::feed() noexcept {
    while (running_ && !events_.inputs.empty()) {
        if (!isHolding_ && !link_.ready.tryPop(held_)) return;
        isHolding_ = false;
        if (held_.life != life_) {
            giveBack(held_);
            continue;
        }
        int32_t input = 0;
        events_.inputs.tryPop(input);
        const bool isFine = decoder_->decode(input, held_);
        giveBack(held_);
        isOwed_ = true;
        if (!isFine) fail();
    }
}

void PictureThread::giveBack(const ReadyFrame& frame) noexcept {
    link_.givenBack.tryPush(frame.slot);
}

void PictureThread::discard(const ReadyFrame& frame) noexcept {
    if (frame.life == life_) isOwed_ = true;
    giveBack(frame);
}

// With no decoder running, for want of a window or after a failure, nothing can use them: the
// frames go back, and the lane learns that the decoder does not have them.
void PictureThread::discardAll() noexcept {
    if (isHolding_) discard(held_);
    isHolding_ = false;
    ReadyFrame frame;
    while (link_.ready.tryPop(frame)) discard(frame);
    if (isOwed_) raiseLife();
}

void PictureThread::raiseLife() noexcept {
    isOwed_ = false;
    ++life_;
    link_.life.store(life_, std::memory_order_release);
    laneHasNews_(context_);
}

void PictureThread::startDecoder() noexcept {
    running_ = decoder_->start(window_, events_);
    counters_.decoderRunning.store(running_, std::memory_order_relaxed);
    if (running_) return;
    stopDecoder();
    retryAt_ = Clock::now() + retryAfter_;
    retryAfter_ = std::min(retryAfter_ * 2, LAST_RETRY);
}

void PictureThread::stopDecoder() noexcept {
    decoder_->stop();
    running_ = false;
    counters_.decoderRunning.store(false, std::memory_order_relaxed);
    // Nothing writes to these once the decoder has stopped.
    int32_t input = 0;
    while (events_.inputs.tryPop(input)) {}
    DecoderOutput output;
    while (events_.outputs.tryPop(output)) {}
    events_.hasFailed.store(false, std::memory_order_seq_cst);
}

void PictureThread::fail() noexcept {
    stopDecoder();
    raiseLife();
    retryAt_ = Clock::now() + retryAfter_;
    retryAfter_ = std::min(retryAfter_ * 2, LAST_RETRY);
}

} // namespace dish_screen
