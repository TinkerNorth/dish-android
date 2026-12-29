// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "lane_receiver.h"

#include <algorithm>
#include <cstring>

namespace dish_screen {

namespace {

constexpr auto RELAXED = std::memory_order_relaxed;
constexpr uint64_t BITS_PER_BYTE = 8;
constexpr uint32_t ACK_MASK_BITS = 32;
constexpr uint64_t US_PER_SECOND = 1'000'000;
constexpr uint64_t PPM_SCALE = 1'000'000;
constexpr uint32_t US_PER_10US = 10;

} // namespace

void WindowedMinimum::add(const int64_t value, const uint64_t nowUs) noexcept {
    const uint64_t slot = nowUs / BUCKET_US + 1U;
    Bucket& bucket = buckets_[slot % BUCKETS];
    if (bucket.slot != slot) {
        bucket = Bucket{slot, value};
    } else {
        bucket.minimum = std::min(bucket.minimum, value);
    }
}

std::optional<int64_t> WindowedMinimum::value(const uint64_t nowUs) const noexcept {
    const uint64_t newest = nowUs / BUCKET_US + 1U;
    std::optional<int64_t> smallest;
    for (const Bucket& bucket : buckets_) {
        if (bucket.slot == 0 || bucket.slot + BUCKETS <= newest) continue;
        smallest = smallest ? std::min(*smallest, bucket.minimum) : bucket.minimum;
    }
    return smallest;
}

LaneReceiver::LaneReceiver(const StreamOffer& offer, const StreamKeys& keys, DecoderLink& decoder,
                           SoundLink& sound, ViewerCounters& counters, const LanePort& port,
                           CursorMailbox* const cursor)
    : decoder_(decoder), sound_(sound), counters_(counters), port_(port), cursor_(cursor),
      frames_(offer.maxFrameBytes, offer.fps), hasPicture_(offer.maxFrameBytes != 0),
      reportEveryFrames_(std::max(offer.reportEveryFrames, 1U)),
      frameIntervalUs_(US_PER_SECOND / (offer.fps > 0 ? offer.fps : DEFAULT_FPS)),
      lateThresholdUs_(std::max(frameIntervalUs_, LATE_MIN_US)) {
    armed_ = up_.arm(offer.cipher, keys.up, offer.streamId) &&
             down_.arm(offer.cipher, keys.down, offer.streamId);
}

void LaneReceiver::onDatagram(uint8_t* datagram, const size_t len, const uint64_t nowUs) noexcept {
    uint64_t number = 0;
    if (ended_ || !down_.readHeader(datagram, len, number) || !window_.mayAccept(number)) return;
    const uint8_t* inner = nullptr;
    size_t innerLen = 0;
    if (!down_.open(datagram, len, inner, innerLen)) return;
    if (!window_.any()) {
        // The stream is open: the PC hears at once what the viewer can show.
        reportNow_ = true;
        nextPingUs_ = std::max(nextPingUs_, nowUs + PING_US);
        bucketHighest_.fill(number);
        bucketReceived_.fill(1U);
        counters_.lossPerMillion.store(0U, RELAXED);
    }
    window_.accept(number);
    ++received_;
    ++totalReceived_;
    bucketBytes_[bucket_] += len;
    counters_.heardUs.store(nowUs, RELAXED);
    switch (inner[0]) {
    case KIND_VIDEO:
        onVideo(inner, innerLen, nowUs);
        break;
    case KIND_AUDIO:
        onAudio(inner, innerLen, nowUs);
        break;
    case KIND_CURSOR:
        onCursor(inner, innerLen);
        break;
    case KIND_PROBE:
        onProbe(inner, innerLen, len);
        break;
    case KIND_PONG:
        onPong(inner, innerLen, nowUs);
        break;
    case KIND_IDLE:
        onIdle(inner, innerLen, nowUs);
        break;
    case KIND_END:
        onEnd(inner, innerLen);
        break;
    default:
        break;
    }
}

void LaneReceiver::echo(const uint32_t sendTimeUs, const uint64_t nowUs) noexcept {
    echoSendTimeUs_ = sendTimeUs;
    echoAcceptedUs_ = nowUs;
    hasEcho_ = true;
    noteJitter(sendTimeUs, nowUs);
    if (hasPicture_) notePathDelay(sendTimeUs, nowUs);
}

void LaneReceiver::noteJitter(const uint32_t sendTimeUs, const uint64_t nowUs) noexcept {
    const uint32_t transit = dish_bits::low32(nowUs) - sendTimeUs;
    if (!hasJitterTransit_) {
        prevJitterTransit_ = transit;
        lastJitterSendTimeUs_ = sendTimeUs;
        hasJitterTransit_ = true;
        return;
    }
    if (sendTimeUs == lastJitterSendTimeUs_) return;
    lastJitterSendTimeUs_ = sendTimeUs;
    const int32_t diff = clockDifference(transit, prevJitterTransit_);
    prevJitterTransit_ = transit;
    const uint64_t absDiff =
        diff < 0 ? static_cast<uint64_t>(-static_cast<int64_t>(diff)) : static_cast<uint64_t>(diff);
    jitterQ4_ = jitterQ4_ + absDiff - (jitterQ4_ >> 4U);
    const uint64_t jitterUs = jitterQ4_ >> 4U;
    counters_.jitterUs.store(static_cast<uint32_t>(std::min<uint64_t>(jitterUs, UINT32_MAX)),
                             RELAXED);
}

void LaneReceiver::publishLoss() noexcept {
    if (!window_.any()) return;
    const size_t oldest = (bucket_ + 1) % BUCKETS;
    const uint64_t highest = window_.highest();
    const uint64_t baseHighest = bucketHighest_[oldest];
    if (highest <= baseHighest) {
        counters_.lossPerMillion.store(0U, RELAXED);
        return;
    }
    const uint64_t expected = highest - baseHighest;
    const uint64_t baseReceived = bucketReceived_[oldest];
    const uint64_t got = totalReceived_ >= baseReceived ? totalReceived_ - baseReceived : 0U;
    const uint64_t lost = expected > got ? expected - got : 0U;
    const uint64_t ppm = (lost * PPM_SCALE) / expected;
    counters_.lossPerMillion.store(std::min<uint64_t>(ppm, PPM_SCALE), RELAXED);
}

void LaneReceiver::notePathDelay(const uint32_t sendTimeUs, const uint64_t nowUs) noexcept {
    const uint32_t offset = dish_bits::low32(nowUs) - sendTimeUs;
    if (!hasDelayOrigin_) {
        delayOrigin_ = offset;
        hasDelayOrigin_ = true;
    }
    const int64_t delay = clockDifference(offset, delayOrigin_);
    delayMin_.add(delay, nowUs);
    const int64_t baseline = delayMin_.value(nowUs).value_or(delay);
    const uint64_t latenessUs = delay > baseline ? static_cast<uint64_t>(delay - baseline) : 0U;
    const bool isLate = latenessUs > lateThresholdUs_;
    if (isLate != pathLate_) {
        pathLate_ = isLate;
        reportNow_ = true;
    } else if (pathLate_ && (!hasReported_ || (nowUs >= lastReportUs_ &&
                                               nowUs - lastReportUs_ >= frameIntervalUs_))) {
        reportNow_ = true;
    }
}

void LaneReceiver::onVideo(const uint8_t* inner, const size_t len, const uint64_t nowUs) noexcept {
    if (!hasPicture_) return;
    VideoHeader header;
    const uint8_t* shard = nullptr;
    size_t shardLen = 0;
    if (!decodeVideo(inner, len, header, shard, shardLen)) return;
    echo(header.sendTimeUs, nowUs);
    counters_.cannotCapture.store(false, RELAXED);
    uint8_t slot = 0;
    while (decoder_.givenBack.tryPop(slot)) frames_.giveBack(slot);
    if (frames_.place(header, shard, shardLen, nowUs) != Placed::Completed) return;
    if (const FrameRecord* const record = frames_.recordOf(header.frame); record != nullptr) {
        counters_.captureUs.store(record->hostCaptureUs, RELAXED);
        counters_.encodeUs.store(record->hostEncodeUs, RELAXED);
        counters_.hostQueueUs.store(record->hostQueueUs, RELAXED);
        counters_.hdr10Active.store(record->hdr10, RELAXED);
    }
    handOverReady();
    if (pathLate_ || frames_.completed() - completedAtReport_ >= reportEveryFrames_) {
        reportNow_ = true;
    }
}

void LaneReceiver::handOverReady() noexcept {
    ReadyFrame ready;
    bool any = false;
    while (frames_.nextReady(ready)) {
        // There is a place for every slot, twice over.
        any = decoder_.ready.tryPush(ready) || any;
    }
    if (any) port_.frameReady(port_.context);
}

void LaneReceiver::onAudio(const uint8_t* inner, const size_t len, const uint64_t nowUs) noexcept {
    AudioHeader audio;
    if (!decodeAudio(inner, len, audio)) return;
    echo(audio.sendTimeUs, nowUs);
    const bool channelChanged =
        audio.channels != 0U && lastAudioChannels_ != 0U && audio.channels != lastAudioChannels_;
    if (audio.channels != 0U) lastAudioChannels_ = audio.channels;
    const size_t prevBytes = channelChanged ? 0U : audio.previousBytes;
    SoundPacket packet;
    packet.seq = audio.seq;
    packet.sendTimeUs = audio.sendTimeUs;
    packet.primaryBytes = static_cast<uint16_t>(audio.primaryBytes);
    packet.previousBytes = static_cast<uint16_t>(prevBytes);
    packet.channels = audio.channels;
    packet.pcm16 = audio.pcm16;
    std::memcpy(packet.bytes.data(), audio.primary, audio.primaryBytes + prevBytes);
    // A sound thread that far behind has nothing to gain from one more.
    if (sound_.packets.tryPush(packet)) port_.soundReady(port_.context);
}

void LaneReceiver::onCursor(const uint8_t* inner, const size_t len) noexcept {
    CursorHeader cursor;
    if (!decodeCursor(inner, len, cursor)) return;
    if (cursor_ != nullptr) cursor_->onPacket(cursor);
    counters_.cursorPackets.fetch_add(1U, RELAXED);
}

void LaneReceiver::onIdle(const uint8_t* inner, const size_t len, const uint64_t nowUs) noexcept {
    Idle idle;
    if (!decodeIdle(inner, len, idle)) return;
    echo(idle.sendTimeUs, nowUs);
    counters_.cannotCapture.store(idle.cannotCapture, RELAXED);
    // On a stream of sound alone it says only that the stream is alive.
    if (hasPicture_) frames_.sawIdle(idle.newestFrame, nowUs);
}

void LaneReceiver::onProbe(const uint8_t* inner, const size_t len,
                           const size_t datagramBytes) noexcept {
    Probe probe;
    if (!decodeProbe(inner, len, probe)) return;
    send(inner_.data(), encodeProbeAck(inner_.data(), probe, static_cast<uint16_t>(datagramBytes)));
}

void LaneReceiver::onPong(const uint8_t* inner, const size_t len, const uint64_t nowUs) noexcept {
    Pong pong;
    if (!decodePong(inner, len, pong)) return;
    offset_.take(pong, nowUs);
    if (offset_.isKnown()) counters_.roundTripUs.store(offset_.latestRoundTripUs(), RELAXED);
}

void LaneReceiver::onEnd(const uint8_t* inner, const size_t len) noexcept {
    uint8_t reason = 0;
    if (!decodeEnd(inner, len, reason)) return;
    ended_ = true;
    counters_.endReason.store(reason, RELAXED);
    counters_.ended.store(true, std::memory_order_release);
}

void LaneReceiver::takeFromDecoder() noexcept {
    uint8_t slot = 0;
    while (decoder_.givenBack.tryPop(slot)) frames_.giveBack(slot);
    decode10us_ = decoder_.decode10us.load(std::memory_order_acquire);
    DecodedFrame decoded;
    bool hasLeft = false;
    while (decoder_.decoded.tryPop(decoded)) {
        noteDecoded(decoded);
        hasLeft = true;
    }
    // Read after the pictures, so what is said is never older than the picture that decided it.
    const bool wasBehind = behind_;
    const bool decoderBehind = decoder_.behind.load(std::memory_order_acquire);
    const size_t behindAt = decoder_.behindAtReady.load(std::memory_order_acquire);
    behind_ = decoderBehind || decoder_.ready.depth() >= behindAt;
    decode10us_ = decoder_.decode10us.load(std::memory_order_acquire);
    counters_.behind.store(behind_, RELAXED);
    if (behind_ != wasBehind || (behind_ && hasLeft)) reportNow_ = true;
    const uint32_t life = decoder_.life.load(std::memory_order_acquire);
    if (life == frames_.life()) return;
    const bool wasHolding = !frames_.needsKeyframe();
    frames_.startOver(life);
    if (wasHolding) reportNow_ = true;
}

// A keyframe costs the PC and the network many frames' worth, so one is asked for only where it can
// be shown: not while there is no window or no decoder, and at once when there is one again.
void LaneReceiver::noteTheDecoder() noexcept {
    const bool took = takesKeyframe_;
    takesKeyframe_ = decoder_.takesKeyframe.load(std::memory_order_acquire);
    if (takesKeyframe_ && !took && wantsKeyframe()) reportNow_ = true;
}

bool LaneReceiver::wantsKeyframe() const noexcept {
    return hasPicture_ && takesKeyframe_ && frames_.needsKeyframe();
}

// What is missing is asked for only where it could be shown, too.
bool LaneReceiver::mayReportGaps() const noexcept {
    return takesKeyframe_ || !frames_.needsKeyframe();
}

void LaneReceiver::noteDecoded(const DecodedFrame& decoded) noexcept {
    if (isNewer32(decoded.frame, ackFrame_)) {
        const uint32_t step = decoded.frame - ackFrame_;
        ackMask_ = step < ACK_MASK_BITS ? ackMask_ << step : 0U;
        if (ackFrame_ != 0 && step <= ACK_MASK_BITS) ackMask_ |= 1U << (step - 1U);
        ackFrame_ = decoded.frame;
    }
    if (!decoded.shown) return;
    counters_.framesShown.fetch_add(1, RELAXED);
    ++bucketShown_[bucket_];
    const uint32_t measuredDecodeUs = decoded.decodeUs != 0U
                                          ? decoded.decodeUs
                                          : static_cast<uint32_t>(decode10us_) * US_PER_10US;
    counters_.decodeUs.store(measuredDecodeUs, RELAXED);
    const FrameRecord* record = frames_.recordOf(decoded.frame);
    if (record == nullptr || decoded.atUs < record->completeUs) {
        counters_.renderUs.store(decoded.renderUs, RELAXED);
        return;
    }
    const uint64_t pipelineUs = decoded.atUs - record->completeUs;
    pipelineUs_ = saturate16(pipelineUs);
    counters_.clientPipelineUs.store(
        static_cast<uint32_t>(std::min<uint64_t>(pipelineUs, UINT32_MAX)), RELAXED);
    const uint32_t renderUs =
        decoded.renderUs != 0U
            ? decoded.renderUs
            : (pipelineUs > measuredDecodeUs ? static_cast<uint32_t>(std::min<uint64_t>(
                                                   pipelineUs - measuredDecodeUs, UINT32_MAX))
                                             : 0U);
    counters_.renderUs.store(renderUs, RELAXED);
    if (!offset_.isKnown()) return;
    const uint32_t latency = offset_.onHost(decoded.atUs) - record->captureUs;
    // The offset is off by up to half a round trip, so a very short way can come out negative.
    const bool isNegative = latency >= 0x80000000U;
    counters_.latencyUs.store(isNegative ? 0 : latency, RELAXED);
}

void LaneReceiver::settle(const uint64_t nowUs) noexcept {
    rollBuckets(nowUs);
    if (hasPicture_) {
        takeFromDecoder();
        noteTheDecoder();
        counters_.framesLost.store(frames_.lost(), RELAXED);
        counters_.framesRepaired.store(frames_.repaired(), RELAXED);
    }
    if (ended_) return;
    if (hasPicture_ && frames_.advanceLate(nowUs) && mayReportGaps()) reportNow_ = true;
    if (nowUs >= nextPingUs_) sendPing(nowUs);
    if (window_.any() && (reportNow_ || nowUs >= nextReportUs_)) sendReport(nowUs);
}

uint64_t LaneReceiver::deadlineUs() const noexcept {
    if (ended_) return UINT64_MAX;
    uint64_t next = hasPicture_ ? std::min(nextPingUs_, frames_.nextLateUs()) : nextPingUs_;
    if (window_.any()) next = std::min({next, nextReportUs_, nextBucketUs_});
    return next;
}

void LaneReceiver::rollBuckets(const uint64_t nowUs) noexcept {
    if (nowUs < nextBucketUs_) return;
    publishLoss();
    uint64_t total = 0;
    for (const uint64_t bytes : bucketBytes_) total += bytes;
    counters_.bitsPerSecond.store(total * BITS_PER_BYTE, RELAXED);
    uint64_t shown = 0;
    for (const uint64_t pictures : bucketShown_) shown += pictures;
    counters_.shownPerSecond.store(shown, RELAXED);
    for (size_t rolled = 0; nowUs >= nextBucketUs_; ++rolled) {
        if (rolled == BUCKETS) {
            nextBucketUs_ = nowUs + BUCKET_US;
            return;
        }
        bucket_ = (bucket_ + 1) % BUCKETS;
        bucketBytes_[bucket_] = 0;
        bucketShown_[bucket_] = 0;
        bucketHighest_[bucket_] = window_.highest();
        bucketReceived_[bucket_] = totalReceived_;
        nextBucketUs_ += BUCKET_US;
    }
}

void LaneReceiver::sendPing(const uint64_t nowUs) noexcept {
    nextPingUs_ = nowUs + (window_.any() ? PING_US : OPENING_PING_US);
    send(inner_.data(), encodePing(inner_.data(), nextPing_, nowUs));
    ++nextPing_;
}

void LaneReceiver::fillTimings(Report& report) const noexcept {
    for (size_t back = 0; back < MAX_TIMINGS; ++back) {
        const FrameRecord* record = frames_.recent(back);
        if (record == nullptr) return;
        report.timings[report.timingCount++] = FrameTiming{
            record->frame, dish_bits::low32(record->firstArrivalUs),
            saturate16(record->completeUs - record->firstArrivalUs), saturate16(record->packets)};
    }
}

void LaneReceiver::sendReport(const uint64_t nowUs) noexcept {
    publishLoss();
    Report report;
    report.needKeyframe = wantsKeyframe();
    report.behind = behind_;
    report.ackFrame = ackFrame_;
    report.ackMask = ackMask_;
    report.highestFrame = hasPicture_ ? frames_.highestFrame() : 0U;
    report.highestPacket = dish_bits::low32(window_.highest());
    report.receivedPackets = received_;
    report.echoSendTimeUs = echoSendTimeUs_;
    if (hasEcho_) {
        report.echoArrivalUs = dish_bits::low32(echoAcceptedUs_);
        report.holdUs = saturate16(nowUs - echoAcceptedUs_);
    }
    // The oldest bucket began a second ago, or when the stream did.
    report.maxLossRun =
        saturate16(window_.longestGapSince(bucketHighest_[(bucket_ + 1) % BUCKETS]));
    report.pipelineUs = pipelineUs_;
    report.decode10us = decode10us_;
    if (hasPicture_) {
        fillTimings(report);
        Gap gap;
        if (mayReportGaps() && frames_.oldestGap(gap)) {
            report.gapFrame = gap.frame;
            report.neededCount = gap.neededCount;
            report.needed = gap.needed;
        }
    }
    reportNow_ = false;
    hasReported_ = true;
    lastReportUs_ = nowUs;
    nextReportUs_ = nowUs + REPORT_FLOOR_US;
    completedAtReport_ = hasPicture_ ? frames_.completed() : 0U;
    send(inner_.data(), encodeReport(inner_.data(), report));
}

void LaneReceiver::send(const uint8_t* inner, const size_t len) noexcept {
    const size_t sealed = up_.seal(nextPacket_, inner, len, outgoing_.data());
    // Counted before it leaves, so a failed send never frees its number for another.
    ++nextPacket_;
    port_.send(port_.context, outgoing_.data(), sealed);
}

} // namespace dish_screen
