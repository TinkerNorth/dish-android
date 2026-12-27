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

    // Position-only update keeps the published RGBA intact and skipRgbaIfShapeGen avoids copy.
    std::array<uint8_t, 12> posOnly{};
    posOnly[0] = dish_screen::KIND_CURSOR;
    posOnly[1] = dish_screen::CURSOR_VISIBLE;
    dish_bits::storeBe16(posOnly.data() + 2, 4);
    dish_bits::storeBe16(posOnly.data() + 4, 300);
    dish_bits::storeBe16(posOnly.data() + 6, 400);
    dish_screen::CursorHeader hPos;
    ASSERT_TRUE(dish_screen::decodeCursor(posOnly.data(), posOnly.size(), hPos));
    box.onPacket(hPos);

    std::array<uint8_t, 64> sentinel{};
    sentinel.fill(0xAA);
    const dish_screen::CursorSnapshot s3 =
        box.read(sentinel.data(), sentinel.size(), s2.updateSeq, static_cast<int32_t>(s2.shapeGen));
    EXPECT_EQ(s3.x, 300);
    EXPECT_EQ(s3.y, 400);
    EXPECT_EQ(s3.rgbaBytes, 16U);
    EXPECT_EQ(sentinel[0], 0xAAU); // Skipped RGBA copy because shapeGen matched.

    // Out-of-order short trailing chunk (chunk 1 of 4B arrives BEFORE chunk 0 of 12B) must
    // reassemble cleanly without corrupting offsets, and small rgbaCap clamps safely.
    std::array<uint8_t, 18 + 4> shortTail{};
    shortTail[0] = dish_screen::KIND_CURSOR;
    shortTail[1] = dish_screen::CURSOR_VISIBLE | dish_screen::CURSOR_HAS_SHAPE;
    dish_bits::storeBe16(shortTail.data() + 2, 5);
    dish_bits::storeBe16(shortTail.data() + 4, 50);
    dish_bits::storeBe16(shortTail.data() + 6, 60);
    dish_bits::storeBe16(shortTail.data() + 12, 2);
    dish_bits::storeBe16(shortTail.data() + 14, 2);
    shortTail[16] = 1; // trailing chunk FIRST
    shortTail[17] = 2;
    for (size_t i = 0; i < 4; ++i) shortTail[18 + i] = static_cast<uint8_t>(0xA0 + i);
    dish_screen::CursorHeader hTail;
    ASSERT_TRUE(dish_screen::decodeCursor(shortTail.data(), shortTail.size(), hTail));
    box.onPacket(hTail);

    std::array<uint8_t, 18 + 12> headChunk{};
    headChunk[0] = dish_screen::KIND_CURSOR;
    headChunk[1] = dish_screen::CURSOR_VISIBLE | dish_screen::CURSOR_HAS_SHAPE;
    dish_bits::storeBe16(headChunk.data() + 2, 5);
    dish_bits::storeBe16(headChunk.data() + 4, 50);
    dish_bits::storeBe16(headChunk.data() + 6, 60);
    dish_bits::storeBe16(headChunk.data() + 12, 2);
    dish_bits::storeBe16(headChunk.data() + 14, 2);
    headChunk[16] = 0;
    headChunk[17] = 2;
    for (size_t i = 0; i < 12; ++i) headChunk[18 + i] = static_cast<uint8_t>(0x30 + i);
    dish_screen::CursorHeader hHead;
    ASSERT_TRUE(dish_screen::decodeCursor(headChunk.data(), headChunk.size(), hHead));
    box.onPacket(hHead);

    std::array<uint8_t, 64> outOoo{};
    const dish_screen::CursorSnapshot s4 = box.read(outOoo.data(), outOoo.size());
    EXPECT_EQ(s4.shapeGen, 5U);
    EXPECT_EQ(s4.rgbaBytes, 16U);
    EXPECT_EQ(outOoo[0], 0x30U);
    EXPECT_EQ(outOoo[11], 0x3BU);
    EXPECT_EQ(outOoo[12], 0xA0U);
    EXPECT_EQ(outOoo[15], 0xA3U);

    // Undersized output buffer clamps safely without overflow.
    std::array<uint8_t, 8> tiny{};
    tiny.fill(0x55);
    const dish_screen::CursorSnapshot s5 = box.read(tiny.data(), 4);
    EXPECT_EQ(s5.rgbaBytes, 16U);
    EXPECT_EQ(tiny[0], 0x30U);
    EXPECT_EQ(tiny[3], 0x33U);
    EXPECT_EQ(tiny[4], 0x55U);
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
