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

TEST(Protocol7Wire, MatchesAll11CanonicalCrossRepoGoldenHexVectors) {
    auto frameInner = [](uint16_t msgType, const uint8_t* payload, size_t len) {
        std::vector<uint8_t> out(dish_wire::INNER_HEADER_BYTES + len);
        dish_bits::storeBe16(out.data(), msgType);
        dish_bits::storeBe16(out.data() + 2, static_cast<uint16_t>(len));
        for (size_t i = 0; i < len; ++i) out[4 + i] = payload[i];
        return out;
    };

    // 1. 0x0019 MSG_KEYBOARD (14 B)
    uint8_t kb[dish_wire::KEYBOARD_PAYLOAD_BYTES]{};
    dish_wire::encodeKeyboardPayload(kb, 0x0006, 0x01, 0x01, 42, 0x01020304U);
    EXPECT_EQ(frameInner(dish_wire::MSG_KEYBOARD, kb, sizeof(kb)),
              (std::vector<uint8_t>{0x00, 0x19, 0x00, 0x0A, 0x06, 0x00, 0x01, 0x01, 0x2A, 0x00,
                                    0x04, 0x03, 0x02, 0x01}));

    // 2. 0x001A MSG_TEXT (10 B)
    uint8_t txt[16]{};
    const uint8_t hi[2] = {'H', 'i'};
    const size_t txtLen = dish_wire::encodeTextPayload(txt, 7, hi, sizeof(hi));
    EXPECT_EQ(frameInner(dish_wire::MSG_TEXT, txt, txtLen),
              (std::vector<uint8_t>{0x00, 0x1A, 0x00, 0x06, 0x07, 0x00, 0x02, 0x00, 0x48, 0x69}));

    // 3. 0x001B MSG_POINTER_ABS (20 B)
    uint8_t pAbs[dish_wire::POINTER_ABS_PAYLOAD_BYTES]{};
    dish_wire::encodePointerAbsPayload(pAbs, 0x8000, 0x4000, 0x01, 0x07, -120, 60, 5, 100000U);
    EXPECT_EQ(frameInner(dish_wire::MSG_POINTER_ABS, pAbs, sizeof(pAbs)),
              (std::vector<uint8_t>{0x00, 0x1B, 0x00, 0x10, 0x00, 0x80, 0x00, 0x40, 0x01, 0x07,
                                    0x88, 0xFF, 0x3C, 0x00, 0x05, 0x00, 0xA0, 0x86, 0x01, 0x00}));

    // 4. 0x001C MSG_POINTER_REL (18 B)
    uint8_t pRel[dish_wire::POINTER_REL_PAYLOAD_BYTES]{};
    dish_wire::encodePointerRelPayload(pRel, -15, 24, 0x02, 0x03, 120, -60, 1000000U);
    EXPECT_EQ(frameInner(dish_wire::MSG_POINTER_REL, pRel, sizeof(pRel)),
              (std::vector<uint8_t>{0x00, 0x1C, 0x00, 0x0E, 0xF1, 0xFF, 0x18, 0x00, 0x02, 0x03,
                                    0x78, 0x00, 0xC4, 0xFF, 0x40, 0x42, 0x0F, 0x00}));

    // 5. 0x001D MSG_TOUCH (22 B)
    uint8_t touch[32]{};
    dish_wire::TouchContactWire tc{};
    tc.pointerId = 1;
    tc.eventType = 1;
    tc.rotationDeg = 0xFF;
    tc.normX = 0x4000;
    tc.normY = 0x8000;
    tc.pressure = 0xFFFF;
    tc.contactRadius = 20;
    const size_t touchLen = dish_wire::encodeTouchPayload(touch, 0x00, &tc, 1);
    EXPECT_EQ(frameInner(dish_wire::MSG_TOUCH, touch, touchLen),
              (std::vector<uint8_t>{0x00, 0x1D, 0x00, 0x12, 0x01, 0x00, 0x00, 0x00, 0x01, 0x00,
                                    0x00, 0x00, 0x01, 0xFF, 0x00, 0x40, 0x00, 0x80, 0xFF, 0xFF,
                                    0x14, 0x00}));

    // 6. 0x001E MSG_PEN (22 B)
    uint8_t pen[dish_wire::PEN_PAYLOAD_BYTES]{};
    dish_wire::encodePenPayload(pen, 2, 0x11, 0x2000, 0x6000, 0x8000, -30, 45, 180, 1000U);
    EXPECT_EQ(frameInner(dish_wire::MSG_PEN, pen, sizeof(pen)),
              (std::vector<uint8_t>{0x00, 0x1E, 0x00, 0x12, 0x02, 0x11, 0x00, 0x20, 0x00, 0x60,
                                    0x00, 0x80, 0xE2, 0xFF, 0x2D, 0x00, 0xB4, 0x00, 0xE8, 0x03,
                                    0x00, 0x00}));

    // 7. 0x001F MSG_CLIPBOARD (16 B)
    uint8_t clip[32]{};
    const uint8_t okBytes[2] = {'O', 'K'};
    const size_t clipLen =
        dish_wire::encodeClipboardPayload(clip, 0x11223344U, 0, 1, 0, 0, okBytes, sizeof(okBytes));
    EXPECT_EQ(frameInner(dish_wire::MSG_CLIPBOARD, clip, clipLen),
              (std::vector<uint8_t>{0x00, 0x1F, 0x00, 0x0C, 0x11, 0x22, 0x33, 0x44, 0x00, 0x00,
                                    0x00, 0x01, 0x00, 0x00, 0x4F, 0x4B}));

    // 8. 0x0020 MSG_SESSION_MODE (12 B)
    uint8_t sm[dish_wire::SESSION_MODE_PAYLOAD_BYTES]{};
    dish_wire::encodeSessionModePayload(sm, dish_wire::SessionModePayload{1, 2, 3, 42U});
    EXPECT_EQ(frameInner(dish_wire::MSG_SESSION_MODE, sm, sizeof(sm)),
              (std::vector<uint8_t>{0x00, 0x20, 0x00, 0x08, 0x01, 0x02, 0x00, 0x03, 0x00, 0x00,
                                    0x00, 0x2A}));

    // 9. MediaKind::Cursor 0x07 Pos (12 B)
    const std::array<uint8_t, 12> curPos{0x07, 0x01, 0x00, 0x03, 0x03, 0xC0,
                                         0x02, 0x1C, 0x00, 0x00, 0x00, 0x00};
    dish_screen::CursorHeader hPos{};
    ASSERT_TRUE(dish_screen::decodeCursor(curPos.data(), curPos.size(), hPos));
    EXPECT_TRUE(hPos.visible);
    EXPECT_FALSE(hPos.hasShape);
    EXPECT_FALSE(hPos.standardShape);
    EXPECT_EQ(hPos.shapeGen, 3U);
    EXPECT_EQ(hPos.x, 960);
    EXPECT_EQ(hPos.y, 540);
    EXPECT_EQ(hPos.hotspotX, 0U);
    EXPECT_EQ(hPos.hotspotY, 0U);

    // 10. MediaKind::Cursor 0x07 Std (13 B)
    const std::array<uint8_t, 13> curStd{0x07, 0x05, 0x00, 0x04, 0xFF, 0xF6, 0x00,
                                         0x14, 0x00, 0x04, 0x00, 0x08, 0x02};
    dish_screen::CursorHeader hStd{};
    ASSERT_TRUE(dish_screen::decodeCursor(curStd.data(), curStd.size(), hStd));
    EXPECT_TRUE(hStd.visible);
    EXPECT_FALSE(hStd.hasShape);
    EXPECT_TRUE(hStd.standardShape);
    EXPECT_EQ(hStd.shapeGen, 4U);
    EXPECT_EQ(hStd.x, -10);
    EXPECT_EQ(hStd.y, 20);
    EXPECT_EQ(hStd.hotspotX, 4U);
    EXPECT_EQ(hStd.hotspotY, 8U);
    EXPECT_EQ(hStd.standardShapeId, 2U);

    // 11. MediaKind::Cursor 0x07 Shape (22 B)
    const std::array<uint8_t, 22> curShape{0x07, 0x03, 0x00, 0x05, 0x00, 0x64, 0x00, 0xC8,
                                           0x00, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01,
                                           0x00, 0x01, 0x4F, 0xE3, 0xFF, 0xFF};
    dish_screen::CursorHeader hShape{};
    ASSERT_TRUE(dish_screen::decodeCursor(curShape.data(), curShape.size(), hShape));
    EXPECT_TRUE(hShape.visible);
    EXPECT_TRUE(hShape.hasShape);
    EXPECT_FALSE(hShape.standardShape);
    EXPECT_EQ(hShape.shapeGen, 5U);
    EXPECT_EQ(hShape.x, 100);
    EXPECT_EQ(hShape.y, 200);
    EXPECT_EQ(hShape.width, 1U);
    EXPECT_EQ(hShape.height, 1U);
    EXPECT_EQ(hShape.chunkIdx, 0U);
    EXPECT_EQ(hShape.chunkTotal, 1U);
    ASSERT_EQ(hShape.shapeLen, 4U);
    ASSERT_NE(hShape.shapeBytes, nullptr);
    EXPECT_EQ(hShape.shapeBytes[0], 0x4FU);
    EXPECT_EQ(hShape.shapeBytes[1], 0xE3U);
    EXPECT_EQ(hShape.shapeBytes[2], 0xFFU);
    EXPECT_EQ(hShape.shapeBytes[3], 0xFFU);
}
