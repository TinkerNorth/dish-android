// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "shard_rebuild.h"

#include <cstring>

#include "gf256.h"

namespace dish_screen {

namespace {

constexpr uint32_t LAST_POINT = 255;

constexpr uint8_t pointOf(const uint8_t row) noexcept {
    return static_cast<uint8_t>(LAST_POINT - row);
}

// The weight of data shard `position` in the parity whose point is `point`.
constexpr uint8_t weightOf(const uint8_t point, const uint32_t position) noexcept {
    return dish_gf::inverse(static_cast<uint8_t>(point ^ position));
}

using Weights = std::array<uint8_t, MAX_BLOCK_DATA_SHARDS>;

// The two halves of every entry of the inverse of a Cauchy matrix. With x the points of the parity
// shards used and y the missing positions, the entry that says how much of parity j goes into
// missing shard i is
//   rowTerm[j] * columnTerm[i] / (x_j + y_i), where
//   rowTerm[j]    = PROD over k of (x_j + y_k) / PROD over k != j of (x_j + x_k)
//   columnTerm[i] = PROD over k of (x_k + y_i) / PROD over k != i of (y_i + y_k)
// so m missing shards cost m * m multiplications rather than an elimination.
struct InverseTerms {
    Weights row{};
    Weights column{};
};

uint8_t termOf(const uint8_t own, const uint32_t self, const uint8_t* same, const uint8_t* other,
               const uint32_t count) noexcept {
    uint8_t above = 1;
    uint8_t below = 1;
    for (uint32_t k = 0; k < count; ++k) {
        above = dish_gf::mul(above, static_cast<uint8_t>(own ^ other[k]));
        if (k != self) below = dish_gf::mul(below, static_cast<uint8_t>(own ^ same[k]));
    }
    return dish_gf::mul(above, dish_gf::inverse(below));
}

InverseTerms inverseTerms(const Weights& points, const MissingShards& missing) noexcept {
    InverseTerms terms;
    const uint8_t* positions = missing.positions.data();
    for (uint32_t i = 0; i < missing.count; ++i) {
        terms.row[i] = termOf(points[i], i, points.data(), positions, missing.count);
        terms.column[i] = termOf(positions[i], i, positions, points.data(), missing.count);
    }
    return terms;
}

// Takes the shards that did arrive out of each parity, leaving what the missing ones put in.
void removeKnownShards(const BlockShards& block, const Weights& points,
                       const MissingShards& missing) noexcept {
    uint32_t nextMissing = 0;
    for (uint32_t position = 0; position < block.dataShards; ++position) {
        if (nextMissing < missing.count && missing.positions[nextMissing] == position) {
            ++nextMissing;
            continue;
        }
        const uint8_t* shard = block.data + position * block.dataStride;
        for (uint32_t j = 0; j < missing.count; ++j) {
            dish_gf::addScaled(block.parity + j * block.parityStride, shard,
                               weightOf(points[j], position), block.shardBytes);
        }
    }
}

} // namespace

void rebuildBlock(const BlockShards& block, const MissingShards& missing) noexcept {
    Weights points{};
    for (uint32_t j = 0; j < missing.count; ++j) points[j] = pointOf(block.rows[j]);
    removeKnownShards(block, points, missing);
    const InverseTerms terms = inverseTerms(points, missing);
    for (uint32_t i = 0; i < missing.count; ++i) {
        const uint8_t position = missing.positions[i];
        uint8_t* shard = block.data + position * block.dataStride;
        std::memset(shard, 0, block.shardBytes);
        for (uint32_t j = 0; j < missing.count; ++j) {
            const uint8_t scale = dish_gf::mul(terms.row[j], terms.column[i]);
            dish_gf::addScaled(shard, block.parity + j * block.parityStride,
                               dish_gf::mul(scale, weightOf(points[j], position)),
                               block.shardBytes);
        }
    }
}

} // namespace dish_screen
