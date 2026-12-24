// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <cstdint>
#include <memory>

#include <netinet/in.h>

#include "media_receiver.h"
#include "picture_thread.h"
#include "sound_thread.h"
#include "stream_clock.h"
#include "tracked_mutex.h"
#include "viewer_link.h"
#include "window_mailbox.h"

namespace dish_screen {

// What a stream shows and plays with. Either may be null: a stream of sound alone has no decoder,
// and a device without AAudio stays silent.
struct ViewerParts {
    std::unique_ptr<PictureDecoder> decoder;
    std::unique_ptr<SoundOutput> output;
};

enum class ViewerPhase : uint8_t { Opening, Streaming, Stalled, Silent, Ended };

struct ViewerReading {
    ViewerPhase phase = ViewerPhase::Opening;
    uint32_t endReason = 0;
    bool cannotCapture = false;
    bool decoderRunning = false;
    uint64_t framesShown = 0;
    uint64_t framesLost = 0;
    uint64_t framesRepaired = 0;
    uint64_t roundTripUs = UNKNOWN_US;
    uint64_t latencyUs = UNKNOWN_US;
    uint64_t bitsPerSecond = 0;
};

// One bound socket and at most one stream on it. The interface's threads call it, and the stream's
// own threads never take its locks. The socket and the window outlive a stream: a stream that
// replaces another arrives on the same port and shows on the same window.
class ScreenViewer {
  public:
    // Null when there is no socket to be had.
    static std::unique_ptr<ScreenViewer> bind(WindowMailbox::LetGo letGo);
    ~ScreenViewer();
    ScreenViewer(const ScreenViewer&) = delete;
    ScreenViewer& operator=(const ScreenViewer&) = delete;

    uint16_t port() const noexcept { return port_; }

    // Ends the stream before, if there is one, and opens this one.
    bool open(const LaneOffer& offer, const sockaddr_in& host, ViewerParts parts);

    void setSound(bool isOn);

    // Takes over one reference to the window. Null takes the picture away, and does not return
    // until the decoder has let go of the window, or a tenth of a second has gone by.
    void setWindow(ANativeWindow* window);

    ViewerReading read();
    void close();

  private:
    static constexpr uint64_t STALLED_AFTER_US = 1'000'000;
    static constexpr uint64_t SILENT_AFTER_US = 5'000'000;
    static constexpr int WINDOW_WAIT_MS = 100;

    // One stream: what its threads share, then the threads, so they are gone before what they
    // share.
    struct Stream {
        StreamClock clock;
        DecoderLink frames;
        SoundLink packets;
        ViewerCounters counters;
        std::unique_ptr<PictureThread> picture;
        std::unique_ptr<SoundThread> sound;
        std::unique_ptr<MediaReceiver> receiver;

        // Ends its threads. Whoever still reads its numbers may keep it a moment longer.
        void halt();
    };

    ScreenViewer(int sock, uint16_t port, WindowMailbox::LetGo letGo) noexcept;

    std::shared_ptr<Stream> current();
    void replaceWith(std::shared_ptr<Stream> next);
    static ViewerPhase phaseOf(const Stream& stream) noexcept;

    const int sock_;
    const uint16_t port_;
    WindowMailbox windows_;
    // One opening or closing at a time.
    TrackedMutex turn_{"viewer.turn"};
    // Held only to read or replace what it guards.
    TrackedMutex guard_{"viewer.stream"};
    std::shared_ptr<Stream> stream_;
    bool isSoundOn_ = false;
};

} // namespace dish_screen
