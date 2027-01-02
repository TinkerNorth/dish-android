// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include <gtest/gtest.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <deque>
#include <limits>
#include <mutex>
#include <set>
#include <vector>

#include "audio_jitter.h"
#include "gf256.h"
#include "mpmc_ring.h"
#include "prop_gen.h"
#include "replay_window.h"
#include "screen_wire.h"
#include "send_counter.h"
#include "shard_rebuild.h"
#include "spsc_ring.h"

namespace {

// Reference oracle for ReplayWindow over bounded test sequences.
class ReplayWindowOracle {
  public:
    bool mayAccept(const uint64_t n) const {
        if (!any_ || n > highest_) return true;
        if (highest_ - n > dish_screen::ReplayWindow::SPAN) return false;
        return seen_.find(n) == seen_.end();
    }

    void accept(const uint64_t n) {
        if (!any_ || n > highest_) {
            any_ = true;
            highest_ = n;
        }
        seen_.insert(n);
    }

    uint32_t longestGapSince(const uint64_t after) const {
        if (!any_ || after >= highest_) return 0;
        uint64_t start = after + 1;
        if (highest_ - after > dish_screen::ReplayWindow::SPAN) {
            start = highest_ - dish_screen::ReplayWindow::SPAN;
        }
        uint32_t longest = 0;
        uint32_t run = 0;
        for (uint64_t v = start;; ++v) {
            if (seen_.find(v) != seen_.end()) {
                run = 0;
            } else {
                ++run;
                if (run > longest) longest = run;
            }
            if (v == highest_) break;
        }
        return longest;
    }

  private:
    std::set<uint64_t> seen_;
    uint64_t highest_ = 0;
    bool any_ = false;
};

} // namespace

TEST(PropertyStateful, ReplayWindowMatchesOracleAcrossPermutationsAnd64BitJumps) {
    dish_prop::PropGen rng;
    const uint64_t seed = rng.state;

    // 1. Oracle equivalence across 2,500 randomized in-window, duplicate, and big-jump arrivals.
    dish_screen::ReplayWindow win;
    ReplayWindowOracle oracle;
    uint64_t cursor = 1000;
    for (int step = 0; step < 2500; ++step) {
        uint64_t candidate = 0;
        switch (rng.nextRange(6)) {
        case 0: // sequential advance
            cursor += 1 + rng.nextRange(4);
            candidate = cursor;
            break;
        case 1: // out-of-order inside window
            candidate = cursor - rng.nextRange(std::min<uint64_t>(cursor, 512));
            break;
        case 2: // stale below window
            candidate = cursor > dish_screen::ReplayWindow::SPAN + 10
                            ? cursor - dish_screen::ReplayWindow::SPAN - 1 - rng.nextRange(256)
                            : 0;
            break;
        case 3: // exact window boundary
            candidate = cursor >= dish_screen::ReplayWindow::SPAN
                            ? cursor - dish_screen::ReplayWindow::SPAN
                            : 0;
            break;
        case 4: // large jump spanning multiple words (> SPAN/2)
            cursor += 4000 + rng.nextRange(20000);
            candidate = cursor;
            break;
        default: // duplicate of highest
            candidate = win.any() ? win.highest() : 0;
            break;
        }
        const bool expected = oracle.mayAccept(candidate);
        const bool actual = win.mayAccept(candidate);
        ASSERT_EQ(actual, expected) << "seed=" << seed << " step=" << step << " n=" << candidate;
        if (actual) {
            win.accept(candidate);
            oracle.accept(candidate);
            ASSERT_FALSE(win.mayAccept(candidate)) << "seed=" << seed << " step=" << step;
        }
        if (step % 50 == 0 && win.any()) {
            const uint64_t after = win.highest() > 300 ? win.highest() - rng.nextRange(300) : 0;
            ASSERT_EQ(win.longestGapSince(after), oracle.longestGapSince(after))
                << "seed=" << seed << " step=" << step << " after=" << after;
        }
    }

    // 2. UINT64_MAX boundary: anti-replay never wraps or overflows.
    dish_screen::ReplayWindow hi;
    const uint64_t maxU64 = std::numeric_limits<uint64_t>::max();
    ASSERT_TRUE(hi.mayAccept(maxU64 - 5));
    hi.accept(maxU64 - 5);
    ASSERT_FALSE(hi.mayAccept(maxU64 - 5));
    ASSERT_TRUE(hi.mayAccept(maxU64));
    hi.accept(maxU64);
    ASSERT_FALSE(hi.mayAccept(maxU64));
    EXPECT_EQ(hi.highest(), maxU64);
    EXPECT_EQ(hi.longestGapSince(maxU64 - 5), 4U);
    EXPECT_EQ(hi.longestGapSince(maxU64), 0U);
}

TEST(PropertyStateful, ShardRebuildRecoversArbitraryKofNErasuresOver1000Trials) {
    dish_prop::PropGen rng;
    const uint64_t seed = rng.state;

    for (int trial = 0; trial < 1000; ++trial) {
        const uint32_t k = static_cast<uint32_t>(1 + rng.nextRange(24));
        const uint32_t maxParity = std::min<uint32_t>(k, 8);
        const uint32_t pCount = static_cast<uint32_t>(1 + rng.nextRange(maxParity));
        const size_t shardBytes = 1 + rng.nextRange(193);

        // Generate original k data shards.
        std::vector<uint8_t> original(static_cast<size_t>(k) * shardBytes);
        for (uint8_t& b : original) b = rng.nextByte();

        // Pick distinct parity row indices in [0..63].
        std::vector<uint8_t> allRows(64);
        for (size_t i = 0; i < 64; ++i) allRows[i] = static_cast<uint8_t>(i);
        for (size_t i = 0; i < pCount; ++i) {
            const size_t swapIdx = i + rng.nextRange(64 - i);
            std::swap(allRows[i], allRows[swapIdx]);
        }
        std::vector<uint8_t> parityRows(allRows.begin(), allRows.begin() + pCount);

        // Encode Cauchy parity matching shard_rebuild.cpp: point = 255 - row, weight = inv(point ^
        // c).
        std::vector<uint8_t> parity(static_cast<size_t>(pCount) * shardBytes, 0);
        for (uint32_t r = 0; r < pCount; ++r) {
            const uint8_t point = static_cast<uint8_t>(255U - parityRows[r]);
            uint8_t* pDst = parity.data() + static_cast<size_t>(r) * shardBytes;
            for (uint32_t c = 0; c < k; ++c) {
                const uint8_t coeff = dish_gf::inverse(static_cast<uint8_t>(point ^ c));
                dish_gf::addScaled(pDst, original.data() + static_cast<size_t>(c) * shardBytes,
                                   coeff, shardBytes);
            }
        }

        // Erase m in [1..pCount] distinct data shard positions (sorted ascending for rebuildBlock).
        const uint32_t eraseCount = static_cast<uint32_t>(1 + rng.nextRange(pCount));
        std::vector<uint8_t> positions(k);
        for (uint32_t i = 0; i < k; ++i) positions[i] = static_cast<uint8_t>(i);
        for (uint32_t i = 0; i < eraseCount; ++i) {
            const size_t swapIdx = i + rng.nextRange(k - i);
            std::swap(positions[i], positions[swapIdx]);
        }
        std::sort(positions.begin(), positions.begin() + eraseCount);

        std::vector<uint8_t> working = original;
        dish_screen::MissingShards missing{};
        missing.count = eraseCount;
        for (uint32_t i = 0; i < eraseCount; ++i) {
            missing.positions[i] = positions[i];
            std::memset(working.data() + static_cast<size_t>(positions[i]) * shardBytes, 0xEE,
                        shardBytes);
        }

        dish_screen::BlockShards block{};
        block.data = working.data();
        block.dataStride = shardBytes;
        block.dataShards = k;
        block.parity = parity.data();
        block.parityStride = shardBytes;
        block.rows = parityRows.data();
        block.shardBytes = shardBytes;

        dish_screen::rebuildBlock(block, missing);
        ASSERT_EQ(working, original) << "seed=" << seed << " trial=" << trial << " k=" << k
                                     << " erased=" << eraseCount << " bytes=" << shardBytes;
    }
}

TEST(PropertyStateful, AudioJitterWindowPreservesOrderingAndBoundsAcross3000RandomPushes) {
    dish_prop::PropGen rng;
    const uint64_t seed = rng.state;
    dish_audio::AudioJitterWindow jitter;
    uint16_t baseSeq = 0xFFFC; // start near u16 wrap boundary
    bool haveLast = false;
    uint16_t lastEmitted = 0;
    std::array<uint8_t, 64> payload{};

    for (int step = 0; step < 3000; ++step) {
        if (rng.nextRange(200) == 0) {
            jitter.reset();
            EXPECT_FALSE(jitter.primed());
            EXPECT_EQ(jitter.buffered(), 0);
            haveLast = false;
            continue;
        }
        uint16_t seq = baseSeq;
        size_t len = 1 + rng.nextRange(payload.size());
        switch (rng.nextRange(6)) {
        case 0: // in-order
            seq = baseSeq++;
            break;
        case 1: // small forward reorder (+1..+3)
            seq = static_cast<uint16_t>(baseSeq + 1 + rng.nextRange(3));
            break;
        case 2: // late packet (-1..-5)
            seq = static_cast<uint16_t>(baseSeq - 1 - rng.nextRange(5));
            break;
        case 3: // dropout jump (+4..+20)
            baseSeq = static_cast<uint16_t>(baseSeq + 4 + rng.nextRange(17));
            seq = baseSeq++;
            break;
        case 4: // invalid length (0 or > MAX)
            len = rng.nextBool()
                      ? 0
                      : static_cast<size_t>(dish_audio::AUDIO_JITTER_MAX_PACKET_BYTES + 1);
            break;
        default: // duplicate of current base
            seq = baseSeq;
            break;
        }
        payload[0] = static_cast<uint8_t>(seq & 0xFFU);
        payload[1] = static_cast<uint8_t>(seq >> 8U);

        const auto res = jitter.push(seq, payload.data(), len);
        ASSERT_LE(res.count, dish_audio::AUDIO_JITTER_MAX_EVENTS_PER_PUSH)
            << "seed=" << seed << " step=" << step;
        ASSERT_LT(jitter.buffered(), dish_audio::AUDIO_JITTER_WINDOW_FRAMES)
            << "seed=" << seed << " step=" << step;

        for (int i = 0; i < res.count; ++i) {
            const auto& ev = res.events[i];
            if (haveLast) {
                const auto diff = static_cast<int16_t>(ev.seq - lastEmitted);
                ASSERT_GT(diff, 0) << "seed=" << seed << " step=" << step << " prev=" << lastEmitted
                                   << " cur=" << ev.seq;
            }
            if (ev.kind == dish_audio::AudioJitterWindow::Event::Kind::Packet) {
                ASSERT_NE(ev.data, nullptr);
                ASSERT_GT(ev.len, 0U);
            }
            lastEmitted = ev.seq;
            haveLast = true;
        }
    }
}

TEST(PropertyStateful, MpmcAndMpscRingsMatchFifoDequeOracleAcross4000Operations) {
    dish_prop::PropGen rng;
    const uint64_t seed = rng.state;

    // 1. MpmcRing<uint64_t, 16>
    dish_hot::MpmcRing<uint64_t, 16> mpmc;
    std::deque<uint64_t> oracle;
    uint64_t nextVal = 1;
    for (int step = 0; step < 4000; ++step) {
        switch (rng.nextRange(4)) {
        case 0: // tryPush
        case 1: {
            const uint64_t v = nextVal++;
            const bool ok = mpmc.tryPush(v);
            if (oracle.size() < 16) {
                ASSERT_TRUE(ok) << "seed=" << seed << " step=" << step;
                oracle.push_back(v);
            } else {
                ASSERT_FALSE(ok) << "seed=" << seed << " step=" << step;
            }
            break;
        }
        case 2: { // tryPop
            uint64_t out = 0;
            const bool ok = mpmc.tryPop(out);
            if (oracle.empty()) {
                ASSERT_FALSE(ok) << "seed=" << seed << " step=" << step;
            } else {
                ASSERT_TRUE(ok) << "seed=" << seed << " step=" << step;
                ASSERT_EQ(out, oracle.front()) << "seed=" << seed << " step=" << step;
                oracle.pop_front();
            }
            break;
        }
        default: { // pushDroppingOldest
            const uint64_t v = nextVal++;
            const bool wasFull = oracle.size() == 16;
            const uint32_t dropped = mpmc.pushDroppingOldest(v);
            ASSERT_EQ(dropped, wasFull ? 1U : 0U) << "seed=" << seed << " step=" << step;
            if (wasFull) oracle.pop_front();
            oracle.push_back(v);
            break;
        }
        }
        ASSERT_EQ(mpmc.depth(), oracle.size()) << "seed=" << seed << " step=" << step;
        ASSERT_EQ(mpmc.empty(), oracle.empty()) << "seed=" << seed << " step=" << step;
    }

    // 2. MpscRing<uint64_t, 8>
    dish_hot::MpscRing<uint64_t, 8> mpsc;
    std::deque<uint64_t> mpscOracle;
    for (int step = 0; step < 2000; ++step) {
        if (rng.nextBool()) {
            const uint64_t v = nextVal++;
            const bool ok = mpsc.push([v](uint64_t& dst) noexcept { dst = v; });
            if (mpscOracle.size() < 8) {
                ASSERT_TRUE(ok) << "seed=" << seed << " step=" << step;
                mpscOracle.push_back(v);
            } else {
                ASSERT_FALSE(ok) << "seed=" << seed << " step=" << step;
            }
        } else {
            uint64_t out = 0;
            const bool ok = mpsc.consume([&out](const uint64_t& src) noexcept { out = src; });
            if (mpscOracle.empty()) {
                ASSERT_FALSE(ok) << "seed=" << seed << " step=" << step;
            } else {
                ASSERT_TRUE(ok) << "seed=" << seed << " step=" << step;
                ASSERT_EQ(out, mpscOracle.front()) << "seed=" << seed << " step=" << step;
                mpscOracle.pop_front();
            }
        }
        ASSERT_EQ(mpsc.empty(), mpscOracle.empty()) << "seed=" << seed << " step=" << step;
    }
}

TEST(PropertyStateful, SpscRingMatchesFifoOracleForSingleAndBulkOperations) {
    dish_prop::PropGen rng;
    const uint64_t seed = rng.state;
    dish_hot::SpscRing<uint32_t, 32> ring;
    std::deque<uint32_t> oracle;
    uint32_t nextVal = 1;

    for (int step = 0; step < 3000; ++step) {
        switch (rng.nextRange(4)) {
        case 0: { // single tryPush
            const uint32_t v = nextVal++;
            const bool ok = ring.tryPush(v);
            if (oracle.size() < 32) {
                ASSERT_TRUE(ok) << "seed=" << seed << " step=" << step;
                oracle.push_back(v);
            } else {
                ASSERT_FALSE(ok) << "seed=" << seed << " step=" << step;
            }
            break;
        }
        case 1: { // single tryPop
            uint32_t out = 0;
            const bool ok = ring.tryPop(out);
            if (oracle.empty()) {
                ASSERT_FALSE(ok) << "seed=" << seed << " step=" << step;
            } else {
                ASSERT_TRUE(ok) << "seed=" << seed << " step=" << step;
                ASSERT_EQ(out, oracle.front()) << "seed=" << seed << " step=" << step;
                oracle.pop_front();
            }
            break;
        }
        case 2: { // bulk push wrapping around capacity
            const size_t n = 1 + rng.nextRange(12);
            std::vector<uint32_t> batch(n);
            for (size_t i = 0; i < n; ++i) batch[i] = nextVal++;
            const size_t expected = std::min(n, 32 - oracle.size());
            const size_t pushed = ring.push(batch.data(), n);
            ASSERT_EQ(pushed, expected) << "seed=" << seed << " step=" << step;
            for (size_t i = 0; i < pushed; ++i) oracle.push_back(batch[i]);
            break;
        }
        default: { // bulk pop wrapping around capacity
            const size_t n = 1 + rng.nextRange(12);
            std::vector<uint32_t> out(n, 0);
            const size_t expected = std::min(n, oracle.size());
            const size_t popped = ring.pop(out.data(), n);
            ASSERT_EQ(popped, expected) << "seed=" << seed << " step=" << step;
            for (size_t i = 0; i < popped; ++i) {
                ASSERT_EQ(out[i], oracle.front()) << "seed=" << seed << " step=" << step;
                oracle.pop_front();
            }
            break;
        }
        }
        ASSERT_EQ(ring.depth(), oracle.size()) << "seed=" << seed << " step=" << step;
        ASSERT_EQ(ring.empty(), oracle.empty()) << "seed=" << seed << " step=" << step;
    }
}

TEST(PropertyStateful, SendCounterNeverWrapsAndReleasesTurnUponExhaustion) {
    dish_prop::PropGen rng;
    const uint64_t seed = rng.state;
    std::mutex turnMtx;

    for (int trial = 0; trial < 200; ++trial) {
        const uint64_t remaining = rng.nextRange(12);
        const uint64_t start = dish_counter::kCounterMaxWire + 1ULL - remaining;
        std::atomic<uint64_t> counter{start};

        uint64_t expected = start;
        for (uint64_t i = 0; i < remaining; ++i) {
            std::unique_lock<std::mutex> turn;
            uint32_t drawn = 0;
            ASSERT_TRUE(dish_counter::takeTurnAndCounter(turnMtx, counter, turn, &drawn))
                << "seed=" << seed << " trial=" << trial << " i=" << i;
            ASSERT_TRUE(turn.owns_lock());
            ASSERT_EQ(drawn, static_cast<uint32_t>(expected));
            ++expected;
        }

        // Next draws must refuse without wrapping and must release the turn mutex immediately.
        for (int extra = 0; extra < 4; ++extra) {
            std::unique_lock<std::mutex> turn;
            uint32_t drawn = 0xDEADBEEFU;
            ASSERT_FALSE(dish_counter::takeTurnAndCounter(turnMtx, counter, turn, &drawn))
                << "seed=" << seed << " trial=" << trial;
            ASSERT_FALSE(turn.owns_lock());
            ASSERT_EQ(drawn, 0xDEADBEEFU);
            EXPECT_EQ(dish_counter::sendCounterView(counter),
                      static_cast<uint32_t>(dish_counter::kCounterMaxWire));
        }
    }
}
