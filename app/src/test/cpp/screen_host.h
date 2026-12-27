// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// A PC on loopback that serves one stream, for the tests that put the media lane on a socket. It
// does what the contract asks of a host: answers PING, probes, sends a frame every interval, fills
// a reported gap with fresh parity, predicts from an acknowledged frame when that is too late,
// starts again with a keyframe when asked, orders fewer frames for a viewer that is behind and
// repeats a still picture until the viewer has shown it. Between it and the viewer lies a path that
// loses and reorders. Linux only.

#pragma once

#include <arpa/inet.h>
#include <gtest/gtest.h>
#include <netinet/in.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>

#include <atomic>
#include <chrono>
#include <deque>
#include <map>
#include <memory>
#include <mutex>
#include <optional>
#include <random>
#include <thread>
#include <vector>

#include "screen_pace.h"
#include "screen_sender.h"

namespace screen_host {

using screen_sender::Bytes;
using Clock = std::chrono::steady_clock;

struct Path {
    double loss = 0;
    double reorder = 0;
};

struct SentFrame {
    uint32_t refFrame = 0;
    size_t bytes = 0;
};

class Host {
  public:
    Host(const screen_sender::Lane& lane, const uint16_t viewerPort, const Path path,
         const uint32_t parityPerFrame)
        : lane_(lane), path_(path), parity_(parityPerFrame), sock_(socket(AF_INET, SOCK_DGRAM, 0)) {
        sockaddr_in self{};
        self.sin_family = AF_INET;
        self.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        EXPECT_EQ(bind(sock_, reinterpret_cast<sockaddr*>(&self), sizeof(self)), 0);
        viewer_ = self;
        viewer_.sin_port = htons(viewerPort);
    }
    ~Host() { close(sock_); }
    Host(const Host&) = delete;
    Host& operator=(const Host&) = delete;

    sockaddr_in address() const {
        sockaddr_in self{};
        socklen_t len = sizeof(self);
        getsockname(sock_, reinterpret_cast<sockaddr*>(&self), &len);
        return self;
    }

    uint32_t nowUs() const {
        return static_cast<uint32_t>(
            std::chrono::duration_cast<std::chrono::microseconds>(Clock::now() - start_).count());
    }

    // Listens until the viewer's first datagram.
    bool waitForViewer() {
        for (int i = 0; i < 100 && !heard_; ++i) {
            say(screen_sender::probe(0, 0, ++token_), false);
            listen(std::chrono::milliseconds(20));
        }
        return heard_;
    }

    // One interval of the stream: a frame, then an ear for the reports until the next is due.
    void frame(const size_t bytes, const std::chrono::microseconds interval) {
        const auto until = Clock::now() + interval;
        const uint32_t n = ++newest_;
        if (pace_) pace_->onOrder(n, n == 1 || needed_, nowUs());
        const bool isKey = n == 1 || needsKeyframe();
        if (isKey) {
            keyframeAt_ = n;
            ++keyframes_;
        }
        const uint32_t ref = isKey ? 0 : reference();
        const Bytes picture = screen_sender::pattern(bytes, n);
        Kept& kept = kept_[n];
        kept.cut = screen_sender::cut(picture, 1140);
        kept.refFrame = ref;
        kept.parity = std::min(parity_, kept.cut.dataShards);
        kept_.erase(kept_.begin(), kept_.lower_bound(n > KEPT ? n - KEPT : 0));
        {
            const std::lock_guard<std::mutex> lock(mutex_);
            sent_[n] = SentFrame{ref, bytes};
        }
        for (uint32_t s = 0; s < kept.cut.dataShards + kept.parity; ++s) {
            const Bytes body = s < kept.cut.dataShards ? kept.cut.data[s]
                                                       : kept.cut.parity(s - kept.cut.dataShards);
            say(video(fieldsOf(n, ref, 0), kept.cut, kept.parity, s, body), true);
        }
        // What already waits is heard even by a PC too slow for its own interval.
        bool heard = true;
        while (heard || Clock::now() < until) {
            heard =
                listen(std::chrono::duration_cast<std::chrono::milliseconds>(until - Clock::now()));
        }
    }

    // A picture that changes at every interval for that long, ordered only when the viewer keeps
    // up.
    void playFor(const std::chrono::milliseconds span, const size_t bytes,
                 const std::chrono::microseconds interval) {
        pace_ = std::make_unique<screen_pace::Pace>(static_cast<uint64_t>(interval.count()));
        pace_->proven(nowUs());
        const auto until = Clock::now() + span;
        while (Clock::now() < until) {
            if (pace_->mayOrder(nowUs())) { frame(bytes, std::chrono::microseconds(0)); }
            listen(std::chrono::milliseconds(1));
        }
    }

    // The picture stops changing: the last one is sent again until the viewer has shown it. How
    // often it was.
    int goStill(const std::chrono::microseconds interval) {
        const uint32_t lastChange = newest_;
        int repeats = 0;
        while (screen_pace::Pace::repeatsAStillPicture(lastChange, acked_, repeats)) {
            frame(100, interval);
            ++repeats;
        }
        return repeats;
    }

    void idleFor(const std::chrono::milliseconds span, const uint8_t state = 0) {
        const auto until = Clock::now() + span;
        while (Clock::now() < until) {
            say(screen_sender::idle(state, newest_, nowUs()), false);
            const auto next = Clock::now() + std::chrono::milliseconds(100);
            while (Clock::now() < std::min(next, until)) listen(std::chrono::milliseconds(5));
        }
    }

    void sound(const uint32_t seq, const Bytes& packet) {
        say(screen_sender::audio(seq, nowUs(), 0, packet), true);
    }

    void cursor(const bool visible, const uint16_t shapeGen, const int16_t x, const int16_t y) {
        say(screen_sender::cursor(visible, shapeGen, x, y), false);
    }

    void setVideoTelemetry(const uint16_t capture10us, const uint16_t encode10us,
                           const uint32_t captureAgeUs, const bool hdr10) {
        capture10us_ = capture10us;
        encode10us_ = encode10us;
        captureAgeUs_ = captureAgeUs;
        hdr10_ = hdr10;
    }

    void end(const uint8_t reason) {
        for (int i = 0; i < 3; ++i) say(screen_sender::end(reason), false);
    }

    // The next frame leaves and never arrives.
    void loseTheNextFrame(const size_t bytes) {
        const Path kept = path_;
        path_.loss = 1.0;
        frame(bytes, std::chrono::microseconds(0));
        path_ = kept;
    }

    // From any thread.
    std::optional<SentFrame> sent(const uint32_t frame) const {
        const std::lock_guard<std::mutex> lock(mutex_);
        const auto it = sent_.find(frame);
        if (it == sent_.end()) return std::nullopt;
        return it->second;
    }

    // Whether something came.
    bool listen(const std::chrono::milliseconds wait) {
        pollfd p{sock_, POLLIN, 0};
        if (poll(&p, 1, static_cast<int>(std::max<int64_t>(wait.count(), 1))) <= 0) return false;
        Bytes datagram(2000);
        const ssize_t got = recv(sock_, datagram.data(), datagram.size(), MSG_DONTWAIT);
        if (got <= 0) return false;
        datagram.resize(static_cast<size_t>(got));
        const auto inner = lane_.openUp(datagram);
        EXPECT_TRUE(inner.has_value());
        if (!inner) return true;
        numbers.push_back(screen_sender::getBe(datagram, 4, 8));
        heard_ = true;
        if (inner->at(0) == 0x81) answerPing(*inner);
        if (inner->at(0) == 0x82) onReport(*screen_sender::readReport(*inner));
        if (inner->at(0) == 0x83) {
            ++probesAnswered;
            const uint64_t token = screen_sender::getBe(*inner, 6, 8);
            EXPECT_GE(token, 1u);
            EXPECT_LE(token, token_);
        }
        return true;
    }

    const std::vector<screen_sender::ReadReport>& reports() const { return reports_; }
    uint32_t newest() const { return newest_; }
    uint64_t datagramsLost() const { return lost_; }
    uint32_t repairsSent() const { return repairs_; }
    uint32_t keyframesSent() const { return keyframes_; }

    std::vector<uint64_t> numbers;
    int probesAnswered = 0;

  private:
    static constexpr uint32_t KEPT = 8;

    struct Kept {
        screen_sender::CutFrame cut;
        uint32_t refFrame = 0;
        uint32_t parity = 0;
        bool isRepaired = false;
    };

    screen_sender::VideoFields fieldsOf(const uint32_t n, const uint32_t ref,
                                        const uint8_t flags) const {
        const uint8_t key = ref == 0 ? 1 : 0;
        const uint8_t hdr = hdr10_ ? 4 : 0;
        return {static_cast<uint8_t>(key | hdr | flags), n, ref, nowUs(), captureAgeUs_,
                capture10us_, encode10us_};
    }

    void answerPing(const Bytes& ping) {
        const uint32_t now = nowUs();
        say(screen_sender::pong(static_cast<uint32_t>(screen_sender::getBe(ping, 4, 4)),
                                screen_sender::getBe(ping, 8, 8), now, now),
            false);
    }

    void onReport(const screen_sender::ReadReport& report) {
        reports_.push_back(report);
        if (pace_) pace_->onReport(report, nowUs());
        // Late and reordered reports say less than the newest one.
        if (report.ackFrame > acked_) acked_ = report.ackFrame;
        needed_ = report.needKeyframe && report.highestFrame >= keyframeAt_;
        if (!report.gap) return;
        broken_ = report.gapFrame;
        const auto kept = kept_.find(report.gapFrame);
        if (kept == kept_.end() || kept->second.isRepaired) return;
        kept->second.isRepaired = true;
        fillGap(report, kept->second);
    }

    // As many fresh rows for each block as the report asked for.
    void fillGap(const screen_sender::ReadReport& report, const Kept& kept) {
        ++repairs_;
        const uint32_t blocks = kept.cut.blocks;
        const uint32_t firstRow = (kept.parity + blocks - 1) / blocks;
        for (uint32_t b = 0; b < blocks; ++b) {
            const uint32_t held = (kept.cut.dataShards + blocks - 1 - b) / blocks;
            const uint32_t wanted = report.needed.empty() ? held : report.needed.at(b);
            for (uint32_t i = 0; i < wanted; ++i) {
                const uint32_t p = b + (firstRow + i) * blocks;
                say(video(fieldsOf(report.gapFrame, kept.refFrame, 2), kept.cut, kept.parity,
                          kept.cut.dataShards + p, kept.cut.parity(p)),
                    true);
            }
        }
    }

    bool needsKeyframe() const { return needed_ || acked_ == 0; }

    // The frame before; the newest one acknowledged when a gap was still open a frame after it was
    // filled.
    uint32_t reference() {
        if (broken_ == 0 || acked_ >= broken_) {
            broken_ = 0;
            waited_ = false;
            return newest_ - 1;
        }
        if (!waited_) {
            waited_ = true;
            return newest_ - 1;
        }
        broken_ = 0;
        waited_ = false;
        return acked_;
    }

    void say(const Bytes& inner, const bool mayBeLost) {
        const Bytes datagram = lane_.sealDown(number_++, inner);
        if (mayBeLost && chance(path_.loss)) {
            ++lost_;
            return;
        }
        if (mayBeLost && chance(path_.reorder)) {
            held_.push_back(datagram);
            return;
        }
        put(datagram);
        if (held_.size() > 3 || (!held_.empty() && !mayBeLost)) {
            put(held_.back());
            held_.pop_back();
        }
    }

    bool chance(const double p) {
        return std::uniform_real_distribution<double>(0, 1)(random_) < p;
    }

    void put(const Bytes& datagram) {
        sendto(sock_, datagram.data(), datagram.size(), 0,
               reinterpret_cast<const sockaddr*>(&viewer_), sizeof(viewer_));
    }

    const screen_sender::Lane& lane_;
    Path path_;
    uint32_t parity_;
    int sock_;
    sockaddr_in viewer_{};
    Clock::time_point start_ = Clock::now();
    std::mt19937 random_{12345};
    uint64_t number_ = 0;
    std::deque<Bytes> held_;
    uint64_t lost_ = 0;
    uint32_t repairs_ = 0;
    uint32_t keyframes_ = 0;
    uint64_t token_ = 0;
    uint16_t capture10us_ = 0;
    uint16_t encode10us_ = 0;
    uint32_t captureAgeUs_ = 500;
    bool hdr10_ = false;
    std::unique_ptr<screen_pace::Pace> pace_;

    bool heard_ = false;
    uint32_t newest_ = 0;
    uint32_t keyframeAt_ = 0;
    uint32_t acked_ = 0;
    uint32_t broken_ = 0;
    bool needed_ = false;
    bool waited_ = false;
    std::map<uint32_t, Kept> kept_;
    std::vector<screen_sender::ReadReport> reports_;

    mutable std::mutex mutex_;
    std::map<uint32_t, SentFrame> sent_;
};

} // namespace screen_host
