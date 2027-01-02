// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "frame_store.h"

#include <cstring>
#include <stdexcept>

#include "shard_rebuild.h"

namespace dish_screen {

namespace {

constexpr uint32_t LAST_ROW = 255;

// Room for the last shard's padding: a frame's shards together are at most this much longer.
constexpr size_t PADDING_BYTES = MAX_DATA_SHARDS;

bool makesSense(const VideoHeader& header, const uint32_t maxFrameBytes) noexcept {
    if (header.frameBytes > maxFrameBytes) return false;
    return header.keyframe || (header.refFrame != 0 && isNewer32(header.frame, header.refFrame));
}

bool fits(const ShardPlan& plan, const uint32_t shard, const size_t len) noexcept {
    if (shard < plan.dataShards) return len == plan.dataShardBytes(shard);
    const uint32_t parity = shard - plan.dataShards;
    const uint32_t row = parity / plan.blocks;
    return len == plan.shardBytes && row <= LAST_ROW - plan.blockDataShards(parity % plan.blocks);
}

} // namespace

// The memory is asked for once, in pieces no larger than a frame, and left as it comes: a frame
// touches only the part it fills. Parity buffers live in a bounded pre-allocated pool borrowed
// only while a slot is Filling so 1..60 fps streams stay strictly <= 48 MB even at 4K60
// (LIVE-AND-8, ERR-UX-13) while keeping full 16-slot depth whenever the frame size fits the budget
// or fps > 60.
namespace {
constexpr size_t FRAME_STORE_60FPS_BUDGET_BYTES = 48'000'000;

size_t chooseActiveSlots(const uint32_t maxFrameBytes, const uint32_t targetFps,
                         const size_t parityPoolCount) noexcept {
    if (maxFrameBytes == 0 || targetFps == 0 || targetFps > 60U) return FrameStore::SLOTS;
    const size_t half = size_t{maxFrameBytes} + PADDING_BYTES;
    const size_t maxTotalBuffers = FRAME_STORE_60FPS_BUDGET_BYTES / half;
    const size_t budgetDataSlots =
        maxTotalBuffers > parityPoolCount ? maxTotalBuffers - parityPoolCount : 0U;
    if (budgetDataSlots <= FrameStore::SLOTS_60FPS) return FrameStore::SLOTS_60FPS;
    return budgetDataSlots < FrameStore::SLOTS ? budgetDataSlots : FrameStore::SLOTS;
}
} // namespace

FrameStore::FrameStore(const uint32_t maxFrameBytes, const uint32_t targetFps)
    : maxFrameBytes_(maxFrameBytes),
      parityPoolCount_(maxFrameBytes > 4'000'000U ? 2U : MAX_PARITY_POOL),
      activeSlots_(chooseActiveSlots(maxFrameBytes, targetFps, parityPoolCount_)) {
    if (maxFrameBytes > MAX_FRAME_BYTES) {
        throw std::invalid_argument("maxFrameBytes exceeds lane limit");
    }
    if (maxFrameBytes == 0) return;
    slots_ = std::make_unique<std::array<Slot, SLOTS>>();
    const size_t half = size_t{maxFrameBytes} + PADDING_BYTES;
    for (size_t i = 0; i < activeSlots_; ++i) {
        (*slots_)[i].data.reset(new uint8_t[half]);
        allocatedBytes_ += half;
    }
    for (size_t p = 0; p < parityPoolCount_; ++p) {
        parityPool_[p].reset(new uint8_t[half]);
        allocatedBytes_ += half;
    }
}

uint8_t FrameStore::borrowParity(const Slot& requester) noexcept {
    for (size_t p = 0; p < parityPoolCount_; ++p) {
        if (!parityInUse_[p] && parityPool_[p] != nullptr) {
            parityInUse_[p] = true;
            return static_cast<uint8_t>(p);
        }
    }
    if (!slots_) return NO_PARITY;
    // At 4K60 (parityPoolCount_ == 2), two stalled incomplete P-frames must never starve an
    // incoming recovery IDR keyframe or a frame > 2 frames ahead. Reclaim cleanly by dropping the
    // oldest eligible stalled Filling slot's parity bookkeeping (leaving already-completed blocks
    // and received data shards intact so neither double-completion nor buffer corruption can
    // occur).
    Slot* victim = nullptr;
    for (size_t i = 0; i < activeSlots_; ++i) {
        Slot& cand = (*slots_)[i];
        if (&cand == &requester || cand.state != State::Filling || cand.parityIdx == NO_PARITY) {
            continue;
        }
        if (cand.keyframe) continue;
        const bool outranks =
            requester.keyframe || (isNewer32(requester.frame, cand.frame) &&
                                   static_cast<uint32_t>(requester.frame - cand.frame) > 2U);
        if (!outranks) continue;
        if (victim == nullptr || isNewer32(victim->frame, cand.frame)) victim = &cand;
    }
    if (victim == nullptr) return NO_PARITY;
    const uint8_t reclaimed = victim->parityIdx;
    dropSlotParity(*victim);
    if (reclaimed < parityPoolCount_ && parityPool_[reclaimed] != nullptr) {
        parityInUse_[reclaimed] = true;
        return reclaimed;
    }
    return NO_PARITY;
}

void FrameStore::releaseParity(Slot& slot) noexcept {
    if (slot.parityIdx < parityPoolCount_) { parityInUse_[slot.parityIdx] = false; }
    slot.parityIdx = NO_PARITY;
}

void FrameStore::dropSlotParity(Slot& slot) noexcept {
    releaseParity(slot);
    slot.parityHeld.fill(0);
}

FrameStore::Slot* FrameStore::slotOf(const uint32_t frame) noexcept {
    if (!slots_) return nullptr;
    for (size_t i = 0; i < activeSlots_; ++i) {
        Slot& slot = (*slots_)[i];
        if (slot.isPending() && slot.frame == frame) return &slot;
    }
    return nullptr;
}

const FrameStore::Slot* FrameStore::slotOf(const uint32_t frame) const noexcept {
    if (!slots_) return nullptr;
    for (size_t i = 0; i < activeSlots_; ++i) {
        const Slot& slot = (*slots_)[i];
        if (slot.isPending() && slot.frame == frame) return &slot;
    }
    return nullptr;
}

FrameStore::Slot* FrameStore::oldestPending() noexcept {
    if (!slots_) return nullptr;
    Slot* oldest = nullptr;
    for (size_t i = 0; i < activeSlots_; ++i) {
        Slot& slot = (*slots_)[i];
        if (!slot.isPending()) continue;
        if (oldest == nullptr || isNewer32(oldest->frame, slot.frame)) oldest = &slot;
    }
    return oldest;
}

// A free slot, or the oldest waiting frame's when it is older than this one.
FrameStore::Slot* FrameStore::takeSlot(const uint32_t frame) noexcept {
    if (!slots_) return nullptr;
    for (size_t i = 0; i < activeSlots_; ++i) {
        Slot& slot = (*slots_)[i];
        if (slot.state == State::Free) return &slot;
    }
    Slot* oldest = oldestPending();
    if (oldest == nullptr || !isNewer32(frame, oldest->frame)) return nullptr;
    uint32_t gap = 0;
    if (holdsReference_ && givenUp_ == 0 && firstGapIn(settled_ + 1, oldest->frame, gap)) {
        givenUp_ = gap;
    }
    if (oldest->state == State::Complete) ++wholeGivenUp_;
    releaseParity(*oldest);
    settled_ = oldest->frame;
    if (isNewer32(settled_, lateThrough_)) lateThrough_ = settled_;
    return oldest;
}

FrameStore::Slot* FrameStore::slotFor(const VideoHeader& header, const ShardPlan& plan,
                                      const uint64_t nowUs) noexcept {
    Slot* known = slotOf(header.frame);
    if (known != nullptr) {
        const bool agrees = known->plan.frameBytes == plan.frameBytes &&
                            known->plan.dataShards == plan.dataShards &&
                            known->keyframe == header.keyframe && known->hdr10 == header.hdr10 &&
                            known->refFrame == header.refFrame;
        return agrees ? known : nullptr;
    }
    Slot* slot = takeSlot(header.frame);
    if (slot == nullptr) return nullptr;
    slot->state = State::Filling;
    slot->keyframe = header.keyframe;
    slot->hdr10 = header.hdr10;
    slot->rebuilt = false;
    slot->frame = header.frame;
    slot->refFrame = header.refFrame;
    slot->packets = 0;
    slot->captureUs = header.sendTimeUs - header.captureAgeUs;
    slot->captureAgeUs = header.captureAgeUs;
    slot->hostCapture10us = header.capture10us;
    slot->hostEncode10us = header.encode10us;
    slot->blocksDone = 0;
    slot->blockDoneMask = 0;
    slot->firstArrivalUs = nowUs;
    slot->plan = plan;
    slot->dataHeld.fill(0);
    slot->parityHeld.fill(0);
    slot->seen.fill(0);
    return slot;
}

Placed FrameStore::place(const VideoHeader& header, const uint8_t* shard, const size_t len,
                         const uint64_t nowUs) noexcept {
    if (!slots_) return Placed::Ignored;
    ShardPlan plan;
    if (!makesSense(header, maxFrameBytes_)) return Placed::Ignored;
    if (!planFrame(header.frameBytes, header.dataShards, plan)) return Placed::Ignored;
    if (!fits(plan, header.shard, len)) return Placed::Ignored;
    if (isNewer32(header.frame, highest_)) {
        highest_ = header.frame;
        raise(header.frame - 1, nowUs);
    }
    if (!isNewer32(header.frame, settled_)) {
        FrameRecord& record = records_[header.frame % RECORDS];
        if (record.frame == header.frame) ++record.packets;
        return Placed::Ignored;
    }
    Slot* slot = slotFor(header, plan, nowUs);
    if (slot == nullptr) return Placed::Ignored;
    if (slot->state == State::Complete) {
        FrameRecord& record = records_[header.frame % RECORDS];
        if (record.frame == header.frame) ++record.packets;
        return Placed::Ignored;
    }
    ++slot->packets;
    if (!placeShard(*slot, header.shard, shard, len)) return Placed::Ignored;
    if (slot->blocksDone < slot->plan.blocks) return Placed::Kept;
    complete(*slot, nowUs);
    return Placed::Completed;
}

bool FrameStore::placeShard(Slot& slot, const uint32_t shard, const uint8_t* bytes,
                            const size_t len) noexcept {
    const ShardPlan& plan = slot.plan;
    if (shard >= plan.dataShards) return placeParity(slot, shard - plan.dataShards, bytes);
    const uint32_t block = shard % plan.blocks;
    if (slot.hasSeen(shard) || slot.stillNeeded(block) == 0) return false;
    uint8_t* to = slot.data.get() + size_t{shard} * plan.shardBytes;
    std::memcpy(to, bytes, len);
    std::memset(to + len, 0, plan.shardBytes - len);
    slot.seen[shard / SEEN_WORD_BITS] |= uint64_t{1} << (shard % SEEN_WORD_BITS);
    ++slot.dataHeld[block];
    if (slot.stillNeeded(block) == 0) finishBlock(slot, block);
    return true;
}

// A block keeps no more parity than it has holes, so a frame's parity never needs more room than
// its data.
bool FrameStore::placeParity(Slot& slot, const uint32_t index, const uint8_t* bytes) noexcept {
    const ShardPlan& plan = slot.plan;
    const uint32_t block = index % plan.blocks;
    const auto row = static_cast<uint8_t>(index / plan.blocks);
    if (slot.stillNeeded(block) == 0) return false;
    const uint32_t held = slot.parityHeld[block];
    auto& rows = slot.rows[block];
    for (uint32_t i = 0; i < held; ++i) {
        if (rows[i] == row) return false;
    }
    if (slot.parityIdx == NO_PARITY) {
        slot.parityIdx = borrowParity(slot);
        if (slot.parityIdx == NO_PARITY) return false;
    }
    uint8_t* const parityBuf = parityPool_[slot.parityIdx].get();
    std::memcpy(parityBuf + size_t{block + held * plan.blocks} * plan.shardBytes, bytes,
                plan.shardBytes);
    rows[held] = row;
    ++slot.parityHeld[block];
    if (slot.stillNeeded(block) == 0) finishBlock(slot, block);
    return true;
}

void FrameStore::finishBlock(Slot& slot, const uint32_t block) noexcept {
    if (slot.isBlockDone(block)) return;
    slot.blockDoneMask |= (uint32_t{1} << block);
    ++slot.blocksDone;
    if (slot.parityHeld[block] == 0 || slot.parityIdx == NO_PARITY) return;
    const ShardPlan& plan = slot.plan;
    MissingShards missing;
    const uint32_t count = plan.blockDataShards(block);
    for (uint32_t position = 0; position < count; ++position) {
        if (slot.hasSeen(block + position * plan.blocks)) continue;
        missing.positions[missing.count++] = static_cast<uint8_t>(position);
    }
    const size_t offset = size_t{block} * plan.shardBytes;
    const size_t stride = size_t{plan.blocks} * plan.shardBytes;
    uint8_t* const parityBuf = parityPool_[slot.parityIdx].get();
    rebuildBlock(BlockShards{slot.data.get() + offset, stride, count, parityBuf + offset, stride,
                             slot.rows[block].data(), plan.shardBytes},
                 missing);
    slot.rebuilt = true;
}

void FrameStore::complete(Slot& slot, const uint64_t nowUs) noexcept {
    releaseParity(slot);
    slot.state = State::Complete;
    const uint32_t hostCaptureUs = static_cast<uint32_t>(slot.hostCapture10us) * 10U;
    const uint32_t hostEncodeUs = static_cast<uint32_t>(slot.hostEncode10us) * 10U;
    const uint64_t stagesUs = static_cast<uint64_t>(hostCaptureUs) + hostEncodeUs;
    const bool hasHostStages = slot.hostCapture10us != 0U || slot.hostEncode10us != 0U;
    const uint32_t hostQueueUs = hasHostStages && slot.captureAgeUs > stagesUs
                                     ? static_cast<uint32_t>(slot.captureAgeUs - stagesUs)
                                     : 0U;
    records_[slot.frame % RECORDS] =
        FrameRecord{slot.frame,    slot.packets, slot.firstArrivalUs, nowUs,     slot.captureUs,
                    hostCaptureUs, hostEncodeUs, hostQueueUs,         slot.hdr10};
    ++completed_;
    if (slot.rebuilt) ++repaired_;
    newestCompleted_[completed_ % MAX_TIMINGS] = slot.frame;
}

void FrameStore::raise(const uint32_t through, const uint64_t nowUs) noexcept {
    if (!isNewer32(through, raisedThrough_)) return;
    raisedThrough_ = through;
    if (raiseCount_ == RAISES) {
        raises_[RAISES - 1] = Raise{through, nowUs};
        return;
    }
    raises_[raiseCount_++] = Raise{through, nowUs};
}

void FrameStore::sawIdle(const uint32_t newestFrame, const uint64_t nowUs) noexcept {
    if (isNewer32(newestFrame, highest_)) highest_ = newestFrame;
    raise(newestFrame, nowUs);
}

bool FrameStore::isDecoded(const uint32_t frame) const noexcept {
    if (!holdsReference_ || isNewer32(frame, newestDecoded_)) return false;
    const uint32_t back = newestDecoded_ - frame;
    if (back == 0) return true;
    return back <= DECODED_SPAN && ((decodedBefore_ >> (back - 1)) & 1U) != 0;
}

bool FrameStore::isDecodable(const Slot& slot) const noexcept {
    return slot.state == State::Complete && (slot.keyframe || isDecoded(slot.refFrame));
}

// A frame whose chain ends in one that is settled and was not decoded. The chain is no longer than
// the slots that hold it.
bool FrameStore::canNeverDecode(const Slot& slot) const noexcept {
    const Slot* at = &slot;
    for (size_t step = 0; step < SLOTS; ++step) {
        if (at->keyframe) return false;
        if (!isNewer32(at->refFrame, settled_)) return !isDecoded(at->refFrame);
        at = slotOf(at->refFrame);
        if (at == nullptr) return false;
    }
    return false;
}

uint32_t FrameStore::dropOlderThan(const uint32_t frame) noexcept {
    if (!slots_) return 0;
    uint32_t dropped = 0;
    for (size_t i = 0; i < activeSlots_; ++i) {
        Slot& slot = (*slots_)[i];
        if (!slot.isPending() || !isNewer32(frame, slot.frame)) continue;
        if (slot.state == State::Complete) ++dropped;
        releaseParity(slot);
        slot.state = State::Free;
    }
    return dropped;
}

void FrameStore::handOver(Slot& slot) noexcept {
    const uint32_t skipped = slot.frame - newestDecoded_ - 1;
    const uint32_t droppedWhole = dropOlderThan(slot.frame) + wholeGivenUp_;
    wholeGivenUp_ = 0;
    // Whole frames passed over while the decoder held nothing, or intentionally shed when jumping
    // straight to a newer complete IDR keyframe without any prior gap, were not lost on the way.
    const bool idrCatchUp = slot.keyframe && givenUp_ == 0 && droppedWhole == skipped;
    lost_ += (holdsReference_ && !idrCatchUp) ? skipped : skipped - droppedWhole;
    if (slot.keyframe) {
        decodedBefore_ = 0;
    } else {
        const uint32_t step = slot.frame - newestDecoded_;
        decodedBefore_ = step < DECODED_SPAN ? decodedBefore_ << step : 0;
        if (step <= DECODED_SPAN) decodedBefore_ |= uint64_t{1} << (step - 1);
    }
    newestDecoded_ = slot.frame;
    holdsReference_ = true;
    settled_ = slot.frame;
    if (isNewer32(settled_, lateThrough_)) lateThrough_ = settled_;
    givenUp_ = 0;
    slot.state = State::WithDecoder;
}

bool FrameStore::nextReady(ReadyFrame& out) noexcept {
    if (!slots_) return false;
    // If a newer complete keyframe (IDR) is already waiting, jump directly to it and drop older
    // queued frames so catch-up bursts never decode stale history before the fresh IDR.
    Slot* newestKeyframe = nullptr;
    Slot* next = nullptr;
    for (size_t i = 0; i < activeSlots_; ++i) {
        Slot& slot = (*slots_)[i];
        if (!isDecodable(slot)) continue;
        if (slot.keyframe &&
            (newestKeyframe == nullptr || isNewer32(slot.frame, newestKeyframe->frame))) {
            newestKeyframe = &slot;
        }
        if (next == nullptr || isNewer32(next->frame, slot.frame)) next = &slot;
    }
    if (newestKeyframe != nullptr) next = newestKeyframe;
    if (next == nullptr) return false;
    handOver(*next);
    out = ReadyFrame{next->data.get(),
                     next->plan.frameBytes,
                     next->frame,
                     life_,
                     static_cast<uint8_t>(next - slots_->data()),
                     next->keyframe,
                     next->hdr10};
    return true;
}

void FrameStore::giveBack(const uint8_t slot) noexcept {
    if (slots_ && slot < activeSlots_ && (*slots_)[slot].state == State::WithDecoder) {
        releaseParity((*slots_)[slot]);
        (*slots_)[slot].state = State::Free;
    }
}

void FrameStore::startOver(const uint32_t life) noexcept {
    life_ = life;
    holdsReference_ = false;
    decodedBefore_ = 0;
    givenUp_ = 0;
    if (!slots_) return;
    for (size_t i = 0; i < activeSlots_; ++i) {
        Slot& slot = (*slots_)[i];
        if (slot.state == State::Filling && !slot.keyframe && slot.parityIdx != NO_PARITY) {
            dropSlotParity(slot);
        }
    }
}

bool FrameStore::advanceLate(const uint64_t nowUs) noexcept {
    size_t due = 0;
    while (due < raiseCount_ && raises_[due].atUs + LATE_AFTER_US <= nowUs) ++due;
    if (due == 0) return false;
    const uint32_t from = isNewer32(lateThrough_, settled_) ? lateThrough_ : settled_;
    lateThrough_ = raises_[due - 1].through;
    for (size_t i = due; i < raiseCount_; ++i) raises_[i - due] = raises_[i];
    raiseCount_ -= due;
    uint32_t frame = 0;
    return firstGapIn(from + 1, lateThrough_, frame);
}

uint64_t FrameStore::nextLateUs() const noexcept {
    for (size_t i = 0; i < raiseCount_; ++i) {
        if (isNewer32(raises_[i].through, settled_)) return raises_[i].atUs + LATE_AFTER_US;
    }
    return UINT64_MAX;
}

// Ends at the first frame nothing was seen of, so it looks at no more frames than there are slots.
bool FrameStore::firstGapIn(const uint32_t from, const uint32_t through,
                            uint32_t& frame) const noexcept {
    if (from != through && !isNewer32(through, from)) return false;
    if (!holdsReference_) return firstUnfinishedKeyframeIn(from, through, frame);
    for (uint32_t f = from; !isNewer32(f, through); ++f) {
        const Slot* slot = slotOf(f);
        if (slot != nullptr && (slot->state == State::Complete || canNeverDecode(*slot))) continue;
        frame = f;
        return true;
    }
    return false;
}

bool FrameStore::firstUnfinishedKeyframeIn(const uint32_t from, const uint32_t through,
                                           uint32_t& frame) const noexcept {
    if (!slots_) return false;
    bool isFound = false;
    for (size_t i = 0; i < activeSlots_; ++i) {
        const Slot& slot = (*slots_)[i];
        if (slot.state != State::Filling || !slot.keyframe) continue;
        if (isNewer32(from, slot.frame) || isNewer32(slot.frame, through)) continue;
        if (isFound && isNewer32(slot.frame, frame)) continue;
        frame = slot.frame;
        isFound = true;
    }
    return isFound;
}

bool FrameStore::oldestGap(Gap& out) const noexcept {
    out = Gap{};
    if (givenUp_ != 0) {
        out.frame = givenUp_;
        return true;
    }
    if (!firstGapIn(settled_ + 1, lateThrough_, out.frame)) return false;
    const Slot* slot = slotOf(out.frame);
    if (slot == nullptr) return true;
    out.neededCount = static_cast<uint8_t>(slot->plan.blocks);
    for (uint32_t b = 0; b < slot->plan.blocks; ++b) {
        out.needed[b] = static_cast<uint8_t>(slot->stillNeeded(b));
    }
    return true;
}

const FrameRecord* FrameStore::recordOf(const uint32_t frame) const noexcept {
    const FrameRecord& record = records_[frame % RECORDS];
    return frame != 0 && record.frame == frame ? &record : nullptr;
}

const FrameRecord* FrameStore::recent(const size_t back) const noexcept {
    if (back >= MAX_TIMINGS || back >= completed_) return nullptr;
    return recordOf(newestCompleted_[(completed_ - back) % MAX_TIMINGS]);
}

} // namespace dish_screen
