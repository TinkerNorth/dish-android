// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "sound_thread.h"

#include <utility>

#include "viewer_thread.h"

namespace dish_screen {

SoundThread::SoundThread(SoundLink& link, std::unique_ptr<SoundOutput> output,
                         const size_t channels)
    : link_(link), buffer_(channels), output_(std::move(output)),
      desiredChannels_(static_cast<uint32_t>(buffer_.channels())) {}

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

void SoundThread::setChannels(const uint32_t channels) noexcept {
    const uint32_t clamped =
        channels == 6U || channels == 8U ? channels : static_cast<uint32_t>(SOUND_CHANNELS);
    desiredChannels_.store(clamped, std::memory_order_release);
    wake_.notify();
}

SoundReading SoundThread::read() const noexcept {
    SoundReading reading;
    reading.playing = playingAtomic_.load(std::memory_order_relaxed);
    reading.channels = static_cast<uint32_t>(buffer_.channels());
    reading.waitingFrames = static_cast<uint32_t>(buffer_.waitingFrames());
    reading.wantedFrames = buffer_.wantedFrames();
    reading.burstFrames = burstFramesAtomic_.load(std::memory_order_relaxed);
    reading.timesDry = buffer_.timesDry();
    return reading;
}

bool SoundThread::hasWork() const noexcept {
    return !link_.packets.empty() || stopping_.load(std::memory_order_seq_cst) ||
           desiredChannels_.load(std::memory_order_acquire) != buffer_.channels() ||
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

void SoundThread::reconfigureChannels(const size_t targetCh) noexcept {
    const size_t clamped = targetCh == 6 || targetCh == 8 ? targetCh : SOUND_CHANNELS;
    if (clamped == buffer_.channels()) return;
    const bool wasPlaying = playing_;
    // 1. Strictly stop & close current output (waits for callbacks to exit -> maxOpenCount <= 1).
    quit();
    // 2. Reconfigure PlaybackBuffer stride while stopped.
    buffer_.setChannels(clamped);
    // 3. O(1) switch into pre-allocated OpusDecoderBank (0 heap allocs).
    decoder_.setChannels(clamped);
    // 4. Immediate reopen without waiting for RETRY_AFTER backoff.
    nextTry_ = {};
    if (wasPlaying && on_.load(std::memory_order_seq_cst)) {
        lastPacket_ = Clock::now();
        play();
    }
}

void SoundThread::mindTheDevice() noexcept {
    const size_t desired = desiredChannels_.load(std::memory_order_acquire);
    if (desired != buffer_.channels()) { reconfigureChannels(desired); }
    if (!playing_) return;
    output_->tuneForXRuns(buffer_.timesDry());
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
        const size_t targetCh =
            packet.channels != 0U
                ? static_cast<size_t>(packet.channels)
                : static_cast<size_t>(desiredChannels_.load(std::memory_order_acquire));
        if (targetCh != buffer_.channels()) {
            desiredChannels_.store(static_cast<uint32_t>(targetCh), std::memory_order_release);
            reconfigureChannels(targetCh);
        }
        lastPacket_ = Clock::now();
        if (!playing_) play();
        if (playing_) decoder_.take(packet);
    }
}

void SoundThread::play() noexcept {
    if (lastPacket_ < nextTry_) return;
    nextTry_ = lastPacket_ + RETRY_AFTER;
    playing_ = output_->start(buffer_, wake_);
    playingAtomic_.store(playing_, std::memory_order_relaxed);
    if (playing_) {
        const uint32_t burst = output_->burstFrames();
        burstFramesAtomic_.store(burst, std::memory_order_relaxed);
        decoder_.setLeastDepth(burst + SOUND_PACKET_FRAMES);
    } else {
        burstFramesAtomic_.store(0, std::memory_order_relaxed);
    }
}

void SoundThread::quit() noexcept {
    if (!playing_) return;
    playing_ = false;
    playingAtomic_.store(false, std::memory_order_relaxed);
    burstFramesAtomic_.store(0, std::memory_order_relaxed);
    output_->stop();
    buffer_.clear();
    decoder_.forget();
}

} // namespace dish_screen
