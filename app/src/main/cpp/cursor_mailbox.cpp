// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "cursor_mailbox.h"

#include <algorithm>
#include <cstring>
#include <thread>

namespace dish_screen {

namespace {

void packSnapshot(const CursorSnapshot& s, std::array<uint64_t, 4>& out) noexcept {
    const uint64_t flags = (s.visible ? uint64_t{1} : uint64_t{0}) |
                           (s.standardShape ? (uint64_t{1} << 1U) : uint64_t{0}) |
                           ((static_cast<uint64_t>(s.rgbaSlot) & uint64_t{1}) << 2U);
    out[0] = static_cast<uint64_t>(static_cast<uint16_t>(s.x)) |
             (static_cast<uint64_t>(static_cast<uint16_t>(s.y)) << 16U) |
             (static_cast<uint64_t>(s.shapeGen) << 32U) |
             (static_cast<uint64_t>(s.standardShapeId) << 48U) | (flags << 56U);
    out[1] = static_cast<uint64_t>(s.hotspotX) | (static_cast<uint64_t>(s.hotspotY) << 16U) |
             (static_cast<uint64_t>(s.width) << 32U) | (static_cast<uint64_t>(s.height) << 48U);
    out[2] = static_cast<uint64_t>(s.rgbaBytes);
    out[3] = s.updateSeq;
}

CursorSnapshot unpackSnapshot(const std::array<uint64_t, 4>& raw) noexcept {
    CursorSnapshot s{};
    s.x = static_cast<int16_t>(static_cast<uint16_t>(raw[0] & 0xFFFFULL));
    s.y = static_cast<int16_t>(static_cast<uint16_t>((raw[0] >> 16U) & 0xFFFFULL));
    s.shapeGen = static_cast<uint16_t>((raw[0] >> 32U) & 0xFFFFULL);
    s.standardShapeId = static_cast<uint8_t>((raw[0] >> 48U) & 0xFFULL);
    const uint64_t flags = raw[0] >> 56U;
    s.visible = (flags & uint64_t{1}) != 0ULL;
    s.standardShape = ((flags >> 1U) & uint64_t{1}) != 0ULL;
    s.rgbaSlot = static_cast<uint8_t>((flags >> 2U) & uint64_t{1});
    s.hotspotX = static_cast<uint16_t>(raw[1] & 0xFFFFULL);
    s.hotspotY = static_cast<uint16_t>((raw[1] >> 16U) & 0xFFFFULL);
    s.width = static_cast<uint16_t>((raw[1] >> 32U) & 0xFFFFULL);
    s.height = static_cast<uint16_t>((raw[1] >> 48U) & 0xFFFFULL);
    s.rgbaBytes = static_cast<uint32_t>(raw[2] & 0xFFFFFFFFULL);
    s.updateSeq = raw[3];
    return s;
}

} // namespace

void CursorMailbox::reset() noexcept {
    assemblingGen_ = 0;
    assemblingTotal_ = 0;
    assemblingWidth_ = 0;
    assemblingHeight_ = 0;
    assemblingMask_ = 0;
    assemblingExpectedBytes_ = 0;
    chunkLens_.fill(0);
    shapeReady_ = false;
    shapeReadyGen_ = 0;
    shapeWidth_ = 0;
    shapeHeight_ = 0;
    shapeLen_ = 0;
    hasPublishedShape_ = false;
    publishedShapeGen_ = 0;
    activeRgbaSlot_ = 0;
    localSnap_ = CursorSnapshot{};
    publishSnapshot(localSnap_);
}

void CursorMailbox::publishSnapshot(const CursorSnapshot& next) noexcept {
    std::array<uint64_t, SNAP_WORDS> raw{};
    packSnapshot(next, raw);
    const uint32_t g = snapGen_.load(std::memory_order_relaxed);
    snapGen_.store(g + 1U, std::memory_order_relaxed);
    std::atomic_thread_fence(std::memory_order_release);
    for (size_t i = 0; i < SNAP_WORDS; ++i) {
        snapWords_[i].store(raw[i], std::memory_order_relaxed);
    }
    snapGen_.store(g + 2U, std::memory_order_release);
}

void CursorMailbox::storeRgbaSlot(const size_t slot, const uint8_t* bytes,
                                  const size_t len) noexcept {
    const size_t clamped = std::min(len, MAX_CURSOR_RGBA_BYTES);
    const size_t fullWords = clamped / sizeof(uint64_t);
    for (size_t i = 0; i < fullWords; ++i) {
        uint64_t word = 0;
        std::memcpy(&word, bytes + i * sizeof(uint64_t), sizeof(uint64_t));
        publishedRgba_[slot][i].store(word, std::memory_order_relaxed);
    }
    const size_t rem = clamped % sizeof(uint64_t);
    if (rem > 0U && fullWords < RGBA_WORDS) {
        uint64_t tail = 0;
        std::memcpy(&tail, bytes + fullWords * sizeof(uint64_t), rem);
        publishedRgba_[slot][fullWords].store(tail, std::memory_order_relaxed);
    }
}

void CursorMailbox::loadRgbaSlot(const size_t slot, uint8_t* out, const size_t len) const noexcept {
    const size_t clamped = std::min(len, MAX_CURSOR_RGBA_BYTES);
    const size_t fullWords = clamped / sizeof(uint64_t);
    for (size_t i = 0; i < fullWords; ++i) {
        const uint64_t word = publishedRgba_[slot][i].load(std::memory_order_relaxed);
        std::memcpy(out + i * sizeof(uint64_t), &word, sizeof(uint64_t));
    }
    const size_t rem = clamped % sizeof(uint64_t);
    if (rem > 0U && fullWords < RGBA_WORDS) {
        const uint64_t tail = publishedRgba_[slot][fullWords].load(std::memory_order_relaxed);
        std::memcpy(out + fullWords * sizeof(uint64_t), &tail, rem);
    }
}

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

    localSnap_.visible = visible;
    localSnap_.x = x;
    localSnap_.y = y;
    localSnap_.hotspotX = hotspotX;
    localSnap_.hotspotY = hotspotY;
    localSnap_.shapeGen = shapeGen;

    if (standardShape) {
        localSnap_.standardShape = true;
        localSnap_.standardShapeId = standardShapeId;
        localSnap_.width = 0;
        localSnap_.height = 0;
        localSnap_.rgbaBytes = 0;
    } else if (shapeReady_ && shapeReadyGen_ == shapeGen) {
        localSnap_.standardShape = false;
        localSnap_.standardShapeId = 0;
        localSnap_.width = shapeWidth_;
        localSnap_.height = shapeHeight_;
        localSnap_.rgbaBytes = shapeLen_;
        // Only write into the inactive RGBA slot and swap when shapeGen actually changes, so
        // 60+ Hz position-only cursor updates perform zero RGBA pixel copies.
        if (!hasPublishedShape_ || publishedShapeGen_ != shapeGen) {
            const auto nextSlot = static_cast<uint8_t>(1U - activeRgbaSlot_);
            if (shapeLen_ > 0U) { storeRgbaSlot(nextSlot, assembledRgba_.data(), shapeLen_); }
            activeRgbaSlot_ = nextSlot;
            publishedShapeGen_ = shapeGen;
            hasPublishedShape_ = true;
        }
        localSnap_.rgbaSlot = activeRgbaSlot_;
    }

    ++localSnap_.updateSeq;
    publishSnapshot(localSnap_);
}

CursorSnapshot CursorMailbox::read(uint8_t* rgbaOut, const size_t rgbaCap, const uint64_t skipIfSeq,
                                   const int32_t skipRgbaIfShapeGen) const noexcept {
    for (;;) {
        const uint32_t before = snapGen_.load(std::memory_order_acquire);
        if ((before & 1U) != 0U) {
            std::this_thread::yield();
            continue;
        }
        std::array<uint64_t, SNAP_WORDS> raw{};
        for (size_t i = 0; i < SNAP_WORDS; ++i) {
            raw[i] = snapWords_[i].load(std::memory_order_relaxed);
        }
        std::atomic_thread_fence(std::memory_order_acquire);
        if (snapGen_.load(std::memory_order_relaxed) != before) continue;

        const CursorSnapshot copy = unpackSnapshot(raw);
        if (skipIfSeq != 0U && copy.updateSeq == skipIfSeq) return copy;

        const bool wantRgba =
            rgbaOut != nullptr && rgbaCap > 0U && !copy.standardShape && copy.rgbaBytes > 0U &&
            (skipRgbaIfShapeGen < 0 || static_cast<int32_t>(copy.shapeGen) != skipRgbaIfShapeGen);
        if (!wantRgba) return copy;

        const size_t slot = static_cast<size_t>(static_cast<uint32_t>(copy.rgbaSlot) & 1U);
        const size_t copyBytes =
            std::min({static_cast<size_t>(copy.rgbaBytes), rgbaCap, MAX_CURSOR_RGBA_BYTES});
        loadRgbaSlot(slot, rgbaOut, copyBytes);
        std::atomic_thread_fence(std::memory_order_acquire);
        if (snapGen_.load(std::memory_order_relaxed) == before) return copy;
    }
}

void CursorMailbox::assembleShapeChunk(const CursorHeader& h) noexcept {
    if (h.chunkTotal == 0U || h.chunkTotal > MAX_CHUNKS || h.chunkIdx >= h.chunkTotal) return;
    if (h.shapeLen > MAX_CHUNK_BYTES) return;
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
        chunkLens_.fill(0);
    }

    // Store each chunk independently by index so out-of-order short trailing chunks never corrupt
    // chunk offsets; concatenate sequentially once all chunks for this generation have arrived.
    if (h.shapeLen > 0U && h.shapeBytes != nullptr) {
        std::memcpy(chunkBuf_[h.chunkIdx].data(), h.shapeBytes, h.shapeLen);
    }
    chunkLens_[h.chunkIdx] = static_cast<uint16_t>(h.shapeLen);
    assemblingMask_ |= uint32_t{1} << static_cast<uint32_t>(h.chunkIdx);

    const uint32_t fullMask = h.chunkTotal == 32U
                                  ? UINT32_MAX
                                  : ((uint32_t{1} << static_cast<uint32_t>(h.chunkTotal)) - 1U);
    if (assemblingMask_ != fullMask) return;

    size_t offset = 0;
    for (uint8_t ci = 0; ci < assemblingTotal_; ++ci) {
        const size_t clen = chunkLens_[ci];
        if (offset + clen > MAX_CURSOR_RGBA_BYTES) return;
        if (clen > 0U) { std::memcpy(assembledRgba_.data() + offset, chunkBuf_[ci].data(), clen); }
        offset += clen;
    }
    if (offset < assemblingExpectedBytes_) return;
    shapeReady_ = true;
    shapeReadyGen_ = h.shapeGen;
    shapeWidth_ = h.width;
    shapeHeight_ = h.height;
    shapeLen_ = assemblingExpectedBytes_;
}

} // namespace dish_screen
