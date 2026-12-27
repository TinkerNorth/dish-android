// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "cursor_mailbox.h"

#include <algorithm>
#include <cstring>
#include <thread>

namespace dish_screen {

void CursorMailbox::onPacket(const CursorHeader& h) noexcept {
    if (h.hasShape) { assembleShapeChunk(h); }
    const bool visible = h.visible;
    const bool standardShape = h.standardShape;
    const uint8_t standardShapeId = h.standardShapeId;
    const uint16_t shapeGen = h.shapeGen;
    const int16_t x = h.x;
    const int16_t y = h.y;
    const uint16_t hotspotX = h.hotspotX;
    const uint16_t hotspotY = h.hotspotY;

    gen_.fetch_add(1U, std::memory_order_acq_rel);
    snap_.visible = visible;
    snap_.x = x;
    snap_.y = y;
    snap_.hotspotX = hotspotX;
    snap_.hotspotY = hotspotY;
    snap_.shapeGen = shapeGen;
    if (standardShape) {
        snap_.standardShape = true;
        snap_.standardShapeId = standardShapeId;
        snap_.width = 0;
        snap_.height = 0;
        snap_.rgbaBytes = 0;
    } else if (shapeReady_ && shapeReadyGen_ == shapeGen) {
        snap_.standardShape = false;
        snap_.standardShapeId = 0;
        snap_.width = shapeWidth_;
        snap_.height = shapeHeight_;
        snap_.rgbaBytes = shapeLen_;
        if (shapeLen_ > 0U) { std::memcpy(publishedRgba_.data(), shapeRgba_.data(), shapeLen_); }
    }
    ++snap_.updateSeq;
    gen_.fetch_add(1U, std::memory_order_release);
}

CursorSnapshot CursorMailbox::read(uint8_t* rgbaOut, const size_t rgbaCap) const noexcept {
    for (;;) {
        const uint32_t before = gen_.load(std::memory_order_acquire);
        if ((before & 1U) != 0U) {
            std::this_thread::yield();
            continue;
        }
        const CursorSnapshot copy = snap_;
        const size_t copyBytes =
            rgbaOut != nullptr ? std::min<size_t>(copy.rgbaBytes, rgbaCap) : 0U;
        if (copyBytes > 0U) { std::memcpy(rgbaOut, publishedRgba_.data(), copyBytes); }
        if (gen_.load(std::memory_order_acquire) == before) return copy;
    }
}

void CursorMailbox::assembleShapeChunk(const CursorHeader& h) noexcept {
    if (h.chunkTotal == 0U || h.chunkTotal > MAX_CHUNKS || h.chunkIdx >= h.chunkTotal) return;
    const size_t totalNeeded =
        static_cast<size_t>(h.width) * static_cast<size_t>(h.height) * size_t{4};
    if (totalNeeded == 0U || totalNeeded > MAX_CURSOR_RGBA_BYTES) return;
    if (assemblingGen_ != h.shapeGen || assemblingTotal_ != h.chunkTotal ||
        assemblingWidth_ != h.width || assemblingHeight_ != h.height) {
        assemblingGen_ = h.shapeGen;
        assemblingTotal_ = h.chunkTotal;
        assemblingWidth_ = h.width;
        assemblingHeight_ = h.height;
        assemblingMask_ = 0U;
        assemblingExpectedBytes_ = static_cast<uint32_t>(totalNeeded);
        assemblingChunkStride_ = 0U;
    }
    if (h.chunkIdx == 0U) { assemblingChunkStride_ = h.shapeLen; }
    const size_t stride = assemblingChunkStride_ > 0U ? assemblingChunkStride_ : h.shapeLen;
    const size_t offset = static_cast<size_t>(h.chunkIdx) * stride;
    if (offset + h.shapeLen > MAX_CURSOR_RGBA_BYTES) return;
    if (h.shapeLen > 0U) { std::memcpy(shapeRgba_.data() + offset, h.shapeBytes, h.shapeLen); }
    assemblingMask_ |= uint32_t{1} << static_cast<uint32_t>(h.chunkIdx);
    const uint32_t fullMask = h.chunkTotal == 32U
                                  ? UINT32_MAX
                                  : ((uint32_t{1} << static_cast<uint32_t>(h.chunkTotal)) - 1U);
    if (assemblingMask_ == fullMask) {
        shapeReady_ = true;
        shapeReadyGen_ = h.shapeGen;
        shapeWidth_ = h.width;
        shapeHeight_ = h.height;
        shapeLen_ = assemblingExpectedBytes_;
    }
}

} // namespace dish_screen
