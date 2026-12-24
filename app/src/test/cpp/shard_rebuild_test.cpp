// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "shard_rebuild.h"

#include <gtest/gtest.h>

#include <algorithm>
#include <numeric>
#include <random>
#include <string>

#include "gf256.h"
#include "screen-vectors/screen_vectors.h"
#include "screen_sender.h"

using dish_screen::BlockShards;
using dish_screen::MissingShards;
using screen_sender::Bytes;
using screen_sender::fromHex;
using screen_sender::pattern;
using screen_sender::toHex;

namespace {

// A block as the receiver holds it: data shards side by side with holes, parity in arrival order.
struct HeldBlock {
    size_t shardBytes = 0;
    uint32_t dataShards = 0;
    Bytes data;
    Bytes parity;
    Bytes rows;
    MissingShards missing;

    HeldBlock(const std::vector<Bytes>& shards, const std::vector<uint32_t>& lost)
        : shardBytes(shards.front().size()), dataShards(static_cast<uint32_t>(shards.size())) {
        for (const Bytes& shard : shards) data.insert(data.end(), shard.begin(), shard.end());
        for (const uint32_t position : lost) {
            std::fill_n(data.begin() + static_cast<std::ptrdiff_t>(position * shardBytes),
                        shardBytes, uint8_t{0xEE});
            missing.positions[missing.count++] = static_cast<uint8_t>(position);
        }
    }

    void addParity(const uint32_t row, const Bytes& shard) {
        rows.push_back(static_cast<uint8_t>(row));
        parity.insert(parity.end(), shard.begin(), shard.end());
    }

    void rebuild() {
        const BlockShards block{data.data(),   shardBytes,  dataShards, parity.data(),
                                shardBytes, rows.data(), shardBytes};
        dish_screen::rebuildBlock(block, missing);
    }
};

std::vector<Bytes> patternShards(const uint32_t count, const size_t bytes, const uint32_t seed) {
    std::vector<Bytes> shards;
    for (uint32_t p = 0; p < count; ++p) shards.push_back(pattern(bytes, seed + p));
    return shards;
}

Bytes joined(const std::vector<Bytes>& shards) {
    Bytes all;
    for (const Bytes& shard : shards) all.insert(all.end(), shard.begin(), shard.end());
    return all;
}

} // namespace

TEST(Gf256, MultipliesAndInvertsAsTheSlowWayDoes) {
    for (uint32_t a = 0; a < 256; ++a) {
        for (uint32_t b = 0; b < 256; ++b) {
            ASSERT_EQ(dish_gf::mul(static_cast<uint8_t>(a), static_cast<uint8_t>(b)),
                      screen_sender::gfMul(a, b));
        }
        if (a != 0) {
            ASSERT_EQ(dish_gf::inverse(static_cast<uint8_t>(a)), screen_sender::gfInverse(a));
        }
    }
}

TEST(Gf256, TheKernelOfThisBuildAgreesWithThePortableOneAtEveryLengthAndFactor) {
    RecordProperty("kernel", dish_gf::kernelName());
    const Bytes source = pattern(300, 77);
    for (uint32_t factor = 0; factor < 256; ++factor) {
        for (size_t len = 0; len < 70; ++len) {
            for (const size_t offset : {size_t{0}, size_t{1}, size_t{7}}) {
                Bytes fast = pattern(300, 5);
                Bytes portable = fast;
                Bytes slow = fast;
                const auto f = static_cast<uint8_t>(factor);
                dish_gf::addScaled(fast.data() + offset, source.data() + 3, f, len);
                dish_gf::addScaledPortable(portable.data() + offset, source.data() + 3, f, len);
                for (size_t i = 0; i < len; ++i) {
                    slow[offset + i] ^= screen_sender::gfMul(factor, source[3 + i]);
                }
                ASSERT_EQ(fast, slow) << factor << " " << len;
                ASSERT_EQ(portable, slow) << factor << " " << len;
            }
        }
    }
}

TEST(Gf256, RunsTheKernelTheProcessorIsBuiltFor) {
#if defined(__aarch64__)
    EXPECT_STREQ(dish_gf::kernelName(), "neon64");
#elif defined(__x86_64__) && !defined(_MSC_VER)
    EXPECT_STREQ(dish_gf::kernelName(), "ssse3");
#endif
}

TEST(ShardRebuild, EveryVectorParityRowRebuildsAShard) {
    for (const screen_vectors::Parity& v : screen_vectors::kParity) {
        std::vector<Bytes> shards;
        for (const char* hex : v.data) {
            shards.push_back(fromHex(hex));
            shards.back().resize(v.shardSize, 0);
        }
        for (const screen_vectors::ParityRow& row : v.rows) {
            for (uint32_t lost = 0; lost < v.blockDataShards; ++lost) {
                HeldBlock block(shards, {lost});
                block.addParity(row.row, fromHex(row.parity));
                block.rebuild();
                ASSERT_EQ(toHex(block.data), toHex(joined(shards))) << row.row << " " << lost;
            }
        }
    }
}

TEST(ShardRebuild, RebuildsEveryVectorBlock) {
    for (const screen_vectors::Rebuild& v : screen_vectors::kRebuilds) {
        HeldBlock block(patternShards(v.blockDataShards, v.shardSize, v.seed),
                        {v.lostPositions.begin(), v.lostPositions.end()});
        for (const screen_vectors::ParityRow& row : v.parity) {
            block.addParity(row.row, fromHex(row.parity));
        }
        block.rebuild();
        EXPECT_EQ(screen_sender::sha256(block.data), v.dataSha256);
    }
}

TEST(ShardRebuild, AnyShardsAreEnoughWhicheverTheyAre) {
    std::mt19937 random(11);
    for (int round = 0; round < 200; ++round) {
        const uint32_t count = 1 + random() % 128;
        const size_t bytes = 1 + random() % 90;
        const std::vector<Bytes> shards = patternShards(count, bytes, random());
        std::vector<uint32_t> positions(count);
        std::iota(positions.begin(), positions.end(), 0U);
        std::shuffle(positions.begin(), positions.end(), random);
        positions.resize(1 + random() % count);
        std::sort(positions.begin(), positions.end());
        std::vector<uint32_t> rows(256 - count);
        std::iota(rows.begin(), rows.end(), 0U);
        std::shuffle(rows.begin(), rows.end(), random);
        HeldBlock block(shards, positions);
        for (size_t j = 0; j < positions.size(); ++j) {
            block.addParity(rows[j], screen_sender::parityRow(shards, bytes, rows[j]));
        }
        block.rebuild();
        ASSERT_EQ(block.data, joined(shards)) << count << " lost " << positions.size();
    }
}
