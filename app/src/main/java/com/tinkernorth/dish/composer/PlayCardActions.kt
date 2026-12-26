// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

internal fun resolveActionFacts(
    input: PlayCardInput,
    ctx: PlayCardDerivedContext,
    hasTiles: Boolean,
): PlayCardActionFacts {
    val fix = resolveFixAction(input.linkState, ctx.unreachable, ctx.refusal, hasTiles)
    val hasActions = !ctx.unreachable && ctx.refusal == null && (ctx.pictureElsewhere || ctx.soundHere)
    val showSoundHere = !input.isTelevision && hasActions
    val showStop = hasActions && ctx.pictureElsewhere
    val liveSound = showSoundHere && !ctx.falters
    val soundOn = showSoundHere && ctx.soundHere && !ctx.noSound
    return PlayCardActionFacts(
        showSoundHere = showSoundHere,
        soundOn = soundOn,
        soundSpeaker = soundSpeakerFor(soundOn = soundOn, silent = ctx.silent),
        soundEnabled = liveSound && !ctx.noSound,
        soundDisabledByNoSound = liveSound && ctx.noSound,
        showStop = showStop,
        stopEnabled = showStop && !ctx.falters,
        fix = fix,
    )
}

internal fun resolveMenuActions(
    input: PlayCardInput,
    ctx: PlayCardDerivedContext,
    actions: PlayCardActionFacts,
): List<PlayCardMenuAction> =
    if (input.isTelevision) {
        emptyList()
    } else {
        buildMenuActions(
            fix = actions.fix,
            answers = !ctx.falters && ctx.knowsLiveState,
            pictureElsewhere = ctx.pictureElsewhere,
            showSoundHere = actions.showSoundHere,
            noSound = ctx.noSound,
            silent = ctx.silent,
        )
    }

private fun resolveFixAction(
    linkState: PlayCardLinkState,
    unreachable: Boolean,
    refusal: PlayCardStatus?,
    hasTiles: Boolean,
): PlayCardFix? =
    when {
        unreachable && linkState == PlayCardLinkState.NOT_CONNECTED && !hasTiles -> PlayCardFix.CONNECT
        unreachable -> fixForLinkState(linkState)
        refusal == PlayCardStatus.NeedsSatellite -> PlayCardFix.HOW_TO_UPDATE
        else -> null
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
