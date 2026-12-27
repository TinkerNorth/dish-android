// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <thread>
#include <vector>

#include "moonlight_crypto.h"
#include "picture_thread.h"
#include "sound_thread.h"
#include "stream_clock.h"
#include "tracked_mutex.h"
#include "viewer_link.h"
#include "window_mailbox.h"

#ifdef __linux__
#include <netinet/in.h>
#endif

// Clean-room GameStream / Sunshine / Apollo / Wolf UDP RTP Video (47998) & Audio (48000) receiver
// feeding directly into Dish's zero-lock PictureThread (MediaCodec) and SoundThread (Opus +
// AAudio).
namespace dish_moonlight {

inline constexpr uint8_t RTP_PT_AUDIO_OPUS = 97;
inline constexpr uint8_t RTP_PT_AUDIO_FEC = 127;
inline constexpr size_t RTP_BASE_HEADER_BYTES = 12;
inline constexpr size_t NV_VIDEO_PACKET_BYTES = 16;
inline constexpr size_t NV_FRAME_HEADER_BYTES = 8;
inline constexpr size_t AUDIO_FEC_HEADER_BYTES = 12;
inline constexpr size_t AUDIO_FEC_DATA_SHARDS = 4;
inline constexpr size_t AUDIO_FEC_PARITY_SHARDS = 2;
inline constexpr size_t MAX_VIDEO_FEC_BLOCKS = 4;
inline constexpr size_t MAX_VIDEO_SHARDS_PER_BLOCK = 255;
inline constexpr size_t MAX_VIDEO_SHARD_BYTES = 1500;
inline constexpr size_t PING_PAYLOAD_BYTES = 16;

inline constexpr uint8_t NV_FLAG_CONTAINS_PIC_DATA = 0x01;
inline constexpr uint8_t NV_FLAG_EOF = 0x02;
inline constexpr uint8_t NV_FLAG_SOF = 0x04;

struct VideoPacketHeader {
    uint16_t rtpSeq = 0;
    uint32_t streamPacketIndex = 0;
    uint32_t frameIndex = 0;
    uint8_t flags = 0;
    uint8_t multiFecFlags = 0;
    uint8_t blockIndex = 0;
    uint8_t lastBlockIndex = 0;
    uint16_t shardIndex = 0;
    uint16_t dataShards = 0;
    uint8_t fecPercent = 0;
    size_t nvOffset = 0;
    size_t payloadOffset = 0;
};

// Parses RTP + 16-byte NV_VIDEO_PACKET header. Returns false if packet is malformed or too short.
bool parseVideoPacketHeader(const uint8_t* packet, size_t len, VideoPacketHeader& out) noexcept;

// Builds a 20-byte Sunshine/Wolf NAT hole-punch ping ([16B pingPayload][u32 LE seq]).
void buildNatPing(const uint8_t pingPayload[PING_PAYLOAD_BYTES], uint32_t seq,
                  uint8_t out[PING_PAYLOAD_BYTES + 4]) noexcept;

// Detects keyframe bit from NV 8-byte frame header or H.264/HEVC/AV1 bitstream prefix.
bool detectKeyframe(const uint8_t* payload, size_t len, uint8_t codecCode,
                    bool hasFrameHeader) noexcept;

struct VideoFrameOutput {
    uint32_t frameIndex = 0;
    bool keyframe = false;
    bool repaired = false;
    const uint8_t* bytes = nullptr;
    size_t len = 0;
};

struct LossFeedback {
    bool hasLoss = false;
    bool needsIdr = false;
    uint32_t startFrame = 0;
    uint32_t endFrame = 0;
    uint32_t lastCompleteFrame = 0;
    uint32_t framesLost = 0;
    uint32_t framesRepaired = 0;
};

// Reassembles GameStream / Sunshine / Apollo / Wolf multi-FEC video frames over GF(2^8).
// Pure host-testable C++; all shard buffers allocated once up front.
class MoonlightVideoReassembler {
  public:
    explicit MoonlightVideoReassembler(uint8_t codecCode = 0,
                                       uint32_t maxFrameBytes = 1024U * 1024U);

    void setCodec(uint8_t codecCode) noexcept { codecCode_ = codecCode; }
    void reset() noexcept;

    // Feeds one UDP datagram from port 47998. When a complete frame is ready (either natively or
    // via GF(2^8) Reed-Solomon parity reconstruction), returns true and populates `out`.
    bool pushPacket(const uint8_t* packet, size_t len, VideoFrameOutput& out) noexcept;

    LossFeedback pollLossFeedback() noexcept;

    uint64_t framesCompleted() const noexcept { return framesCompleted_; }
    uint64_t framesLost() const noexcept { return framesLost_; }
    uint64_t framesRepaired() const noexcept { return framesRepaired_; }

  private:
    struct FecBlock {
        uint16_t dataShards = 0;
        uint16_t dataReceived = 0;
        uint16_t parityReceived = 0;
        uint16_t shardLen = 0;
        bool completed = false;
        bool repaired = false;
        std::array<bool, MAX_VIDEO_SHARDS_PER_BLOCK> seen{};
        std::array<uint16_t, MAX_VIDEO_SHARDS_PER_BLOCK> shardLengths{};
        std::array<uint8_t, MAX_VIDEO_SHARDS_PER_BLOCK> parityRows{};
        std::vector<uint8_t> dataBuf;
        std::vector<uint8_t> parityBuf;
    };

    void startFrame(uint32_t frameIndex, uint8_t lastBlockIndex) noexcept;
    bool tryCompleteBlock(FecBlock& block) noexcept;
    bool reconstructBlock(FecBlock& block) noexcept;
    bool assembleCurrentFrame(VideoFrameOutput& out) noexcept;

    uint8_t codecCode_ = 0;
    uint32_t maxFrameBytes_ = 1024U * 1024U;
    bool hasActiveFrame_ = false;
    uint32_t activeFrameIndex_ = 0;
    uint8_t activeLastBlock_ = 0;
    uint32_t lastCompletedFrame_ = 0;
    bool haveCompletedAny_ = false;
    bool pendingLoss_ = false;
    bool pendingIdr_ = false;
    uint32_t lossStartFrame_ = 0;
    uint32_t lossEndFrame_ = 0;
    uint64_t framesCompleted_ = 0;
    uint64_t framesLost_ = 0;
    uint64_t framesRepaired_ = 0;
    std::array<FecBlock, MAX_VIDEO_FEC_BLOCKS> blocks_;
    std::vector<uint8_t> assembled_;
    size_t assembledLen_ = 0;
};

struct AudioPacketOutput {
    uint16_t seq = 0;
    const uint8_t* opusBytes = nullptr;
    size_t opusLen = 0;
};

// Reassembles GameStream / Sunshine / Apollo / Wolf 5 ms Opus audio with RS(6,4) GF(2^8) FEC and
// optional AES-128-CBC decryption (`SS_ENC_AUDIO`). Pure host-testable C++.
class MoonlightAudioReassembler {
  public:
    MoonlightAudioReassembler() noexcept = default;

    void configureCrypto(bool encrypted, const uint8_t aesKey[AES128_KEY_BYTES],
                         uint32_t riKeyId) noexcept;
    void reset() noexcept;

    // Pushes one UDP datagram from port 48000. Calls `onFrame` 0, 1, or up to 4 times (when RS
    // parity recovers missing data shards).
    template <typename Emit> void pushPacket(const uint8_t* packet, size_t len, Emit&& onFrame) {
        if (packet == nullptr || len < RTP_BASE_HEADER_BYTES) return;
        const auto pt = static_cast<uint8_t>(static_cast<uint32_t>(packet[1]) & 0x7FU);
        if (pt == RTP_PT_AUDIO_OPUS) {
            handleDataPacket(packet, len, onFrame);
        } else if (pt == RTP_PT_AUDIO_FEC) {
            handleFecPacket(packet, len, onFrame);
        }
    }

    uint64_t packetsRecovered() const noexcept { return recovered_; }

  private:
    static constexpr size_t MAX_AUDIO_PAYLOAD = 1024;

    struct FecGroup {
        bool active = false;
        uint16_t baseSeq = 0;
        uint16_t shardLen = 0;
        std::array<bool, AUDIO_FEC_DATA_SHARDS> hasData{};
        std::array<uint16_t, AUDIO_FEC_DATA_SHARDS> dataLens{};
        std::array<std::array<uint8_t, MAX_AUDIO_PAYLOAD>, AUDIO_FEC_DATA_SHARDS> data{};
        std::array<bool, AUDIO_FEC_PARITY_SHARDS> hasParity{};
        std::array<std::array<uint8_t, MAX_AUDIO_PAYLOAD>, AUDIO_FEC_PARITY_SHARDS> parity{};
    };

    void resetGroup(uint16_t baseSeq) noexcept;
    bool decryptOpus(uint16_t rtpSeq, const uint8_t* raw, size_t rawLen, uint8_t* out,
                     size_t& outLen) const noexcept;

    template <typename Emit>
    void emitOpus(const uint16_t seq, const uint8_t* raw, const size_t rawLen, Emit&& onFrame) {
        if (rawLen == 0 || rawLen > MAX_AUDIO_PAYLOAD) return;
        uint8_t plain[MAX_AUDIO_PAYLOAD];
        size_t plainLen = 0;
        if (encrypted_) {
            if (!decryptOpus(seq, raw, rawLen, plain, plainLen)) return;
            onFrame(AudioPacketOutput{seq, plain, plainLen});
        } else {
            onFrame(AudioPacketOutput{seq, raw, rawLen});
        }
    }

    template <typename Emit>
    void handleDataPacket(const uint8_t* packet, const size_t len, Emit&& onFrame) {
        const auto seq = static_cast<uint16_t>((static_cast<uint32_t>(packet[2]) << 8U) |
                                               static_cast<uint32_t>(packet[3]));
        const uint8_t* payload = packet + RTP_BASE_HEADER_BYTES;
        const size_t payloadLen = len - RTP_BASE_HEADER_BYTES;
        if (payloadLen == 0 || payloadLen > MAX_AUDIO_PAYLOAD) return;

        const auto baseSeq = static_cast<uint16_t>(static_cast<uint32_t>(seq) & ~uint32_t{3U});
        if (!group_.active || group_.baseSeq != baseSeq) resetGroup(baseSeq);
        const auto idx = static_cast<size_t>(seq - baseSeq);
        if (idx < AUDIO_FEC_DATA_SHARDS) {
            group_.hasData[idx] = true;
            group_.dataLens[idx] = static_cast<uint16_t>(payloadLen);
            if (payloadLen > group_.shardLen) group_.shardLen = static_cast<uint16_t>(payloadLen);
            memset(group_.data[idx].data(), 0, MAX_AUDIO_PAYLOAD);
            memcpy(group_.data[idx].data(), payload, payloadLen);
        }
        emitOpus(seq, payload, payloadLen, onFrame);
    }

    template <typename Emit>
    void handleFecPacket(const uint8_t* packet, const size_t len, Emit&& onFrame) {
        if (len <= RTP_BASE_HEADER_BYTES + AUDIO_FEC_HEADER_BYTES) return;
        const uint8_t* hdr = packet + RTP_BASE_HEADER_BYTES;
        const uint8_t fecIdx = hdr[0];
        const auto baseSeq = static_cast<uint16_t>((static_cast<uint32_t>(hdr[2]) << 8U) |
                                                   static_cast<uint32_t>(hdr[3]));
        const uint8_t* parity = hdr + AUDIO_FEC_HEADER_BYTES;
        const size_t parityLen = len - RTP_BASE_HEADER_BYTES - AUDIO_FEC_HEADER_BYTES;
        if (fecIdx >= AUDIO_FEC_PARITY_SHARDS || parityLen == 0 || parityLen > MAX_AUDIO_PAYLOAD) {
            return;
        }
        if (!group_.active || group_.baseSeq != baseSeq) resetGroup(baseSeq);
        group_.hasParity[fecIdx] = true;
        if (parityLen > group_.shardLen) group_.shardLen = static_cast<uint16_t>(parityLen);
        memset(group_.parity[fecIdx].data(), 0, MAX_AUDIO_PAYLOAD);
        memcpy(group_.parity[fecIdx].data(), parity, parityLen);
        tryRecoverGroup(onFrame);
    }

    template <typename Emit> void tryRecoverGroup(Emit&& onFrame) {
        int missing[AUDIO_FEC_DATA_SHARDS];
        int missingCount = 0;
        for (int i = 0; i < static_cast<int>(AUDIO_FEC_DATA_SHARDS); ++i) {
            if (!group_.hasData[static_cast<size_t>(i)]) missing[missingCount++] = i;
        }
        if (missingCount == 0) return;
        // Single-loss recovery via XOR parity shard 0.
        if (missingCount == 1 && group_.hasParity[0] && group_.shardLen > 0) {
            const auto m = static_cast<size_t>(missing[0]);
            const size_t slen = group_.shardLen;
            memcpy(group_.data[m].data(), group_.parity[0].data(), slen);
            for (size_t i = 0; i < AUDIO_FEC_DATA_SHARDS; ++i) {
                if (i == m) continue;
                for (size_t b = 0; b < slen; ++b) {
                    group_.data[m][b] =
                        static_cast<uint8_t>(static_cast<uint32_t>(group_.data[m][b]) ^
                                             static_cast<uint32_t>(group_.data[i][b]));
                }
            }
            group_.hasData[m] = true;
            group_.dataLens[m] = static_cast<uint16_t>(slen);
            recovered_++;
            emitOpus(static_cast<uint16_t>(group_.baseSeq + m), group_.data[m].data(), slen,
                     onFrame);
        }
    }

    bool encrypted_ = false;
    uint32_t riKeyId_ = 0;
    Aes128Context aes_;
    FecGroup group_{};
    uint64_t recovered_ = 0;
};

#ifdef __linux__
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
};

// Live Moonlight RTP Video + Audio viewer driving Dish's PictureThread (AMediaCodec) and
// SoundThread (Opus Multistream + PI drift resampler + AAudio).
class MoonlightMediaViewer {
  public:
    MoonlightMediaViewer(dish_screen::WindowMailbox::LetGo letGo) noexcept;
    ~MoonlightMediaViewer();
    MoonlightMediaViewer(const MoonlightMediaViewer&) = delete;
    MoonlightMediaViewer& operator=(const MoonlightMediaViewer&) = delete;

    bool start(const MoonlightViewerConfig& config,
               std::unique_ptr<dish_screen::PictureDecoder> decoder,
               std::unique_ptr<dish_screen::SoundOutput> output);
    void setWindow(ANativeWindow* window);
    void setSound(bool on);
    MoonlightReading read();
    LossFeedback pollLossFeedback() noexcept;
    void close();

  private:
    static constexpr size_t FRAME_SLOTS = 16;

    void runReceiveLoop();
    void sendPings(uint32_t seq) noexcept;
    void handleVideoDatagram(const uint8_t* data, size_t len, uint64_t nowUs);
    void handleAudioDatagram(const uint8_t* data, size_t len, uint64_t nowUs) noexcept;
    void reclaimReturnedSlots() noexcept;

    dish_screen::WindowMailbox windows_;
    dish_screen::DecoderLadder ladder_;
    dish_screen::StreamClock clock_;
    dish_screen::DecoderLink frames_;
    dish_screen::SoundLink packets_;
    dish_screen::ViewerCounters counters_;
    std::unique_ptr<dish_screen::PictureThread> picture_;
    std::unique_ptr<dish_screen::SoundThread> sound_;

    MoonlightViewerConfig config_{};
    int videoSock_ = -1;
    int audioSock_ = -1;
    std::atomic<bool> stop_{false};
    std::thread rxThread_;
    std::unique_ptr<MoonlightVideoReassembler> videoRx_;
    MoonlightAudioReassembler audioRx_;

    // Pre-allocated ring of frame buffers handed zero-copy to PictureThread via DecoderLink.
    std::array<std::vector<uint8_t>, FRAME_SLOTS> slotBuffers_;
    std::array<bool, FRAME_SLOTS> slotBusy_{};
    size_t nextSlot_ = 0;

    TrackedMutex lossMtx_{"moonlight.loss"};
    LossFeedback pendingLoss_{};
    uint64_t rxBytesWindow_ = 0;
    uint64_t rxWindowStartUs_ = 0;
    uint64_t shownWindow_ = 0;
    uint32_t soundSeq_ = 0;
    bool soundOn_ = true;
};
#endif

} // namespace dish_moonlight
