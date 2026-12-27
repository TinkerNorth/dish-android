// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "cursor_mailbox.h"
#include "gf256.h"
#include "screen_wire.h"
#include "wire_encoders.h"

#include <gtest/gtest.h>

#include <array>
#include <cstdint>
#include <vector>

TEST(Protocol7Wire, EncodesPointerV7AndAllDesktopOpcodesWithoutCollidingWithScreenState) {
    EXPECT_EQ(dish_wire::MSG_SCREEN_STATE, 0x0018U);
    EXPECT_EQ(dish_wire::MSG_KEYBOARD, 0x0019U);
    EXPECT_EQ(dish_wire::MSG_TEXT, 0x001AU);
    EXPECT_EQ(dish_wire::MSG_POINTER_ABS, 0x001BU);
    EXPECT_EQ(dish_wire::MSG_POINTER_REL, 0x001CU);
    EXPECT_EQ(dish_wire::MSG_TOUCH, 0x001DU);
    EXPECT_EQ(dish_wire::MSG_PEN, 0x001EU);
    EXPECT_EQ(dish_wire::MSG_CLIPBOARD, 0x001FU);
    EXPECT_EQ(dish_wire::MSG_SESSION_MODE, 0x0020U);

    uint8_t ptr[dish_wire::POINTER_V7_PAYLOAD_BYTES]{};
    dish_wire::encodePointerPayloadV7(ptr, true, false, true, false, false, 7, 100, -200, 0, 0, 0,
                                      5000U, -120, 240, 999999U);
    EXPECT_EQ(static_cast<int16_t>(dish_bits::loadLe16(ptr + 16)), -120);
    EXPECT_EQ(static_cast<int16_t>(dish_bits::loadLe16(ptr + 18)), 240);
    EXPECT_EQ(dish_bits::loadLe32(ptr + 20), 999999U);

    uint8_t modeBuf[dish_wire::SESSION_MODE_PAYLOAD_BYTES]{};
    const dish_wire::SessionModePayload modeIn{dish_wire::SESSION_MODE_GAME, 2, 0x0003, 0x12345678U};
    dish_wire::encodeSessionModePayload(modeBuf, modeIn);
    const dish_wire::SessionModePayload modeOut = dish_wire::decodeSessionModePayload(modeBuf);
    EXPECT_EQ(modeOut.mode, dish_wire::SESSION_MODE_GAME);
    EXPECT_EQ(modeOut.reason, 2U);
    EXPECT_EQ(modeOut.flags, 0x0003U);
    EXPECT_EQ(modeOut.screenEpoch, 0x12345678U);
}

TEST(Protocol7Wire, CursorMailboxHandlesStandardShapeAndChunkedRgbaBitmap) {
    dish_screen::CursorMailbox box;

    // Standard shape packet (13 bytes, CURSOR_STANDARD_SHAPE = 0x04).
    std::array<uint8_t, 13> stdPkt{};
    stdPkt[0] = dish_screen::KIND_CURSOR;
    stdPkt[1] = dish_screen::CURSOR_VISIBLE | dish_screen::CURSOR_STANDARD_SHAPE;
    dish_bits::storeBe16(stdPkt.data() + 2, 3);
    dish_bits::storeBe16(stdPkt.data() + 4, 640);
    dish_bits::storeBe16(stdPkt.data() + 6, 360);
    dish_bits::storeBe16(stdPkt.data() + 8, 1);
    dish_bits::storeBe16(stdPkt.data() + 10, 2);
    stdPkt[12] = 5; // Hand cursor
    dish_screen::CursorHeader h1;
    ASSERT_TRUE(dish_screen::decodeCursor(stdPkt.data(), stdPkt.size(), h1));
    box.onPacket(h1);
    const dish_screen::CursorSnapshot s1 = box.read();
    EXPECT_TRUE(s1.visible);
    EXPECT_TRUE(s1.standardShape);
    EXPECT_EQ(s1.standardShapeId, 5U);
    EXPECT_EQ(s1.x, 640);
    EXPECT_EQ(s1.y, 360);

    // Custom 2x2 RGBA32 bitmap (16 bytes) across 2 chunks.
    std::array<uint8_t, 20 + 8> c0{};
    c0[0] = dish_screen::KIND_CURSOR;
    c0[1] = dish_screen::CURSOR_VISIBLE | dish_screen::CURSOR_HAS_SHAPE;
    dish_bits::storeBe16(c0.data() + 2, 4);
    dish_bits::storeBe16(c0.data() + 4, 100);
    dish_bits::storeBe16(c0.data() + 6, 200);
    dish_bits::storeBe16(c0.data() + 8, 0);
    dish_bits::storeBe16(c0.data() + 10, 0);
    dish_bits::storeBe16(c0.data() + 12, 2);
    dish_bits::storeBe16(c0.data() + 14, 2);
    c0[16] = 0; // chunkIdx
    c0[17] = 2; // chunkTotal
    for (size_t i = 0; i < 8; ++i) c0[18 + i] = static_cast<uint8_t>(0x10 + i);
    dish_screen::CursorHeader h2;
    ASSERT_TRUE(dish_screen::decodeCursor(c0.data(), 18 + 8, h2));
    box.onPacket(h2);

    std::array<uint8_t, 20 + 8> c1 = c0;
    c1[16] = 1; // chunkIdx
    for (size_t i = 0; i < 8; ++i) c1[18 + i] = static_cast<uint8_t>(0x20 + i);
    dish_screen::CursorHeader h3;
    ASSERT_TRUE(dish_screen::decodeCursor(c1.data(), 18 + 8, h3));
    box.onPacket(h3);

    std::array<uint8_t, 64> rgba{};
    const dish_screen::CursorSnapshot s2 = box.read(rgba.data(), rgba.size());
    EXPECT_TRUE(s2.visible);
    EXPECT_FALSE(s2.standardShape);
    EXPECT_EQ(s2.shapeGen, 4U);
    EXPECT_EQ(s2.width, 2U);
    EXPECT_EQ(s2.height, 2U);
    EXPECT_EQ(s2.rgbaBytes, 16U);
    EXPECT_EQ(rgba[0], 0x10U);
    EXPECT_EQ(rgba[8], 0x20U);
}

TEST(Protocol7Wire, Gf256XorAndUnrolledAddScaledMatchScalar) {
    constexpr size_t N = 131; // Exercises 64B unroll, 16B tail, and 3B scalar tail.
    std::array<uint8_t, N> src{};
    std::array<uint8_t, N> dstXor{};
    std::array<uint8_t, N> dstMul{};
    std::array<uint8_t, N> refXor{};
    std::array<uint8_t, N> refMul{};
    for (size_t i = 0; i < N; ++i) {
        src[i] = static_cast<uint8_t>((i * 37 + 11) & 0xFFU);
        dstXor[i] = refXor[i] = static_cast<uint8_t>((i * 13 + 7) & 0xFFU);
        dstMul[i] = refMul[i] = dstXor[i];
        refXor[i] ^= src[i];
        refMul[i] ^= dish_gf::mul(src[i], 0xA7);
    }
    dish_gf::addScaled(dstXor.data(), src.data(), 1, N);
    dish_gf::addScaled(dstMul.data(), src.data(), 0xA7, N);
    EXPECT_EQ(dstXor, refXor);
    EXPECT_EQ(dstMul, refMul);
}
