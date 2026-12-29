// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <cstdint>
#include <map>
#include <memory>
#include <string>

#include <netinet/in.h>

#include "cursor_mailbox.h"
#include "media_receiver.h"
#include "picture_config_mailbox.h"
#include "picture_thread.h"
#include "sound_thread.h"
#include "stream_clock.h"
#include "tracked_mutex.h"
#include "viewer_identity.h"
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
    // The decoder will never show this stream, however it is started.
    bool decoderSpent = false;
    bool behind = false;
    uint64_t framesShown = 0;
    uint64_t framesLost = 0;
    uint64_t framesRepaired = 0;
    uint64_t roundTripUs = UNKNOWN_US;
    uint64_t latencyUs = UNKNOWN_US;
    uint64_t bitsPerSecond = 0;
    uint64_t shownPerSecond = 0;
    uint32_t captureUs = 0;
    uint32_t encodeUs = 0;
    uint32_t hostQueueUs = 0;
    uint32_t decodeUs = 0;
    uint32_t renderUs = 0;
    uint32_t clientPipelineUs = 0;
    uint32_t jitterUs = 0;
    uint64_t lossPerMillion = UNKNOWN_US;
    bool hdr10Active = false;
    uint32_t outputWidth = 0;
    uint32_t outputHeight = 0;
    bool soundPlaying = false;
    uint32_t soundChannels = 0;
    uint32_t soundWaitingFrames = 0;
    uint32_t soundWantedFrames = 0;
    uint32_t soundBurstFrames = 0;
    uint32_t soundTimesDry = 0;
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

    // What the PC is told of this viewer, and what it names the viewer by.
    const ViewerSalt& salt() const noexcept { return identity_.salt(); }
    ViewerTag tag() const noexcept { return identity_.tag(); }

    // Ends the stream before, if there is one, and opens this one. False, with the one before left
    // alone, for a stream that is not this viewer's to open (ViewerIdentity::deriveOnce) and once
    // the viewer is closed; false as well when there is no memory or no thread for it.
    bool open(const StreamOffer& offer, const sockaddr_in& host, ViewerParts parts) noexcept;

    void setSound(bool isOn);

    // Switches active audio channel layout (2, 6, or 8) cleanly mid-stream without tearing down
    // the UDP media lane or video decoder.
    void setAudioChannels(uint32_t channels);

    // Updates live frame pacing mode for the picture thread via lock-free mailbox.
    void setPicturePacing(PacingMode pacing);

    // Updates live target FPS for the picture thread via lock-free mailbox so subsequent
    // HDR10 <-> SDR decoder restarts preserve the current effective frame rate.
    void setPictureFrameRate(uint32_t fps);

    // Stops the picture thread and frees FrameStore buffers when a kept stream transitions to
    // sound-only, keeping audio uninterrupted on the same socket.
    void dropPicture();

    bool holdsFrameBuffers();

    // Takes over one reference to the window. Null takes the picture away, and does not return
    // until the decoder has let go of the window, whatever else is happening to the stream. Only a
    // decoder that takes longer than a second to let go is not waited for; the reference it holds
    // keeps the window itself alive.
    void setWindow(ANativeWindow* window);

    ViewerReading read();
    CursorSnapshot readCursor(uint8_t* rgbaOut = nullptr, size_t rgbaCap = 0,
                              uint64_t skipIfSeq = 0,
                              int32_t skipRgbaIfShapeGen = -1) const noexcept;
    // For good.
    void close();

  private:
    static constexpr uint64_t STALLED_AFTER_US = 1'000'000;
    static constexpr uint64_t SILENT_AFTER_US = 5'000'000;
    static constexpr int WINDOW_WAIT_MS = 1000;

    // One stream: what its threads share, then the threads, so they are gone before what they
    // share.
    struct Stream {
        Stream() = default;
        ~Stream() { halt(); }
        Stream(const Stream&) = delete;
        Stream& operator=(const Stream&) = delete;

        StreamClock clock;
        DecoderLink frames;
        SoundLink packets;
        ViewerCounters counters;
        std::unique_ptr<PictureThread> picture;
        std::unique_ptr<SoundThread> sound;
        std::unique_ptr<MediaReceiver> receiver;

        // Ends its threads. Whoever still reads its numbers may keep it a moment longer.
        void halt() noexcept;
    };

    ScreenViewer(int sock, uint16_t port, WindowMailbox::LetGo letGo) noexcept;

    std::shared_ptr<Stream> current();
    std::shared_ptr<Stream> make(const StreamOffer& offer, const StreamKeys& keys,
                                 const sockaddr_in& host, ViewerParts parts);
    void replaceWith(std::shared_ptr<Stream> next);
    static ViewerPhase phaseOf(const Stream& stream) noexcept;

    const int sock_;
    const uint16_t port_;
    WindowMailbox windows_;
    // Lock-free pacing & HDR metadata mailbox outliving individual streams; writes serialize under
    // cold turn_ while PictureThread reads with zero locks.
    PictureConfigMailbox config_;
    // Lock-free hardware cursor mailbox outliving individual streams so 60 Hz reads take zero
    // locks.
    CursorMailbox cursor_;
    // One opening or closing at a time. It guards the identity, the ladders and isClosed_.
    TrackedMutex turn_{"viewer.turn"};
    ViewerIdentity identity_;
    // For each decoder, by its name: how far down its ladder this viewing has come.
    std::map<std::string, DecoderLadder> ladders_;
    bool isClosed_ = false;
    // Held only to read or replace what it guards.
    TrackedMutex guard_{"viewer.stream"};
    std::shared_ptr<Stream> stream_;
    bool isSoundOn_ = false;
};

} // namespace dish_screen
