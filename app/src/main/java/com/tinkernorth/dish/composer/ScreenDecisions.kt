// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.PLACE_NONE
import com.tinkernorth.dish.core.model.PLACE_OTHER
import com.tinkernorth.dish.core.model.PLACE_SELF
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream

// A write says the whole of what a PC's screen should be: what the person asked for, and the rest as
// it was read. These are the pure steps of that.

// The sound goes wherever the picture is.
const val SOUND_WITH_THE_PICTURE = "picture"

private const val APP_DESKTOP = "desktop"

data class ScreenWish(
    val app: String,
    val video: String,
    val audio: String,
) {
    // Whether the picture, the sound or both land on this device.
    val landsHere: Boolean get() = video == PLACE_SELF || audio == PLACE_SELF
}

// One thing a person asked of a PC's screen.
sealed interface ScreenAsk {
    // The app becomes the current one and the picture stays where it is; a picture that is nowhere
    // comes to this device.
    data class Play(
        val app: String,
    ) : ScreenAsk

    data class PlayHere(
        val app: String,
    ) : ScreenAsk

    data class PlayOnCast(
        val app: String,
        val target: String,
    ) : ScreenAsk

    data object StopThePicture : ScreenAsk

    data object TakeTheSoundHere : ScreenAsk

    data object GiveTheSoundBack : ScreenAsk
}

internal fun screenWishFor(
    state: ScreenState,
    ask: ScreenAsk,
): ScreenWish {
    val app = state.app?.id ?: APP_DESKTOP
    val video = placeAsRead(state.video)
    val audio = soundAsRead(state)
    return when (ask) {
        is ScreenAsk.Play -> ScreenWish(ask.app, if (state.video == ScreenPlace.Nowhere) PLACE_SELF else video, audio)
        is ScreenAsk.PlayHere -> ScreenWish(ask.app, PLACE_SELF, audio)
        is ScreenAsk.PlayOnCast -> ScreenWish(ask.app, ask.target, audio)
        ScreenAsk.StopThePicture -> ScreenWish(app, PLACE_NONE, audio)
        ScreenAsk.TakeTheSoundHere -> ScreenWish(app, video, PLACE_SELF)
        ScreenAsk.GiveTheSoundBack -> ScreenWish(app, video, SOUND_WITH_THE_PICTURE)
    }
}

private fun placeAsRead(place: ScreenPlace): String =
    when (place) {
        ScreenPlace.Nowhere -> PLACE_NONE
        ScreenPlace.Here -> PLACE_SELF
        ScreenPlace.AnotherDevice -> PLACE_OTHER
        is ScreenPlace.Cast -> place.target
    }

// The sound follows the picture unless someone put it somewhere else: on another device than the
// picture's, or nowhere while a picture shows. With no picture and no sound there is nothing to keep.
private fun soundAsRead(state: ScreenState): String {
    val isWithThePicture = state.audio == state.video || state.audio is ScreenPlace.Cast
    return if (isWithThePicture) SOUND_WITH_THE_PICTURE else placeAsRead(state.audio)
}

// What the viewer on this device does about the stream a state offers it.
sealed interface ViewerStep {
    data object Nothing : ViewerStep

    data class Open(
        val stream: ScreenStream,
    ) : ViewerStep

    // The same stream: its sound can have come or gone, or its picture gone.
    data class Keep(
        val stream: ScreenStream,
    ) : ViewerStep

    data object Close : ViewerStep
}

// [openId] is the stream the viewer runs, [spentId] the last one it was ever opened on. A stream is
// opened once in a lifetime: opening it again would restart its packet numbers under the same key.
internal fun viewerStepFor(
    hasViewer: Boolean,
    openId: Long?,
    spentId: Long?,
    stream: ScreenStream?,
): ViewerStep =
    when {
        !hasViewer -> ViewerStep.Nothing
        stream == null -> ViewerStep.Close
        stream.id == openId -> ViewerStep.Keep(stream)
        stream.id == spentId -> ViewerStep.Nothing
        else -> ViewerStep.Open(stream)
    }
