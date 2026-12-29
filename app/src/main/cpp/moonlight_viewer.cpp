// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "moonlight_viewer.h"

#ifdef __linux__

#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <cstring>
#include <mutex>
#include <utility>

#include "viewer_thread.h"

namespace dish_moonlight {

namespace {

int openNonBlockingUdp(const int recvBufBytes, uint16_t& boundPortOut) noexcept {
    boundPortOut = 0;
    const int fd = socket(AF_INET, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, IPPROTO_UDP);
    if (fd < 0) return -1;
    setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &recvBufBytes, sizeof(recvBufBytes));
#ifdef SO_BUSY_POLL
    const int busyPollUs = 50;
    setsockopt(fd, SOL_SOCKET, SO_BUSY_POLL, &busyPollUs, sizeof(busyPollUs));
#endif
    sockaddr_in any{};
    any.sin_family = AF_INET;
    any.sin_addr.s_addr = htonl(INADDR_ANY);
    any.sin_port = 0;
    if (bind(fd, reinterpret_cast<const sockaddr*>(&any), sizeof(any)) == 0) {
        sockaddr_in bound{};
        socklen_t len = sizeof(bound);
        if (getsockname(fd, reinterpret_cast<sockaddr*>(&bound), &len) == 0) {
            boundPortOut = ntohs(bound.sin_port);
        }
    }
    return fd;
}

void mergeLoss(LossFeedback& dst, const LossFeedback& src) noexcept {
    if (!src.hasLoss) return;
    if (!dst.hasLoss) {
        dst = src;
        return;
    }
    dst.needsIdr = dst.needsIdr || src.needsIdr;
    dst.startFrame = std::min(dst.startFrame, src.startFrame);
    dst.endFrame = std::max(dst.endFrame, src.endFrame);
    dst.lastCompleteFrame = std::max(dst.lastCompleteFrame, src.lastCompleteFrame);
    dst.framesLost = std::max(dst.framesLost, src.framesLost);
    dst.framesRepaired = std::max(dst.framesRepaired, src.framesRepaired);
}

} // namespace

MoonlightMediaViewer::Stream::Stream(const MoonlightViewerConfig& cfg)
    : config(cfg), slotCap(cfg.maxFrameBytes) {
    const bool initialHdr = cfg.hdr10 && cfg.allowHdr10;
    liveHdr10.store(initialHdr, std::memory_order_relaxed);
    counters.hdr10Active.store(initialHdr, std::memory_order_relaxed);
    counters.outputWidth.store(cfg.width, std::memory_order_relaxed);
    counters.outputHeight.store(cfg.height, std::memory_order_relaxed);
    videoSock = openNonBlockingUdp(2 * 1024 * 1024, localVideoPort);
    audioSock = openNonBlockingUdp(512 * 1024, localAudioPort);
    wakeFd = dish_screen::openWake();
    if (videoSock < 0 || audioSock < 0 || wakeFd < 0) return;

    videoRx =
        std::make_unique<MoonlightVideoReassembler>(config.codecCode, config.maxFrameBytes, false);
    audioRx.configureCrypto(config.encryptAudio, config.aesKey.data(), config.riKeyId);
    audioRx.reset();
    for (size_t i = 0; i < FRAME_SLOTS; ++i) {
        slotBuffers[i].reset(new uint8_t[slotCap]);
        slotBusy[i] = false;
    }
}

MoonlightMediaViewer::Stream::~Stream() {
    halt();
    if (videoSock >= 0) ::close(videoSock);
    if (audioSock >= 0) ::close(audioSock);
    if (wakeFd >= 0) ::close(wakeFd);
}

void MoonlightMediaViewer::Stream::halt() noexcept {
    stop.store(true, std::memory_order_release);
    if (wakeFd >= 0) dish_screen::writeWake(wakeFd);
    if (rxThread.joinable()) rxThread.join();
    // Stop worker threads without resetting the unique_ptrs: concurrent shared_ptr<Stream> holders
    // (e.g. setSound) can safely reach the stopped wrappers until ~Stream destroys them.
    if (picture) picture->stop();
    if (sound) sound->stop();
}

void MoonlightMediaViewer::Stream::sendPings(const uint32_t seq) noexcept {
    uint8_t ping[PING_PAYLOAD_BYTES + 4];
    static constexpr uint8_t kFallbackPing[4] = {'P', 'I', 'N', 'G'};
    if (videoSock >= 0 && config.videoHost.sin_port != 0) {
        if (config.hasVideoPing) {
            buildNatPing(config.videoPing.data(), seq, ping);
            sendto(videoSock, ping, sizeof(ping), MSG_DONTWAIT,
                   reinterpret_cast<const sockaddr*>(&config.videoHost), sizeof(config.videoHost));
        } else {
            sendto(videoSock, kFallbackPing, sizeof(kFallbackPing), MSG_DONTWAIT,
                   reinterpret_cast<const sockaddr*>(&config.videoHost), sizeof(config.videoHost));
        }
    }
    if (audioSock >= 0 && config.audioHost.sin_port != 0) {
        if (config.hasAudioPing) {
            buildNatPing(config.audioPing.data(), seq, ping);
            sendto(audioSock, ping, sizeof(ping), MSG_DONTWAIT,
                   reinterpret_cast<const sockaddr*>(&config.audioHost), sizeof(config.audioHost));
        } else {
            sendto(audioSock, kFallbackPing, sizeof(kFallbackPing), MSG_DONTWAIT,
                   reinterpret_cast<const sockaddr*>(&config.audioHost), sizeof(config.audioHost));
        }
    }
}

void MoonlightMediaViewer::Stream::reclaimReturnedSlots() noexcept {
    uint8_t returned = 0;
    while (frames.givenBack.tryPop(returned)) {
        if (returned < FRAME_SLOTS) slotBusy[returned] = false;
    }
    dish_screen::DecodedFrame dec;
    while (frames.decoded.tryPop(dec)) {
        if (dec.shown) {
            counters.framesShown.fetch_add(1, std::memory_order_relaxed);
            shownWindow++;
        }
        if (dec.decodeUs > 0U) counters.decodeUs.store(dec.decodeUs, std::memory_order_relaxed);
        if (dec.renderUs > 0U) counters.renderUs.store(dec.renderUs, std::memory_order_relaxed);
    }
}

void MoonlightMediaViewer::Stream::publishLossFeedback() noexcept {
    if (!videoRx) return;
    counters.framesLost.store(videoRx->framesLost(), std::memory_order_relaxed);
    counters.framesRepaired.store(videoRx->framesRepaired(), std::memory_order_relaxed);
    const LossFeedback fb = videoRx->pollLossFeedback();
    if (fb.hasLoss && !lossRing.tryPush(fb)) { overflowIdr.store(true, std::memory_order_release); }
}

void MoonlightMediaViewer::Stream::handleVideoDatagram(const uint8_t* const data, const size_t len,
                                                       const uint64_t nowUs) noexcept {
    counters.heardUs.store(nowUs, std::memory_order_relaxed);
    rxBytesWindow += len;
    if (!videoRx) return;

    reclaimReturnedSlots();
    size_t chosen = FRAME_SLOTS;
    for (size_t attempt = 0; attempt < FRAME_SLOTS; ++attempt) {
        const size_t idx = (nextSlot + attempt) % FRAME_SLOTS;
        if (!slotBusy[idx]) {
            chosen = idx;
            break;
        }
    }

    VideoFrameOutput frameOut{};
    uint8_t* const targetBuf = chosen < FRAME_SLOTS ? slotBuffers[chosen].get() : nullptr;
    const size_t targetCap = chosen < FRAME_SLOTS ? slotCap : 0U;
    const bool completed = videoRx->pushPacketInto(data, len, targetBuf, targetCap, frameOut);

    // ALWAYS drain loss feedback and update lost/repaired counters even when pushPacketInto
    // returned false so burst-loss IDR/RFI requests are never starved.
    publishLossFeedback();
    if (!completed || chosen == FRAME_SLOTS) return;

    nextSlot = (chosen + 1U) % FRAME_SLOTS;
    slotBusy[chosen] = true;

    dish_screen::ReadyFrame rf;
    rf.bytes = targetBuf;
    rf.len = static_cast<uint32_t>(frameOut.len);
    rf.frame = frameOut.frameIndex;
    rf.life = frames.life.load(std::memory_order_acquire);
    rf.slot = static_cast<uint8_t>(chosen);
    rf.keyframe = frameOut.keyframe;
    rf.hdr10 = liveHdr10.load(std::memory_order_relaxed);
    if (frames.ready.tryPush(rf)) {
        if (picture) picture->wake();
    } else {
        slotBusy[chosen] = false;
    }
}

uint32_t MoonlightMediaViewer::Stream::unwrapAudioSeq(const uint16_t rtpSeq) noexcept {
    if (!hasAudioSeq) {
        hasAudioSeq = true;
        lastAudioRtpSeq = rtpSeq;
        unwrappedAudioSeq = 1U;
        return unwrappedAudioSeq;
    }
    const auto delta = static_cast<int16_t>(static_cast<uint16_t>(rtpSeq - lastAudioRtpSeq));
    if (delta > 0) {
        unwrappedAudioSeq += static_cast<uint32_t>(delta);
        if (unwrappedAudioSeq == 0U) unwrappedAudioSeq = 1U;
        lastAudioRtpSeq = rtpSeq;
    }
    return unwrappedAudioSeq;
}

void MoonlightMediaViewer::Stream::handleAudioDatagram(const uint8_t* const data, const size_t len,
                                                       const uint64_t nowUs) noexcept {
    counters.heardUs.store(nowUs, std::memory_order_relaxed);
    rxBytesWindow += len;
    audioRx.pushPacket(data, len, [this](const AudioPacketOutput& pkt) {
        if (pkt.opusLen == 0U || pkt.opusLen > dish_screen::MAX_SOUND_PACKET_BYTES) return;
        dish_screen::SoundPacket sp;
        sp.seq = unwrapAudioSeq(pkt.seq);
        sp.primaryBytes = static_cast<uint16_t>(pkt.opusLen);
        sp.previousBytes = 0;
        sp.pcm16 = false;
        std::memcpy(sp.bytes.data(), pkt.opusBytes, pkt.opusLen);
        if (packets.packets.tryPush(sp) && sound) sound->wake();
    });
}

void MoonlightMediaViewer::Stream::runReceiveLoop() noexcept {
    dish_screen::enterViewerThread("moonlight-receive", ThreadRole::MediaReceive);
    uint32_t pingSeq = 0;
    uint64_t lastPingUs = 0;
    rxWindowStartUs = clock.nowUs();

    sendPings(++pingSeq);
    lastPingUs = rxWindowStartUs;

    while (!stop.load(std::memory_order_acquire)) {
        pollfd pfds[3] = {
            {videoSock, POLLIN, 0},
            {audioSock, POLLIN, 0},
            {wakeFd, POLLIN, 0},
        };
        const int ready = poll(pfds, 3, 10);
        const uint64_t nowUs = clock.nowUs();

        if (ready > 0) {
            if ((static_cast<unsigned int>(pfds[2].revents) & static_cast<unsigned int>(POLLIN)) !=
                0U) {
                uint64_t drain = 0;
                while (::read(wakeFd, &drain, sizeof(drain)) > 0) {}
            }
            if ((static_cast<unsigned int>(pfds[0].revents) & static_cast<unsigned int>(POLLIN)) !=
                0U) {
                for (;;) {
                    const size_t n = videoBatch.read(videoSock);
                    if (n == 0U) break;
                    for (size_t i = 0; i < n; ++i) {
                        handleVideoDatagram(videoBatch.bytes(i), videoBatch.length(i), nowUs);
                    }
                    if (n < dish_screen::DatagramBatch::MESSAGES ||
                        stop.load(std::memory_order_relaxed)) {
                        break;
                    }
                }
            }
            if ((static_cast<unsigned int>(pfds[1].revents) & static_cast<unsigned int>(POLLIN)) !=
                0U) {
                for (;;) {
                    const size_t n = audioBatch.read(audioSock);
                    if (n == 0U) break;
                    for (size_t i = 0; i < n; ++i) {
                        handleAudioDatagram(audioBatch.bytes(i), audioBatch.length(i), nowUs);
                    }
                    if (n < dish_screen::DatagramBatch::MESSAGES ||
                        stop.load(std::memory_order_relaxed)) {
                        break;
                    }
                }
            }
        }

        reclaimReturnedSlots();
        if (nowUs >= lastPingUs + 500'000ULL) {
            sendPings(++pingSeq);
            lastPingUs = nowUs;
        }
        if (nowUs >= rxWindowStartUs + 1'000'000ULL) {
            const uint64_t elapsedUs = nowUs - rxWindowStartUs;
            const uint64_t bps = (rxBytesWindow * 8ULL * 1'000'000ULL) / elapsedUs;
            counters.bitsPerSecond.store(bps, std::memory_order_relaxed);
            counters.shownPerSecond.store(shownWindow, std::memory_order_relaxed);
            rxBytesWindow = 0;
            shownWindow = 0;
            rxWindowStartUs = nowUs;
        }
    }
}

MoonlightMediaViewer::MoonlightMediaViewer(dish_screen::WindowMailbox::LetGo letGo) noexcept
    : windows_(letGo) {}

MoonlightMediaViewer::~MoonlightMediaViewer() { close(); }

std::shared_ptr<MoonlightMediaViewer::Stream> MoonlightMediaViewer::current() const {
    const std::lock_guard<TrackedMutex> lock(guard_);
    return stream_;
}

void MoonlightMediaViewer::replaceWith(std::shared_ptr<Stream> next) {
    {
        const std::lock_guard<TrackedMutex> lock(guard_);
        if (next && next->sound) next->sound->setOn(soundOn_.load(std::memory_order_acquire));
        std::swap(stream_, next);
    }
    if (next) next->halt();
}

bool MoonlightMediaViewer::start(const MoonlightViewerConfig& config,
                                 std::unique_ptr<dish_screen::PictureDecoder> decoder,
                                 std::unique_ptr<dish_screen::SoundOutput> output) {
    const std::lock_guard<TrackedMutex> turn(turn_);
    replaceWith(nullptr);

    auto next = std::make_shared<Stream>(config);
    if (next->videoSock < 0 || next->audioSock < 0 || next->wakeFd < 0) return false;

    dish_screen::PictureConfig picCfg = config_.current();
    picCfg.hdrOverride = dish_screen::HdrOverrideMode::FollowStream;
    picCfg.hasHdrStaticInfo = false;
    picCfg.targetFps = 0U;
    picCfg.hdrStaticInfo.fill(0);
    config_.publish(picCfg);

    if (decoder) {
        next->picture = std::make_unique<dish_screen::PictureThread>(
            next->frames, next->counters, next->clock, windows_, std::move(decoder), ladder_,
            config.fps, &config_);
        next->picture->start(nullptr, [](void*) {});
        next->picture->wake();
    }
    if (output) {
        next->sound = std::make_unique<dish_screen::SoundThread>(next->packets, std::move(output),
                                                                 config.audioChannels);
        if (!next->sound->start(soundOn_.load(std::memory_order_acquire))) next->sound.reset();
    }
    Stream* const raw = next.get();
    next->rxThread = std::thread([raw] { raw->runReceiveLoop(); });
    replaceWith(std::move(next));
    return true;
}

void MoonlightMediaViewer::setWindow(ANativeWindow* const window) {
    const std::lock_guard<TrackedMutex> turn(turn_);
    const uint32_t ticket = windows_.post(window);
    const auto s = current();
    if (s && s->picture) s->picture->wake();
    if (window == nullptr) windows_.waitServed(ticket, 1000);
}

void MoonlightMediaViewer::setSound(const bool on) {
    const std::lock_guard<TrackedMutex> lock(guard_);
    soundOn_.store(on, std::memory_order_release);
    if (stream_ && stream_->sound) stream_->sound->setOn(on);
}

void MoonlightMediaViewer::setPicturePacing(const dish_screen::PacingMode pacing) {
    const std::lock_guard<TrackedMutex> turn(turn_);
    dish_screen::PictureConfig next = config_.current();
    next.pacing = pacing;
    config_.publish(next);
    const auto s = current();
    if (s && s->picture) s->picture->wake();
}

void MoonlightMediaViewer::setHdrMode(const bool enabled, const uint8_t* const staticInfo25,
                                      const size_t len) {
    const std::lock_guard<TrackedMutex> turn(turn_);
    const auto s = current();
    const bool allowHdr = !s || s->config.allowHdr10;
    const bool activeHdr = enabled && allowHdr;
    if (s) {
        s->liveHdr10.store(activeHdr, std::memory_order_relaxed);
        s->counters.hdr10Active.store(activeHdr, std::memory_order_relaxed);
    }
    dish_screen::PictureConfig next = config_.current();
    next.hdrOverride = activeHdr ? dish_screen::HdrOverrideMode::ForceHdr10
                                 : dish_screen::HdrOverrideMode::ForceSdr;
    if (activeHdr) {
        dish_screen::copyHdrStaticInfo(staticInfo25, len, next.hasHdrStaticInfo,
                                       next.hdrStaticInfo);
    } else {
        next.hasHdrStaticInfo = false;
        next.hdrStaticInfo.fill(0);
    }
    config_.publish(next);
    if (s && s->picture) s->picture->wake();
}

MoonlightReading MoonlightMediaViewer::read() {
    MoonlightReading r;
    const auto s = current();
    if (!s) return r;
    const uint64_t heard = s->counters.heardUs.load(std::memory_order_relaxed);
    const uint64_t now = s->clock.nowUs();
    if (s->counters.ended.load(std::memory_order_relaxed)) {
        r.phase = 4;
    } else if (heard == dish_screen::UNKNOWN_US) {
        r.phase = 0;
    } else if (now > heard + 5'000'000ULL) {
        r.phase = 3;
    } else if (now > heard + 1'000'000ULL) {
        r.phase = 2;
    } else {
        r.phase = 1;
    }
    r.decoderRunning = s->counters.decoderRunning.load(std::memory_order_relaxed);
    r.decoderSpent = s->counters.decoderSpent.load(std::memory_order_relaxed);
    r.behind = s->counters.behind.load(std::memory_order_relaxed);
    r.framesShown = s->counters.framesShown.load(std::memory_order_relaxed);
    r.framesLost = s->counters.framesLost.load(std::memory_order_relaxed);
    r.framesRepaired = s->counters.framesRepaired.load(std::memory_order_relaxed);
    r.bitsPerSecond = s->counters.bitsPerSecond.load(std::memory_order_relaxed);
    r.shownPerSecond = s->counters.shownPerSecond.load(std::memory_order_relaxed);
    r.decodeUs = s->counters.decodeUs.load(std::memory_order_relaxed);
    r.renderUs = s->counters.renderUs.load(std::memory_order_relaxed);
    r.hdr10Active = s->counters.hdr10Active.load(std::memory_order_relaxed);
    r.outputWidth = s->counters.outputWidth.load(std::memory_order_relaxed);
    r.outputHeight = s->counters.outputHeight.load(std::memory_order_relaxed);
    return r;
}

LossFeedback MoonlightMediaViewer::pollLossFeedback() {
    LossFeedback merged{};
    const auto s = current();
    if (!s) return merged;
    LossFeedback item{};
    while (s->lossRing.tryPop(item)) { mergeLoss(merged, item); }
    if (s->overflowIdr.exchange(false, std::memory_order_acq_rel)) {
        merged.hasLoss = true;
        merged.needsIdr = true;
    }
    return merged;
}

uint16_t MoonlightMediaViewer::videoPort() const {
    const auto s = current();
    return s ? s->localVideoPort : 0U;
}

uint16_t MoonlightMediaViewer::audioPort() const {
    const auto s = current();
    return s ? s->localAudioPort : 0U;
}

void MoonlightMediaViewer::close() {
    const std::lock_guard<TrackedMutex> turn(turn_);
    replaceWith(nullptr);
    const uint32_t ticket = windows_.post(nullptr);
    windows_.waitServed(ticket, 1000);
}

} // namespace dish_moonlight

#endif // __linux__
