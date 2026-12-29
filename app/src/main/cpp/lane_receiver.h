// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <optional>

#include "cursor_mailbox.h"
#include "frame_store.h"
#include "media_crypto.h"
#include "replay_window.h"
#include "screen_wire.h"
#include "stream_clock.h"
#include "viewer_identity.h"
#include "viewer_link.h"

namespace dish_screen {

// A 32-bit clock field against another: the signed distance modulo 2^32.
constexpr int32_t clockDifference(const uint32_t later, const uint32_t earlier) noexcept {
    return dish_bits::asInt32(later - earlier);
}

// The smallest value put in over the last WINDOW_US, to a bucket's precision.
class WindowedMinimum {
  public:
    static constexpr uint64_t WINDOW_US = 10'000'000;

    void add(int64_t value, uint64_t nowUs) noexcept;
    std::optional<int64_t> value(uint64_t nowUs) const noexcept;

  private:
    static constexpr size_t BUCKETS = 10;
    static constexpr uint64_t BUCKET_US = WINDOW_US / BUCKETS;

    struct Bucket {
        uint64_t slot = 0; // time / BUCKET_US + 1; 0 is empty
        int64_t minimum = 0;
    };

    std::array<Bucket, BUCKETS> buckets_{};
};

// Where the receiver's own datagrams go, and whom it wakes.
struct LanePort {
    void* context = nullptr;
    void (*send)(void* context, const uint8_t* datagram, size_t len) = nullptr;
    void (*frameReady)(void* context) = nullptr;
    void (*soundReady)(void* context) = nullptr;
};

// The receiving end of one stream: opens each datagram, puts it where it belongs, hands frames and
// sound on, and answers with PING, PROBE_ACK and REPORT when the contract says to. It is given the
// time and never asks for it, so every rule can be shown without a socket or a thread. One thread
// owns it.
class LaneReceiver {
  public:
    static constexpr uint64_t OPENING_PING_US = 50'000;
    static constexpr uint64_t PING_US = 1'000'000;
    static constexpr uint64_t REPORT_FLOOR_US = 100'000;

    // Throws when there is not enough memory for the stream's frames.
    LaneReceiver(const StreamOffer& offer, const StreamKeys& keys, DecoderLink& decoder,
                 SoundLink& sound, ViewerCounters& counters, const LanePort& port,
                 CursorMailbox* cursor = nullptr);
    LaneReceiver(const LaneReceiver&) = delete;
    LaneReceiver& operator=(const LaneReceiver&) = delete;

    // False when the cipher offered cannot run here: the stream is then never opened.
    bool isArmed() const noexcept { return armed_; }

    // Opens the datagram in place and acts on it.
    void onDatagram(uint8_t* datagram, size_t len, uint64_t nowUs) noexcept;

    // After each batch of datagrams, and whenever deadlineUs has passed: takes what the decoder
    // gave back and sends whatever is due.
    void settle(uint64_t nowUs) noexcept;

    // When settle is next wanted, if nothing arrives first.
    uint64_t deadlineUs() const noexcept;

    // Stops accepting or reporting video frames on the receive thread once a kept stream drops its
    // picture. Call releaseFrames() from the control thread afterwards to free the frame buffers.
    void stopPicture() noexcept { hasPicture_ = false; }
    void releaseFrames() noexcept { frames_.release(); }
    bool holdsFrameBuffers() const noexcept { return frames_.holdsBuffers(); }

  private:
    static constexpr uint64_t BUCKET_US = 100'000;
    static constexpr size_t BUCKETS = 10;
    static constexpr uint64_t LATE_MIN_US = 10'000;
    static constexpr uint32_t DEFAULT_FPS = 60;

    void onVideo(const uint8_t* inner, size_t len, uint64_t nowUs) noexcept;
    void onAudio(const uint8_t* inner, size_t len, uint64_t nowUs) noexcept;
    void onCursor(const uint8_t* inner, size_t len) noexcept;
    void onIdle(const uint8_t* inner, size_t len, uint64_t nowUs) noexcept;
    void onProbe(const uint8_t* inner, size_t len, size_t datagramBytes) noexcept;
    void onPong(const uint8_t* inner, size_t len, uint64_t nowUs) noexcept;
    void onEnd(const uint8_t* inner, size_t len) noexcept;
    void echo(uint32_t sendTimeUs, uint64_t nowUs) noexcept;
    void noteJitter(uint32_t sendTimeUs, uint64_t nowUs) noexcept;
    void notePathDelay(uint32_t sendTimeUs, uint64_t nowUs) noexcept;
    void publishLoss() noexcept;
    void handOverReady() noexcept;
    void takeFromDecoder() noexcept;
    void noteTheDecoder() noexcept;
    bool mayReportGaps() const noexcept;
    bool wantsKeyframe() const noexcept;
    void noteDecoded(const DecodedFrame& decoded) noexcept;
    void rollBuckets(uint64_t nowUs) noexcept;
    void sendPing(uint64_t nowUs) noexcept;
    void sendReport(uint64_t nowUs) noexcept;
    void fillTimings(Report& report) const noexcept;
    void send(const uint8_t* inner, size_t len) noexcept;

    DecoderLink& decoder_;
    SoundLink& sound_;
    ViewerCounters& counters_;
    LanePort port_;
    CursorMailbox* cursor_ = nullptr;
    MediaSeal up_;
    MediaSeal down_;
    bool armed_ = false;
    FrameStore frames_;
    bool hasPicture_;
    uint32_t reportEveryFrames_;
    uint64_t frameIntervalUs_;
    uint64_t lateThresholdUs_;
    ReplayWindow window_;
    ClockOffset offset_;
    WindowedMinimum delayMin_;

    uint64_t nextPacket_ = 0;
    uint32_t nextPing_ = 1;
    uint64_t nextPingUs_ = 0;
    uint64_t nextReportUs_ = REPORT_FLOOR_US;
    uint64_t lastReportUs_ = 0;
    uint64_t completedAtReport_ = 0;
    bool hasReported_ = false;
    bool reportNow_ = false;
    bool takesKeyframe_ = false;
    bool behind_ = false;
    bool pathLate_ = false;
    bool ended_ = false;
    uint8_t lastAudioChannels_ = 0;

    uint32_t received_ = 0;
    uint64_t totalReceived_ = 0;
    uint32_t echoSendTimeUs_ = 0;
    uint64_t echoAcceptedUs_ = 0;
    bool hasEcho_ = false;
    uint32_t delayOrigin_ = 0;
    bool hasDelayOrigin_ = false;
    uint32_t prevJitterTransit_ = 0;
    uint32_t lastJitterSendTimeUs_ = 0;
    uint64_t jitterQ4_ = 0;
    bool hasJitterTransit_ = false;

    uint32_t ackFrame_ = 0;
    uint32_t ackMask_ = 0;
    uint16_t pipelineUs_ = 0;
    uint16_t decode10us_ = 0;

    // Per tenth of a second, over the last one: the bytes that came, the pictures shown, and the
    // highest packet number and received count when it began.
    std::array<uint64_t, BUCKETS> bucketBytes_{};
    std::array<uint64_t, BUCKETS> bucketShown_{};
    std::array<uint64_t, BUCKETS> bucketHighest_{};
    std::array<uint64_t, BUCKETS> bucketReceived_{};
    size_t bucket_ = 0;
    uint64_t nextBucketUs_ = BUCKET_US;

    std::array<uint8_t, MAX_REPORT_BYTES> inner_{};
    std::array<uint8_t, MAX_REPORT_BYTES + CLEAR_HEADER_BYTES + TAG_BYTES> outgoing_{};
};

} // namespace dish_screen
