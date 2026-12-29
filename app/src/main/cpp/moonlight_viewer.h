// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#ifdef __linux__

#include <netinet/in.h>

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <thread>

#include "media_socket.h"
#include "moonlight_audio_reassembler.h"
#include "moonlight_crypto.h"
#include "moonlight_video_reassembler.h"
#include "picture_config_mailbox.h"
#include "picture_thread.h"
#include "sound_thread.h"
#include "spsc_ring.h"
#include "stream_clock.h"
#include "tracked_mutex.h"
#include "viewer_link.h"
#include "window_mailbox.h"

namespace dish_moonlight {

struct MoonlightViewerConfig {
    sockaddr_in videoHost{};
    sockaddr_in audioHost{};
    uint8_t codecCode = 0; // 0 = H.264, 1 = HEVC, 2 = AV1
    uint32_t width = 1920;
    uint32_t height = 1080;
    uint32_t fps = 60;
    uint32_t maxFrameBytes = 1024U * 1024U;
    uint32_t audioChannels = 2;
    bool hdr10 = false;
    bool allowHdr10 = false;
    bool encryptAudio = false;
    uint32_t riKeyId = 0;
    std::array<uint8_t, AES128_KEY_BYTES> aesKey{};
    bool hasVideoPing = false;
    std::array<uint8_t, PING_PAYLOAD_BYTES> videoPing{};
    bool hasAudioPing = false;
    std::array<uint8_t, PING_PAYLOAD_BYTES> audioPing{};
};

struct MoonlightReading {
    uint8_t phase = 0; // 0=Opening, 1=Streaming, 2=Stalled, 3=Silent, 4=Ended
    bool decoderRunning = false;
    bool decoderSpent = false;
    bool behind = false;
    uint64_t framesShown = 0;
    uint64_t framesLost = 0;
    uint64_t framesRepaired = 0;
    uint64_t bitsPerSecond = 0;
    uint64_t shownPerSecond = 0;
    uint32_t decodeUs = 0;
    uint32_t renderUs = 0;
    bool hdr10Active = false;
    uint32_t outputWidth = 0;
    uint32_t outputHeight = 0;
};

// Live Moonlight RTP Video + Audio viewer driving Dish's PictureThread (AMediaCodec) and
// SoundThread (Opus Multistream + PI drift resampler + AAudio). Lifecycle mutations (`start`,
// `setWindow`, `close`) are serialized on cold `turn_`, while hot receive/decode/audio threads
// acquire ZERO locks and allocate ZERO heap memory.
class MoonlightMediaViewer {
  public:
    explicit MoonlightMediaViewer(dish_screen::WindowMailbox::LetGo letGo) noexcept;
    ~MoonlightMediaViewer();
    MoonlightMediaViewer(const MoonlightMediaViewer&) = delete;
    MoonlightMediaViewer& operator=(const MoonlightMediaViewer&) = delete;

    bool start(const MoonlightViewerConfig& config,
               std::unique_ptr<dish_screen::PictureDecoder> decoder,
               std::unique_ptr<dish_screen::SoundOutput> output);
    void setWindow(ANativeWindow* window);
    void setSound(bool on);
    void setPicturePacing(dish_screen::PacingMode pacing);
    void setHdrMode(bool enabled, const uint8_t* staticInfo25, size_t len);
    MoonlightReading read();
    LossFeedback pollLossFeedback();
    uint16_t videoPort() const;
    uint16_t audioPort() const;
    void close();

  private:
    static constexpr size_t FRAME_SLOTS = 16;

    // One live stream instance; kept alive by std::shared_ptr across concurrent setSound/read/poll
    // callers so teardown can never use-after-free picture_, sound_, or sockets.
    struct Stream {
        explicit Stream(const MoonlightViewerConfig& cfg);
        ~Stream();
        Stream(const Stream&) = delete;
        Stream& operator=(const Stream&) = delete;

        void halt() noexcept;
        void runReceiveLoop() noexcept;
        void sendPings(uint32_t seq) noexcept;
        void handleVideoDatagram(const uint8_t* data, size_t len, uint64_t nowUs) noexcept;
        void handleAudioDatagram(const uint8_t* data, size_t len, uint64_t nowUs) noexcept;
        void publishLossFeedback() noexcept;
        void reclaimReturnedSlots() noexcept;
        uint32_t unwrapAudioSeq(uint16_t rtpSeq) noexcept;

        MoonlightViewerConfig config;
        dish_screen::StreamClock clock;
        dish_screen::DecoderLink frames;
        dish_screen::SoundLink packets;
        dish_screen::ViewerCounters counters;
        std::unique_ptr<MoonlightVideoReassembler> videoRx;
        MoonlightAudioReassembler audioRx;
        dish_screen::DatagramBatch videoBatch;
        dish_screen::DatagramBatch audioBatch;

        // Pre-allocated uninitialized slot buffers (direct zero-copy assembly target).
        std::array<std::unique_ptr<uint8_t[]>, FRAME_SLOTS> slotBuffers;
        size_t slotCap = 0;
        std::array<bool, FRAME_SLOTS> slotBusy{};
        size_t nextSlot = 0;

        // Lock-free SPSC loss feedback handoff from MediaReceive to control pump.
        dish_hot::SpscRing<LossFeedback, 8> lossRing;
        std::atomic<bool> overflowIdr{false};

        int videoSock = -1;
        int audioSock = -1;
        int wakeFd = -1;
        uint16_t localVideoPort = 0;
        uint16_t localAudioPort = 0;
        std::atomic<bool> stop{false};
        std::atomic<bool> liveHdr10{false};
        uint64_t rxBytesWindow = 0;
        uint64_t rxWindowStartUs = 0;
        uint64_t shownWindow = 0;
        bool hasAudioSeq = false;
        uint16_t lastAudioRtpSeq = 0;
        uint32_t unwrappedAudioSeq = 0;

        std::unique_ptr<dish_screen::PictureThread> picture;
        std::unique_ptr<dish_screen::SoundThread> sound;
        std::thread rxThread;
    };

    std::shared_ptr<Stream> current() const;
    void replaceWith(std::shared_ptr<Stream> next);

    dish_screen::WindowMailbox windows_;
    dish_screen::PictureConfigMailbox config_;
    dish_screen::DecoderLadder ladder_;
    TrackedMutex turn_{"moonlight.turn"};
    mutable TrackedMutex guard_{"moonlight.stream"};
    std::shared_ptr<Stream> stream_;
    std::atomic<bool> soundOn_{true};
};

} // namespace dish_moonlight

#endif // __linux__
