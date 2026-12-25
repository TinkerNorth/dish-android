// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute

private data class PlayCardActionFacts(
    val showSoundHere: Boolean,
    val soundOn: Boolean,
    val soundSpeaker: PlaySoundSpeaker,
    val soundEnabled: Boolean,
    val soundDisabledByNoSound: Boolean,
    val showStop: Boolean,
    val stopEnabled: Boolean,
    val fix: PlayCardFix?,
)

/**
 * Pure D-91 play card reducer ("From the wire to the words" + `dish-design/model/play.py`).
 * One status at a time: what stops the PC answering, then what is true now, then why it ended.
 */
fun playCardFactsFor(input: PlayCardInput): PlayCardFacts {
    val unreachable = isUnreachableLink(input.linkState)
    val falters = input.linkState == PlayCardLinkState.STOPPED_RESPONDING
    val refusal = if (!unreachable && !falters) refusalStatusFor(input.hostFeatures, input.grant) else null
    val knowsLiveState = !unreachable && refusal == null && input.state != null
    val effectiveState = if (knowsLiveState) input.state else null
    val picturePlace = effectivePicturePlace(effectiveState)
    val pictureElsewhere = picturePlace is ScreenPlace.Cast || picturePlace == ScreenPlace.AnotherDevice
    val noSound = input.hostFeatures != null && !input.hostFeatures.sound
    val soundHere = isSoundHereOnly(effectiveState, input.holdsViewer)
    val silent = effectiveState?.audio?.route == SoundRoute.OFF && pictureElsewhere && !noSound

    val status =
        resolvePlayStatus(
            linkState = input.linkState,
            refusal = refusal,
            state = effectiveState,
            picturePlace = picturePlace,
            localEnding = input.localPictureEnding,
            pendingTilePlay = input.pendingTilePlay,
        )
    val tilesEnabled = areTilesEnabled(input, knowsLiveState, falters, refusal)
    val appsSource = resolveAppsForTiles(effectiveState?.apps, input.rememberedApps)
    val tiles = buildPlayTiles(appsSource, effectiveState, pictureElsewhere, tilesEnabled, input.tileLimit)
    val actions = resolveActionFacts(input.linkState, unreachable, falters, refusal, pictureElsewhere, soundHere, silent, noSound)
    val tailSoundOff = silent && (status is PlayCardStatus.OnTv || status == PlayCardStatus.OnAnotherDevice)
    val playsOn = resolveTileDestination(tilesEnabled, picturePlace)
    val menuActions =
        buildMenuActions(actions.fix, !falters && knowsLiveState, pictureElsewhere, actions.showSoundHere, noSound, silent)

    return PlayCardFacts(
        status = status,
        picturePlace = picturePlace,
        soundHere = soundHere,
        silent = silent,
        noSound = noSound,
        showSoundHere = actions.showSoundHere,
        soundOn = actions.soundOn,
        soundSpeaker = actions.soundSpeaker,
        soundEnabled = actions.soundEnabled,
        soundDisabledByNoSound = actions.soundDisabledByNoSound,
        showStop = actions.showStop,
        stopEnabled = actions.stopEnabled,
        fix = actions.fix,
        tiles = tiles,
        tilesEnabled = tilesEnabled,
        playsOn = playsOn,
        tailSoundOff = tailSoundOff,
        menuActions = menuActions,
        totalAppCount = appsSource.size,
    )
}

private fun isSoundHereOnly(
    state: ScreenState?,
    holdsViewer: Boolean,
): Boolean =
    state != null &&
        holdsViewer &&
        state.audio.route == SoundRoute.ONE_DEVICE &&
        state.audio.on == ScreenPlace.Here &&
        state.video != ScreenPlace.Here

private fun areTilesEnabled(
    input: PlayCardInput,
    knowsLiveState: Boolean,
    falters: Boolean,
    refusal: PlayCardStatus?,
): Boolean {
    if (falters) return false
    val liveWhileReaching =
        input.linkState == PlayCardLinkState.NOT_CONNECTED ||
            input.linkState == PlayCardLinkState.CONNECTING ||
            (input.linkState == PlayCardLinkState.ONLINE && refusal == null && input.state == null)
    return knowsLiveState || liveWhileReaching
}

private fun effectivePicturePlace(state: ScreenState?): ScreenPlace =
    when (val raw = state?.video) {
        ScreenPlace.AnotherDevice -> ScreenPlace.AnotherDevice
        is ScreenPlace.Cast -> raw
        else -> ScreenPlace.Nowhere
    }

private fun resolveActionFacts(
    linkState: PlayCardLinkState,
    unreachable: Boolean,
    falters: Boolean,
    refusal: PlayCardStatus?,
    pictureElsewhere: Boolean,
    soundHere: Boolean,
    silent: Boolean,
    noSound: Boolean,
): PlayCardActionFacts {
    val fix = if (unreachable) fixForLinkState(linkState) else null
    val hasActions = !unreachable && refusal == null && (pictureElsewhere || soundHere)
    val showStop = hasActions && pictureElsewhere
    val liveSound = hasActions && !falters
    val soundOn = hasActions && soundHere && !noSound
    return PlayCardActionFacts(
        showSoundHere = hasActions,
        soundOn = soundOn,
        soundSpeaker = soundSpeakerFor(soundOn = soundOn, silent = silent),
        soundEnabled = liveSound && !noSound,
        soundDisabledByNoSound = liveSound && noSound,
        showStop = showStop,
        stopEnabled = showStop && !falters,
        fix = fix,
    )
}

private fun soundSpeakerFor(
    soundOn: Boolean,
    silent: Boolean,
): PlaySoundSpeaker =
    when {
        soundOn -> PlaySoundSpeaker.WAVES
        silent -> PlaySoundSpeaker.STRUCK
        else -> PlaySoundSpeaker.PLAIN
    }

private fun resolveTileDestination(
    tilesEnabled: Boolean,
    picturePlace: ScreenPlace,
): PlayTileDestination =
    when {
        !tilesEnabled -> PlayTileDestination.Here
        picturePlace is ScreenPlace.Cast -> PlayTileDestination.Tv(picturePlace.name)
        picturePlace == ScreenPlace.AnotherDevice -> PlayTileDestination.AnotherDevice
        else -> PlayTileDestination.Here
    }

private fun fixForLinkState(linkState: PlayCardLinkState): PlayCardFix? =
    when (linkState) {
        PlayCardLinkState.PC_IS_BUSY -> PlayCardFix.TRY_AGAIN
        PlayCardLinkState.CONNECTION_LOST -> PlayCardFix.RECONNECT_NOW
        PlayCardLinkState.NEEDS_PAIRING -> PlayCardFix.PAIR_AGAIN_FILLED
        PlayCardLinkState.SECURITY_IDENTITY_CHANGED -> PlayCardFix.PAIR_AGAIN_TONAL
        PlayCardLinkState.SATELLITE_UPDATE_NEEDED -> PlayCardFix.HOW_TO_UPDATE
        PlayCardLinkState.DISH_UPDATE_NEEDED -> PlayCardFix.UPDATE_DISH
        else -> null
    }

private fun buildMenuActions(
    fix: PlayCardFix?,
    answers: Boolean,
    pictureElsewhere: Boolean,
    showSoundHere: Boolean,
    noSound: Boolean,
    silent: Boolean,
): List<PlayCardMenuAction> =
    buildList {
        add(PlayCardMenuAction.OPEN)
        if (fix != null) {
            add(PlayCardMenuAction.FIX)
            return@buildList
        }
        if (!answers) return@buildList
        if (pictureElsewhere) add(PlayCardMenuAction.SHOW_HERE)
        if (showSoundHere && !noSound) add(PlayCardMenuAction.SOUND_HERE)
        if (silent) add(PlayCardMenuAction.SOUND_WITH_SCREEN)
        if (pictureElsewhere) add(PlayCardMenuAction.STOP)
    }
