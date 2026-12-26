// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.PLACE_NONE
import com.tinkernorth.dish.core.model.PLACE_SELF
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.SoundRoute

// A write says only what the person changed and leaves everything else out, so an old reading never
// undoes what somebody else just did (dish-design docs/states/play-states.md, "From an act to the
// wire").

// The sound goes wherever the picture is.
const val SOUND_WITH_THE_PICTURE = "picture"

private const val APP_DESKTOP = "desktop"

data class ScreenWish(
    val app: String? = null,
    val video: String? = null,
    val audio: String? = null,
) {
    // Whether the picture, the sound or both ask to land on this device.
    val landsHere: Boolean get() = video == PLACE_SELF || audio == PLACE_SELF

    val isEmpty: Boolean get() = app == null && video == null && audio == null
}

// One thing a person asked of a PC's screen.
sealed interface ScreenAsk {
    // The app becomes the current one; the picture comes here only when it is nowhere.
    data class Play(
        val app: String,
    ) : ScreenAsk

    // What a tile does on a television: the app and the picture on this device.
    data class PlayHere(
        val app: String,
    ) : ScreenAsk

    // Bring the picture here without naming an app (unless none is current).
    data object ShowHere : ScreenAsk

    // Send the picture to a Cast device without naming an app (unless none is current).
    data class PlayOnCast(
        val target: String,
    ) : ScreenAsk

    data object StopThePicture : ScreenAsk

    data object TakeTheSoundHere : ScreenAsk

    data object GiveTheSoundBack : ScreenAsk

    // Turn the sound off: either the person picked Off, or this device's system stopped playback
    // (headphones unplugged, another app took audio focus, media pause) or another PC took over.
    data object SilenceTheSound : ScreenAsk
}

internal fun screenWishFor(
    state: ScreenState,
    ask: ScreenAsk,
    holdsViewer: Boolean = true,
): ScreenWish {
    val desktopIfNoApp = if (state.app == null) APP_DESKTOP else null
    val restoreMutedAudio = if (state.audio.route == SoundRoute.OFF) SOUND_WITH_THE_PICTURE else null
    return when (ask) {
        is ScreenAsk.Play -> {
            val pictureNowhere = state.video == ScreenPlace.Nowhere || (state.video == ScreenPlace.Here && !holdsViewer)
            val video = if (pictureNowhere) PLACE_SELF else null
            ScreenWish(app = ask.app, video = video, audio = if (video == PLACE_SELF) restoreMutedAudio else null)
        }
        is ScreenAsk.PlayHere -> ScreenWish(app = ask.app, video = PLACE_SELF, audio = restoreMutedAudio)
        ScreenAsk.ShowHere -> ScreenWish(app = desktopIfNoApp, video = PLACE_SELF, audio = restoreMutedAudio)
        is ScreenAsk.PlayOnCast -> ScreenWish(app = desktopIfNoApp, video = ask.target)
        ScreenAsk.StopThePicture -> ScreenWish(video = PLACE_NONE)
        ScreenAsk.TakeTheSoundHere -> ScreenWish(app = desktopIfNoApp, audio = PLACE_SELF)
        ScreenAsk.GiveTheSoundBack -> ScreenWish(audio = SOUND_WITH_THE_PICTURE)
        ScreenAsk.SilenceTheSound -> ScreenWish(audio = PLACE_NONE)
    }
}

// Putting right a state that names this device for a viewer this process does not hold: `video`
// `none` for a picture here, `audio` `none` for a sound here by route `device`; with route
// `picture` stopping the picture is enough.
internal fun takeOffThisDeviceWish(state: ScreenState): ScreenWish {
    val video = if (state.video == ScreenPlace.Here) PLACE_NONE else null
    val soundAloneHere = state.audio.on == ScreenPlace.Here && state.audio.route == SoundRoute.ONE_DEVICE
    val audio = if (soundAloneHere) PLACE_NONE else null
    return ScreenWish(video = video, audio = audio)
}

// Whether an act that asked for the sound came to nothing. With no current app the app closed in
// the same moment, so nothing failed; sent to the picture, it can fail only while a picture shows.
internal fun didSoundFail(
    askedAudio: String?,
    answer: ScreenState?,
): Boolean {
    if (askedAudio != PLACE_SELF && askedAudio != SOUND_WITH_THE_PICTURE) return false
    if (answer == null) return true
    val hasCurrentApp = answer.app != null
    val soundIsNowhere = answer.audio.on == ScreenPlace.Nowhere
    if (!hasCurrentApp || !soundIsNowhere) return false
    return askedAudio == PLACE_SELF || answer.video != ScreenPlace.Nowhere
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
