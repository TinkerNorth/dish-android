// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.holdsTheScreenOn
import com.tinkernorth.dish.source.system.DishPresence

// What a screen of Dish does with the display. A hold keeps it on; the dim only ever runs on a
// screen in front, because a tile's window brightness is the app's behind it.
internal data class ScreenPlan(
    val keepsScreenOn: Boolean,
    val dims: Boolean,
    val streaming: Boolean,
)

internal fun screenPlanFor(
    play: PlayState,
    screenHeld: Boolean,
): ScreenPlan {
    val keepsScreenOn = holdsTheScreenOn(play) || screenHeld
    val isInFront = play.presence == DishPresence.ON_SCREEN
    return ScreenPlan(
        keepsScreenOn = keepsScreenOn,
        dims = keepsScreenOn && isInFront,
        streaming = play.playing.isNotEmpty(),
    )
}
