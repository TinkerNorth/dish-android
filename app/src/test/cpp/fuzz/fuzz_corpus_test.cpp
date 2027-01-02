// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include <gtest/gtest.h>

#include <algorithm>
#include <cctype>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

#include "fuzz_targets.h"

namespace {

namespace fs = std::filesystem;

std::vector<uint8_t> decodeHexFile(const fs::path& path) {
    std::ifstream in(path);
    EXPECT_TRUE(in.is_open()) << "failed to open corpus file " << path;
    std::vector<uint8_t> bytes;
    std::string line;
    int hi = -1;
    while (std::getline(in, line)) {
        for (const char ch : line) {
            if (ch == '#') break;
            if (std::isspace(static_cast<unsigned char>(ch))) continue;
            int nibble = -1;
            if (ch >= '0' && ch <= '9') {
                nibble = ch - '0';
            } else if (ch >= 'a' && ch <= 'f') {
                nibble = 10 + (ch - 'a');
            } else if (ch >= 'A' && ch <= 'F') {
                nibble = 10 + (ch - 'A');
            } else {
                ADD_FAILURE() << "non-hex character '" << ch << "' in " << path;
                return {};
            }
            if (hi < 0) {
                hi = nibble;
            } else {
                bytes.push_back(static_cast<uint8_t>((hi << 4) | nibble));
                hi = -1;
            }
        }
    }
    EXPECT_EQ(hi, -1) << "odd hex nibble count in " << path;
    return bytes;
}

std::vector<std::vector<uint8_t>> loadCorpus(const std::string& subdir) {
    const fs::path dir = fs::path(DISH_FUZZ_CORPUS_DIR) / subdir;
    EXPECT_TRUE(fs::is_directory(dir)) << "missing corpus directory " << dir;
    std::vector<fs::path> files;
    if (fs::is_directory(dir)) {
        for (const auto& entry : fs::directory_iterator(dir)) {
            if (entry.is_regular_file()) { files.push_back(entry.path()); }
        }
    }
    std::sort(files.begin(), files.end());
    EXPECT_FALSE(files.empty()) << "corpus directory is empty: " << dir;
    std::vector<std::vector<uint8_t>> inputs;
    for (const fs::path& file : files) {
        if (file.extension() == ".hex") {
            inputs.push_back(decodeHexFile(file));
        } else {
            std::ifstream in(file, std::ios::binary);
            inputs.emplace_back(std::istreambuf_iterator<char>(in),
                                std::istreambuf_iterator<char>());
        }
    }
    return inputs;
}

struct XorShift64 {
    uint64_t state;
    uint64_t next() {
        uint64_t x = state;
        x ^= x << 13U;
        x ^= x >> 7U;
        x ^= x << 17U;
        state = x;
        return x;
    }
    uint8_t nextByte() { return static_cast<uint8_t>(next() & 0xFFU); }
    size_t nextRange(const size_t bound) {
        return bound == 0 ? 0 : static_cast<size_t>(next() % bound);
    }
};

std::vector<uint8_t> mutate(const std::vector<uint8_t>& seed, XorShift64& rng,
                            const size_t maxLen) {
    std::vector<uint8_t> out = seed;
    const size_t ops = 1 + rng.nextRange(4);
    for (size_t op = 0; op < ops; ++op) {
        switch (rng.nextRange(5)) {
        case 0: // flip bit
            if (!out.empty()) {
                const size_t idx = rng.nextRange(out.size());
                out[idx] ^= static_cast<uint8_t>(1U << rng.nextRange(8));
            }
            break;
        case 1: // overwrite byte with boundary value
            if (!out.empty()) {
                static constexpr uint8_t kInteresting[] = {0x00, 0x01, 0x7F, 0x80, 0xFE, 0xFF};
                out[rng.nextRange(out.size())] = kInteresting[rng.nextRange(6)];
            }
            break;
        case 2: // truncate
            if (!out.empty()) { out.resize(rng.nextRange(out.size())); }
            break;
        case 3: // append random bytes
            if (out.size() < maxLen) {
                const size_t extra = 1 + rng.nextRange(std::min<size_t>(16, maxLen - out.size()));
                for (size_t i = 0; i < extra; ++i) out.push_back(rng.nextByte());
            }
            break;
        default: // overwrite byte with random value
            if (!out.empty()) {
                out[rng.nextRange(out.size())] = rng.nextByte();
            } else {
                out.push_back(rng.nextByte());
            }
            break;
        }
    }
    return out;
}

} // namespace

TEST(FuzzCorpus, HidDescriptorSeedsAndMutations) {
    const auto seeds = loadCorpus("hid");
    for (const auto& seed : seeds) { dish_fuzz::fuzzHidDescriptor(seed.data(), seed.size()); }
    XorShift64 rng{0xD154'0001ULL};
    for (int i = 0; i < 2500; ++i) {
        const auto& base = seeds[rng.nextRange(seeds.size())];
        const auto mutated = mutate(base, rng, 256);
        dish_fuzz::fuzzHidDescriptor(mutated.data(), mutated.size());
    }
}

TEST(FuzzCorpus, UsbParserSeedsAndMutations) {
    const auto seeds = loadCorpus("usb");
    for (const auto& seed : seeds) { dish_fuzz::fuzzUsbParsers(seed.data(), seed.size()); }
    XorShift64 rng{0xD154'0002ULL};
    for (int i = 0; i < 3000; ++i) {
        const auto& base = seeds[rng.nextRange(seeds.size())];
        const auto mutated = mutate(base, rng, 192);
        dish_fuzz::fuzzUsbParsers(mutated.data(), mutated.size());
    }
}

TEST(FuzzCorpus, ReceiveDatagramSeedsAndMutations) {
    const auto seeds = loadCorpus("wire");
    for (const auto& seed : seeds) { dish_fuzz::fuzzReceiveDatagram(seed.data(), seed.size()); }
    XorShift64 rng{0xD154'0003ULL};
    for (int i = 0; i < 600; ++i) {
        const auto& base = seeds[rng.nextRange(seeds.size())];
        const auto mutated = mutate(base, rng, 512);
        dish_fuzz::fuzzReceiveDatagram(mutated.data(), mutated.size());
    }
}

TEST(FuzzCorpus, MediaLaneSeedsAndMutations) {
    const auto seeds = loadCorpus("media");
    for (const auto& seed : seeds) { dish_fuzz::fuzzMediaLane(seed.data(), seed.size()); }
    XorShift64 rng{0xD154'0004ULL};
    for (int i = 0; i < 3000; ++i) {
        const auto& base = seeds[rng.nextRange(seeds.size())];
        const auto mutated = mutate(base, rng, 4096);
        dish_fuzz::fuzzMediaLane(mutated.data(), mutated.size());
    }
}

TEST(FuzzCorpus, MoonlightMediaSeedsAndMutations) {
    const auto seeds = loadCorpus("moonlight");
    for (const auto& seed : seeds) { dish_fuzz::fuzzMoonlightMedia(seed.data(), seed.size()); }
    XorShift64 rng{0xD154'0005ULL};
    for (int i = 0; i < 3000; ++i) {
        const auto& base = seeds[rng.nextRange(seeds.size())];
        const auto mutated = mutate(base, rng, 2048);
        dish_fuzz::fuzzMoonlightMedia(mutated.data(), mutated.size());
    }
}
