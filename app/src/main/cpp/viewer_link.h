// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>

#include "frame_store.h"
#include "screen_wire.h"
#include "spsc_ring.h"

// What the viewer's threads share, and all they share: rings with one writer and one reader each,
// and numbers anyone may read. Nothing here blocks.
namespace dish_screen {

// A picture that came out of the decoder, shown or passed over for a newer one.
struct DecodedFrame {
    uint32_t frame = 0;
    bool shown = false;
    uint64_t atUs = 0;
    uint32_t decodeUs = 0;
    uint32_t renderUs = 0;
};

// Between the receive thread and the decoder thread.
struct DecoderLink {
    static constexpr size_t DECODED = 256;

    dish_hot::SpscRing<ReadyFrame, FrameStore::SLOTS * 2> ready;
    dish_hot::SpscRing<uint8_t, FrameStore::SLOTS * 2> givenBack;
    dish_hot::SpscRing<DecodedFrame, DECODED> decoded;
    // Raised by the decoder thread whenever its decoder loses everything it held.
    std::atomic<uint32_t> life{0};
    // Whether a keyframe could be used: there is a window, and a decoder there or being made. None
    // is asked for otherwise.
    std::atomic<bool> takesKeyframe{false};
    // Whether frames wait in the decoder. Written before the picture that decided it is passed on.
    std::atomic<bool> behind{false};
    // Ready-queue depth at which WAITING_AT_ANY_TIME is reached, so the receive thread can report
    // BEHIND at once even while the picture thread is inside the codec. SIZE_MAX while starting or
    // already behind.
    std::atomic<size_t> behindAtReady{SIZE_MAX};
    // Mean decode time in units of 10 us, 0 when none. Written beside `behind`.
    std::atomic<uint16_t> decode10us{0};
};

struct SoundPacket {
    uint32_t seq = 0;
    uint32_t sendTimeUs = 0;
    uint16_t primaryBytes = 0;
    uint16_t previousBytes = 0;
    uint8_t channels = 0;
    bool pcm16 = false;
    // The packet, then the copy of the one before it.
    std::array<uint8_t, MAX_SOUND_PACKET_BYTES> bytes{};
};

// From the receive thread to the sound thread: 160 ms of packets, far more than are ever waiting.
struct SoundLink {
    static constexpr size_t PACKETS = 32;

    dish_hot::SpscRing<SoundPacket, PACKETS> packets;
};

inline constexpr uint64_t UNKNOWN_US = UINT64_MAX;

// The numbers the interface reads. Each stands alone, so each is read alone.
struct ViewerCounters {
    std::atomic<uint64_t> framesShown{0};
    std::atomic<uint64_t> framesLost{0};
    std::atomic<uint64_t> framesRepaired{0};
    std::atomic<uint64_t> roundTripUs{UNKNOWN_US};
    std::atomic<uint64_t> latencyUs{UNKNOWN_US};
    std::atomic<uint64_t> bitsPerSecond{0};
    // Pictures shown in the last second.
    std::atomic<uint64_t> shownPerSecond{0};
    // When a datagram was last accepted, on the stream clock; UNKNOWN_US before the first.
    std::atomic<uint64_t> heardUs{UNKNOWN_US};
    std::atomic<uint32_t> endReason{0};
    std::atomic<bool> ended{false};
    std::atomic<bool> cannotCapture{false};
    std::atomic<bool> decoderRunning{false};
    // Every way of starting this decoder has been tried and none shows pictures.
    std::atomic<bool> decoderSpent{false};
    std::atomic<bool> behind{false};
    // Additive Protocol 6 per-stage timings (0 = unmeasured/legacy).
    std::atomic<uint32_t> captureUs{0};
    std::atomic<uint32_t> encodeUs{0};
    std::atomic<uint32_t> hostQueueUs{0};
    std::atomic<uint32_t> decodeUs{0};
    std::atomic<uint32_t> renderUs{0};
    std::atomic<uint32_t> clientPipelineUs{0};
    std::atomic<uint32_t> jitterUs{0};
    // Packet loss in parts per million over the last second; UNKNOWN_US until measured.
    std::atomic<uint64_t> lossPerMillion{UNKNOWN_US};
    std::atomic<bool> hdr10Active{false};
    std::atomic<uint64_t> cursorPackets{0};
    // Live decoder output dimensions reported by AMediaCodec onFormat (0 until known).
    std::atomic<int32_t> outputWidth{0};
    std::atomic<int32_t> outputHeight{0};
};

} // namespace dish_screen
