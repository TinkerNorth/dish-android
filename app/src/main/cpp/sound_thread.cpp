// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "sound_thread.h"

#include <utility>

#include "viewer_thread.h"

namespace dish_screen {

SoundThread::SoundThread(SoundLink& link, std::unique_ptr<SoundOutput> output,
                         const size_t channels)
    : link_(link), buffer_(channels), output_(std::move(output)) {}

SoundThread::~SoundThread() { stop(); }

bool SoundThread::start(const bool isOn) {
    if (!decoder_.isReady() || output_ == nullptr || thread_.joinable()) return false;
    on_.store(isOn, std::memory_order_seq_cst);
    thread_ = std::thread([this] { run(); });
    return true;
}

void SoundThread::stop() {
    stopping_.store(true, std::memory_order_seq_cst);
    wake_.notify();
    if (thread_.joinable()) thread_.join();
}

void SoundThread::setOn(const bool isOn) noexcept {
    on_.store(isOn, std::memory_order_seq_cst);
    wake_.notify();
}

bool SoundThread::hasWork() const noexcept {
    return !link_.packets.empty() || stopping_.load(std::memory_order_seq_cst) ||
           (playing_ && (output_->isLost() || !on_.load(std::memory_order_seq_cst)));
}

void SoundThread::run() noexcept {
    enterViewerThread("media-sound", ThreadRole::SoundDecode);
    while (!stopping_.load(std::memory_order_seq_cst)) {
        mindTheDevice();
        takePackets();
        wake_.sleepUnlessFor([this] { return hasWork(); },
                             static_cast<uint32_t>(QUIET_AFTER.count()));
    }
    quit();
}

void SoundThread::mindTheDevice() noexcept {
    if (!playing_) return;
    output_->tuneForXRuns();
    const bool isLost = output_->isLost();
    const bool isUnwanted = !on_.load(std::memory_order_seq_cst);
    const bool isQuiet = link_.packets.empty() && Clock::now() - lastPacket_ >= QUIET_AFTER;
    if (isLost || isUnwanted || isQuiet) {
        quit();
        if (isLost) nextTry_ = Clock::now() + LOST_REOPEN_DELAY;
    }
}

void SoundThread::takePackets() noexcept {
    SoundPacket packet;
    while (link_.packets.tryPop(packet)) {
        if (!on_.load(std::memory_order_seq_cst)) continue;
        lastPacket_ = Clock::now();
        if (!playing_) play();
        if (playing_) decoder_.take(packet);
    }
}

void SoundThread::play() noexcept {
    if (lastPacket_ < nextTry_) return;
    nextTry_ = lastPacket_ + RETRY_AFTER;
    playing_ = output_->start(buffer_, wake_);
    if (playing_) decoder_.setLeastDepth(output_->burstFrames() + SOUND_PACKET_FRAMES);
}

void SoundThread::quit() noexcept {
    if (!playing_) return;
    playing_ = false;
    output_->stop();
    buffer_.clear();
    decoder_.forget();
}

} // namespace dish_screen
