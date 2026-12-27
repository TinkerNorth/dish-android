// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <thread>

#include "screen_wire.h"

namespace dish_screen {

// Lock-free seqlock mailbox for UDP 9880 MediaKind::Cursor (0x07) hardware cursor updates,
// supporting both standard shape IDs (CURSOR_FLAG_STANDARD_SHAPE = 0x04) and chunked RGBA32
// custom bitmaps (up to 64x64). Written on MediaReceive; read on UI/render thread with zero locks.
struct CursorSnapshot {
    bool visible = false;
    bool standardShape = false;
    uint8_t standardShapeId = 0;
    uint16_t shapeGen = 0;
    int16_t x = 0;
    int16_t y = 0;
    uint16_t hotspotX = 0;
    uint16_t hotspotY = 0;
    uint16_t width = 0;
    uint16_t height = 0;
    uint32_t rgbaBytes = 0;
    uint64_t updateSeq = 0;
};

class CursorMailbox {
  public:
    static constexpr size_t MAX_CURSOR_RGBA_BYTES = 64 * 64 * 4;
    static constexpr size_t MAX_CHUNKS = 32;

    void onPacket(const CursorHeader& h) noexcept {
        if (h.hasShape) { assembleShapeChunk(h); }
        gen_.fetch_add(1U, std::memory_order_acq_rel);
        snap_.visible = h.visible;
        snap_.x = h.x;
        snap_.y = h.y;
        snap_.hotspotX = h.hotspotX;
        snap_.hotspotY = h.hotspotY;
        snap_.shapeGen = h.shapeGen;
        if (h.standardShape) {
            snap_.standardShape = true;
            snap_.standardShapeId = h.standardShapeId;
            snap_.width = 0;
            snap_.height = 0;
            snap_.rgbaBytes = 0;
        } else if (shapeReady_ && shapeReadyGen_ == h.shapeGen) {
            snap_.standardShape = false;
            snap_.standardShapeId = 0;
            snap_.width = shapeWidth_;
            snap_.height = shapeHeight_;
            snap_.rgbaBytes = shapeLen_;
            if (shapeLen_ > 0) std::memcpy(publishedRgba_.data(), shapeRgba_.data(), shapeLen_);
        }
        ++snap_.updateSeq;
        gen_.fetch_add(1U, std::memory_order_release);
    }

    CursorSnapshot read(uint8_t* rgbaOut = nullptr, const size_t rgbaCap = 0) const noexcept {
        for (;;) {
            const uint32_t before = gen_.load(std::memory_order_acquire);
            if ((before & 1U) != 0U) {
                std::this_thread::yield();
                continue;
            }
            const CursorSnapshot copy = snap_;
            const size_t copyBytes =
                rgbaOut != nullptr ? std::min<size_t>(copy.rgbaBytes, rgbaCap) : 0;
            if (copyBytes > 0) std::memcpy(rgbaOut, publishedRgba_.data(), copyBytes);
            if (gen_.load(std::memory_order_acquire) == before) return copy;
        }
    }

  private:
    void assembleShapeChunk(const CursorHeader& h) noexcept {
        if (h.chunkTotal == 0 || h.chunkTotal > MAX_CHUNKS || h.chunkIdx >= h.chunkTotal) return;
        const size_t totalNeeded = static_cast<size_t>(h.width) * static_cast<size_t>(h.height) * 4;
        if (totalNeeded == 0 || totalNeeded > MAX_CURSOR_RGBA_BYTES) return;
        if (assemblingGen_ != h.shapeGen || assemblingTotal_ != h.chunkTotal ||
            assemblingWidth_ != h.width || assemblingHeight_ != h.height) {
            assemblingGen_ = h.shapeGen;
            assemblingTotal_ = h.chunkTotal;
            assemblingWidth_ = h.width;
            assemblingHeight_ = h.height;
            assemblingMask_ = 0;
            assemblingExpectedBytes_ = static_cast<uint32_t>(totalNeeded);
            assemblingChunkStride_ = 0;
        }
        if (h.chunkIdx == 0) assemblingChunkStride_ = h.shapeLen;
        const size_t stride = assemblingChunkStride_ > 0 ? assemblingChunkStride_ : h.shapeLen;
        const size_t offset = static_cast<size_t>(h.chunkIdx) * stride;
        if (offset + h.shapeLen > MAX_CURSOR_RGBA_BYTES) return;
        if (h.shapeLen > 0) std::memcpy(shapeRgba_.data() + offset, h.shapeBytes, h.shapeLen);
        assemblingMask_ |= uint32_t{1} << h.chunkIdx;
        const uint32_t fullMask =
            h.chunkTotal == 32 ? UINT32_MAX : ((uint32_t{1} << h.chunkTotal) - 1U);
        if (assemblingMask_ == fullMask) {
            shapeReady_ = true;
            shapeReadyGen_ = h.shapeGen;
            shapeWidth_ = h.width;
            shapeHeight_ = h.height;
            shapeLen_ = assemblingExpectedBytes_;
        }
    }

    // Receive-thread-only reassembly scratch.
    uint16_t assemblingGen_ = 0;
    uint8_t assemblingTotal_ = 0;
    uint16_t assemblingWidth_ = 0;
    uint16_t assemblingHeight_ = 0;
    uint32_t assemblingMask_ = 0;
    uint32_t assemblingExpectedBytes_ = 0;
    size_t assemblingChunkStride_ = 0;
    bool shapeReady_ = false;
    uint16_t shapeReadyGen_ = 0;
    uint16_t shapeWidth_ = 0;
    uint16_t shapeHeight_ = 0;
    uint32_t shapeLen_ = 0;
    std::array<uint8_t, MAX_CURSOR_RGBA_BYTES> shapeRgba_{};

    // Published under seqlock.
    alignas(64) std::atomic<uint32_t> gen_{0};
    CursorSnapshot snap_{};
    std::array<uint8_t, MAX_CURSOR_RGBA_BYTES> publishedRgba_{};
};

} // namespace dish_screen
