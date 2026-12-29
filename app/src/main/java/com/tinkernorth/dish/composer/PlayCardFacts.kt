// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute

private fun deriveCardContext(input: PlayCardInput): PlayCardDerivedContext {
    val unreachable = isUnreachableLink(input.linkState)
    val falters = input.linkState == PlayCardLinkState.STOPPED_RESPONDING
    val refusal = if (!unreachable && !falters) refusalStatusFor(input.hostFeatures, input.grant) else null
    val knowsLiveState = !unreachable && refusal == null && input.state != null
    val effectiveState = if (knowsLiveState) input.state else null
    val picturePlace = effectivePicturePlace(effectiveState, input.holdsViewer)
    val pictureElsewhere = picturePlace is ScreenPlace.Cast || picturePlace == ScreenPlace.AnotherDevice
    val noSound = input.hostFeatures != null && !input.hostFeatures.sound
    val soundHere = isSoundHereOnly(effectiveState, input.holdsViewer)
    val silent = effectiveState?.audio?.route == SoundRoute.OFF && pictureElsewhere && !noSound
    return PlayCardDerivedContext(
        unreachable = unreachable,
        falters = falters,
        refusal = refusal,
        knowsLiveState = knowsLiveState,
        effectiveState = effectiveState,
        picturePlace = picturePlace,
        pictureElsewhere = pictureElsewhere,
        noSound = noSound,
        soundHere = soundHere,
        silent = silent,
    )
}

/**
 * Pure D-91 play card reducer ("From the wire to the words" + `dish-design/model/play.py`).
 * One status at a time: what stops the PC answering, then what is true now, then why it ended.
 */
fun playCardFactsFor(input: PlayCardInput): PlayCardFacts {
    val ctx = deriveCardContext(input)
    val status =
        resolvePlayStatus(
            linkState = input.linkState,
            refusal = ctx.refusal,
            state = ctx.effectiveState,
            picturePlace = ctx.picturePlace,
            localEnding = input.localPictureEnding,
            pendingTilePlay = input.pendingTilePlay,
        )
    val tilesEnabled = areTilesEnabled(input, ctx.knowsLiveState, ctx.falters, ctx.refusal)
    val effectiveTileLimit = if (input.isTelevision) TV_PLAY_TILE_LIMIT else input.tileLimit
    val appsSource =
        resolveAppsForTiles(ctx.effectiveState?.apps, input.rememberedApps, allowEmpty = input.isTelevision && !ctx.knowsLiveState)
    val tiles = buildPlayTiles(appsSource, ctx.effectiveState, ctx.pictureElsewhere, tilesEnabled, effectiveTileLimit)
    val actions = resolveActionFacts(input, ctx, hasTiles = tiles.isNotEmpty())
    val tailSoundOff = ctx.silent && (status is PlayCardStatus.OnTv || status == PlayCardStatus.OnAnotherDevice)
    val playsOn = if (input.isTelevision) PlayTileDestination.Here else resolveTileDestination(tilesEnabled, ctx.picturePlace)
    val menuActions = resolveMenuActions(input, ctx, actions)
    val noAppsLine = resolveNoAppsLine(tiles.isEmpty(), status)

    return PlayCardFacts(
        status = status,
        picturePlace = ctx.picturePlace,
        soundHere = ctx.soundHere,
        silent = ctx.silent,
        noSound = ctx.noSound,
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
        noAppsLine = noAppsLine,
    )
}

private fun resolveNoAppsLine(
    noTiles: Boolean,
    status: PlayCardStatus,
): PlayCardNoAppsLine? =
    if (noTiles && status != PlayCardStatus.Connecting && status != PlayCardStatus.Starting) {
        noAppsLineFor(status)
    } else {
        null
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

private fun effectivePicturePlace(
    state: ScreenState?,
    holdsViewer: Boolean,
): ScreenPlace =
    when (val raw = state?.video) {
        ScreenPlace.Here -> if (holdsViewer) ScreenPlace.Here else ScreenPlace.Nowhere
        ScreenPlace.AnotherDevice -> ScreenPlace.AnotherDevice
        is ScreenPlace.Cast -> raw
        else -> ScreenPlace.Nowhere
    }

private fun noAppsLineFor(status: PlayCardStatus): PlayCardNoAppsLine =
    when (status) {
        PlayCardStatus.ScreenOffOnPc -> PlayCardNoAppsLine.TURN_ON_SCREEN_IN_SATELLITE
        PlayCardStatus.ScreenNotSupported,
        PlayCardStatus.ScreenNotAvailable,
        -> PlayCardNoAppsLine.OPEN_SATELLITE_SETTINGS
        PlayCardStatus.NeedsSatellite -> PlayCardNoAppsLine.UPDATE_SATELLITE_TO_PLAY
        else -> PlayCardNoAppsLine.PC_SESSION_DETAIL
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
