// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "picture_thread.h"

#include <algorithm>
#include <time.h>
#include <utility>

#include "viewer_thread.h"

namespace dish_screen {

namespace {

constexpr uint64_t US_PER_MS = 1000;
constexpr int64_t NS_PER_SECOND = 1'000'000'000LL;
constexpr uint32_t MIN_ADPF_FPS = 30;

int64_t threadCpuTimeNs() noexcept {
#if defined(CLOCK_THREAD_CPUTIME_ID)
    timespec ts{};
    if (clock_gettime(CLOCK_THREAD_CPUTIME_ID, &ts) == 0) {
        return static_cast<int64_t>(ts.tv_sec) * NS_PER_SECOND + static_cast<int64_t>(ts.tv_nsec);
    }
#endif
    return 0;
}

} // namespace

PictureThread::PictureThread(DecoderLink& link, ViewerCounters& counters, const StreamClock& clock,
                             WindowMailbox& windows, std::unique_ptr<PictureDecoder> decoder,
                             DecoderLadder& ladder, const uint32_t targetFps,
                             PictureConfigMailbox* const config)
    : link_(link), counters_(counters), clock_(clock), windows_(windows),
      decoder_(std::move(decoder)), ladder_(ladder), config_(config),
      targetFps_(std::max<uint32_t>(targetFps, 1U)),
      targetFrameNs_(NS_PER_SECOND / static_cast<int64_t>(std::max(targetFps, MIN_ADPF_FPS))) {}

PictureThread::~PictureThread() { stop(); }

void PictureThread::start(void* context, void (*laneHasNews)(void*)) {
    context_ = context;
    laneHasNews_ = laneHasNews;
    windows_.beginReading();
    try {
        thread_ = std::thread([this] { run(); });
    } catch (...) {
        windows_.neverRead();
        throw;
    }
}

void PictureThread::stop() {
    stopping_.store(true, std::memory_order_seq_cst);
    wake();
    if (thread_.joinable()) thread_.join();
}

bool PictureThread::hasWork() const noexcept {
    if (stopping_.load(std::memory_order_seq_cst) || windows_.hasNews()) return true;
    if (config_ != nullptr && config_->hasNews(lastConfigSeq_)) return true;
    if (events_.formatSeq.load(std::memory_order_acquire) != lastFormatSeq_) return true;
    if (events_.hasFailed.load(std::memory_order_seq_cst) || !events_.outputs.empty()) return true;
    if (mayStart()) return true;
    const size_t ready = link_.ready.depth();
    if (ready == 0) return false;
    return !running_ || !events_.inputs.empty() || ready != lastJudgedReady_;
}

uint32_t PictureThread::sleepMs() const noexcept {
    const bool willStart = window_ != nullptr && !isSpent();
    const uint64_t now = clock_.nowUs();
    const uint64_t next = running_ ? std::min(load_.nextUs(), load_.decodeExpiryUs(now))
                                   : (willStart ? startAtUs_ : UINT64_MAX);
    const uint64_t left = next > now ? (next - now) / US_PER_MS + 1 : 1;
    return static_cast<uint32_t>(std::min<uint64_t>(left, LONG_SLEEP_MS));
}

void PictureThread::run() noexcept {
    enterViewerThread("media-picture", ThreadRole::PictureDecode);
    adpf_.startForCurrentThread(targetFrameNs_);
    life_ = link_.life.load(std::memory_order_relaxed);
    counters_.decoderSpent.store(isSpent(), std::memory_order_relaxed);
    while (!stopping_.load(std::memory_order_seq_cst)) {
        const bool hadWork = !events_.outputs.empty() || !link_.ready.empty();
        const int64_t cpuStartNs = hadWork ? threadCpuTimeNs() : 0;
        takeWindow();
        applyConfig();
        applyFormatNews();
        if (events_.hasFailed.load(std::memory_order_seq_cst)) endRun(Ending::Failed);
        showNewest();
        if (running_ && load_.hasStopped(clock_.nowUs())) endRun(Ending::Stopped);
        while (mayStart()) startDecoder();
        if (!running_) discardAll();
        feed();
        judgeTheLoad();
        if (hadWork && cpuStartNs > 0) {
            const int64_t cpuEndNs = threadCpuTimeNs();
            if (cpuEndNs > cpuStartNs) { adpf_.reportActualWorkDuration(cpuEndNs - cpuStartNs); }
        }
        events_.wake.sleepUnlessFor([this] { return hasWork(); }, sleepMs());
    }
    stopDecoder();
    adpf_.close();
    windows_.endReading(window_);
}

void PictureThread::applyConfig() noexcept {
    if (config_ == nullptr) return;
    PictureConfig cfg{};
    if (!config_->tryRead(lastConfigSeq_, cfg)) return;
    pacingMode_ = cfg.pacing;
    hdrOverride_ = cfg.hdrOverride;
    if (cfg.targetFps > 0U) {
        targetFps_ = cfg.targetFps;
        decoder_->setFrameRate(static_cast<int32_t>(cfg.targetFps));
        targetFrameNs_ =
            NS_PER_SECOND / static_cast<int64_t>(std::max<uint32_t>(cfg.targetFps, MIN_ADPF_FPS));
        adpf_.updateTargetWorkDuration(targetFrameNs_);
        if (running_ && window_ != nullptr) { decoder_->applyWindowFrameRate(window_); }
    }
    bool needsReconfigure = false;
    if (cfg.hasHdrStaticInfo) {
        needsReconfigure =
            decoder_->setHdrStaticInfo(cfg.hdrStaticInfo.data(), cfg.hdrStaticInfo.size()) ||
            needsReconfigure;
    } else if (hdrOverride_ == HdrOverrideMode::ForceSdr ||
               hdrOverride_ == HdrOverrideMode::ForceHdr10) {
        needsReconfigure = decoder_->setHdrStaticInfo(nullptr, 0U) || needsReconfigure;
    }
    if (hdrOverride_ == HdrOverrideMode::ForceSdr) {
        counters_.hdr10Active.store(false, std::memory_order_relaxed);
        needsReconfigure = decoder_->setHdr10(false) || needsReconfigure;
    } else if (hdrOverride_ == HdrOverrideMode::ForceHdr10) {
        counters_.hdr10Active.store(true, std::memory_order_relaxed);
        needsReconfigure = decoder_->setHdr10(true) || needsReconfigure;
    }
    if (needsReconfigure && running_) reconfigureForColorimetry();
}

void PictureThread::applyFormatNews() noexcept {
    const uint32_t seq = events_.formatSeq.load(std::memory_order_acquire);
    if (seq == lastFormatSeq_) return;
    lastFormatSeq_ = seq;
    const int32_t width = events_.formatWidth.load(std::memory_order_relaxed);
    const int32_t height = events_.formatHeight.load(std::memory_order_relaxed);
    if (width > 0 && height > 0) {
        counters_.outputWidth.store(width, std::memory_order_relaxed);
        counters_.outputHeight.store(height, std::memory_order_relaxed);
    }
    if (events_.formatColorKnown.load(std::memory_order_relaxed) &&
        hdrOverride_ == HdrOverrideMode::FollowStream) {
        counters_.hdr10Active.store(events_.formatHdr10.load(std::memory_order_relaxed),
                                    std::memory_order_relaxed);
    }
}

void PictureThread::takeWindow() noexcept {
    if (!windows_.hasNews()) return;
    ANativeWindow* next = nullptr;
    uint32_t ticket = 0;
    if (windows_.take(next, ticket)) {
        if (next == window_) {
            windows_.letGo(next);
        } else {
            const bool moved = running_ && next != nullptr && decoder_->moveTo(next);
            const bool isLost = running_ && !moved;
            if (isLost) stopDecoder();
            windows_.letGo(window_);
            window_ = next;
            startAtUs_ = 0;
            pauseUs_ = 0;
            sayWhetherAKeyframeHelps();
            if (isLost) raiseLife();
        }
    }
    windows_.served(ticket);
}

void PictureThread::showNewest() noexcept {
    DecoderOutput output;
    if (!events_.outputs.tryPop(output)) return;
    bool isFine = true;
    bool isLast = false;
    bool isNews = false;
    // In Balanced / Smooth pacing modes, allow a single extra frame to present cleanly when only
    // 2 outputs are queued together AND the previous presentation was not too recent (< 55% of a
    // frame period), preventing BufferQueue latch back-pressure stalls on compressed Wi-Fi bursts.
    const size_t pacedKeepTail =
        pacingMode_ == PacingMode::Smooth ? 2U : (pacingMode_ == PacingMode::Balanced ? 1U : 0U);
    const uint64_t framePeriodUs = 1'000'000ULL / std::max<uint32_t>(targetFps_, 60U);
    const uint64_t minPacedGapUs = (framePeriodUs * 55ULL) / 100ULL;
    while (!isLast) {
        DecoderOutput next;
        isLast = !events_.outputs.tryPop(next);
        const uint64_t beforeReleaseUs = output.isPicture ? clock_.nowUs() : 0U;
        const bool burstCompressed = lastShowUs_ != 0U && beforeReleaseUs >= lastShowUs_ &&
                                     beforeReleaseUs - lastShowUs_ < minPacedGapUs;
        const bool allowPacedIntermediate =
            pacedKeepTail > 0U && events_.outputs.depth() < pacedKeepTail && !burstCompressed;
        const bool show = output.isPicture && (isLast || allowPacedIntermediate);
        isFine = decoder_->release(output.index, show) && isFine;
        if (output.isPicture) {
            const uint64_t now = clock_.nowUs();
            if (show) lastShowUs_ = now;
            const FrameStamp& stamp = fedStamps_[output.frame % FED_STAMPS];
            const uint32_t decodeUs = stamp.frame == output.frame && beforeReleaseUs >= stamp.fedUs
                                          ? static_cast<uint32_t>(std::min<uint64_t>(
                                                beforeReleaseUs - stamp.fedUs, UINT32_MAX))
                                          : 0U;
            const uint32_t renderUs =
                show && now >= beforeReleaseUs
                    ? static_cast<uint32_t>(std::min<uint64_t>(now - beforeReleaseUs, UINT32_MAX))
                    : 0U;
            load_.left(output.frame);
            // Judged once for those that left together, and before the last of them is passed on.
            if (isLast) {
                const size_t ready = link_.ready.depth();
                const bool mayHaveTrippedReady = ready >= lastBehindAtReady_;
                lastJudgedReady_ = ready;
                load_.judge(ready, now);
                isNews = sayWhetherFramesWait(now) || load_.isBehind() || mayHaveTrippedReady;
            }
            link_.decoded.tryPush(DecodedFrame{output.frame, show, now, decodeUs, renderUs});
        }
        output = next;
    }
    if (isNews) laneHasNews_(context_);
    if (!isFine) endRun(Ending::Failed);
}

void PictureThread::feed() noexcept {
    ReadyFrame frame;
    while (running_ && !events_.inputs.empty() && link_.ready.tryPop(frame)) {
        if (frame.life != life_) {
            giveBack(frame);
            continue;
        }
        const bool targetHdr10 =
            hdrOverride_ == HdrOverrideMode::ForceSdr
                ? false
                : (hdrOverride_ == HdrOverrideMode::ForceHdr10 ? true : frame.hdr10);
        if (decoder_->setHdr10(targetHdr10)) {
            giveBack(frame);
            reconfigureForColorimetry();
            return;
        }
        int32_t input = 0;
        events_.inputs.tryPop(input);
        const uint64_t fedUs = clock_.nowUs();
        const bool isFine = decoder_->decode(input, frame);
        giveBack(frame);
        isOwed_ = true;
        fedStamps_[frame.frame % FED_STAMPS] = FrameStamp{frame.frame, fedUs};
        load_.given(frame.frame, fedUs);
        if (!isFine) endRun(Ending::Failed);
    }
}

// Reconfigures the decoder cleanly for an SDR<->HDR10 transition without penalizing the ladder.
void PictureThread::reconfigureForColorimetry() noexcept {
    stopDecoder();
    startAtUs_ = 0;
    pauseUs_ = 0;
    sayWhetherAKeyframeHelps();
    raiseLife();
}

void PictureThread::giveBack(const ReadyFrame& frame) noexcept {
    link_.givenBack.tryPush(frame.slot);
}

// With no decoder running, for want of a window or after a failure, nothing can use them: the
// frames go back, and the lane learns that the decoder does not have them.
void PictureThread::discardAll() noexcept {
    ReadyFrame frame;
    while (link_.ready.tryPop(frame)) {
        if (frame.life == life_) isOwed_ = true;
        giveBack(frame);
    }
    if (isOwed_) raiseLife();
}

void PictureThread::raiseLife() noexcept {
    isOwed_ = false;
    ++life_;
    link_.life.store(life_, std::memory_order_release);
    laneHasNews_(context_);
}

void PictureThread::sayWhetherAKeyframeHelps() noexcept {
    const bool helps =
        window_ != nullptr && !isSpent() && (running_ || startAtUs_ <= clock_.nowUs());
    if (helps == link_.takesKeyframe.load(std::memory_order_relaxed)) return;
    link_.takesKeyframe.store(helps, std::memory_order_release);
    if (helps) laneHasNews_(context_);
}

// True when BEHIND says something else than before. Always publishes decode10us beforehand so the
// report that turns BEHIND off carries it too, and orders behindAtReady around behind so the
// receive thread never observes a transient false between the two flags.
bool PictureThread::sayWhetherFramesWait(const uint64_t nowUs) noexcept {
    const uint16_t decode = load_.decode10us(nowUs);
    if (decode != link_.decode10us.load(std::memory_order_relaxed)) {
        link_.decode10us.store(decode, std::memory_order_release);
    }
    const bool behind = load_.isBehind();
    const bool changed = behind != link_.behind.load(std::memory_order_relaxed);
    const size_t behindAt = load_.behindAtReady();
    if (behind) {
        if (changed) link_.behind.store(true, std::memory_order_release);
        if (behindAt != lastBehindAtReady_) {
            lastBehindAtReady_ = behindAt;
            link_.behindAtReady.store(behindAt, std::memory_order_release);
        }
    } else {
        if (behindAt != lastBehindAtReady_) {
            lastBehindAtReady_ = behindAt;
            link_.behindAtReady.store(behindAt, std::memory_order_release);
        }
        if (changed) link_.behind.store(false, std::memory_order_release);
    }
    return changed;
}

void PictureThread::judgeTheLoad() noexcept {
    if (!running_) return;
    const uint64_t now = clock_.nowUs();
    lastJudgedReady_ = link_.ready.depth();
    load_.judge(lastJudgedReady_, now);
    if (sayWhetherFramesWait(now)) laneHasNews_(context_);
}

bool PictureThread::mayStart() const noexcept {
    return window_ != nullptr && !running_ && !isSpent() && clock_.nowUs() >= startAtUs_;
}

void PictureThread::startDecoder() noexcept {
    running_ = decoder_->start(ladder_.step, window_, events_);
    counters_.decoderRunning.store(running_, std::memory_order_relaxed);
    if (running_) {
        startedUs_ = clock_.nowUs();
    } else {
        stopDecoder();
        stepDown();
        pause();
    }
    sayWhetherAKeyframeHelps();
}

void PictureThread::stopDecoder() noexcept {
    decoder_->stop();
    running_ = false;
    lastShowUs_ = 0;
    counters_.decoderRunning.store(false, std::memory_order_relaxed);
    lastJudgedReady_ = 0;
    load_.startOver();
    if (sayWhetherFramesWait(clock_.nowUs())) laneHasNews_(context_);
    // Nothing writes to these once the decoder has stopped, and nothing of this run is left for the
    // next.
    int32_t input = 0;
    while (events_.inputs.tryPop(input)) {}
    DecoderOutput output;
    while (events_.outputs.tryPop(output)) {}
    events_.hasFailed.store(false, std::memory_order_seq_cst);
}

void PictureThread::endRun(const Ending ending) noexcept {
    const bool showed = load_.returnsPictures();
    const bool wasShort = clock_.nowUs() - startedUs_ < SHORT_RUN_US;
    stopDecoder();
    ladder_.shortRuns = wasShort ? ladder_.shortRuns + 1 : 0;
    if (ending == Ending::Stopped || !showed || ladder_.shortRuns == MOST_SHORT_RUNS) stepDown();
    if (showed && !wasShort) pauseUs_ = 0;
    pause();
    sayWhetherAKeyframeHelps();
    raiseLife();
}

void PictureThread::stepDown() noexcept {
    ++ladder_.step;
    ladder_.shortRuns = 0;
    counters_.decoderSpent.store(isSpent(), std::memory_order_release);
}

// None the first time, then longer each time.
void PictureThread::pause() noexcept {
    startAtUs_ = clock_.nowUs() + pauseUs_;
    pauseUs_ = pauseUs_ == 0 ? FIRST_PAUSE_US : std::min(pauseUs_ * 2, LONGEST_PAUSE_US);
}

} // namespace dish_screen
