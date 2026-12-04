// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

internal const val DRIFT_STEP_MS = 2_000L

// The space the dim's block can move in: its frame, less the block's own size.
internal data class DriftRoom(
    val width: Int,
    val height: Int,
)

// A place in the room, from its top left corner.
internal data class DriftPoint(
    val x: Int,
    val y: Int,
)

// Where the block is, and which leg of its walk it is on.
internal data class Drift(
    val at: DriftPoint,
    val leg: Int,
)

// A fraction of the room, kept exact so a leg ends on the same pixel however it is reached.
internal data class LegPlace(
    val numerator: Int,
    val denominator: Int,
)

internal fun driftRoomFor(
    frameWidth: Int,
    frameHeight: Int,
    blockWidth: Int,
    blockHeight: Int,
): DriftRoom {
    val width = (frameWidth - blockWidth).coerceAtLeast(0)
    val height = (frameHeight - blockHeight).coerceAtLeast(0)
    return DriftRoom(width, height)
}

internal fun driftStartIn(
    room: DriftRoom,
    leg: Int,
): Drift {
    val middle = DriftPoint(room.width / 2, room.height / 2)
    return Drift(middle, leg)
}

// The block is laid out in the middle of its room, so its place is drawn as an offset from there.
internal fun offsetFromTheMiddle(
    position: Int,
    room: Int,
): Int = position - room / 2

// The leg's digits in the base, read back to front after the point: the Halton sequence's place.
internal fun legPlace(
    leg: Int,
    base: Int,
): LegPlace {
    val digits =
        generateSequence(leg) { it / base }
            .takeWhile { it > 0 }
            .map { it % base }
            .toList()
    val numerator = digits.fold(0) { place, digit -> place * base + digit }
    val denominator = digits.fold(1) { power, _ -> power * base }
    return LegPlace(numerator, denominator)
}

internal fun legTarget(
    leg: Int,
    room: DriftRoom,
): DriftPoint {
    val across = partOf(room.width, legPlace(leg, ACROSS_BASE))
    val down = partOf(room.height, legPlace(leg, DOWN_BASE))
    return DriftPoint(across, down)
}

private fun partOf(
    room: Int,
    place: LegPlace,
): Int = (room.toLong() * place.numerator / place.denominator).toInt()

internal fun driftAfter(
    drift: Drift,
    room: DriftRoom,
    step: Int,
): Drift {
    val from = insideOf(room, drift.at)
    val isAlreadyAtTheEnd = from == legTarget(drift.leg, room)
    val leg = if (isAlreadyAtTheEnd) drift.leg + 1 else drift.leg
    val end = legTarget(leg, room)
    val at = DriftPoint(stepToward(from.x, end.x, step), stepToward(from.y, end.y, step))
    val hasArrived = at == end
    val nextLeg = if (hasArrived) leg + 1 else leg
    return Drift(at, nextLeg)
}

private fun insideOf(
    room: DriftRoom,
    point: DriftPoint,
): DriftPoint = DriftPoint(point.x.coerceIn(0, room.width), point.y.coerceIn(0, room.height))

private fun stepToward(
    from: Int,
    to: Int,
    step: Int,
): Int = from + (to - from).coerceIn(-step, step)

internal fun firstLegAt(epochMillis: Long): Int {
    val minute = epochMillis / MINUTE_MS
    val minuteOfTheDay = (minute % MINUTES_A_DAY).toInt()
    return minuteOfTheDay + 1
}

private const val ACROSS_BASE = 2
private const val DOWN_BASE = 3
private const val MINUTE_MS = 60_000L
private const val MINUTES_A_DAY = 1_440L
