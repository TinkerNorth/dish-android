// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "media_crypto.h"

#include <gtest/gtest.h>

#include <algorithm>
#include <array>
#include <fstream>
#include <new>
#include <sstream>
#include <string>

#include "screen-vectors/screen_vectors.h"
#include "screen_sender.h"

using dish_screen::Direction;
using dish_screen::MediaCipher;
using dish_screen::MediaKey;
using dish_screen::MediaSeal;
using dish_screen::PairingKey;
using dish_screen::StreamSalt;
using dish_screen::ViewerSalt;
using screen_sender::Bytes;
using screen_sender::fromHex;
using screen_sender::toHex;

namespace {

class MediaCrypto : public ::testing::Test {
  protected:
    static void SetUpTestSuite() { ASSERT_GE(sodium_init(), 0); }
};

template <typename Out> Out filledFrom(const char* hex) {
    const Bytes bytes = fromHex(hex);
    Out out{};
    EXPECT_EQ(bytes.size(), out.size());
    std::copy(bytes.begin(), bytes.end(), out.data());
    return out;
}

MediaKey keyFor(const Direction direction) {
    return dish_screen::deriveMediaKey(filledFrom<PairingKey>(screen_vectors::kPairingKey),
                                       filledFrom<StreamSalt>(screen_vectors::kStreamSalt),
                                       filledFrom<ViewerSalt>(screen_vectors::kViewerSalt),
                                       direction, screen_vectors::kStreamId);
}

bool isAes(const char* aead) { return std::string(aead) == "aes256gcm"; }

MediaCipher cipherOf(const char* aead) {
    return isAes(aead) ? MediaCipher::Aes256Gcm : MediaCipher::ChaCha20Poly1305;
}

} // namespace

TEST_F(MediaCrypto, DerivesTheKeyOfEachDirection) {
    const MediaKey up = keyFor(Direction::Up);
    const MediaKey down = keyFor(Direction::Down);
    EXPECT_EQ(toHex(up.data(), up.size()), screen_vectors::kUpKey);
    EXPECT_EQ(toHex(down.data(), down.size()), screen_vectors::kDownKey);
}

TEST_F(MediaCrypto, NamesAViewerByTheTagOfItsSalt) {
    const auto tag = dish_screen::viewerTagOf(filledFrom<ViewerSalt>(screen_vectors::kViewerSalt));
    EXPECT_EQ(toHex(tag.data(), tag.size()), screen_vectors::kViewerTag);
}

TEST_F(MediaCrypto, ASecretIsWipedWhenItGoes) {
    alignas(MediaKey) std::array<uint8_t, sizeof(MediaKey)> memory{};
    auto* const key = new (memory.data()) MediaKey(keyFor(Direction::Up));
    ASSERT_NE(toHex(memory.data(), memory.size()), std::string(64, '0'));
    key->~MediaKey();
    EXPECT_EQ(toHex(memory.data(), memory.size()), std::string(64, '0'));
}

TEST_F(MediaCrypto, SealsAndOpensEveryVectorDatagram) {
    int checked = 0;
    for (const screen_vectors::Datagram& v : screen_vectors::kDatagrams) {
        if (isAes(v.aead) && !dish_screen::hasHardwareAes()) continue;
        SCOPED_TRACE(std::string(v.name) + " " + v.aead);
        MediaSeal seal;
        ASSERT_TRUE(seal.arm(cipherOf(v.aead), keyFor(v.up ? Direction::Up : Direction::Down),
                             screen_vectors::kStreamId));
        const Bytes inner = fromHex(v.inner);
        Bytes datagram(inner.size() + 28);
        ASSERT_EQ(seal.seal(v.packetNumber, inner.data(), inner.size(), datagram.data()),
                  datagram.size());
        EXPECT_EQ(toHex(datagram), v.datagram);

        uint64_t number = 0;
        ASSERT_TRUE(seal.readHeader(datagram.data(), datagram.size(), number));
        EXPECT_EQ(number, v.packetNumber);
        const uint8_t* opened = nullptr;
        size_t openedLen = 0;
        ASSERT_TRUE(seal.open(datagram.data(), datagram.size(), opened, openedLen));
        EXPECT_EQ(toHex(opened, openedLen), v.inner);
        ++checked;
    }
    EXPECT_GT(checked, 0);
}

TEST_F(MediaCrypto, RefusesWhatWasTouchedAnywhereOrIsForAnotherStream) {
    MediaSeal seal;
    ASSERT_TRUE(seal.arm(MediaCipher::ChaCha20Poly1305, keyFor(Direction::Down), 7));
    const Bytes inner = {6, 1, 0, 0};
    Bytes datagram(inner.size() + 28);
    seal.seal(3, inner.data(), inner.size(), datagram.data());
    const uint8_t* opened = nullptr;
    size_t openedLen = 0;
    for (size_t i = 0; i < datagram.size(); ++i) {
        Bytes touched = datagram;
        touched[i] ^= 0x40;
        EXPECT_FALSE(seal.open(touched.data(), touched.size(), opened, openedLen)) << i;
    }
    for (size_t len = 0; len < datagram.size(); ++len) {
        Bytes cut = datagram;
        EXPECT_FALSE(seal.open(cut.data(), len, opened, openedLen)) << len;
    }
    EXPECT_TRUE(seal.open(datagram.data(), datagram.size(), opened, openedLen));
}

TEST_F(MediaCrypto, ArmsAesOnlyWhereTheProcessorHasIt) {
    MediaSeal seal;
    EXPECT_EQ(seal.arm(MediaCipher::Aes256Gcm, keyFor(Direction::Up), 1),
              dish_screen::hasHardwareAes());
}

#if defined(__linux__) && (defined(__aarch64__) || defined(__x86_64__))
TEST_F(MediaCrypto, FindsTheProcessorsAes) {
    std::ifstream file("/proc/cpuinfo");
    std::stringstream text;
    text << file.rdbuf();
    const bool listed = text.str().find(" aes ") != std::string::npos;
    EXPECT_EQ(dish_screen::hasHardwareAes(), listed);
}
#endif
