// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <memory>

#include "screen_wire.h"

// The frames on their way from the network to the decoder, and the contract's rules about them
// (docs/contract.md of the satellite, "What a viewer does with frames"). Owned by the receive
// thread, handed the time, and free of threads, sockets and clocks. All its memory is taken when it
// is built.
namespace dish_screen {

// A frame that may be decoded now. Its bytes stay put until the slot is given back.
struct ReadyFrame {
    const uint8_t* bytes = nullptr;
    uint32_t len = 0;
    uint32_t frame = 0;
    // Which life of the decoder it was meant for: a decoder that has started over since skips it.
    uint32_t life = 0;
    uint8_t slot = 0;
    bool keyframe = false;
    bool hdr10 = false;
};

struct Gap {
    uint32_t frame = 0;
    uint8_t neededCount = 0;
    std::array<uint8_t, MAX_BLOCKS> needed{};
};

// What became of a completed frame, kept a little longer than the frame.
struct FrameRecord {
    uint32_t frame = 0;
    uint32_t packets = 0;
    uint64_t firstArrivalUs = 0;
    uint64_t completeUs = 0;
    // When the PC captured it, low 32 bits of the PC's clock.
    uint32_t captureUs = 0;
    // Additive Protocol 6 per-stage host timings in microseconds (0 = unmeasured/legacy).
    uint32_t hostCaptureUs = 0;
    uint32_t hostEncodeUs = 0;
    uint32_t hostQueueUs = 0;
    bool hdr10 = false;
};

enum class Placed : uint8_t { Ignored, Kept, Completed };

class FrameStore {
  public:
    // Four frames wait before the PC is told to hold back, one is being put together and one copied
    // into the decoder; at 120 fps an 80 ms RTT needs 16 slots, while 1..60 fps fits cleanly in 8
    // slots + a bounded ParityPool so native media buffers stay <= 48 MB even at 4K60 (LIVE-AND-8).
    static constexpr size_t SLOTS = 16;
    static constexpr size_t SLOTS_60FPS = 8;
    static constexpr size_t MAX_PARITY_POOL = 3;
    static constexpr uint64_t LATE_AFTER_US = 1000;

    // Throws when there is not enough memory.
    explicit FrameStore(uint32_t maxFrameBytes, uint32_t targetFps = 0);
    FrameStore(const FrameStore&) = delete;
    FrameStore& operator=(const FrameStore&) = delete;

    Placed place(const VideoHeader& header, const uint8_t* shard, size_t len,
                 uint64_t nowUs) noexcept;

    // An IDLE names the newest frame, and is only sent once that frame has left whole.
    void sawIdle(uint32_t newestFrame, uint64_t nowUs) noexcept;

    // The next frame to hand to the decoder, if there is one: from then on it counts as decoded and
    // every older frame is dropped.
    bool nextReady(ReadyFrame& out) noexcept;

    // The decoder is done with the slot's bytes.
    void giveBack(uint8_t slot) noexcept;

    // The decoder lost everything it held. Nothing is decodable until a keyframe.
    void startOver(uint32_t life) noexcept;

    // Releases the frame buffers once a kept stream drops its picture and carries sound alone.
    void release() noexcept {
        slots_.reset();
        for (auto& buf : parityPool_) buf.reset();
        parityInUse_.fill(false);
        allocatedBytes_ = 0;
    }

    bool holdsBuffers() const noexcept { return slots_ != nullptr; }
    size_t activeSlotCount() const noexcept { return activeSlots_; }
    size_t allocatedBytes() const noexcept { return allocatedBytes_; }

    // Moves time on. True when a frame has just turned late.
    bool advanceLate(uint64_t nowUs) noexcept;
    // When advanceLate next has something to say; UINT64_MAX for never.
    uint64_t nextLateUs() const noexcept;

    // The oldest late frame that stands in the way. With nothing decoded to predict from only a
    // keyframe that has begun to arrive does: any other frame is of no use before the next
    // keyframe.
    bool oldestGap(Gap& out) const noexcept;

    bool needsKeyframe() const noexcept { return !holdsReference_; }
    uint32_t highestFrame() const noexcept { return highest_; }
    uint32_t life() const noexcept { return life_; }
    uint64_t completed() const noexcept { return completed_; }
    uint64_t repaired() const noexcept { return repaired_; }
    uint64_t lost() const noexcept { return lost_; }

    // The record of the completed frame `back` places before the newest completed one, or null.
    const FrameRecord* recent(size_t back) const noexcept;
    const FrameRecord* recordOf(uint32_t frame) const noexcept;

  private:
    static constexpr size_t SEEN_WORD_BITS = 64;
    static constexpr size_t SEEN_WORDS = MAX_DATA_SHARDS / SEEN_WORD_BITS;
    static constexpr size_t RECORDS = 64;
    static constexpr size_t RAISES = 16;
    static constexpr uint32_t DECODED_SPAN = 64;
    static constexpr uint8_t NO_PARITY = 0xFFU;
    static_assert(MAX_BLOCKS <= 32U, "Slot::blockDoneMask tracks up to 32 blocks");

    enum class State : uint8_t { Free, Filling, Complete, WithDecoder };

    struct Slot {
        State state = State::Free;
        bool keyframe = false;
        bool hdr10 = false;
        bool rebuilt = false;
        uint32_t frame = 0;
        uint32_t refFrame = 0;
        uint32_t packets = 0;
        uint32_t captureUs = 0;
        uint32_t captureAgeUs = 0;
        uint16_t hostCapture10us = 0;
        uint16_t hostEncode10us = 0;
        uint32_t blocksDone = 0;
        uint32_t blockDoneMask = 0;
        uint64_t firstArrivalUs = 0;
        ShardPlan plan{};
        std::array<uint8_t, MAX_BLOCKS> dataHeld{};
        std::array<uint8_t, MAX_BLOCKS> parityHeld{};
        std::array<uint64_t, SEEN_WORDS> seen{};
        // For each block, the rows of its parity shards in the order they came.
        std::array<std::array<uint8_t, MAX_BLOCK_DATA_SHARDS>, MAX_BLOCKS> rows{};
        std::unique_ptr<uint8_t[]> data;
        // Borrowed index into parityPool_ while State::Filling with parity shards; NO_PARITY
        // otherwise. Unsigned so array indexing stays free of signed-char promotion warnings.
        uint8_t parityIdx = NO_PARITY;

        bool isPending() const noexcept {
            return state == State::Filling || state == State::Complete;
        }
        bool hasSeen(const uint32_t shard) const noexcept {
            return ((seen[shard / SEEN_WORD_BITS] >> (shard % SEEN_WORD_BITS)) & 1U) != 0;
        }
        bool isBlockDone(const uint32_t block) const noexcept {
            return ((blockDoneMask >> block) & 1U) != 0U;
        }
        uint32_t stillNeeded(const uint32_t block) const noexcept {
            if (isBlockDone(block)) return 0;
            return plan.blockDataShards(block) - dataHeld[block] - parityHeld[block];
        }
    };

    // From `atUs` on, every frame up to `through` is one the PC has finished sending.
    struct Raise {
        uint32_t through = 0;
        uint64_t atUs = 0;
    };

    Slot* slotOf(uint32_t frame) noexcept;
    const Slot* slotOf(uint32_t frame) const noexcept;
    Slot* oldestPending() noexcept;
    Slot* slotFor(const VideoHeader& header, const ShardPlan& plan, uint64_t nowUs) noexcept;
    Slot* takeSlot(uint32_t frame) noexcept;
    uint8_t borrowParity(const Slot& requester) noexcept;
    void releaseParity(Slot& slot) noexcept;
    void dropSlotParity(Slot& slot) noexcept;
    bool placeShard(Slot& slot, uint32_t shard, const uint8_t* bytes, size_t len) noexcept;
    bool placeParity(Slot& slot, uint32_t index, const uint8_t* bytes) noexcept;
    void finishBlock(Slot& slot, uint32_t block) noexcept;
    void complete(Slot& slot, uint64_t nowUs) noexcept;
    void raise(uint32_t through, uint64_t nowUs) noexcept;
    bool isDecoded(uint32_t frame) const noexcept;
    bool isDecodable(const Slot& slot) const noexcept;
    bool canNeverDecode(const Slot& slot) const noexcept;
    bool firstGapIn(uint32_t from, uint32_t through, uint32_t& frame) const noexcept;
    bool firstUnfinishedKeyframeIn(uint32_t from, uint32_t through, uint32_t& frame) const noexcept;
    void handOver(Slot& slot) noexcept;
    uint32_t dropOlderThan(uint32_t frame) noexcept;

    uint32_t maxFrameBytes_;
    size_t parityPoolCount_ = MAX_PARITY_POOL;
    size_t activeSlots_ = SLOTS;
    size_t allocatedBytes_ = 0;
    std::unique_ptr<std::array<Slot, SLOTS>> slots_;
    std::array<std::unique_ptr<uint8_t[]>, MAX_PARITY_POOL> parityPool_{};
    std::array<bool, MAX_PARITY_POOL> parityInUse_{};

    // The newest frame seen or named, and the newest one that is settled: decoded or given up.
    uint32_t highest_ = 0;
    uint32_t settled_ = 0;

    uint32_t life_ = 0;
    bool holdsReference_ = false;
    uint32_t newestDecoded_ = 0;
    uint64_t decodedBefore_ = 0;

    std::array<Raise, RAISES> raises_{};
    size_t raiseCount_ = 0;
    uint32_t raisedThrough_ = 0;
    uint32_t lateThrough_ = 0;
    // The oldest frame whose slot was taken for a newer one while it still stood in the way.
    uint32_t givenUp_ = 0;
    // Whole frames among those whose slot was taken, since a frame was last decoded.
    uint32_t wholeGivenUp_ = 0;

    std::array<FrameRecord, RECORDS> records_{};
    std::array<uint32_t, MAX_TIMINGS> newestCompleted_{};
    uint64_t completed_ = 0;
    uint64_t repaired_ = 0;
    uint64_t lost_ = 0;
};

} // namespace dish_screen
