// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.content.DialogInterface
import android.util.TypedValue
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PLAY_OVERLAY_AUTO_HIDE_MS
import com.tinkernorth.dish.composer.PlayAppCloseState
import com.tinkernorth.dish.composer.PlayHudLabels
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlaySoundActionState
import com.tinkernorth.dish.composer.effectiveActiveStreamCountFor
import com.tinkernorth.dish.composer.playOverlayAutoHidePaused
import com.tinkernorth.dish.composer.shouldShowPlaySummonHandle
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.ui.tv.nextTvOverlayAction
import com.tinkernorth.dish.ui.tv.tvOverlayActionsFor

internal class PlayCommandBarNavCallbacks(
    val onSummonOverlay: () -> Unit,
    val onDismissOverlay: () -> Unit,
    val onLeaveStream: () -> Unit,
    val onCloseAppConfirmed: (ScreenApp, Boolean) -> Unit,
    val onCycleTelemetry: () -> Unit,
    val onMuteSound: () -> Unit,
    val onRestoreSound: () -> Unit,
    val onToggleSessionMode: () -> Unit,
)

internal class PlayCommandBarSheetCallbacks(
    val onOpenVideoStream: () -> Unit,
    val onOpenAudioStream: () -> Unit,
    val onOpenMoveScreen: () -> Unit,
    val onOpenViewers: () -> Unit,
    val onOpenControls: () -> Unit,
)

internal class PlayCommandBarCallbacks(
    val nav: PlayCommandBarNavCallbacks,
    val sheets: PlayCommandBarSheetCallbacks,
)

/**
 * Pure `Context` + ViewBinding binder for the passive XML views kept outside `playSurfaceOverlayHost`
 * (`playTelemetryHud`, `playSummonHandle`, `playStatusBanner`, `playCommandOverlay`) per ERR-R4-18.
 * Zero `PlaySurfaceActivity` coupling (passes Rule N4).
 */
internal class PlaySurfaceCommandBarBinder(
    private val context: Context,
    private val binding: ActivityPlaySurfaceBinding,
    private val isTelevision: Boolean,
    private val isLocalSoundMuted: () -> Boolean,
    private val callbacks: PlayCommandBarCallbacks,
) {
    private val presenter = PlayCommandBarPresenter(context, binding, isTelevision)
    private var snapshot = PlaySurfaceUiSnapshot()
    private var currentLayer = PlayLayer.NONE
    private var useComposeQuickPill = false
    private var overlayOpen = false
    private var pointerHovered = false
    private var nonTvFocusInside = false
    private var baseTopInsetPx = 0
    private var baseStartInsetPx = 0
    private var baseBottomInsetPx = 0
    private var activeOverlayActions: List<PlayOverlayAction> = emptyList()
    private var focusedOverlayAction: PlayOverlayAction? = null
    private var lastTelemetryHudText: String? = null
    private var closeDialog: AlertDialog? = null

    private val autoHideRunnable = Runnable(::hideOverlayIfAllowed)
    private val hoverListener = CommandBarHoverListener(::onOverlayHoverChanged)
    private val dialogDismissListener = CloseAppDialogDismissListener(::onCloseDialogDismissed)

    val isOverlayOpen: Boolean get() = overlayOpen
    val isDialogOpen: Boolean get() = closeDialog?.isShowing == true

    fun hudLabels(): PlayHudLabels = presenter.hudLabels()

    fun install(
        initialLayer: PlayLayer,
        useComposeQuickPill: Boolean,
    ) {
        currentLayer = initialLayer
        this.useComposeQuickPill = useComposeQuickPill
        val hudSizePx = context.resources.getDimension(if (isTelevision) R.dimen.text_body_lg else R.dimen.text_label)
        binding.tvPlayTelemetryHud.setTextSize(TypedValue.COMPLEX_UNIT_PX, hudSizePx)
        binding.btnPlayActionControls.isVisible = !isTelevision
        applyDynamicMargins()
        wireActionListeners()
        renderAll()
    }

    fun render(next: PlaySurfaceUiSnapshot) {
        snapshot = next
        renderAll()
    }

    fun onLayerChanged(layer: PlayLayer) {
        currentLayer = layer
        renderSummonHandle()
        if (overlayOpen) refreshOverlayActions(resetFocus = false)
    }

    fun applyCutoutInsets(
        topPx: Int,
        startPx: Int,
        bottomPx: Int,
    ) {
        if (isTelevision) return
        baseTopInsetPx = topPx
        baseStartInsetPx = startPx
        baseBottomInsetPx = bottomPx
        applyDynamicMargins()
    }

    fun setCommandOverlayVisible(
        visible: Boolean,
        restoreFocus: PlayOverlayAction? = null,
    ) {
        if (visible) {
            overlayOpen = true
            binding.playCommandOverlay.isVisible = true
            presenter.renderHeader(snapshot, isLocalSoundMuted())
            refreshOverlayActions(resetFocus = restoreFocus == null, restoreFocus = restoreFocus)
            renderSummonHandle()
            applyDynamicMargins()
            scheduleOverlayAutoHide()
        } else if (overlayOpen) {
            overlayOpen = false
            pointerHovered = false
            nonTvFocusInside = false
            focusedOverlayAction = null
            binding.playCommandOverlay.isVisible = false
            binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
            renderSummonHandle()
            applyDynamicMargins()
        }
    }

    fun cancelAutoHide() {
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
    }

    fun resetAutoHide() {
        if (overlayOpen) scheduleOverlayAutoHide()
    }

    fun activateFocusedTvAction(): Boolean {
        val focused = focusedOverlayAction ?: return false
        presenter.actionViewFor(focused).performClick()
        return true
    }

    fun handleTvOverlayDpad(keyCode: Int): Boolean {
        val next = nextTvOverlayAction(activeOverlayActions, focusedOverlayAction, keyCode) ?: return false
        focusedOverlayAction = next
        presenter.actionViewFor(next).requestFocus()
        scheduleOverlayAutoHide()
        return true
    }

    fun dismissPopups() {
        closeDialog?.dismiss()
        closeDialog = null
        setCommandOverlayVisible(false)
    }

    fun dispose() {
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
        dismissPopups()
    }

    private fun renderAll() {
        binding.btnPlayActionMode.setText(
            if (snapshot.sessionMode == SessionMode.DESKTOP) R.string.dish_mode_desktop else R.string.dish_mode_game,
        )
        presenter.renderBanner(snapshot)
        renderSummonHandle()
        renderTelemetryHud()
        if (overlayOpen) {
            presenter.renderHeader(snapshot, isLocalSoundMuted())
            refreshOverlayActions(resetFocus = false)
        }
    }

    private fun wireActionListeners() {
        binding.playSummonHandle.setOnClickListener { callbacks.nav.onSummonOverlay() }
        binding.playOverlayScrim.setOnClickListener { callbacks.nav.onDismissOverlay() }
        binding.playTelemetryHud.contentDescription = context.getString(R.string.dish_telemetry)
        binding.btnPlayBannerForceClose.setOnClickListener { onForceCloseClicked() }
        binding.btnPlayActionResume.setOnClickListener { callbacks.nav.onDismissOverlay() }
        binding.btnPlayActionLeave.setOnClickListener { callbacks.nav.onLeaveStream() }
        binding.btnPlayActionCloseApp.setOnClickListener { onCloseAppClicked() }
        binding.btnPlayActionMoveScreen.setOnClickListener { callbacks.sheets.onOpenMoveScreen() }
        binding.btnPlayActionViewers.setOnClickListener { callbacks.sheets.onOpenViewers() }
        binding.btnPlayActionTelemetry.setOnClickListener { onTelemetryClicked() }
        binding.btnPlayActionSound.setOnClickListener { onSoundClicked() }
        binding.btnPlayActionQuality.setOnClickListener { callbacks.sheets.onOpenVideoStream() }
        binding.btnPlayActionMode.setOnClickListener { onModeClicked() }
        if (!isTelevision) {
            binding.btnPlayActionControls.setOnClickListener { callbacks.sheets.onOpenControls() }
        }
        binding.playOverlayActionBar.setOnHoverListener(hoverListener)
        binding.playOverlayTopBar.setOnHoverListener(hoverListener)
        for (action in PlayOverlayAction.entries) {
            presenter.actionViewFor(action).setOnFocusChangeListener(CommandBarFocusListener(::onActionFocusChanged, action))
        }
    }

    private fun onActionFocusChanged(
        action: PlayOverlayAction,
        hasFocus: Boolean,
    ) {
        if (hasFocus) {
            focusedOverlayAction = action
            if (!isTelevision) nonTvFocusInside = true
        } else if (!isTelevision && focusedOverlayAction == action) {
            nonTvFocusInside = false
        }
        if (overlayOpen) scheduleOverlayAutoHide()
    }

    private fun onOverlayHoverChanged(hovered: Boolean) {
        pointerHovered = hovered
        scheduleOverlayAutoHide()
    }

    private fun onCloseDialogDismissed(dialog: DialogInterface) {
        if (closeDialog === dialog) {
            closeDialog = null
            if (isTelevision && overlayOpen) binding.btnPlayActionCloseApp.requestFocus()
            scheduleOverlayAutoHide()
        }
    }

    private fun onCloseAppClicked() {
        val app = presenter.overlaySpecFor(currentLayer, snapshot).closeableApp ?: snapshot.closingApp ?: return
        confirmCloseApp(app, force = snapshot.closeState == PlayAppCloseState.STILL_RUNNING)
    }

    private fun onForceCloseClicked() {
        val app = snapshot.closingApp ?: presenter.overlaySpecFor(currentLayer, snapshot).closeableApp ?: return
        confirmCloseApp(app, force = true)
    }

    private fun onTelemetryClicked() {
        callbacks.nav.onCycleTelemetry()
        scheduleOverlayAutoHide()
    }

    private fun onModeClicked() {
        callbacks.nav.onToggleSessionMode()
        scheduleOverlayAutoHide()
    }

    private fun onSoundClicked() {
        when (presenter.overlaySpecFor(currentLayer, snapshot).soundState) {
            PlaySoundActionState.AUDIO_STREAM -> {
                callbacks.sheets.onOpenAudioStream()
                return
            }
            PlaySoundActionState.MUTE -> callbacks.nav.onMuteSound()
            PlaySoundActionState.UNMUTE, PlaySoundActionState.SOUND_HERE -> callbacks.nav.onRestoreSound()
            PlaySoundActionState.UNAVAILABLE -> return
        }
        scheduleOverlayAutoHide()
    }

    private fun confirmCloseApp(
        app: ScreenApp,
        force: Boolean,
    ) {
        closeDialog?.dismiss()
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
        val viewerCount = effectiveActiveStreamCountFor(snapshot.screen?.state, viewingHere = true)
        closeDialog =
            showPlayCloseAppDialog(
                context = context,
                app = app,
                force = force,
                viewerCount = viewerCount,
                onConfirm = CloseAppConfirmClickListener(callbacks.nav.onCloseAppConfirmed, app, force),
                onDismiss = dialogDismissListener,
            )
    }

    private fun refreshOverlayActions(
        resetFocus: Boolean,
        restoreFocus: PlayOverlayAction? = null,
    ) {
        val spec = presenter.overlaySpecFor(currentLayer, snapshot)
        val visibleActions = if (isTelevision) tvOverlayActionsFor(spec) else spec.actions
        activeOverlayActions = visibleActions
        renderPlayOverlayActions(context, binding, spec, visibleActions, snapshot.closeState, isTelevision)
        if (!isTelevision) return
        val target =
            resolveTvOverlayFocusTarget(
                visibleActions = visibleActions,
                defaultFocus = spec.defaultFocusAction,
                currentFocus = focusedOverlayAction,
                resetFocus = resetFocus,
                restoreFocus = restoreFocus,
            )
        if (target != null) {
            focusedOverlayAction = target
            presenter.actionViewFor(target).requestFocus()
        }
    }

    private fun renderSummonHandle() {
        val showHandle = !useComposeQuickPill && shouldShowPlaySummonHandle(isTelevision, currentLayer, overlayOpen)
        binding.playSummonHandle.isVisible = showHandle
    }

    private fun renderTelemetryHud() {
        val text = snapshot.telemetryHud.formattedText
        if (text == null) {
            binding.playTelemetryHud.isVisible = false
            return
        }
        if (text != lastTelemetryHudText) {
            lastTelemetryHudText = text
            binding.tvPlayTelemetryHud.text = text
        }
        binding.playTelemetryHud.isVisible = true
    }

    private fun applyDynamicMargins() {
        applyPlayOverlayMargins(
            context = context,
            binding = binding,
            isTelevision = isTelevision,
            overlayOpen = overlayOpen,
            baseTopInsetPx = baseTopInsetPx,
            baseStartInsetPx = baseStartInsetPx,
            baseBottomInsetPx = baseBottomInsetPx,
        )
    }

    private fun scheduleOverlayAutoHide() {
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
        if (!overlayOpen) return
        val paused =
            playOverlayAutoHidePaused(
                pointerHovered = pointerHovered,
                focusPinned = !isTelevision && nonTvFocusInside,
                dialogOpen = isDialogOpen,
                screenReaderOn = presenter.isTouchExplorationActive(),
            )
        if (!paused) binding.playCommandOverlay.postDelayed(autoHideRunnable, PLAY_OVERLAY_AUTO_HIDE_MS)
    }

    private fun hideOverlayIfAllowed() {
        if (!overlayOpen) return
        val paused =
            playOverlayAutoHidePaused(
                pointerHovered = pointerHovered,
                focusPinned = !isTelevision && nonTvFocusInside,
                dialogOpen = isDialogOpen,
                screenReaderOn = presenter.isTouchExplorationActive(),
            )
        if (!paused) callbacks.nav.onDismissOverlay()
    }
}
