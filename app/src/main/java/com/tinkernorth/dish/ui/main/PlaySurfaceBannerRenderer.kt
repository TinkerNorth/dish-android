// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.view.Menu
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayPillMessageKind
import com.tinkernorth.dish.composer.PlayPillStatus
import com.tinkernorth.dish.composer.PlayPillTone
import com.tinkernorth.dish.composer.StreamingDiagnosticKind
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding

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

internal fun streamingDiagnosticTextFor(
    activity: PlaySurfaceActivity,
    kind: StreamingDiagnosticKind,
): String =
    when (kind) {
        StreamingDiagnosticKind.MEDIA_UDP_BLOCKED -> activity.getString(R.string.dish_diag_udp_blocked)
        StreamingDiagnosticKind.HEADLESS_MONITOR_OFF -> activity.getString(R.string.dish_diag_headless_monitor)
        StreamingDiagnosticKind.WIFI_CONGESTION -> activity.getString(R.string.dish_diag_wifi_congestion)
        StreamingDiagnosticKind.DECODER_FAILED_FALLBACK_H264 -> activity.getString(R.string.dish_diag_decoder_h264)
    }

internal fun playBannerTextFor(
    activity: PlaySurfaceActivity,
    kind: PlayPillMessageKind,
    stillRunningAppName: String,
): String =
    when (kind) {
        PlayPillMessageKind.STARTING -> activity.getString(R.string.dish_starting)
        PlayPillMessageKind.STOPPED_RESPONDING -> activity.getString(R.string.dish_stopped_responding)
        PlayPillMessageKind.SCREEN_NOT_AVAILABLE -> activity.getString(R.string.dish_screen_not_available)
        PlayPillMessageKind.CLOSING -> activity.getString(R.string.dish_closing)
        PlayPillMessageKind.STILL_RUNNING ->
            if (stillRunningAppName.isNotEmpty()) {
                activity.getString(R.string.dish_s_is_still_running, stillRunningAppName)
            } else {
                activity.getString(R.string.dish_still_running)
            }
        PlayPillMessageKind.SOUND_FAILED -> activity.getString(R.string.dish_couldn_t_play_the_sound)
        PlayPillMessageKind.SOUND_OFF -> activity.getString(R.string.dish_sound_off)
        PlayPillMessageKind.GAMEPAD_NOTICE ->
            activity.getString(R.string.dish_controllers_connect_through_dish_on_your_phone)
    }

internal fun buildPlayControlsPopup(
    activity: PlaySurfaceActivity,
    anchor: View,
    currentLayer: PlayLayer,
    onMenuClick: PopupMenu.OnMenuItemClickListener,
    onDismiss: PopupMenu.OnDismissListener,
): PopupMenu {
    val popup = PopupMenu(activity, anchor)
    addControlLayerItem(popup.menu, MENU_LAYER_NONE, R.string.dish_no_controls, currentLayer == PlayLayer.NONE)
    addControlLayerItem(popup.menu, MENU_LAYER_GAMEPAD, R.string.dish_gamepad, currentLayer == PlayLayer.GAMEPAD)
    addControlLayerItem(popup.menu, MENU_LAYER_TOUCHPAD, R.string.dish_touchpad, currentLayer == PlayLayer.TOUCHPAD)
    addControlLayerItem(popup.menu, MENU_LAYER_MOUSE, R.string.dish_mouse, currentLayer == PlayLayer.MOUSE)
    popup.menu.setGroupCheckable(GROUP_CONTROLS, true, true)
    popup.setOnMenuItemClickListener(onMenuClick)
    popup.setOnDismissListener(onDismiss)
    return popup
}

internal fun playLayerForMenuItem(itemId: Int): PlayLayer? =
    when (itemId) {
        MENU_LAYER_NONE -> PlayLayer.NONE
        MENU_LAYER_GAMEPAD -> PlayLayer.GAMEPAD
        MENU_LAYER_TOUCHPAD -> PlayLayer.TOUCHPAD
        MENU_LAYER_MOUSE -> PlayLayer.MOUSE
        else -> null
    }

private fun addControlLayerItem(
    menu: Menu,
    id: Int,
    titleRes: Int,
    checked: Boolean,
) {
    menu.add(GROUP_CONTROLS, id, Menu.NONE, titleRes).apply {
        isCheckable = true
        isChecked = checked
    }
}

private const val GROUP_CONTROLS = 1
private const val MENU_LAYER_NONE = 101
private const val MENU_LAYER_GAMEPAD = 102
private const val MENU_LAYER_TOUCHPAD = 103
private const val MENU_LAYER_MOUSE = 104
