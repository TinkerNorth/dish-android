// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// The viewer's own end for the loopback tests: the real receive thread on a real socket, and a
// stand-in for the decoder thread that checks every frame it is handed. Linux only.

#pragma once

#include <gtest/gtest.h>
#include <netinet/in.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <functional>
#include <memory>
#include <thread>

#include "media_receiver.h"
#include "screen_host.h"
#include "screen_sender.h"
#include "tracked_mutex.h"
#include "worker_wake.h"

namespace screen_rig {

using namespace dish_screen;

inline MediaKey keyOf(const screen_sender::Bytes& bytes) {
    MediaKey key{};
    std::copy(bytes.begin(), bytes.end(), key.begin());
    return key;
}

struct Stream {
    screen_sender::Bytes pairing = screen_sender::pattern(32, 1);
    screen_sender::Bytes salt = screen_sender::pattern(16, 2);
    uint32_t id = 0x0A0B0C0D;

    screen_sender::Lane lane() const { return {pairing, salt, id, false}; }

    LaneOffer offer(const uint32_t maxFrameBytes, const uint32_t reportEvery) const {
        LaneOffer o;
        o.streamId = id;
        o.upKey = keyOf(screen_sender::Lane::deriveKey(pairing, salt, id, 0));
        o.downKey = keyOf(screen_sender::Lane::deriveKey(pairing, salt, id, 1));
        o.maxFrameBytes = maxFrameBytes;
        o.reportEveryFrames = reportEvery;
        return o;
    }
};

struct Taken {
    uint32_t frame = 0;
    bool keyframe = false;
    uint32_t life = 0;
    uint64_t sum = 0;
};

// Adds up a frame's bytes, each by its place: enough to know it, and nothing on the heap.
inline uint64_t sumOf(const uint8_t* bytes, const size_t len) {
    uint64_t sum = len;
    for (size_t i = 0; i < len; ++i) sum = sum * 31 + bytes[i];
    return sum;
}

class Viewer {
  public:
    static constexpr size_t MOST_TAKEN = 4096;

    Viewer() : sock_(openMediaSocket()) {}
    ~Viewer() {
        stop();
        close(sock_);
    }
    Viewer(const Viewer&) = delete;
    Viewer& operator=(const Viewer&) = delete;

    uint16_t port() const { return mediaSocketPort(sock_); }
    int socket() const { return sock_; }

    bool open(const LaneOffer& offer, const sockaddr_in& host) {
        MediaReceiver::Wakes wakes;
        wakes.context = this;
        wakes.frameReady = [](void* self) { static_cast<Viewer*>(self)->wake_.notify(); };
        wakes.soundReady = [](void*) {};
        receiver = std::make_unique<MediaReceiver>(sock_, host, offer, clock, link, sound, counters,
                                                   wakes);
        stopping_ = false;
        decoder_ = std::thread([this] { decode(); });
        return receiver->start();
    }

    void stop() {
        if (receiver) receiver->stop();
        stopping_ = true;
        wake_.notify();
        if (decoder_.joinable()) decoder_.join();
    }

    // The decoder loses everything, as after an error or with its surface.
    void breakTheDecoder() {
        breaking_ = true;
        wake_.notify();
    }

    size_t takenCount() const { return takenCount_.load(std::memory_order_acquire); }
    const Taken& taken(const size_t i) const { return taken_[i]; }

    DecoderLink link;
    SoundLink sound;
    ViewerCounters counters;
    StreamClock clock;
    std::unique_ptr<MediaReceiver> receiver;

  private:
    void decode() {
        setThreadRole(ThreadRole::PictureDecode);
        link.hasWindow.store(true);
        uint32_t life = link.life.load();
        while (!stopping_.load()) {
            if (breaking_.exchange(false)) {
                life = link.life.fetch_add(1) + 1;
                receiver->wake();
            }
            ReadyFrame frame;
            while (link.ready.tryPop(frame)) take(frame, life);
            wake_.sleepUnless(
                [this] { return !link.ready.empty() || stopping_.load() || breaking_.load(); });
        }
    }

    void take(const ReadyFrame& frame, const uint32_t life) {
        if (frame.life == life) {
            const size_t at = takenCount_.load(std::memory_order_relaxed);
            if (at < MOST_TAKEN) {
                taken_[at] =
                    Taken{frame.frame, frame.keyframe, frame.life, sumOf(frame.bytes, frame.len)};
                takenCount_.store(at + 1, std::memory_order_release);
            }
            link.decoded.tryPush(DecodedFrame{frame.frame, true, clock.nowUs()});
        }
        link.givenBack.tryPush(frame.slot);
    }

    int sock_;
    dish_hot::WorkerWake wake_;
    std::atomic<bool> stopping_{false};
    std::atomic<bool> breaking_{false};
    std::array<Taken, MOST_TAKEN> taken_{};
    std::atomic<size_t> takenCount_{0};
    std::thread decoder_;
};

inline bool eventually(const std::function<bool()>& holds, const int seconds = 5) {
    const auto until = std::chrono::steady_clock::now() + std::chrono::seconds(seconds);
    while (std::chrono::steady_clock::now() < until) {
        if (holds()) return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    return false;
}

} // namespace screen_rig
