// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "screen_viewer.h"

#include <chrono>
#include <exception>
#include <mutex>
#include <thread>
#include <utility>

#include <unistd.h>

#include "log_port.h"
#include "media_socket.h"

namespace dish_screen {

using Lock = std::lock_guard<TrackedMutex>;

void ScreenViewer::Stream::halt() noexcept {
    // The one that hands work on stops first.
    if (receiver) receiver->stop();
    if (picture) picture->stop();
    if (sound) sound->stop();
}

ScreenViewer::ScreenViewer(const int sock, const uint16_t port,
                           const WindowMailbox::LetGo letGo) noexcept
    : sock_(sock), port_(port), windows_(letGo) {}

std::unique_ptr<ScreenViewer> ScreenViewer::bind(const WindowMailbox::LetGo letGo) {
    const int sock = openMediaSocket();
    if (sock < 0) return nullptr;
    const uint16_t port = mediaSocketPort(sock);
    if (port == 0) {
        ::close(sock);
        return nullptr;
    }
    return std::unique_ptr<ScreenViewer>(new ScreenViewer(sock, port, letGo));
}

ScreenViewer::~ScreenViewer() {
    close();
    ::close(sock_);
}

std::shared_ptr<ScreenViewer::Stream> ScreenViewer::current() {
    const Lock lock(guard_);
    return stream_;
}

// The stream before is ended here, by the one thread whose turn it is.
void ScreenViewer::replaceWith(std::shared_ptr<Stream> next) {
    {
        const Lock lock(guard_);
        if (next && next->sound) next->sound->setOn(isSoundOn_);
        std::swap(stream_, next);
    }
    if (next) next->halt();
}

bool ScreenViewer::open(const StreamOffer& offer, const sockaddr_in& host,
                        ViewerParts parts) noexcept {
    const Lock turn(turn_);
    StreamKeys keys;
    if (isClosed_ || !identity_.deriveOnce(offer, keys)) return false;
    // Its threads are gone before the next ones read the socket or the window.
    replaceWith(nullptr);
    cursor_.reset();
    PictureConfig picCfg = config_.current();
    picCfg.targetFps = 0U;
    config_.publish(picCfg);
    try {
        std::shared_ptr<Stream> stream = make(offer, keys, host, std::move(parts));
        if (!stream) return false;
        PictureThread* const picture = stream->picture.get();
        replaceWith(std::move(stream));
        // A window that came before this found no stream to wake.
        if (picture != nullptr) picture->wake();
        return true;
    } catch (const std::exception& e) {
        dish_log::error("viewer: a stream could not be opened: %s", e.what());
        return false;
    }
}

// Null when the stream's cipher cannot run here or the system has no descriptor left. Throws when
// it has no memory or no thread left; what was made by then is ended.
std::shared_ptr<ScreenViewer::Stream> ScreenViewer::make(const StreamOffer& offer,
                                                         const StreamKeys& keys,
                                                         const sockaddr_in& host,
                                                         ViewerParts parts) {
    auto stream = std::make_shared<Stream>();
    Stream* const s = stream.get();
    MediaReceiver::Wakes wakes;
    wakes.context = s;
    wakes.frameReady = [](void* self) {
        const auto* to = static_cast<Stream*>(self);
        if (to->picture) to->picture->wake();
    };
    wakes.soundReady = [](void* self) {
        const auto* to = static_cast<Stream*>(self);
        if (to->sound) to->sound->wake();
    };
    s->receiver = std::make_unique<MediaReceiver>(sock_, host, offer, keys, s->clock, s->frames,
                                                  s->packets, s->counters, wakes, &cursor_);
    if (parts.decoder) {
        DecoderLadder& ladder = ladders_[parts.decoder->name()];
        s->picture =
            std::make_unique<PictureThread>(s->frames, s->counters, s->clock, windows_,
                                            std::move(parts.decoder), ladder, offer.fps, &config_);
        s->picture->start(s->receiver.get(),
                          [](void* receiver) { static_cast<MediaReceiver*>(receiver)->wake(); });
    }
    if (parts.output) {
        s->sound =
            std::make_unique<SoundThread>(s->packets, std::move(parts.output), offer.audioChannels);
        if (!s->sound->start(false)) s->sound.reset();
    }
    if (!s->receiver->start()) return nullptr;
    return stream;
}

void ScreenViewer::close() {
    const Lock turn(turn_);
    isClosed_ = true;
    replaceWith(nullptr);
}

void ScreenViewer::setSound(const bool isOn) {
    const Lock lock(guard_);
    isSoundOn_ = isOn;
    if (stream_ && stream_->sound) stream_->sound->setOn(isOn);
}

void ScreenViewer::setAudioChannels(const uint32_t channels) {
    const std::shared_ptr<Stream> stream = current();
    if (stream && stream->sound) stream->sound->setChannels(channels);
}

void ScreenViewer::setPicturePacing(const PacingMode pacing) {
    const Lock turn(turn_);
    PictureConfig next = config_.current();
    next.pacing = pacing;
    config_.publish(next);
    const std::shared_ptr<Stream> stream = current();
    if (stream && stream->picture) stream->picture->wake();
}

void ScreenViewer::setPictureFrameRate(const uint32_t fps) {
    if (fps == 0U) return;
    const Lock turn(turn_);
    PictureConfig next = config_.current();
    next.targetFps = static_cast<uint16_t>(std::min<uint32_t>(fps, 480U));
    config_.publish(next);
    const std::shared_ptr<Stream> stream = current();
    if (stream && stream->picture) stream->picture->wake();
}

void ScreenViewer::dropPicture() {
    const Lock turn(turn_);
    const std::shared_ptr<Stream> stream = current();
    if (!stream || !stream->picture) return;
    if (stream->receiver) stream->receiver->dropPicture();
    stream->picture->stop();
}

bool ScreenViewer::holdsFrameBuffers() {
    const std::shared_ptr<Stream> stream = current();
    return stream && stream->receiver && stream->receiver->holdsFrameBuffers();
}

void ScreenViewer::setWindow(ANativeWindow* window) {
    const uint32_t ticket = windows_.post(window);
    const std::shared_ptr<Stream> stream = current();
    if (stream && stream->picture) stream->picture->wake();
    if (window != nullptr) return;
    windows_.waitServed(ticket, static_cast<uint32_t>(WINDOW_WAIT_MS));
}

ViewerPhase ScreenViewer::phaseOf(const Stream& stream) noexcept {
    if (stream.counters.ended.load(std::memory_order_acquire)) return ViewerPhase::Ended;
    const uint64_t heard = stream.counters.heardUs.load(std::memory_order_relaxed);
    const uint64_t now = stream.clock.nowUs();
    const bool isOpen = heard != UNKNOWN_US;
    const uint64_t since = isOpen ? heard : 0;
    const uint64_t quiet = now > since ? now - since : 0;
    if (quiet >= SILENT_AFTER_US) return ViewerPhase::Silent;
    if (!isOpen) return ViewerPhase::Opening;
    return quiet >= STALLED_AFTER_US ? ViewerPhase::Stalled : ViewerPhase::Streaming;
}

ViewerReading ScreenViewer::read() {
    const std::shared_ptr<Stream> stream = current();
    ViewerReading reading;
    if (!stream) return reading;
    constexpr auto RELAXED = std::memory_order_relaxed;
    const ViewerCounters& c = stream->counters;
    reading.phase = phaseOf(*stream);
    reading.endReason = c.endReason.load(RELAXED);
    reading.cannotCapture = c.cannotCapture.load(RELAXED);
    reading.decoderRunning = c.decoderRunning.load(RELAXED);
    reading.decoderSpent = c.decoderSpent.load(std::memory_order_acquire);
    reading.behind = c.behind.load(RELAXED);
    reading.framesShown = c.framesShown.load(RELAXED);
    reading.framesLost = c.framesLost.load(RELAXED);
    reading.framesRepaired = c.framesRepaired.load(RELAXED);
    reading.roundTripUs = c.roundTripUs.load(RELAXED);
    reading.latencyUs = c.latencyUs.load(RELAXED);
    reading.bitsPerSecond = c.bitsPerSecond.load(RELAXED);
    reading.shownPerSecond = c.shownPerSecond.load(RELAXED);
    reading.captureUs = c.captureUs.load(RELAXED);
    reading.encodeUs = c.encodeUs.load(RELAXED);
    reading.hostQueueUs = c.hostQueueUs.load(RELAXED);
    const uint32_t counterDecodeUs = c.decodeUs.load(RELAXED);
    const uint16_t decode10us = stream->frames.decode10us.load(RELAXED);
    reading.decodeUs =
        counterDecodeUs != 0U ? counterDecodeUs : static_cast<uint32_t>(decode10us) * 10U;
    reading.renderUs = c.renderUs.load(RELAXED);
    reading.clientPipelineUs = c.clientPipelineUs.load(RELAXED);
    reading.jitterUs = c.jitterUs.load(RELAXED);
    reading.lossPerMillion = c.lossPerMillion.load(RELAXED);
    reading.hdr10Active = c.hdr10Active.load(RELAXED);
    reading.outputWidth = c.outputWidth.load(RELAXED);
    reading.outputHeight = c.outputHeight.load(RELAXED);
    if (stream->sound) {
        const SoundReading sr = stream->sound->read();
        reading.soundPlaying = sr.playing;
        reading.soundChannels = sr.channels;
        reading.soundWaitingFrames = sr.waitingFrames;
        reading.soundWantedFrames = sr.wantedFrames;
        reading.soundBurstFrames = sr.burstFrames;
        reading.soundTimesDry = sr.timesDry;
    }
    return reading;
}

CursorSnapshot ScreenViewer::readCursor(uint8_t* rgbaOut, const size_t rgbaCap,
                                        const uint64_t skipIfSeq,
                                        const int32_t skipRgbaIfShapeGen) const noexcept {
    return cursor_.read(rgbaOut, rgbaCap, skipIfSeq, skipRgbaIfShapeGen);
}

} // namespace dish_screen
