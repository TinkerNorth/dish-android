// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.ViewingHere
import com.tinkernorth.dish.composer.holdsTheScreenOn
import com.tinkernorth.dish.source.system.DishPresence

// What a screen of Dish does with the display. A hold keeps it on; the dim only ever runs on a
// screen in front, because a tile's window brightness is the app's behind it. While this device
// shows a PC's picture, the display stays awake regardless of Keep screen on until no new picture
// arrives for 10 minutes, and the OLED dim and its timer never run (D-91).
internal data class ScreenPlan(
    val keepsScreenOn: Boolean,
    val dims: Boolean,
    val streaming: Boolean,
)

internal fun screenPlanFor(
    play: PlayState,
    screenHeld: Boolean,
    pictureStill: Boolean = false,
): ScreenPlan {
    val isInFront = play.presence == DishPresence.ON_SCREEN
    val showingPicture = play.viewing == ViewingHere.PICTURE
    val keepsScreenOn =
        if (showingPicture && isInFront) {
            !pictureStill
        } else {
            holdsTheScreenOn(play) || screenHeld
        }
    return ScreenPlan(
        keepsScreenOn = keepsScreenOn,
        dims = !showingPicture && keepsScreenOn && isInFront,
        streaming = play.playing.isNotEmpty(),
    )
}

// On TV, play.playing is always empty so plan.keepsScreenOn stays true while showing a moving PC
// picture (and releases after 10 minutes of still picture), while OLED dim and streaming pill stay off.
internal fun effectiveScreenPlanFor(
    plan: ScreenPlan,
    isTelevision: Boolean,
): ScreenPlan = if (isTelevision) plan.copy(dims = false, streaming = false) else plan
