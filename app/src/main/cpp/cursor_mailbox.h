// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>

#include "screen_wire.h"

namespace dish_screen {

// Lock-free C++11 atomic-word seqlock mailbox for UDP 9880 MediaKind::Cursor (0x07) hardware
// cursor updates, supporting both standard shape IDs (CURSOR_FLAG_STANDARD_SHAPE = 0x04) and
// chunked RGBA32 custom bitmaps (up to 64x64). Written on MediaReceive; read on UI/render thread
// with zero locks, ARM64-sound acquire/release fences, and double-buffered RGBA publication so
// position-only moves never copy bitmap pixels.
struct CursorSnapshot {
    bool visible = false;
    bool standardShape = false;
    uint8_t standardShapeId = 0;
    uint8_t rgbaSlot = 0;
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

    void reset() noexcept;
    void onPacket(const CursorHeader& h) noexcept;

    // Reads the latest snapshot. When `skipIfSeq != 0` and the mailbox sequence matches, returns
    // early without copying RGBA bytes. When `skipRgbaIfShapeGen >= 0` matches the snapshot's
    // `shapeGen`, skips copying RGBA bytes while still returning updated cursor coordinates.
    CursorSnapshot read(uint8_t* rgbaOut = nullptr, size_t rgbaCap = 0, uint64_t skipIfSeq = 0,
                        int32_t skipRgbaIfShapeGen = -1) const noexcept;

  private:
    static constexpr size_t SNAP_WORDS = (sizeof(CursorSnapshot) + sizeof(uint64_t) - 1U) / 8U;
    static constexpr size_t RGBA_WORDS = MAX_CURSOR_RGBA_BYTES / sizeof(uint64_t);
    static constexpr size_t MAX_CHUNK_BYTES = MAX_INNER_BYTES;

    void assembleShapeChunk(const CursorHeader& h) noexcept;
    void publishSnapshot(const CursorSnapshot& next) noexcept;
    void storeRgbaSlot(size_t slot, const uint8_t* bytes, size_t len) noexcept;
    void loadRgbaSlot(size_t slot, uint8_t* out, size_t len) const noexcept;

    // Receive-thread-only reassembly state (never read concurrently).
    uint16_t assemblingGen_ = 0;
    uint8_t assemblingTotal_ = 0;
    uint16_t assemblingWidth_ = 0;
    uint16_t assemblingHeight_ = 0;
    uint32_t assemblingMask_ = 0;
    uint32_t assemblingExpectedBytes_ = 0;
    std::array<uint16_t, MAX_CHUNKS> chunkLens_{};
    std::array<std::array<uint8_t, MAX_CHUNK_BYTES>, MAX_CHUNKS> chunkBuf_{};

    bool shapeReady_ = false;
    uint16_t shapeReadyGen_ = 0;
    uint16_t shapeWidth_ = 0;
    uint16_t shapeHeight_ = 0;
    uint32_t shapeLen_ = 0;
    std::array<uint8_t, MAX_CURSOR_RGBA_BYTES> assembledRgba_{};

    // Receive-thread-only mirror of what is currently published.
    CursorSnapshot localSnap_{};
    bool hasPublishedShape_ = false;
    uint16_t publishedShapeGen_ = 0;
    uint8_t activeRgbaSlot_ = 0;

    // Published under atomic-word C++11 seqlock (ARM64 fence-ordered).
    alignas(64) std::atomic<uint32_t> snapGen_{0};
    std::array<std::atomic<uint64_t>, SNAP_WORDS> snapWords_{};
    std::array<std::array<std::atomic<uint64_t>, RGBA_WORDS>, 2> publishedRgba_{};
};

} // namespace dish_screen
