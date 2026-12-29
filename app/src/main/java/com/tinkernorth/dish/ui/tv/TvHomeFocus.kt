// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.tv

import androidx.compose.runtime.Immutable

/**
 * Pure TV Home focus model and Play pill menu focus retention (`dish-design/model/home.py`, D-92).
 */
@Immutable
data class TvLaneTileSpec(
    val id: String,
    val name: String,
    val isAllApps: Boolean,
    val enabled: Boolean,
)

@Immutable
enum class TvLaneActionKind {
    FIX,
    STOP,
}

@Immutable
data class TvLaneFocusSpec(
    val id: String,
    val tiles: List<TvLaneTileSpec>,
    val hasFix: Boolean,
    val hasStop: Boolean = false,
)

@Immutable
sealed interface TvHomeFocusTarget {
    data object Primer : TvHomeFocusTarget

    data object EmptyAction : TvHomeFocusTarget

    @Immutable
    data class LaneHeader(
        val laneId: String,
    ) : TvHomeFocusTarget

    @Immutable
    data class LaneTile(
        val laneId: String,
        val tileIndex: Int,
        val tileId: String,
    ) : TvHomeFocusTarget

    @Immutable
    data class LaneAction(
        val laneId: String,
        val kind: TvLaneActionKind,
    ) : TvHomeFocusTarget

    @Immutable
    data class BindingCard(
        val slotId: String,
    ) : TvHomeFocusTarget

    @Immutable
    data class ControllerCard(
        val slotId: String,
    ) : TvHomeFocusTarget
}

/**
 * Focus walk order inside one lane: header -> tiles left-to-right (disabled tiles keep their
 * place so they can explain why) -> fix or Stop button when present.
 */
fun tvLaneOrder(lane: TvLaneFocusSpec): List<TvHomeFocusTarget> =
    buildList {
        add(TvHomeFocusTarget.LaneHeader(lane.id))
        lane.tiles.forEachIndexed { index, tile ->
            add(TvHomeFocusTarget.LaneTile(laneId = lane.id, tileIndex = index, tileId = tile.id))
        }
        val kind =
            when {
                lane.hasFix -> TvLaneActionKind.FIX
                lane.hasStop -> TvLaneActionKind.STOP
                else -> null
            }
        if (kind != null) {
            add(TvHomeFocusTarget.LaneAction(laneId = lane.id, kind = kind))
        }
    }

/** Where focus starts inside a single lane: first enabled tile -> fix -> header. */
fun tvLaneStart(lane: TvLaneFocusSpec): TvHomeFocusTarget {
    val firstEnabledIndex = lane.tiles.indexOfFirst(TvLaneTileSpec::enabled)
    if (firstEnabledIndex >= 0) {
        val tile = lane.tiles[firstEnabledIndex]
        return TvHomeFocusTarget.LaneTile(laneId = lane.id, tileIndex = firstEnabledIndex, tileId = tile.id)
    }
    if (lane.hasFix) {
        return TvHomeFocusTarget.LaneAction(laneId = lane.id, kind = TvLaneActionKind.FIX)
    }
    return TvHomeFocusTarget.LaneHeader(lane.id)
}

/**
 * Where focus starts on TV Home:
 * 1. If the local network primer or refused banner stands above the lanes -> [TvHomeFocusTarget.Primer].
 * 2. Else the first enabled tile in the first lane that has one.
 * 3. Else the first fix in the first lane that has one.
 * 4. Else the first lane's header.
 * 5. Else [TvHomeFocusTarget.EmptyAction] (`A0`'s `Add a connection`).
 */
fun tvHomeStart(
    lanes: List<TvLaneFocusSpec>,
    primerVisible: Boolean = false,
): TvHomeFocusTarget =
    when {
        primerVisible -> TvHomeFocusTarget.Primer
        lanes.isEmpty() -> TvHomeFocusTarget.EmptyAction
        else -> {
            val starts = lanes.map(::tvLaneStart)
            starts.firstOrNull { it is TvHomeFocusTarget.LaneTile }
                ?: starts.firstOrNull { it is TvHomeFocusTarget.LaneAction }
                ?: starts.first()
        }
    }

/**
 * Reconciles TV Home focus as PCs answer or update:
 * - Until a key has been pressed ([userPressedKey] == false), re-evaluates [tvHomeStart].
 * - Once a key has been pressed, focus never jumps away from an existing control. If its control
 *   disappears, focus stays in the same lane (matching a tile by app identity, else [tvLaneStart]);
 *   only if the whole lane disappears does focus fall back to [tvHomeStart].
 */
fun reconcileTvHomeFocus(
    before: List<TvLaneFocusSpec>,
    after: List<TvLaneFocusSpec>,
    current: TvHomeFocusTarget?,
    userPressedKey: Boolean,
    primerVisible: Boolean = false,
): TvHomeFocusTarget {
    if (!userPressedKey || current == null) {
        return tvHomeStart(after, primerVisible)
    }
    return when (current) {
        TvHomeFocusTarget.Primer -> if (primerVisible) TvHomeFocusTarget.Primer else tvHomeStart(after, primerVisible = false)
        TvHomeFocusTarget.EmptyAction -> if (after.isEmpty() && !primerVisible) current else tvHomeStart(after, primerVisible)
        is TvHomeFocusTarget.LaneHeader,
        is TvHomeFocusTarget.LaneTile,
        is TvHomeFocusTarget.LaneAction,
        -> reconcileLaneFocus(before, after, current, primerVisible)
        is TvHomeFocusTarget.BindingCard,
        is TvHomeFocusTarget.ControllerCard,
        -> current
    }
}

private fun reconcileLaneFocus(
    before: List<TvLaneFocusSpec>,
    after: List<TvLaneFocusSpec>,
    current: TvHomeFocusTarget,
    primerVisible: Boolean,
): TvHomeFocusTarget {
    val laneId = current.laneIdOrNull()
    val afterLane = laneId?.let { id -> after.firstOrNull { it.id == id } }
    return when {
        laneId == null || afterLane == null -> tvHomeStart(after, primerVisible)
        current is TvHomeFocusTarget.LaneTile -> reconcileTileInLane(before, afterLane, current)
        current in tvLaneOrder(afterLane) -> current
        else -> tvLaneStart(afterLane)
    }
}

private fun reconcileTileInLane(
    before: List<TvLaneFocusSpec>,
    afterLane: TvLaneFocusSpec,
    current: TvHomeFocusTarget.LaneTile,
): TvHomeFocusTarget {
    val beforeLane = before.firstOrNull { it.id == afterLane.id }
    val priorTile =
        beforeLane?.tiles?.firstOrNull { it.id == current.tileId }
            ?: beforeLane?.tiles?.getOrNull(current.tileIndex)
    val matchedIdx =
        if (priorTile != null) {
            afterLane.tiles.indexOfFirst { tile ->
                tile.id == priorTile.id || (tile.isAllApps == priorTile.isAllApps && tile.name == priorTile.name)
            }
        } else {
            -1
        }
    return if (matchedIdx >= 0) {
        val matched = afterLane.tiles[matchedIdx]
        TvHomeFocusTarget.LaneTile(laneId = afterLane.id, tileIndex = matchedIdx, tileId = matched.id)
    } else {
        tvLaneStart(afterLane)
    }
}

private fun TvHomeFocusTarget.laneIdOrNull(): String? =
    when (this) {
        is TvHomeFocusTarget.LaneHeader -> laneId
        is TvHomeFocusTarget.LaneTile -> laneId
        is TvHomeFocusTarget.LaneAction -> laneId
        TvHomeFocusTarget.Primer,
        TvHomeFocusTarget.EmptyAction,
        is TvHomeFocusTarget.BindingCard,
        is TvHomeFocusTarget.ControllerCard,
        -> null
    }

/**
 * Pure TV Play pill menu focus retention (`model/home.py#menu_focus`):
 * Keeps focus on [focusedRow] if still present in [after]; otherwise moves to the next remaining
 * row in [before] order, or the previous remaining row when [focusedRow] was the last.
 */
fun <T> reconcileTvMenuFocus(
    before: List<T>,
    after: List<T>,
    focusedRow: T?,
): T? {
    val afterSet = after.toSet()
    val idx = if (focusedRow != null) before.indexOf(focusedRow) else -1
    return when {
        after.isEmpty() -> null
        focusedRow == null -> after.first()
        focusedRow in afterSet -> focusedRow
        idx < 0 -> after.first()
        else ->
            before.drop(idx + 1).firstOrNull { it in afterSet }
                ?: before.take(idx).lastOrNull { it in afterSet }
                ?: after.first()
    }
}

/**
 * Scroll offset keeping `[top, bottom]` whole within a viewport of height [room] (`model/home.py#scrolled`):
 * scrolls no further than necessary, aligning to [top] if the item is taller than [room].
 */
fun tvScrolledOffset(
    top: Int,
    bottom: Int,
    room: Int,
    currentScroll: Int = 0,
): Int = minOf(maxOf(currentScroll, bottom - room), top)
