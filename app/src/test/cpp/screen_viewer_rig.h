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

// A stream as a PC makes one, for the viewer whose salt it was told.
struct Stream {
    screen_sender::Bytes pairing = screen_sender::pattern(32, 1);
    screen_sender::Bytes viewerSalt = screen_sender::pattern(16, 3);
    uint32_t id = 0x0A0B0C0D;

    Stream() = default;
    Stream(const uint32_t streamId, const ViewerSalt& salt)
        : viewerSalt(salt.data(), salt.data() + salt.size()), id(streamId) {}

    screen_sender::Bytes salt() const { return screen_sender::pattern(16, id); }
    screen_sender::Lane lane() const { return {pairing, salt(), viewerSalt, id, false}; }

    StreamOffer offer(const uint32_t maxFrameBytes, const uint32_t reportEvery) const {
        StreamOffer o;
        o.streamId = id;
        const screen_sender::Bytes hosts = salt();
        std::copy(hosts.begin(), hosts.end(), o.salt.begin());
        std::copy(pairing.begin(), pairing.end(), o.pairingKey.data());
        ViewerSalt viewers;
        std::copy(viewerSalt.begin(), viewerSalt.end(), viewers.data());
        o.viewerTag = viewerTagOf(viewers);
        o.maxFrameBytes = maxFrameBytes;
        o.reportEveryFrames = reportEvery;
        return o;
    }
    StreamKeys keys() const {
        StreamKeys k;
        const auto derive = [this](const uint8_t direction, MediaKey& into) {
            const screen_sender::Bytes key =
                screen_sender::Lane::deriveKey(pairing, salt(), viewerSalt, id, direction);
            std::copy(key.begin(), key.end(), into.data());
        };
        derive(0, k.up);
        derive(1, k.down);
        return k;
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

    bool open(const Stream& stream, const uint32_t maxFrameBytes, const uint32_t reportEvery,
              const sockaddr_in& host) {
        MediaReceiver::Wakes wakes;
        wakes.context = this;
        wakes.frameReady = [](void* self) { static_cast<Viewer*>(self)->wake_.notify(); };
        wakes.soundReady = [](void*) {};
        receiver =
            std::make_unique<MediaReceiver>(sock_, host, stream.offer(maxFrameBytes, reportEvery),
                                            stream.keys(), clock, link, sound, counters, wakes);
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

    // The decoder loses everything, as after an error or with its surface, and may take a while
    // until it can be used again.
    void breakTheDecoder(const bool pauses = false) {
        isPaused_ = pauses;
        breaking_ = true;
        wake_.notify();
    }
    void repairTheDecoder() {
        isPaused_ = false;
        link.takesKeyframe.store(true);
        receiver->wake();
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
        link.takesKeyframe.store(true);
        uint32_t life = link.life.load();
        while (!stopping_.load()) {
            if (breaking_.exchange(false)) {
                link.takesKeyframe.store(!isPaused_);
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
        if (frame.life == life && !isPaused_) {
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
    std::atomic<bool> isPaused_{false};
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
