// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where the dim's block goes. An OLED pixel lit with the same glyph for hours wears unevenly and
 * shows a ghost, so the block never rests, and over a session it passes through every part of the
 * room the screen leaves it, whatever the screen's shape.
 */
class LowPowerDriftTest {
    @Test
    fun `the room is what the frame leaves around the block`() {
        val room = driftRoomFor(frameWidth = 500, frameHeight = 700, blockWidth = 200, blockHeight = 150)

        assertEquals(DriftRoom(width = 300, height = 550), room)
    }

    @Test
    fun `a block as big as its frame has no room, never less than none`() {
        val room = driftRoomFor(frameWidth = 100, frameHeight = 100, blockWidth = 240, blockHeight = 100)

        assertEquals(DriftRoom(width = 0, height = 0), room)
    }

    @Test
    fun `the block starts in the middle of its room, where the dim first draws it`() {
        val drift = driftStartIn(DriftRoom(width = 300, height = 551), leg = FIRST_LEG)

        assertEquals(DriftPoint(x = 150, y = 275), drift.at)
    }

    @Test
    fun `the offset is measured from the middle of the room`() {
        assertEquals(0, offsetFromTheMiddle(position = 150, room = 300))
        assertEquals(-150, offsetFromTheMiddle(position = 0, room = 300))
        assertEquals(150, offsetFromTheMiddle(position = 300, room = 300))
    }

    @Test
    fun `each new leg ends in the widest gap the earlier legs left, in halves across and thirds down`() {
        val across = (1..4).map { legPlace(it, base = 2) }
        val down = (1..4).map { legPlace(it, base = 3) }

        assertEquals(listOf(LegPlace(1, 2), LegPlace(1, 4), LegPlace(3, 4), LegPlace(1, 8)), across)
        assertEquals(listOf(LegPlace(1, 3), LegPlace(2, 3), LegPlace(1, 9), LegPlace(4, 9)), down)
    }

    @Test
    fun `a leg ends at its place in the room`() {
        val end = legTarget(leg = 1, room = DriftRoom(width = 300, height = 600))

        assertEquals(DriftPoint(x = 150, y = 200), end)
    }

    @Test
    fun `a step moves the block one step toward the end of its leg on each axis`() {
        val room = DriftRoom(width = 300, height = 600)
        val start = Drift(DriftPoint(x = 100, y = 100), leg = 1)

        val next = driftAfter(start, room, step = STEP)

        assertEquals(DriftPoint(x = 100 + STEP, y = 100 + STEP), next.at)
        assertEquals(1, next.leg)
    }

    @Test
    fun `an axis already in line with the end of the leg stays put while the other moves`() {
        val room = DriftRoom(width = 300, height = 600)
        val inLineAcross = Drift(DriftPoint(x = 150, y = 100), leg = 1)

        val next = driftAfter(inLineAcross, room, step = STEP)

        assertEquals(DriftPoint(x = 150, y = 100 + STEP), next.at)
    }

    @Test
    fun `the step that reaches the end of a leg stops on it and sets off on the next leg`() {
        val room = DriftRoom(width = 300, height = 600)
        val nearlyThere = Drift(DriftPoint(x = 148, y = 199), leg = 1)

        val next = driftAfter(nearlyThere, room, step = STEP)

        assertEquals(DriftPoint(x = 150, y = 200), next.at)
        assertEquals(2, next.leg)
    }

    @Test
    fun `a block already at the end of its leg sets off for the next one in the same step`() {
        val room = DriftRoom(width = 300, height = 600)
        val atTheEnd = Drift(legTarget(leg = 1, room), leg = 1)

        val next = driftAfter(atTheEnd, room, step = STEP)

        assertNotEquals(atTheEnd.at, next.at)
        assertEquals(2, next.leg)
    }

    @Test
    fun `a block left outside a room that shrank comes back inside it`() {
        val shrunk = DriftRoom(width = 100, height = 100)
        val outside = Drift(DriftPoint(x = 400, y = -30), leg = 1)

        val next = driftAfter(outside, shrunk, step = STEP)

        assertTrue("x ${next.at.x}", next.at.x in 0..shrunk.width)
        assertTrue("y ${next.at.y}", next.at.y in 0..shrunk.height)
    }

    @Test
    fun `with no room the block stays where it is`() {
        val none = DriftRoom(width = 0, height = 0)

        val next = driftAfter(driftStartIn(none, leg = FIRST_LEG), none, step = STEP)

        assertEquals(DriftPoint(x = 0, y = 0), next.at)
    }

    @Test
    fun `a dim started in another minute sets off on another leg`() {
        val first = firstLegAt(epochMillis = A_MOMENT)
        val aMinuteLater = firstLegAt(epochMillis = A_MOMENT + MINUTE_MS)

        assertNotEquals(first, aMinuteLater)
    }

    @Test
    fun `within one minute every dim sets off on the same leg`() {
        assertEquals(firstLegAt(epochMillis = A_MOMENT), firstLegAt(epochMillis = A_MOMENT + MINUTE_MS - 1))
    }

    @Test
    fun `in any room big enough to move in, the block never rests`() {
        for ((shape, room) in ROOMS) {
            val path = walk(room, firstLeg = FIRST_LEG)

            val rests = path.zipWithNext().count { (before, after) -> before == after }
            assertEquals("rests in $shape", 0, rests)
        }
    }

    @Test
    fun `whatever the room's shape, the block never leaves it`() {
        for ((shape, room) in ROOMS + TINY_ROOMS) {
            val path = walk(room, firstLeg = FIRST_LEG)

            val outside = path.filterNot { isInside(it, room) }
            assertTrue("left $shape at $outside", outside.isEmpty())
        }
    }

    @Test
    fun `whatever the room's shape and the leg it starts on, the block passes through every ninth of it`() {
        for ((shape, room) in ROOMS) {
            for (firstLeg in FIRST_LEGS) {
                val path = walk(room, firstLeg)

                val ninths = path.map { ninthOf(it, room) }.toSet()
                assertEquals("ninths of $shape reached from leg $firstLeg", NINTHS, ninths.size)
            }
        }
    }

    @Test
    fun `in a square room the block reaches the two corners a bounce at a fixed angle from the middle never does`() {
        for ((shape, room) in SQUARE_ROOMS) {
            val path = walk(room, firstLeg = FIRST_LEG)

            val corners = path.map { ninthOf(it, room) }.filter { it in OFF_DIAGONAL_CORNERS }.toSet()
            assertEquals("corners of $shape", OFF_DIAGONAL_CORNERS, corners)
        }
    }

    private fun walk(
        room: DriftRoom,
        firstLeg: Int,
    ): List<DriftPoint> {
        val start = driftStartIn(room, firstLeg)
        val drifts = generateSequence(start) { driftAfter(it, room, STEP) }
        return drifts.take(TWO_HOURS_OF_STEPS).map(Drift::at).toList()
    }

    private fun isInside(
        point: DriftPoint,
        room: DriftRoom,
    ): Boolean {
        val isInsideAcross = point.x in 0..room.width
        val isInsideDown = point.y in 0..room.height
        return isInsideAcross && isInsideDown
    }

    private fun ninthOf(
        point: DriftPoint,
        room: DriftRoom,
    ): Pair<Int, Int> {
        val column = thirdOf(point.x, room.width)
        val row = thirdOf(point.y, room.height)
        return column to row
    }

    private fun thirdOf(
        position: Int,
        room: Int,
    ): Int = minOf(2, position * 3 / (room + 1))

    private companion object {
        const val STEP = 6
        const val FIRST_LEG = 1
        const val NINTHS = 9
        const val MINUTE_MS = 60_000L
        const val A_MOMENT = 1_796_000_040_000L
        const val TWO_HOURS_MS = 7_200_000L
        const val TWO_HOURS_OF_STEPS = (TWO_HOURS_MS / DRIFT_STEP_MS).toInt()

        val SQUARE_ROOMS =
            mapOf(
                "a square" to DriftRoom(width = 600, height = 600),
                "nearly a square" to DriftRoom(width = 430, height = 429),
                "a big square" to DriftRoom(width = 2_400, height = 2_400),
            )

        val ROOMS =
            mapOf(
                "a phone held upright" to DriftRoom(width = 420, height = 1_890),
                "a phone on its side" to DriftRoom(width = 1_890, height = 300),
                "a tablet" to DriftRoom(width = 1_400, height = 1_000),
                "a foldable opened out" to DriftRoom(width = 1_610, height = 1_400),
                "a strip across a split screen" to DriftRoom(width = 2_400, height = 90),
                "a strip down a split screen" to DriftRoom(width = 90, height = 2_400),
            ) + SQUARE_ROOMS

        val TINY_ROOMS =
            mapOf(
                "no room" to DriftRoom(width = 0, height = 0),
                "a pixel across" to DriftRoom(width = 1, height = 0),
                "a few pixels" to DriftRoom(width = 5, height = 3),
            )

        val FIRST_LEGS = listOf(1, 2, 7, 500, 9_999)

        val OFF_DIAGONAL_CORNERS = setOf(0 to 2, 2 to 0)
    }
}
