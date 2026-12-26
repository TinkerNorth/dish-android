// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

#include <sodium.h>

namespace dish_screen {

// Bytes nobody else may learn. Every copy wipes itself when it goes, on whatever path it goes.
template <size_t N> class Secret {
  public:
    static constexpr size_t BYTES = N;

    Secret() noexcept = default;
    Secret(const Secret&) noexcept = default;
    Secret& operator=(const Secret&) noexcept = default;
    ~Secret() { sodium_memzero(bytes_.data(), N); }

    uint8_t* data() noexcept { return bytes_.data(); }
    const uint8_t* data() const noexcept { return bytes_.data(); }
    static constexpr size_t size() noexcept { return N; }

  private:
    std::array<uint8_t, N> bytes_{};
};

} // namespace dish_screen
