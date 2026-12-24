// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "screen_viewer.h"

#include <chrono>
#include <mutex>
#include <thread>
#include <utility>

#include <unistd.h>

#include "media_socket.h"

namespace dish_screen {

using Lock = std::lock_guard<TrackedMutex>;

void ScreenViewer::Stream::halt() {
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

bool ScreenViewer::open(const LaneOffer& offer, const sockaddr_in& host, ViewerParts parts) {
    const Lock turn(turn_);
    // Its threads are gone before the next ones read the socket or the window.
    replaceWith(nullptr);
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
    s->receiver = std::make_unique<MediaReceiver>(sock_, host, offer, s->clock, s->frames,
                                                  s->packets, s->counters, wakes);
    if (parts.decoder) {
        s->picture = std::make_unique<PictureThread>(s->frames, s->counters, s->clock, windows_,
                                                     std::move(parts.decoder));
        s->picture->start(s->receiver.get(),
                          [](void* receiver) { static_cast<MediaReceiver*>(receiver)->wake(); });
    }
    if (parts.output) {
        s->sound = std::make_unique<SoundThread>(s->packets, std::move(parts.output));
        if (!s->sound->start(false)) s->sound.reset();
    }
    if (!s->receiver->start()) {
        s->halt();
        return false;
    }
    replaceWith(std::move(stream));
    return true;
}

void ScreenViewer::close() {
    const Lock turn(turn_);
    replaceWith(nullptr);
}

void ScreenViewer::setSound(const bool isOn) {
    const Lock lock(guard_);
    isSoundOn_ = isOn;
    if (stream_ && stream_->sound) stream_->sound->setOn(isOn);
}

void ScreenViewer::setWindow(ANativeWindow* window) {
    const uint32_t ticket = windows_.post(window);
    const std::shared_ptr<Stream> stream = current();
    if (!stream || !stream->picture) return;
    stream->picture->wake();
    if (window != nullptr) return;
    for (int waited = 0; waited < WINDOW_WAIT_MS && !windows_.isServed(ticket); ++waited) {
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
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
    reading.framesShown = c.framesShown.load(RELAXED);
    reading.framesLost = c.framesLost.load(RELAXED);
    reading.framesRepaired = c.framesRepaired.load(RELAXED);
    reading.roundTripUs = c.roundTripUs.load(RELAXED);
    reading.latencyUs = c.latencyUs.load(RELAXED);
    reading.bitsPerSecond = c.bitsPerSecond.load(RELAXED);
    return reading;
}

} // namespace dish_screen
