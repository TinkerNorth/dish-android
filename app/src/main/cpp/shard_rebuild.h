// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

#include "screen_wire.h"

namespace dish_screen {

// Where one block's shards lie in memory. Data shard i of the block is at data + i * dataStride,
// each padded with zeros to shardBytes; the parity shards that arrived are at
// parity + j * parityStride and carry the row numbers in `rows`.
struct BlockShards {
    uint8_t* data = nullptr;
    size_t dataStride = 0;
    uint32_t dataShards = 0;
    uint8_t* parity = nullptr;
    size_t parityStride = 0;
    const uint8_t* rows = nullptr;
    size_t shardBytes = 0;
};

// The positions in a block whose data shard never came.
struct MissingShards {
    std::array<uint8_t, MAX_BLOCK_DATA_SHARDS> positions{};
    uint32_t count = 0;
};

// Rebuilds the missing data shards in their own places from the others and from the first
// `missing.count` parity shards, whose memory it uses up. Takes nothing from the heap.
void rebuildBlock(const BlockShards& block, const MissingShards& missing) noexcept;

} // namespace dish_screen
