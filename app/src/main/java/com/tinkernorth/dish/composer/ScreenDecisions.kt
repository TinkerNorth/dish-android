// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.PLACE_NONE
import com.tinkernorth.dish.core.model.PLACE_OTHER
import com.tinkernorth.dish.core.model.PLACE_SELF
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.SoundRoute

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

    // The sound stopped here by something that was no choice in Dish: headphones pulled out, another
    // app, the system's media controls. It goes nowhere else, since that would start another device.
    data object SilenceTheSound : ScreenAsk
}

internal fun screenWishFor(
    state: ScreenState,
    ask: ScreenAsk,
): ScreenWish {
    val (app, video, audio) = wishAsRead(state)
    return when (ask) {
        is ScreenAsk.Play -> ScreenWish(ask.app, if (state.video == ScreenPlace.Nowhere) PLACE_SELF else video, audio)
        is ScreenAsk.PlayHere -> ScreenWish(ask.app, PLACE_SELF, audio)
        is ScreenAsk.PlayOnCast -> ScreenWish(ask.app, ask.target, audio)
        ScreenAsk.StopThePicture -> ScreenWish(app, PLACE_NONE, audio)
        ScreenAsk.TakeTheSoundHere -> ScreenWish(app, video, PLACE_SELF)
        ScreenAsk.GiveTheSoundBack -> ScreenWish(app, video, SOUND_WITH_THE_PICTURE)
        ScreenAsk.SilenceTheSound -> ScreenWish(app, video, PLACE_NONE)
    }
}

// What a write says of everything a person did not touch.
internal fun wishAsRead(state: ScreenState): ScreenWish =
    ScreenWish(state.app?.id ?: APP_DESKTOP, placeAsRead(state.video), soundAsRead(state.audio))

internal val ScreenState.putsSomethingHere: Boolean
    get() = video == ScreenPlace.Here || audio.on == ScreenPlace.Here

// The same with neither the picture nor the sound on this device, for a viewer that is not there.
internal fun withNothingHere(state: ScreenState): ScreenState =
    state.copy(
        video = if (state.video == ScreenPlace.Here) ScreenPlace.Nowhere else state.video,
        audio = if (state.audio.on == ScreenPlace.Here) silenced(state.audio) else state.audio,
    )

// A sound that was with the picture stays with it, wherever that is next.
private fun silenced(sound: ScreenSound): ScreenSound {
    val isWithThePicture = sound.route == SoundRoute.WITH_THE_PICTURE
    return ScreenSound(route = if (isWithThePicture) SoundRoute.WITH_THE_PICTURE else SoundRoute.OFF)
}

private fun placeAsRead(place: ScreenPlace): String =
    when (place) {
        ScreenPlace.Nowhere -> PLACE_NONE
        ScreenPlace.Here -> PLACE_SELF
        ScreenPlace.AnotherDevice -> PLACE_OTHER
        is ScreenPlace.Cast -> place.target
    }

// The sound goes back as its route. One device's, or a route this version has not heard of, goes back
// as the place it is at: nowhere stays nowhere, which starts no device. A Cast device has the sound
// only with the picture.
internal fun soundAsRead(sound: ScreenSound): String =
    when (sound.route) {
        SoundRoute.WITH_THE_PICTURE -> SOUND_WITH_THE_PICTURE
        SoundRoute.OFF -> PLACE_NONE
        SoundRoute.ONE_DEVICE, null -> if (sound.on is ScreenPlace.Cast) SOUND_WITH_THE_PICTURE else placeAsRead(sound.on)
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

// [tag] is the viewer's own, null when this device holds none; [openId] the stream it runs and
// [opened] every one it was ever told to open. A stream is opened when it was made for this viewer and
// this viewer has not opened it, and nothing else decides it. The native viewer holds to the same.
internal fun viewerStepFor(
    tag: String?,
    openId: Long?,
    opened: Set<Long>,
    stream: ScreenStream?,
): ViewerStep =
    when {
        tag == null -> ViewerStep.Nothing
        stream == null || stream.viewerTag != tag -> ViewerStep.Close
        stream.id == openId -> ViewerStep.Keep(stream)
        stream.id in opened -> ViewerStep.Nothing
        else -> ViewerStep.Open(stream)
    }
