// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.content.res.ColorStateList
import android.text.SpannableString
import android.text.Spanned
import android.text.style.TypefaceSpan
import android.view.Menu
import android.view.MenuItem
import android.view.accessibility.AccessibilityManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PLAY_PILL_AUTO_HIDE_MS
import com.tinkernorth.dish.composer.PLAY_PILL_CLOSING_TIMEOUT_MS
import com.tinkernorth.dish.composer.PLAY_PILL_TRANSIENT_STATUS_MS
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayPillInput
import com.tinkernorth.dish.composer.PlayPillMenuSpec
import com.tinkernorth.dish.composer.PlayPillMessageKind
import com.tinkernorth.dish.composer.PlayPillStatus
import com.tinkernorth.dish.composer.PlayPillTone
import com.tinkernorth.dish.composer.playPillMenuFor
import com.tinkernorth.dish.composer.playPillStatusFor
import com.tinkernorth.dish.composer.playPillStaysVisible
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ViewerPhase

internal class PlayPillActions(
    val onBack: () -> Unit,
    val onSelectLayer: (PlayLayer) -> Unit,
    val onSoundHere: () -> Unit,
    val onCloseAppConfirmed: (ScreenApp) -> Unit,
)

/**
 * Drives the floating Play pill over a PC's picture: Back (with platform name + stopping hint),
 * single prioritized status readout, overflow menu (Controls, Sound here, Picture figures, Close
 * app), 3-second auto-hide, and Closing / Still running / Sound transient timers (D-91).
 */
internal class PlaySurfacePillController(
    private val activity: PlaySurfaceActivity,
    private val binding: ActivityPlaySurfaceBinding,
    private val actions: PlayPillActions,
) {
    private var hasShownFirstPicture = false
    private var viewerPhase = ViewerPhase.OPENING
    private var hostHidesItsScreen = false
    private var closingActive = false
    private var stillRunningVisible = false
    private var soundFailedVisible = false
    private var soundOffVisible = false
    private var menuOpen = false
    private var currentLayer = PlayLayer.NONE
    private var currentScreen: PcScreen? = null
    private var currentFeatures: HostFeatureSet? = null
    private var currentPictureFigures: String? = null

    private var activeMenu: PopupMenu? = null
    private var closeDialog: AlertDialog? = null

    private val autoHideRunnable = Runnable(::hidePillIfAllowed)
    private val closingTimeoutRunnable = Runnable(::onClosingTimedOut)
    private val clearStillRunningRunnable = Runnable(::clearStillRunning)
    private val clearSoundFailedRunnable = Runnable(::clearSoundFailed)
    private val clearSoundOffRunnable = Runnable(::clearSoundOff)

    fun install(initialLayer: PlayLayer) {
        currentLayer = initialLayer
        binding.btnPlayPillBack.contentDescription = activity.getString(R.string.play_pill_back)
        ViewCompat.setStateDescription(
            binding.btnPlayPillBack,
            activity.getString(R.string.dish_the_picture_stops_here_the_app_keeps_running),
        )
        binding.btnPlayPillBack.setOnClickListener { actions.onBack() }
        binding.btnPlayPillMenu.setOnClickListener { openMenu() }
        renderAndScheduleHide(reveal = true)
    }

    fun onLayerChanged(layer: PlayLayer) {
        currentLayer = layer
    }

    fun updateState(
        screen: PcScreen?,
        features: HostFeatureSet?,
        phase: ViewerPhase,
        hasFirstPicture: Boolean,
        hostHidesScreen: Boolean,
        pictureFigures: String?,
    ) {
        currentScreen = screen
        currentFeatures = features
        viewerPhase = phase
        hasShownFirstPicture = hasFirstPicture
        hostHidesItsScreen = hostHidesScreen
        currentPictureFigures = pictureFigures
        if (closingActive && screen?.state?.app == null) {
            closingActive = false
            binding.playPill.removeCallbacks(closingTimeoutRunnable)
        }
        renderAndScheduleHide(reveal = false)
    }

    fun showSoundFailed() {
        soundFailedVisible = true
        binding.playPill.removeCallbacks(clearSoundFailedRunnable)
        binding.playPill.postDelayed(clearSoundFailedRunnable, PLAY_PILL_TRANSIENT_STATUS_MS)
        renderAndScheduleHide(reveal = true)
    }

    fun showSoundOff() {
        soundOffVisible = true
        binding.playPill.removeCallbacks(clearSoundOffRunnable)
        binding.playPill.postDelayed(clearSoundOffRunnable, PLAY_PILL_TRANSIENT_STATUS_MS)
        renderAndScheduleHide(reveal = true)
    }

    fun reveal() {
        renderAndScheduleHide(reveal = true)
    }

    fun dismissPopups() {
        activeMenu?.dismiss()
        activeMenu = null
        menuOpen = false
        closeDialog?.dismiss()
        closeDialog = null
    }

    fun dispose() {
        binding.playPill.removeCallbacks(autoHideRunnable)
        binding.playPill.removeCallbacks(closingTimeoutRunnable)
        binding.playPill.removeCallbacks(clearStillRunningRunnable)
        binding.playPill.removeCallbacks(clearSoundFailedRunnable)
        binding.playPill.removeCallbacks(clearSoundOffRunnable)
        dismissPopups()
    }

    private fun currentStatus(): PlayPillStatus? =
        playPillStatusFor(
            PlayPillInput(
                hasShownFirstPicture = hasShownFirstPicture,
                viewerPhase = viewerPhase,
                hostHidesItsScreen = hostHidesItsScreen,
                closingActive = closingActive,
                stillRunningVisible = stillRunningVisible,
                soundFailedVisible = soundFailedVisible,
                soundOffVisible = soundOffVisible,
            ),
        )

    private fun renderAndScheduleHide(reveal: Boolean) {
        val status = currentStatus()
        renderStatus(status)
        val staysVisible = playPillStaysVisible(status != null, menuOpen, isScreenReaderActive())
        if (staysVisible || reveal) {
            binding.playPill.isVisible = true
        }
        binding.playPill.removeCallbacks(autoHideRunnable)
        if (!staysVisible && binding.playPill.isVisible) {
            binding.playPill.postDelayed(autoHideRunnable, PLAY_PILL_AUTO_HIDE_MS)
        }
    }

    private fun renderStatus(status: PlayPillStatus?) {
        if (status == null) {
            binding.playPillStatusGroup.isVisible = false
            return
        }
        binding.playPillStatusGroup.isVisible = true
        binding.tvPlayPillStatus.setText(statusStringRes(status.kind))
        val textColor =
            when (status.tone) {
                PlayPillTone.WARNING -> R.color.dish_warning
                PlayPillTone.MUTED -> R.color.dish_muted
                PlayPillTone.PROGRESS -> R.color.dish_on_surface
            }
        binding.tvPlayPillStatus.setTextColor(activity.getColor(textColor))
        binding.pbPlayPillProgress.isVisible = status.tone == PlayPillTone.PROGRESS
        binding.ivPlayPillMark.isVisible = status.tone != PlayPillTone.PROGRESS
        if (status.tone == PlayPillTone.WARNING) {
            binding.ivPlayPillMark.setImageResource(R.drawable.ic_mark_triangle)
            binding.ivPlayPillMark.imageTintList = ColorStateList.valueOf(activity.getColor(R.color.dish_warning))
        } else if (status.tone == PlayPillTone.MUTED) {
            binding.ivPlayPillMark.setImageResource(R.drawable.ic_mark_dot)
            binding.ivPlayPillMark.imageTintList = ColorStateList.valueOf(activity.getColor(R.color.dish_muted))
        }
    }

    private fun hidePillIfAllowed() {
        val status = currentStatus()
        if (!playPillStaysVisible(status != null, menuOpen, isScreenReaderActive())) {
            binding.playPill.isVisible = false
        }
    }

    private fun isScreenReaderActive(): Boolean {
        val manager = activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        return manager?.isTouchExplorationEnabled == true
    }

    private fun openMenu() {
        val spec = playPillMenuFor(currentLayer, currentScreen, currentFeatures, currentPictureFigures)
        activeMenu?.dismiss()
        val popup = PopupMenu(activity, binding.btnPlayPillMenu)
        populateMenu(popup.menu, spec)
        popup.setOnMenuItemClickListener { item -> handleMenuClick(item, spec) }
        popup.setOnDismissListener(::onMenuDismissed)
        menuOpen = true
        activeMenu = popup
        renderAndScheduleHide(reveal = true)
        popup.show()
    }

    private fun onMenuDismissed(menu: PopupMenu) {
        if (activeMenu !== menu) return
        menuOpen = false
        activeMenu = null
        renderAndScheduleHide(reveal = false)
    }

    private fun populateMenu(
        menu: Menu,
        spec: PlayPillMenuSpec,
    ) {
        val controls = menu.addSubMenu(Menu.NONE, MENU_CONTROLS, 0, R.string.dish_controls)
        addLayerOption(controls, MENU_LAYER_NONE, R.string.dish_no_controls, spec.activeLayer == PlayLayer.NONE)
        addLayerOption(controls, MENU_LAYER_GAMEPAD, R.string.dish_gamepad, spec.activeLayer == PlayLayer.GAMEPAD)
        addLayerOption(controls, MENU_LAYER_TOUCHPAD, R.string.dish_touchpad, spec.activeLayer == PlayLayer.TOUCHPAD)
        addLayerOption(controls, MENU_LAYER_MOUSE, R.string.dish_mouse, spec.activeLayer == PlayLayer.MOUSE)
        controls.setGroupCheckable(GROUP_CONTROLS, true, true)
        if (spec.showSoundHere) {
            val label =
                if (spec.soundHereNotSupported) {
                    "${activity.getString(R.string.dish_sound_here)} · ${activity.getString(R.string.dish_sound_not_supported)}"
                } else {
                    activity.getString(R.string.dish_sound_here)
                }
            menu.add(Menu.NONE, MENU_SOUND_HERE, 1, label).isEnabled = spec.soundHereEnabled
        }
        spec.pictureFigures?.let { figures ->
            val mono = SpannableString("${activity.getString(R.string.dish_picture)}: $figures")
            mono.setSpan(TypefaceSpan("monospace"), 0, mono.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            menu.add(Menu.NONE, MENU_PICTURE_FIGURES, 2, mono).isEnabled = false
        }
        if (spec.closeableApp != null) {
            menu.add(Menu.NONE, MENU_CLOSE_APP, 3, R.string.dish_close_app)
        }
    }

    private fun addLayerOption(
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

    private fun handleMenuClick(
        item: MenuItem,
        spec: PlayPillMenuSpec,
    ): Boolean =
        when (item.itemId) {
            MENU_LAYER_NONE -> selectLayer(PlayLayer.NONE)
            MENU_LAYER_GAMEPAD -> selectLayer(PlayLayer.GAMEPAD)
            MENU_LAYER_TOUCHPAD -> selectLayer(PlayLayer.TOUCHPAD)
            MENU_LAYER_MOUSE -> selectLayer(PlayLayer.MOUSE)
            MENU_SOUND_HERE -> {
                actions.onSoundHere()
                true
            }
            MENU_CLOSE_APP -> {
                spec.closeableApp?.let(::confirmCloseApp)
                true
            }
            else -> false
        }

    private fun selectLayer(layer: PlayLayer): Boolean {
        currentLayer = layer
        actions.onSelectLayer(layer)
        return true
    }

    private fun confirmCloseApp(app: ScreenApp) {
        closeDialog?.dismiss()
        val body =
            buildString {
                append(activity.getString(R.string.dish_the_pc_asks_the_app_to_close_anything_not_saved_in_the_app_may))
                append("\n\n")
                append(activity.getString(R.string.dish_the_picture_stops_on_every_device_when_it_has_closed))
            }
        closeDialog =
            MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.dish_close_s, app.name))
                .setMessage(body)
                .setNegativeButton(R.string.dish_cancel, null)
                .setPositiveButton(R.string.dish_close) { _, _ -> startClosingApp(app) }
                .setOnDismissListener { closeDialog = null }
                .show()
    }

    private fun startClosingApp(app: ScreenApp) {
        closingActive = true
        stillRunningVisible = false
        binding.playPill.removeCallbacks(closingTimeoutRunnable)
        binding.playPill.removeCallbacks(clearStillRunningRunnable)
        binding.playPill.postDelayed(closingTimeoutRunnable, PLAY_PILL_CLOSING_TIMEOUT_MS)
        actions.onCloseAppConfirmed(app)
        renderAndScheduleHide(reveal = true)
    }

    private fun onClosingTimedOut() {
        if (!closingActive) return
        closingActive = false
        stillRunningVisible = true
        binding.playPill.removeCallbacks(clearStillRunningRunnable)
        binding.playPill.postDelayed(clearStillRunningRunnable, PLAY_PILL_TRANSIENT_STATUS_MS)
        renderAndScheduleHide(reveal = true)
    }

    private fun clearStillRunning() {
        stillRunningVisible = false
        renderAndScheduleHide(reveal = false)
    }

    private fun clearSoundFailed() {
        soundFailedVisible = false
        renderAndScheduleHide(reveal = false)
    }

    private fun clearSoundOff() {
        soundOffVisible = false
        renderAndScheduleHide(reveal = false)
    }

    private companion object {
        const val GROUP_CONTROLS = 1
        const val MENU_CONTROLS = 100
        const val MENU_LAYER_NONE = 101
        const val MENU_LAYER_GAMEPAD = 102
        const val MENU_LAYER_TOUCHPAD = 103
        const val MENU_LAYER_MOUSE = 104
        const val MENU_SOUND_HERE = 105
        const val MENU_PICTURE_FIGURES = 106
        const val MENU_CLOSE_APP = 107
    }
}

private fun statusStringRes(kind: PlayPillMessageKind): Int =
    when (kind) {
        PlayPillMessageKind.STARTING -> R.string.dish_starting
        PlayPillMessageKind.STOPPED_RESPONDING -> R.string.dish_stopped_responding
        PlayPillMessageKind.SCREEN_NOT_AVAILABLE -> R.string.dish_screen_not_available
        PlayPillMessageKind.CLOSING -> R.string.dish_closing
        PlayPillMessageKind.STILL_RUNNING -> R.string.dish_still_running
        PlayPillMessageKind.SOUND_FAILED -> R.string.dish_couldn_t_play_the_sound
        PlayPillMessageKind.SOUND_OFF -> R.string.dish_sound_off
    }
