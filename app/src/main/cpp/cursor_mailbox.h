// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>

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
    static constexpr size_t MAX_CURSOR_RGBA_BYTES = size_t{64} * size_t{64} * size_t{4};
    static constexpr size_t MAX_CHUNKS = 32;

    void onPacket(const CursorHeader& h) noexcept;
    CursorSnapshot read(uint8_t* rgbaOut = nullptr, size_t rgbaCap = 0) const noexcept;

  private:
    void assembleShapeChunk(const CursorHeader& h) noexcept;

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
