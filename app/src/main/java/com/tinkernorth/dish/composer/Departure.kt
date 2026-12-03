// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence

// Where a tap on the pill's Background button stands: nothing asked, asked of the next departure,
// or away on the departure it asked for.
enum class BackgroundAsk { NONE, ASKED, AWAY }

// The ask, and the tap count it has taken in.
internal data class Departure(
    val ask: BackgroundAsk = BackgroundAsk.NONE,
    val tapsSeen: Int = 0,
)

internal fun departureAfter(
    before: Departure,
    presence: DishPresence,
    taps: Int,
): Departure {
    val isANewTap = taps != before.tapsSeen
    val asked = if (isANewTap) BackgroundAsk.ASKED else before.ask
    val isAway = presence == DishPresence.OFF_SCREEN
    return Departure(askWhere(asked, isAway), taps)
}

private fun askWhere(
    ask: BackgroundAsk,
    isAway: Boolean,
): BackgroundAsk =
    when (ask) {
        BackgroundAsk.NONE -> BackgroundAsk.NONE
        BackgroundAsk.ASKED -> if (isAway) BackgroundAsk.AWAY else BackgroundAsk.ASKED
        BackgroundAsk.AWAY -> if (isAway) BackgroundAsk.AWAY else BackgroundAsk.NONE
    }

internal fun leaveBehaviorFor(
    chosen: LeaveBehavior,
    ask: BackgroundAsk,
): LeaveBehavior = if (ask == BackgroundAsk.NONE) chosen else LeaveBehavior.BACKGROUND
