// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PcLiveActionKind
import com.tinkernorth.dish.composer.PcLiveSessionState
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.resolvePcLiveSession
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishPlayDestinationPillUi
import com.tinkernorth.dish.ui.kit.DishPlayLiveActionUi
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList

internal data class PlayCardLiveOverlayUi(
    val active: Boolean,
    val statusUi: DishStatusUi,
    val liveActions: DishList<DishPlayLiveActionUi>,
    val destinationPill: DishPlayDestinationPillUi?,
)

internal fun resolvePlayCardLiveOverlay(
    context: Context,
    screen: PcScreen?,
    linkState: PlayCardLinkState,
    baseStatusUi: DishStatusUi,
    isTelevision: Boolean,
): PlayCardLiveOverlayUi {
    val onlineGranted = screen?.grant?.granted == true && linkState == PlayCardLinkState.ONLINE
    val liveSession =
        if (onlineGranted) {
            resolvePcLiveSession(screen.state, viewingHere = screen.viewing?.picture != null)
        } else {
            null
        }
    val hasMultiStreamLive = liveSession != null && liveSession.multiStreamSupported && liveSession.effectiveStreamCount > 0
    val statusUi =
        if (hasMultiStreamLive) {
            val activeAppLabel =
                liveSession.activeAppName?.takeIf(String::isNotBlank) ?: context.getString(R.string.dish_desktop)
            val liveLabel =
                context.resources.getQuantityString(
                    R.plurals.dish_multi_stream_live_viewers,
                    liveSession.effectiveStreamCount,
                    activeAppLabel,
                    liveSession.effectiveStreamCount,
                )
            DishStatusUi(label = liveLabel, mark = DishMarkKind.DOT, tone = DishTone.ON_SURFACE)
        } else {
            baseStatusUi
        }
    val liveActions =
        if (hasMultiStreamLive) {
            buildLiveSessionActionButtons(context, liveSession, enabled = linkState == PlayCardLinkState.ONLINE)
        } else {
            emptyDishList()
        }
    val destinationPill = if (!isTelevision && onlineGranted) playDestinationPillFor(context, screen.state?.video) else null
    return PlayCardLiveOverlayUi(
        active = hasMultiStreamLive,
        statusUi = statusUi,
        liveActions = liveActions,
        destinationPill = destinationPill,
    )
}

private fun buildLiveSessionActionButtons(
    context: Context,
    live: PcLiveSessionState,
    enabled: Boolean,
): DishList<DishPlayLiveActionUi> =
    buildList {
        add(
            DishPlayLiveActionUi(
                id = live.primaryAction.name,
                label = context.getString(liveActionLabelRes(live.primaryAction)),
                filled = true,
                enabled = enabled,
            ),
        )
        val secondary = live.secondaryAction
        if (secondary != null) {
            add(
                DishPlayLiveActionUi(
                    id = secondary.name,
                    label = context.getString(liveActionLabelRes(secondary)),
                    filled = false,
                    enabled = enabled,
                ),
            )
        }
    }.toDishList()

private fun liveActionLabelRes(kind: PcLiveActionKind): Int =
    when (kind) {
        PcLiveActionKind.PLAY -> R.string.dish_play
        PcLiveActionKind.JOIN_STREAM -> R.string.dish_join_stream
        PcLiveActionKind.START_NEW_SCREEN -> R.string.dish_start_new_screen
        PcLiveActionKind.RETURN_TO_STREAM -> R.string.dish_return_to_stream
        PcLiveActionKind.LEAVE_STREAM -> R.string.dish_leave_stream
        PcLiveActionKind.OPEN_REMOTE -> R.string.dish_open_remote
        PcLiveActionKind.PULL_TO_THIS_DEVICE -> R.string.dish_pull_to_this_device
        PcLiveActionKind.STOP_CASTING -> R.string.cast_stop_casting
    }

internal fun playDestinationPillFor(
    context: Context,
    video: ScreenPlace?,
): DishPlayDestinationPillUi =
    when (video) {
        is ScreenPlace.Cast ->
            DishPlayDestinationPillUi(
                label = context.getString(R.string.cast_play_on_value, video.name),
                isCasting = true,
            )
        ScreenPlace.AnotherDevice ->
            DishPlayDestinationPillUi(
                label = context.getString(R.string.cast_play_on_value, context.getString(R.string.dish_on_another_device)),
                isCasting = false,
            )
        else ->
            DishPlayDestinationPillUi(
                label = context.getString(R.string.cast_play_on_value, context.getString(R.string.dish_this_phone)),
                isCasting = false,
            )
    }
