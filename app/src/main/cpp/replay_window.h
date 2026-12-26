// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

namespace dish_screen {

// Which packet numbers of one direction were accepted: the highest, and a bit for each of the
// 16,384 below it. A number is marked only once its tag verified, so a forged datagram moves
// nothing.
class ReplayWindow {
  public:
    static constexpr uint64_t SPAN = 16384;

    // Whether a datagram numbered so could still be new.
    bool mayAccept(const uint64_t number) const noexcept {
        if (!any_ || number > highest_) return true;
        if (highest_ - number > SPAN) return false;
        return !isMarked(number);
    }

    void accept(const uint64_t number) noexcept {
        if (!any_) {
            any_ = true;
            highest_ = number;
        } else if (number > highest_) {
            forgetBetween(highest_, number);
            highest_ = number;
        }
        words_[wordOf(number)] |= bitOf(number);
    }

    bool any() const noexcept { return any_; }
    uint64_t highest() const noexcept { return highest_; }

    // The longest run of numbers in (after, highest] that never arrived. What lies below the window
    // is not looked at.
    uint32_t longestGapSince(const uint64_t after) const noexcept {
        if (!any_ || after >= highest_) return 0;
        uint64_t number = after + 1;
        if (highest_ - after > SPAN) number = highest_ - SPAN;
        uint32_t longest = 0;
        uint32_t run = 0;
        while (true) {
            const bool isWordStart = (number % WORD_BITS) == 0;
            if (isWordStart && highest_ - number >= WORD_BITS) {
                const uint64_t word = words_[wordOf(number)];
                if (word == ~uint64_t{0}) {
                    run = 0;
                    number += WORD_BITS;
                    continue;
                }
            }
            run = isMarked(number) ? 0 : run + 1;
            if (run > longest) longest = run;
            if (number == highest_) break;
            ++number;
        }
        return longest;
    }

  private:
    static constexpr uint64_t WORD_BITS = 64;
    // Twice the span, so the word being filled never holds a number still in reach.
    static constexpr size_t WORDS = SPAN / WORD_BITS * 2;

    static constexpr size_t wordOf(const uint64_t number) noexcept {
        return static_cast<size_t>((number / WORD_BITS) % WORDS);
    }
    static constexpr uint64_t bitOf(const uint64_t number) noexcept {
        return uint64_t{1} << (number % WORD_BITS);
    }
    bool isMarked(const uint64_t number) const noexcept {
        return (words_[wordOf(number)] & bitOf(number)) != 0;
    }
    // Every word the window moves into starts empty.
    void forgetBetween(const uint64_t from, const uint64_t to) noexcept {
        const uint64_t firstWord = from / WORD_BITS + 1;
        const uint64_t lastWord = to / WORD_BITS;
        if (lastWord < firstWord) return;
        if (lastWord - firstWord >= WORDS) {
            words_.fill(0);
            return;
        }
        for (uint64_t w = firstWord; w <= lastWord; ++w) words_[static_cast<size_t>(w % WORDS)] = 0;
    }

    std::array<uint64_t, WORDS> words_{};
    uint64_t highest_ = 0;
    bool any_ = false;
};

} // namespace dish_screen
