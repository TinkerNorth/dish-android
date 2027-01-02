// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayAppCloseState
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlayOverlaySpec
import com.tinkernorth.dish.composer.PlaySoundActionState
import com.tinkernorth.dish.core.model.PlayTelemetryHudMode
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding

private const val TABLET_MIN_SW_DP = 600

internal fun isPhonePortraitSurface(
    context: Context,
    isTelevision: Boolean,
): Boolean {
    if (isTelevision) return false
    val cfg = context.resources.configuration
    return cfg.orientation == Configuration.ORIENTATION_PORTRAIT && cfg.smallestScreenWidthDp < TABLET_MIN_SW_DP
}

internal fun applyPlayOverlayMargins(
    context: Context,
    binding: ActivityPlaySurfaceBinding,
    isTelevision: Boolean,
    overlayOpen: Boolean,
    baseTopInsetPx: Int,
    baseStartInsetPx: Int,
    baseBottomInsetPx: Int,
) {
    val res = context.resources
    val safeH =
        if (isTelevision) {
            res.getDimensionPixelSize(R.dimen.tv_safe_horizontal)
        } else {
            res.getDimensionPixelSize(R.dimen.spacing_xl) + baseStartInsetPx
        }
    val safeTop =
        if (isTelevision) {
            res.getDimensionPixelSize(R.dimen.tv_safe_vertical)
        } else {
            res.getDimensionPixelSize(R.dimen.spacing_xl) + baseTopInsetPx
        }
    val safeBottom =
        if (isTelevision) {
            res.getDimensionPixelSize(R.dimen.tv_safe_vertical)
        } else {
            res.getDimensionPixelSize(R.dimen.spacing_3xl) + baseBottomInsetPx
        }
    val hudTop =
        if (overlayOpen) {
            safeTop + res.getDimensionPixelSize(R.dimen.play_hud_offset_under_topbar)
        } else {
            safeTop
        }
    setViewMargins(binding.playTelemetryHud, start = safeH, top = hudTop)
    setViewMargins(binding.playStatusBanner, top = safeTop)
    setViewMargins(binding.playSummonHandle, top = baseTopInsetPx)
    setViewMargins(binding.playOverlayTopBar, top = safeTop)
    setViewMargins(binding.playOverlayBottomScroll, start = safeH, end = safeH, bottom = safeBottom)
}

private fun setViewMargins(
    view: View,
    start: Int? = null,
    top: Int? = null,
    end: Int? = null,
    bottom: Int? = null,
) {
    val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
    var changed = false
    if (start != null && lp.marginStart != start) {
        lp.marginStart = start
        changed = true
    }
    if (top != null && lp.topMargin != top) {
        lp.topMargin = top
        changed = true
    }
    if (end != null && lp.marginEnd != end) {
        lp.marginEnd = end
        changed = true
    }
    if (bottom != null && lp.bottomMargin != bottom) {
        lp.bottomMargin = bottom
        changed = true
    }
    if (changed) view.layoutParams = lp
}

internal fun renderPlayOverlayHeader(
    binding: ActivityPlaySurfaceBinding,
    appName: String,
    pcName: String,
) {
    val title =
        when {
            appName.isNotEmpty() && pcName.isNotEmpty() -> "$appName \u00B7 $pcName"
            appName.isNotEmpty() -> appName
            else -> pcName
        }
    binding.playOverlayTopBar.isVisible = title.isNotEmpty()
    binding.tvPlayOverlayTitle.text = title
}

internal fun renderPlayOverlayActions(
    context: Context,
    binding: ActivityPlaySurfaceBinding,
    spec: PlayOverlaySpec,
    visibleActions: List<PlayOverlayAction>,
    closeState: PlayAppCloseState,
    isTelevision: Boolean,
) {
    binding.btnPlayActionResume.isVisible = PlayOverlayAction.RESUME in visibleActions
    binding.btnPlayActionLeave.isVisible = PlayOverlayAction.LEAVE_STREAM in visibleActions
    val leaveDescRes =
        if (isTelevision) {
            R.string.dish_the_picture_stops_here_the_app_keeps_running
        } else {
            R.string.dish_stops_viewing_here_the_app_keeps_running_on_the_pc_so_you_can
        }
    ViewCompat.setStateDescription(binding.btnPlayActionLeave, context.getString(leaveDescRes))
    bindPlayCloseAction(context, binding, spec, PlayOverlayAction.CLOSE_APP in visibleActions, closeState)
    val telemetryLabelRes =
        when (spec.telemetryMode) {
            PlayTelemetryHudMode.OFF -> R.string.play_telemetry_off
            PlayTelemetryHudMode.COMPACT -> R.string.play_telemetry_compact
            PlayTelemetryHudMode.FULL -> R.string.play_telemetry_on
        }
    binding.btnPlayActionTelemetry.setText(telemetryLabelRes)
    bindPlaySoundAction(context, binding, spec.soundState)
    binding.btnPlayActionMoveScreen.isVisible = PlayOverlayAction.MOVE_SCREEN in visibleActions
    binding.btnPlayActionViewers.isVisible = PlayOverlayAction.VIEWERS in visibleActions
    binding.btnPlayActionQuality.isVisible = PlayOverlayAction.QUALITY in visibleActions
    binding.btnPlayActionMode.isVisible = PlayOverlayAction.MODE in visibleActions
    binding.btnPlayActionControls.isVisible = PlayOverlayAction.CONTROLS in visibleActions
}

private fun bindPlayCloseAction(
    context: Context,
    binding: ActivityPlaySurfaceBinding,
    spec: PlayOverlaySpec,
    visible: Boolean,
    closeState: PlayAppCloseState,
) {
    binding.btnPlayActionCloseApp.isVisible = visible
    if (!visible) return
    val labelRes = if (closeState == PlayAppCloseState.STILL_RUNNING) R.string.dish_force_close else R.string.dish_close_app
    binding.btnPlayActionCloseApp.setText(labelRes)
    val appName = spec.closeableApp?.name.orEmpty()
    val closeDesc =
        if (appName.isNotEmpty()) {
            context.getString(R.string.dish_closes_s_on_the_pc_and_stops_the_stream, appName)
        } else {
            null
        }
    ViewCompat.setStateDescription(binding.btnPlayActionCloseApp, closeDesc)
}

private fun bindPlaySoundAction(
    context: Context,
    binding: ActivityPlaySurfaceBinding,
    soundState: PlaySoundActionState,
) {
    val btn = binding.btnPlayActionSound
    when (soundState) {
        PlaySoundActionState.AUDIO_STREAM -> {
            btn.isEnabled = true
            btn.setText(R.string.play_action_audio_stream)
            btn.setTextColor(context.getColor(R.color.dish_on_surface))
            ViewCompat.setStateDescription(btn, null)
        }
        PlaySoundActionState.MUTE -> {
            btn.isEnabled = true
            btn.setText(R.string.dish_mute)
            btn.setTextColor(context.getColor(R.color.dish_on_surface))
            ViewCompat.setStateDescription(btn, null)
        }
        PlaySoundActionState.UNMUTE -> {
            btn.isEnabled = true
            btn.setText(R.string.dish_unmute)
            btn.setTextColor(context.getColor(R.color.dish_on_surface))
            ViewCompat.setStateDescription(btn, null)
        }
        PlaySoundActionState.SOUND_HERE -> {
            btn.isEnabled = true
            btn.setText(R.string.dish_sound_here)
            btn.setTextColor(context.getColor(R.color.dish_on_surface))
            ViewCompat.setStateDescription(btn, null)
        }
        PlaySoundActionState.UNAVAILABLE -> {
            btn.isEnabled = false
            btn.setText(R.string.dish_sound_not_supported)
            btn.setTextColor(context.getColor(R.color.dish_disabled))
            ViewCompat.setStateDescription(btn, context.getString(R.string.dish_sound_not_supported))
        }
    }
}

internal fun resolveTvOverlayFocusTarget(
    visibleActions: List<PlayOverlayAction>,
    defaultFocus: PlayOverlayAction,
    currentFocus: PlayOverlayAction?,
    resetFocus: Boolean,
    restoreFocus: PlayOverlayAction? = null,
): PlayOverlayAction? =
    when {
        restoreFocus != null ->
            when {
                restoreFocus in visibleActions -> restoreFocus
                defaultFocus in visibleActions -> defaultFocus
                else -> visibleActions.firstOrNull()
            }
        resetFocus -> if (defaultFocus in visibleActions) defaultFocus else visibleActions.firstOrNull()
        currentFocus != null && currentFocus !in visibleActions ->
            if (PlayOverlayAction.LEAVE_STREAM in visibleActions) PlayOverlayAction.LEAVE_STREAM else visibleActions.firstOrNull()
        else -> null
    }
