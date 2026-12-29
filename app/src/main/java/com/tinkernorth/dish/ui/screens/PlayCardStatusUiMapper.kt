// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.annotation.DrawableRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayCardFix
import com.tinkernorth.dish.composer.PlayCardMark
import com.tinkernorth.dish.composer.PlayCardStatus
import com.tinkernorth.dish.composer.PlayCardStatusTone
import com.tinkernorth.dish.composer.PlaySoundSpeaker
import com.tinkernorth.dish.composer.SoundEndedMessage
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.net.SATELLITE_VERSION_FOR_SCREEN
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone

const val APP_NAME_STEAM_BIG_PICTURE = "Steam Big Picture"
const val APP_NAME_PLAYNITE = "Playnite"

internal fun playStatusUiFor(
    context: Context,
    status: PlayCardStatus,
    pcName: String? = null,
): DishStatusUi =
    DishStatusUi(
        mark = status.mark.toDishMarkKind(),
        tone = status.tone.toDishTone(status.mark),
        label = playStatusWordsFor(context, status, pcName),
        banded = status.banded,
    )

internal fun playStatusWordsFor(
    context: Context,
    status: PlayCardStatus,
    pcName: String? = null,
): String =
    when (status) {
        PlayCardStatus.StoppedResponding -> context.getString(R.string.dish_stopped_responding)
        PlayCardStatus.NotConnected -> context.getString(R.string.dish_not_connected)
        PlayCardStatus.Connecting -> context.getString(R.string.dish_connecting)
        PlayCardStatus.Offline -> context.getString(R.string.dish_offline)
        PlayCardStatus.PcConnectionLost -> context.getString(R.string.dish_connection_lost)
        PlayCardStatus.PcIsBusy -> context.getString(R.string.dish_pc_is_busy)
        PlayCardStatus.NeedsPairing -> context.getString(R.string.dish_needs_pairing)
        PlayCardStatus.SecurityIdentityChanged -> context.getString(R.string.dish_security_identity_changed)
        PlayCardStatus.UpdateNeeded -> context.getString(R.string.dish_update_needed)
        PlayCardStatus.ScreenOffOnPc -> context.getString(R.string.dish_screen_off_on_the_pc)
        PlayCardStatus.ScreenNotSupported -> context.getString(R.string.dish_screen_not_supported)
        PlayCardStatus.ScreenNotAvailable -> context.getString(R.string.dish_screen_not_available)
        PlayCardStatus.NeedsSatellite -> context.getString(R.string.dish_needs_satellite_v_or_later, SATELLITE_VERSION_FOR_SCREEN)
        PlayCardStatus.Starting -> context.getString(R.string.dish_starting)
        is PlayCardStatus.OnTv -> context.getString(R.string.dish_on_s, status.tvName)
        PlayCardStatus.OnAnotherDevice -> context.getString(R.string.dish_on_another_device)
        PlayCardStatus.CouldntStart -> context.getString(R.string.dish_couldn_t_start)
        PlayCardStatus.CouldntShow -> context.getString(R.string.dish_couldn_t_show_the_screen)
        PlayCardStatus.PictureConnectionLost -> context.getString(R.string.dish_connection_lost)
        PlayCardStatus.Stopped -> context.getString(R.string.dish_stopped)
        PlayCardStatus.AdminStopped ->
            if (!pcName.isNullOrBlank()) {
                context.getString(R.string.dish_stopped_on_s, pcName)
            } else {
                context.getString(R.string.dish_stopped)
            }
        PlayCardStatus.AppClosed -> context.getString(R.string.dish_app_closed)
        PlayCardStatus.Ready -> context.getString(R.string.dish_ready)
    }

internal fun appDisplayNameFor(
    context: Context,
    kind: ScreenAppKind,
    openName: String,
): String =
    when (kind) {
        ScreenAppKind.DESKTOP -> context.getString(R.string.dish_desktop)
        ScreenAppKind.STEAM_BIG_PICTURE -> APP_NAME_STEAM_BIG_PICTURE
        ScreenAppKind.PLAYNITE -> APP_NAME_PLAYNITE
        ScreenAppKind.OTHER -> openName
    }

@DrawableRes
internal fun appIconResFor(kind: ScreenAppKind): Int =
    when (kind) {
        ScreenAppKind.DESKTOP -> R.drawable.ic_app_desktop
        ScreenAppKind.STEAM_BIG_PICTURE -> R.drawable.ic_app_big_picture
        ScreenAppKind.PLAYNITE -> R.drawable.ic_app_library
        ScreenAppKind.OTHER -> R.drawable.ic_app
    }

@DrawableRes
internal fun soundSpeakerIconRes(speaker: PlaySoundSpeaker): Int =
    when (speaker) {
        PlaySoundSpeaker.PLAIN -> R.drawable.ic_sound
        PlaySoundSpeaker.WAVES -> R.drawable.ic_sound_here
        PlaySoundSpeaker.STRUCK -> R.drawable.ic_sound_off
    }

internal fun playFixLabelRes(fix: PlayCardFix): Int =
    when (fix) {
        PlayCardFix.CONNECT -> R.string.dish_connect
        PlayCardFix.TRY_AGAIN -> R.string.dish_try_again
        PlayCardFix.RECONNECT_NOW -> R.string.dish_reconnect_now
        PlayCardFix.PAIR_AGAIN_FILLED,
        PlayCardFix.PAIR_AGAIN_TONAL,
        -> R.string.dish_pair_again
        PlayCardFix.HOW_TO_UPDATE -> R.string.dish_how_to_update
        PlayCardFix.UPDATE_DISH -> R.string.dish_update_dish
    }

internal fun soundEndedStringRes(message: SoundEndedMessage): Int =
    when (message) {
        SoundEndedMessage.ANOTHER_DEVICE_TOOK_THE_SOUND -> R.string.dish_another_device_took_the_sound
        SoundEndedMessage.COULDNT_PLAY_THE_SOUND -> R.string.dish_couldn_t_play_the_sound
        SoundEndedMessage.SOUND_CONNECTION_LOST -> R.string.dish_sound_connection_lost
        SoundEndedMessage.SOUND_STOPPED -> R.string.dish_sound_stopped
    }

internal fun onTvPrefixFor(context: Context): String {
    val sentinel = "\u0000"
    val full = context.getString(R.string.dish_on_s, sentinel)
    val idx = full.indexOf(sentinel)
    return if (idx > 0) full.substring(0, idx).trimEnd() else full.trim()
}

private fun PlayCardMark.toDishMarkKind(): DishMarkKind =
    when (this) {
        PlayCardMark.DOT -> DishMarkKind.DOT
        PlayCardMark.RING,
        PlayCardMark.RING_PRIMARY,
        -> DishMarkKind.RING
        PlayCardMark.TRIANGLE -> DishMarkKind.TRIANGLE
        PlayCardMark.CROSS -> DishMarkKind.CROSS
        PlayCardMark.DASH -> DishMarkKind.DASH
        PlayCardMark.SPINNER -> DishMarkKind.SPINNER
    }

private fun PlayCardStatusTone.toDishTone(mark: PlayCardMark): DishTone =
    when {
        mark == PlayCardMark.DOT -> DishTone.SUCCESS
        mark == PlayCardMark.RING_PRIMARY -> DishTone.PRIMARY
        mark == PlayCardMark.SPINNER -> DishTone.PRIMARY
        this == PlayCardStatusTone.WARNING -> DishTone.WARNING
        this == PlayCardStatusTone.ERROR -> DishTone.ERROR
        this == PlayCardStatusTone.ON_SURFACE -> DishTone.ON_SURFACE
        this == PlayCardStatusTone.PRIMARY -> DishTone.PRIMARY
        else -> DishTone.MUTED
    }
