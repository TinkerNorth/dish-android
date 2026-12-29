// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayPillMessageKind
import com.tinkernorth.dish.composer.PlayPillStatus
import com.tinkernorth.dish.composer.PlayPillTone
import com.tinkernorth.dish.composer.StreamingDiagnosticKind
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding

internal fun renderPlayStatusBanner(
    context: Context,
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
    binding.tvPlayBannerText.setTextColor(context.getColor(textColor))
    binding.pbPlayBannerProgress.isVisible = status.tone == PlayPillTone.PROGRESS
    binding.ivPlayBannerMark.isVisible = status.tone != PlayPillTone.PROGRESS
    if (status.tone == PlayPillTone.WARNING) {
        binding.ivPlayBannerMark.setImageResource(R.drawable.ic_mark_triangle)
        binding.ivPlayBannerMark.imageTintList = ColorStateList.valueOf(context.getColor(R.color.dish_warning))
    } else if (status.tone == PlayPillTone.MUTED) {
        binding.ivPlayBannerMark.setImageResource(R.drawable.ic_mark_dot)
        binding.ivPlayBannerMark.imageTintList = ColorStateList.valueOf(context.getColor(R.color.dish_muted))
    }
    binding.btnPlayBannerForceClose.isVisible = status.kind == PlayPillMessageKind.STILL_RUNNING
}

internal fun showPlayCloseAppDialog(
    context: Context,
    app: ScreenApp,
    force: Boolean,
    viewerCount: Int = 1,
    onConfirm: DialogInterface.OnClickListener,
    onDismiss: DialogInterface.OnDismissListener,
): AlertDialog {
    val count = viewerCount.coerceAtLeast(1)
    val builder =
        if (force) {
            MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.dish_force_close_s, app.name))
                .setMessage(context.getString(R.string.dish_unsaved_progress_in_s_will_be_lost, app.name))
                .setPositiveButton(R.string.dish_force_close, onConfirm)
        } else {
            val body =
                context.resources.getQuantityString(
                    R.plurals.dish_close_app_confirm_viewers,
                    count,
                    app.name,
                    count,
                )
            MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.dish_close_s, app.name))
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

internal fun streamingDiagnosticTextFor(
    context: Context,
    kind: StreamingDiagnosticKind,
): String =
    when (kind) {
        StreamingDiagnosticKind.MEDIA_UDP_BLOCKED -> context.getString(R.string.dish_diag_udp_blocked)
        StreamingDiagnosticKind.HEADLESS_MONITOR_OFF -> context.getString(R.string.dish_diag_headless_monitor)
        StreamingDiagnosticKind.WIFI_CONGESTION -> context.getString(R.string.dish_diag_wifi_congestion)
        StreamingDiagnosticKind.DECODER_FAILED_FALLBACK_H264 -> context.getString(R.string.dish_diag_decoder_h264)
    }

internal fun playBannerTextFor(
    context: Context,
    kind: PlayPillMessageKind,
    stillRunningAppName: String,
): String =
    when (kind) {
        PlayPillMessageKind.STARTING -> context.getString(R.string.dish_starting)
        PlayPillMessageKind.STOPPED_RESPONDING -> context.getString(R.string.dish_stopped_responding)
        PlayPillMessageKind.SCREEN_NOT_AVAILABLE -> context.getString(R.string.dish_screen_not_available)
        PlayPillMessageKind.CLOSING -> context.getString(R.string.dish_closing)
        PlayPillMessageKind.STILL_RUNNING ->
            if (stillRunningAppName.isNotEmpty()) {
                context.getString(R.string.dish_s_is_still_running, stillRunningAppName)
            } else {
                context.getString(R.string.dish_still_running)
            }
        PlayPillMessageKind.SOUND_FAILED -> context.getString(R.string.dish_couldn_t_play_the_sound)
        PlayPillMessageKind.SOUND_OFF -> context.getString(R.string.dish_sound_off)
        PlayPillMessageKind.GAMEPAD_NOTICE ->
            context.getString(R.string.dish_controllers_connect_through_dish_on_your_phone)
    }
