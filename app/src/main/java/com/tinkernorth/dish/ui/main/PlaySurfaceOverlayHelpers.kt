// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayAppCloseState
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlayOverlaySpec
import com.tinkernorth.dish.composer.PlayPillMessageKind
import com.tinkernorth.dish.composer.PlayPillStatus
import com.tinkernorth.dish.composer.PlayPillTone
import com.tinkernorth.dish.composer.PlaySoundActionState
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding

private const val TABLET_MIN_SW_DP = 600

internal fun isPhonePortraitSurface(
    activity: PlaySurfaceActivity,
    isTelevision: Boolean,
): Boolean {
    if (isTelevision) return false
    val cfg = activity.resources.configuration
    return cfg.orientation == Configuration.ORIENTATION_PORTRAIT && cfg.smallestScreenWidthDp < TABLET_MIN_SW_DP
}

internal fun applyPlayOverlayMargins(
    activity: PlaySurfaceActivity,
    binding: ActivityPlaySurfaceBinding,
    isTelevision: Boolean,
    overlayOpen: Boolean,
    baseTopInsetPx: Int,
    baseStartInsetPx: Int,
    baseBottomInsetPx: Int,
) {
    val res = activity.resources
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

internal fun renderPlayStatusBanner(
    activity: PlaySurfaceActivity,
    binding: ActivityPlaySurfaceBinding,
    status: PlayPillStatus?,
    text: String,
) {
    if (status == null) {
        binding.playStatusBanner.isVisible = false
        return
    }
    binding.playStatusBanner.isVisible = true
    binding.tvPlayBannerText.text = text
    val textColor =
        when (status.tone) {
            PlayPillTone.WARNING -> R.color.dish_warning
            PlayPillTone.MUTED -> R.color.dish_muted
            PlayPillTone.PROGRESS -> R.color.dish_on_surface
        }
    binding.tvPlayBannerText.setTextColor(activity.getColor(textColor))
    binding.pbPlayBannerProgress.isVisible = status.tone == PlayPillTone.PROGRESS
    binding.ivPlayBannerMark.isVisible = status.tone != PlayPillTone.PROGRESS
    if (status.tone == PlayPillTone.WARNING) {
        binding.ivPlayBannerMark.setImageResource(R.drawable.ic_mark_triangle)
        binding.ivPlayBannerMark.imageTintList = ColorStateList.valueOf(activity.getColor(R.color.dish_warning))
    } else if (status.tone == PlayPillTone.MUTED) {
        binding.ivPlayBannerMark.setImageResource(R.drawable.ic_mark_dot)
        binding.ivPlayBannerMark.imageTintList = ColorStateList.valueOf(activity.getColor(R.color.dish_muted))
    }
    binding.btnPlayBannerForceClose.isVisible = status.kind == PlayPillMessageKind.STILL_RUNNING
}

internal fun showPlayCloseAppDialog(
    activity: PlaySurfaceActivity,
    app: ScreenApp,
    force: Boolean,
    onConfirm: DialogInterface.OnClickListener,
    onDismiss: DialogInterface.OnDismissListener,
): AlertDialog {
    val builder =
        if (force) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.dish_force_close_s, app.name))
                .setMessage(activity.getString(R.string.dish_unsaved_progress_in_s_will_be_lost, app.name))
                .setPositiveButton(R.string.dish_force_close, onConfirm)
        } else {
            val body =
                buildString {
                    append(activity.getString(R.string.dish_the_pc_asks_the_app_to_close_anything_not_saved_in_the_app_may))
                    append("\n\n")
                    append(activity.getString(R.string.dish_the_picture_stops_on_every_device_when_it_has_closed))
                }
            MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.dish_close_s, app.name))
                .setMessage(body)
                .setPositiveButton(R.string.dish_close_app, onConfirm)
        }
    val dialog =
        builder
            .setNegativeButton(R.string.dish_cancel, null)
            .setOnDismissListener(onDismiss)
            .show()
    dialog.getButton(DialogInterface.BUTTON_NEGATIVE)?.requestFocus()
    return dialog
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
    activity: PlaySurfaceActivity,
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
    ViewCompat.setStateDescription(binding.btnPlayActionLeave, activity.getString(leaveDescRes))
    bindPlayCloseAction(activity, binding, spec, PlayOverlayAction.CLOSE_APP in visibleActions, closeState)
    binding.btnPlayActionTelemetry.setText(
        if (spec.telemetryEnabled) R.string.play_telemetry_on else R.string.play_telemetry_off,
    )
    bindPlaySoundAction(activity, binding, spec.soundState)
    binding.btnPlayActionControls.isVisible = PlayOverlayAction.CONTROLS in visibleActions
}

private fun bindPlayCloseAction(
    activity: PlaySurfaceActivity,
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
            activity.getString(R.string.dish_closes_s_on_the_pc_and_stops_the_stream, appName)
        } else {
            null
        }
    ViewCompat.setStateDescription(binding.btnPlayActionCloseApp, closeDesc)
}

private fun bindPlaySoundAction(
    activity: PlaySurfaceActivity,
    binding: ActivityPlaySurfaceBinding,
    soundState: PlaySoundActionState,
) {
    val btn = binding.btnPlayActionSound
    when (soundState) {
        PlaySoundActionState.MUTE -> {
            btn.isEnabled = true
            btn.setText(R.string.dish_mute)
            btn.setTextColor(activity.getColor(R.color.dish_on_surface))
            ViewCompat.setStateDescription(btn, null)
        }
        PlaySoundActionState.UNMUTE -> {
            btn.isEnabled = true
            btn.setText(R.string.dish_unmute)
            btn.setTextColor(activity.getColor(R.color.dish_on_surface))
            ViewCompat.setStateDescription(btn, null)
        }
        PlaySoundActionState.SOUND_HERE -> {
            btn.isEnabled = true
            btn.setText(R.string.dish_sound_here)
            btn.setTextColor(activity.getColor(R.color.dish_on_surface))
            ViewCompat.setStateDescription(btn, null)
        }
        PlaySoundActionState.UNAVAILABLE -> {
            btn.isEnabled = false
            btn.setText(R.string.dish_sound_not_supported)
            btn.setTextColor(activity.getColor(R.color.dish_disabled))
            ViewCompat.setStateDescription(btn, activity.getString(R.string.dish_sound_not_supported))
        }
    }
}

internal fun resolveTvOverlayFocusTarget(
    visibleActions: List<PlayOverlayAction>,
    defaultFocus: PlayOverlayAction,
    currentFocus: PlayOverlayAction?,
    resetFocus: Boolean,
): PlayOverlayAction? =
    when {
        resetFocus -> if (defaultFocus in visibleActions) defaultFocus else visibleActions.firstOrNull()
        currentFocus != null && currentFocus !in visibleActions ->
            if (PlayOverlayAction.LEAVE_STREAM in visibleActions) PlayOverlayAction.LEAVE_STREAM else visibleActions.firstOrNull()
        else -> null
    }
