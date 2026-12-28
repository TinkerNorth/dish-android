// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <memory>
#include <thread>
#include <vector>

#include "gf256.h"
#include "moonlight_crypto.h"
#include "picture_config_mailbox.h"
#include "picture_thread.h"
#include "sound_thread.h"
#include "spsc_ring.h"
#include "stream_clock.h"
#include "tracked_mutex.h"
#include "viewer_link.h"
#include "window_mailbox.h"

#ifdef __linux__
#include <netinet/in.h>

#include "media_socket.h"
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
inline constexpr size_t MAX_VIDEO_PARITY_SHARDS = 64;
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

// Computes the systematic Vandermonde parity submatrix `P = V_bot * V_top^{-1}` over GF(2^8)
// (primitive polynomial 0x11D, evaluation points 0 .. dataShards + parityShards - 1).
// Writes `parityShards * dataShards` bytes into `outParity` (row-major: row `r` at `r * k + c`).
bool buildSystematicVandermondeParity(uint16_t dataShards, uint16_t parityShards,
                                      uint8_t* outParity) noexcept;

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

// Reassembles GameStream / Sunshine / Apollo / Wolf multi-FEC video frames over GF(2^8) using
// systematic Vandermonde Reed-Solomon, a 2-slot active-frame window to tolerate minor inter-frame
// UDP reordering, non-destructive scratch buffers, and optional direct-into-caller assembly.
// Pure host-testable C++; all shard buffers allocated once up front.
class MoonlightVideoReassembler {
  public:
    // When `allocateInternalAssembly` is false, callers supply their own destination buffer via
    // `pushPacketInto(...)`, avoiding redundant frame-size allocations and copies.
    explicit MoonlightVideoReassembler(uint8_t codecCode = 0,
                                       uint32_t maxFrameBytes = 1024U * 1024U,
                                       bool allocateInternalAssembly = true);

    void setCodec(uint8_t codecCode) noexcept { codecCode_ = codecCode; }
    void reset() noexcept;

    // Feeds one UDP datagram from port 47998 and assembles completed frames into internal storage.
    bool pushPacket(const uint8_t* packet, size_t len, VideoFrameOutput& out) noexcept;

    // Feeds one UDP datagram and assembles completed frames directly into `dstBuf[0..dstCap)` with
    // zero intermediate copy.
    bool pushPacketInto(const uint8_t* packet, size_t len, uint8_t* dstBuf, size_t dstCap,
                        VideoFrameOutput& out) noexcept;

    LossFeedback pollLossFeedback() noexcept;

    uint64_t framesCompleted() const noexcept { return framesCompleted_; }
    uint64_t framesLost() const noexcept { return framesLost_; }
    uint64_t framesRepaired() const noexcept { return framesRepaired_; }

  private:
    static constexpr size_t ACTIVE_WINDOW_SLOTS = 2;

    struct FecBlock {
        uint16_t dataShards = 0;
        uint16_t dataReceived = 0;
        uint16_t parityReceived = 0;
        uint16_t shardLen = 0;
        bool completed = false;
        bool repaired = false;
        std::array<bool, MAX_VIDEO_SHARDS_PER_BLOCK> seen{};
        std::array<uint16_t, MAX_VIDEO_SHARDS_PER_BLOCK> shardLengths{};
        std::array<uint8_t, MAX_VIDEO_PARITY_SHARDS> parityRows{};
        std::array<uint16_t, MAX_VIDEO_PARITY_SHARDS> parityLengths{};
        std::vector<uint8_t> dataBuf;
        std::vector<uint8_t> parityBuf;
    };

    struct FrameSlot {
        bool active = false;
        uint32_t frameIndex = 0;
        uint8_t lastBlockIndex = 0;
        std::array<FecBlock, MAX_VIDEO_FEC_BLOCKS> blocks;

        void clearBlocks(uint8_t lastBlock) noexcept;
    };

    void recordLossRange(uint32_t firstLost, uint32_t lastLost) noexcept;
    FrameSlot* findOrOpenFrameSlot(uint32_t frameIndex, uint8_t lastBlockIndex) noexcept;
    bool ensureParityMatrix(uint16_t dataShards, uint16_t neededParityRows) noexcept;
    bool tryCompleteBlock(FecBlock& block) noexcept;
    bool reconstructBlock(FecBlock& block) noexcept;
    bool assembleFrame(FrameSlot& slot, uint8_t* dstBuf, size_t dstCap,
                       VideoFrameOutput& out) noexcept;

    uint8_t codecCode_ = 0;
    uint32_t maxFrameBytes_ = 1024U * 1024U;
    uint32_t lastCompletedFrame_ = 0;
    uint32_t highestSeenFrame_ = 0;
    bool haveSeenAny_ = false;
    bool haveCompletedAny_ = false;
    bool pendingLoss_ = false;
    bool pendingIdr_ = false;
    uint32_t lossStartFrame_ = 0;
    uint32_t lossEndFrame_ = 0;
    uint64_t framesCompleted_ = 0;
    uint64_t framesLost_ = 0;
    uint64_t framesRepaired_ = 0;
    std::array<FrameSlot, ACTIVE_WINDOW_SLOTS> frameSlots_;
    std::unique_ptr<uint8_t[]> assembled_;
    size_t assembledCap_ = 0;

    // Pre-allocated non-destructive RS reconstruction workspace and cached Vandermonde parity
    // matrix (allocated once in ctor; zero allocations on hot path).
    std::vector<uint8_t> reconstructScratch_;
    std::vector<uint8_t> parityMatrix_;
    uint16_t cachedMatrixK_ = 0;
    uint16_t cachedMatrixM_ = 0;
};

struct AudioPacketOutput {
    uint16_t seq = 0;
    const uint8_t* opusBytes = nullptr;
    size_t opusLen = 0;
};

// Reassembles GameStream / Sunshine / Apollo / Wolf 5 ms Opus audio with systematic Vandermonde
// RS(6,4) GF(2^8) FEC (recovering up to 2 lost shards per 4-packet group), strictly in-order
// emission so Opus PLC and playback ordering stay intact, and optional AES-128-CBC decryption.
// Pure host-testable C++.
class MoonlightAudioReassembler {
  public:
    MoonlightAudioReassembler() noexcept;

    void configureCrypto(bool encrypted, const uint8_t aesKey[AES128_KEY_BYTES],
                         uint32_t riKeyId) noexcept;
    void reset() noexcept;

    // Pushes one UDP datagram from port 48000. Calls `onFrame` strictly in sequence order as
    // contiguous shards arrive or are reconstructed by RS(6,4) parity.
    template <typename Emit> void pushPacket(const uint8_t* packet, size_t len, Emit&& onFrame) {
        if (packet == nullptr || len < RTP_BASE_HEADER_BYTES) return;
        const auto pt = static_cast<uint8_t>(static_cast<uint32_t>(packet[1]) & 0x7FU);
        if (pt == RTP_PT_AUDIO_OPUS) {
            handleDataPacket(packet, len, onFrame);
        } else if (pt == RTP_PT_AUDIO_FEC) {
            handleFecPacket(packet, len, onFrame);
        }
    }

    // Flushes any buffered shards waiting behind an unrecovered gap (e.g. on stream end).
    template <typename Emit> void flush(Emit&& onFrame) {
        if (!group_.active) return;
        flushRemainingInOrder(onFrame);
        group_.active = false;
    }

    uint64_t packetsRecovered() const noexcept { return recovered_; }

  private:
    static constexpr size_t MAX_AUDIO_PAYLOAD = 1024;

    struct FecGroup {
        bool active = false;
        uint16_t baseSeq = 0;
        uint16_t shardLen = 0;
        uint8_t nextEmitIdx = 0;
        std::array<bool, AUDIO_FEC_DATA_SHARDS> hasData{};
        std::array<uint16_t, AUDIO_FEC_DATA_SHARDS> dataLens{};
        std::array<std::array<uint8_t, MAX_AUDIO_PAYLOAD>, AUDIO_FEC_DATA_SHARDS> data{};
        std::array<bool, AUDIO_FEC_PARITY_SHARDS> hasParity{};
        std::array<uint16_t, AUDIO_FEC_PARITY_SHARDS> parityLens{};
        std::array<std::array<uint8_t, MAX_AUDIO_PAYLOAD>, AUDIO_FEC_PARITY_SHARDS> parity{};
    };

    static bool isNewerGroup(uint16_t candidateBase, uint16_t currentBase) noexcept {
        const auto diff = static_cast<uint16_t>(candidateBase - currentBase);
        return diff != 0U && diff < 0x8000U;
    }

    void resetGroup(uint16_t baseSeq) noexcept;
    bool decryptOpus(uint16_t rtpSeq, const uint8_t* raw, size_t rawLen, uint8_t* out,
                     size_t& outLen) const noexcept;
    bool reconstructMissingAudio() noexcept;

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

    template <typename Emit> void emitContiguousReady(Emit&& onFrame) {
        while (group_.nextEmitIdx < AUDIO_FEC_DATA_SHARDS && group_.hasData[group_.nextEmitIdx]) {
            const size_t i = group_.nextEmitIdx;
            ++group_.nextEmitIdx;
            emitOpus(static_cast<uint16_t>(group_.baseSeq + i), group_.data[i].data(),
                     group_.dataLens[i], onFrame);
        }
    }

    template <typename Emit> void flushRemainingInOrder(Emit&& onFrame) {
        for (size_t i = group_.nextEmitIdx; i < AUDIO_FEC_DATA_SHARDS; ++i) {
            if (group_.hasData[i]) {
                emitOpus(static_cast<uint16_t>(group_.baseSeq + i), group_.data[i].data(),
                         group_.dataLens[i], onFrame);
            }
        }
        group_.nextEmitIdx = static_cast<uint8_t>(AUDIO_FEC_DATA_SHARDS);
    }

    template <typename Emit>
    void handleDataPacket(const uint8_t* packet, const size_t len, Emit&& onFrame) {
        const auto seq = static_cast<uint16_t>((static_cast<uint32_t>(packet[2]) << 8U) |
                                               static_cast<uint32_t>(packet[3]));
        const uint8_t* payload = packet + RTP_BASE_HEADER_BYTES;
        const size_t payloadLen = len - RTP_BASE_HEADER_BYTES;
        if (payloadLen == 0 || payloadLen > MAX_AUDIO_PAYLOAD) return;

        const auto baseSeq = static_cast<uint16_t>(static_cast<uint32_t>(seq) & ~uint32_t{3U});
        if (!group_.active) {
            resetGroup(baseSeq);
        } else if (group_.baseSeq != baseSeq) {
            if (!isNewerGroup(baseSeq, group_.baseSeq)) return;
            flushRemainingInOrder(onFrame);
            resetGroup(baseSeq);
        }
        const auto idx = static_cast<size_t>(seq - baseSeq);
        if (idx < AUDIO_FEC_DATA_SHARDS && !group_.hasData[idx]) {
            group_.hasData[idx] = true;
            group_.dataLens[idx] = static_cast<uint16_t>(payloadLen);
            if (payloadLen > group_.shardLen) group_.shardLen = static_cast<uint16_t>(payloadLen);
            memcpy(group_.data[idx].data(), payload, payloadLen);
        }
        emitContiguousReady(onFrame);
        // If parity arrived before this data shard and we now have enough shards, recover the rest.
        if (group_.nextEmitIdx < AUDIO_FEC_DATA_SHARDS &&
            (group_.hasParity[0] || group_.hasParity[1])) {
            if (reconstructMissingAudio()) emitContiguousReady(onFrame);
        }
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
        if (!group_.active) {
            resetGroup(baseSeq);
        } else if (group_.baseSeq != baseSeq) {
            if (!isNewerGroup(baseSeq, group_.baseSeq)) return;
            flushRemainingInOrder(onFrame);
            resetGroup(baseSeq);
        }
        group_.hasParity[fecIdx] = true;
        group_.parityLens[fecIdx] = static_cast<uint16_t>(parityLen);
        if (parityLen > group_.shardLen) group_.shardLen = static_cast<uint16_t>(parityLen);
        memcpy(group_.parity[fecIdx].data(), parity, parityLen);
        if (reconstructMissingAudio()) emitContiguousReady(onFrame);
    }

    bool encrypted_ = false;
    uint32_t riKeyId_ = 0;
    Aes128Context aes_;
    FecGroup group_{};
    uint64_t recovered_ = 0;
    std::array<uint8_t, AUDIO_FEC_PARITY_SHARDS * AUDIO_FEC_DATA_SHARDS> rs64Parity_{};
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
#endif

} // namespace dish_moonlight
