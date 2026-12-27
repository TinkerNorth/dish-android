// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "media_receiver.h"

#include <chrono>
#include <unistd.h>

#include "viewer_thread.h"

namespace dish_screen {

MediaReceiver::MediaReceiver(const int sock, const sockaddr_in& host, const StreamOffer& offer,
                             const StreamKeys& keys, const StreamClock& clock, DecoderLink& decoder,
                             SoundLink& sound, ViewerCounters& counters, const Wakes& wakes,
                             CursorMailbox* const cursor)
    : sock_(sock), host_(host), clock_(clock), wakes_(wakes),
      lane_(offer, keys, decoder, sound, counters, lanePort(), cursor), wake_(openWake()) {}

MediaReceiver::~MediaReceiver() {
    stop();
    if (wake_ >= 0) close(wake_);
}

LanePort MediaReceiver::lanePort() noexcept {
    LanePort port;
    port.context = this;
    // Best effort, as the lane is: what does not leave now is said again by the next report.
    port.send = [](void* self, const uint8_t* datagram, const size_t len) {
        const auto* receiver = static_cast<MediaReceiver*>(self);
        sendto(receiver->sock_, datagram, len, MSG_DONTWAIT,
               reinterpret_cast<const sockaddr*>(&receiver->host_), sizeof(receiver->host_));
    };
    port.frameReady = [](void* self) {
        const Wakes& wakes = static_cast<MediaReceiver*>(self)->wakes_;
        wakes.frameReady(wakes.context);
    };
    port.soundReady = [](void* self) {
        const Wakes& wakes = static_cast<MediaReceiver*>(self)->wakes_;
        wakes.soundReady(wakes.context);
    };
    return port;
}

bool MediaReceiver::start() {
    if (wake_ < 0 || !lane_.isArmed() || thread_.joinable()) return false;
    thread_ = std::thread([this] { run(); });
    return true;
}

void MediaReceiver::stop() {
    stopping_.store(true, std::memory_order_release);
    if (!thread_.joinable()) return;
    wake();
    thread_.join();
}

void MediaReceiver::dropPicture() noexcept {
    stopPicture_.store(true, std::memory_order_release);
    if (thread_.joinable()) {
        wake();
        while (!pictureStopped_.load(std::memory_order_acquire)) {
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        }
    } else {
        lane_.stopPicture();
        pictureStopped_.store(true, std::memory_order_release);
    }
    lane_.releaseFrames();
}

void MediaReceiver::run() noexcept {
    enterViewerThread("media-receive", ThreadRole::MediaReceive);
    while (!stopping_.load(std::memory_order_acquire)) {
        if (stopPicture_.load(std::memory_order_acquire) &&
            !pictureStopped_.load(std::memory_order_relaxed)) {
            lane_.stopPicture();
            pictureStopped_.store(true, std::memory_order_release);
        }
        lane_.settle(clock_.nowUs());
        const uint64_t deadline = lane_.deadlineUs();
        const uint64_t now = clock_.nowUs();
        const uint64_t wait = deadline <= now ? 0 : deadline - now;
        const bool woken = waitForMedia(sock_, wake_, deadline == UINT64_MAX ? UINT64_MAX : wait);
        if (stopPicture_.load(std::memory_order_acquire) &&
            !pictureStopped_.load(std::memory_order_relaxed)) {
            lane_.stopPicture();
            pictureStopped_.store(true, std::memory_order_release);
        }
        if (woken) lane_.settle(clock_.nowUs());
        readAll();
    }
    pictureStopped_.store(true, std::memory_order_release);
}

// Settles after every batch, so a socket that never runs dry still lets the reports out.
void MediaReceiver::readAll() noexcept {
    for (;;) {
        const size_t count = batch_.read(sock_);
        const uint64_t now = clock_.nowUs();
        for (size_t i = 0; i < count; ++i) lane_.onDatagram(batch_.bytes(i), batch_.length(i), now);
        if (count < DatagramBatch::MESSAGES || stopping_.load(std::memory_order_relaxed)) return;
        lane_.settle(now);
    }
}

} // namespace dish_screen
