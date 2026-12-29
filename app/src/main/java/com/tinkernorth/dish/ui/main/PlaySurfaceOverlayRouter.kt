// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlayOverlayEffect
import com.tinkernorth.dish.composer.PlayOverlayFrame
import com.tinkernorth.dish.composer.PlayOverlayStackState
import com.tinkernorth.dish.composer.parsePlayLayer
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.parsePlayControlMode
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.store.PlayControlModeStore
import com.tinkernorth.dish.ui.common.FoldAwareSession
import com.tinkernorth.dish.ui.common.Posture
import com.tinkernorth.dish.ui.tv.isGamepadButtonKeyCode
import com.tinkernorth.dish.ui.tv.isTvRemoteControlKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal fun resolveInitialPlayControlMode(
    isTelevision: Boolean,
    savedInstanceState: Bundle?,
    stateModeKey: String,
    intent: Intent,
    extraLayerKey: String,
    storedMode: PlayControlMode?,
): PlayControlMode {
    if (isTelevision) return PlayControlMode.NONE
    parsePlayControlMode(savedInstanceState?.getString(stateModeKey))?.let { return it }
    val extraLayer = parsePlayLayer(intent.getStringExtra(extraLayerKey))
    if (extraLayer != PlayLayer.NONE) return modeForLegacyLayer(extraLayer)
    return storedMode ?: PlayControlMode.NONE
}

internal fun applyPlaySurfaceWindowInsets(
    isTelevision: Boolean,
    overlay: PlaySurfacePillController?,
    chromeController: PlaySurfaceChromeController?,
    view: View,
    insets: WindowInsetsCompat,
): WindowInsetsCompat {
    if (!isTelevision && overlay != null) {
        applyPlayCutoutInsets(view, insets, overlay)
        val cutoutTop = insets.getInsets(WindowInsetsCompat.Type.displayCutout()).top
        val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
        val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        chromeController?.updateInsets(cutoutTop, imeVisible, imeBottom)
    }
    return insets
}

internal fun routePlaySurfaceKeyEvent(
    event: KeyEvent,
    isTelevision: Boolean,
    childSheetOpen: Boolean,
    overlay: PlaySurfacePillController,
    inputBridge: PlaySurfaceInputBridge,
    onLeave: () -> Unit,
    superDispatch: () -> Boolean,
): Boolean {
    val gamepad = isGamepadButtonKeyCode(event.keyCode)
    val tvHwKeyboard = isTelevision && !isTvRemoteControlKey(event.keyCode) && !gamepad
    return when {
        childSheetOpen || overlay.isDialogOpen -> superDispatch()
        overlay.isOverlayOpen ->
            if (isTelevision) handlePlayTvOverlayKey(event, overlay, onLeave, superDispatch) else superDispatch()
        tvHwKeyboard && inputBridge.tryForwardHardwareKeyboardKey(event) -> true
        isTelevision -> handlePlayTvKey(event, overlay, onLeave, superDispatch)
        !gamepad && inputBridge.tryForwardHardwareKeyboardKey(event) -> true
        else -> superDispatch()
    }
}

internal fun startPlayControlSurfaceObservers(
    owner: LifecycleOwner,
    controlModeStore: PlayControlModeStore,
    foldAwareSession: FoldAwareSession,
    gamepadRegistry: PhysicalGamepadRegistry,
    chromeController: () -> PlaySurfaceChromeController?,
    onPosture: (Posture) -> Unit,
    onPeripheralChanged: () -> Unit,
    onHardwareMouseChanged: (Boolean) -> Unit,
) {
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            controlModeStore.state.collect { prefs -> chromeController()?.updatePreferences(prefs) }
        }
    }
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            foldAwareSession.posture.collect(onPosture)
        }
    }
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            gamepadRegistry.devices.collect { onPeripheralChanged() }
        }
    }
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            gamepadRegistry.hasHardwareMouse.collect(onHardwareMouseChanged)
        }
    }
}

internal fun startPlayMediaObservers(
    owner: LifecycleOwner,
    isMoonlightSession: Boolean,
    connectionId: String,
    moonlight: MoonlightConnectionManager,
    screenController: ScreenController,
    media: PlaySurfaceMediaController,
    viewerPollMs: Long,
    fastPollMs: Long,
    onFastPoll: () -> Unit,
) {
    if (isMoonlightSession) {
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                moonlight.connections.collect { map -> media.handleMoonlightConnectionUpdate(map[connectionId]) }
            }
        }
    } else {
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                screenController.screens.state.collect { screens -> media.handleScreenSnapshot(screens[connectionId]) }
            }
        }
    }
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                media.pollViewerStatus()
                delay(viewerPollMs)
            }
        }
    }
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                onFastPoll()
                delay(fastPollMs)
            }
        }
    }
}

internal class PlayPictureLayoutListener(
    private val onSizeChanged: () -> Unit,
) : View.OnLayoutChangeListener {
    override fun onLayoutChange(
        v: View,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        oldLeft: Int,
        oldTop: Int,
        oldRight: Int,
        oldBottom: Int,
    ) {
        val sizeChanged = (right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)
        if (sizeChanged) onSizeChanged()
    }
}

internal class PlaySurfaceMouseCallback(
    private val onToggleKeyboard: () -> Unit,
    private val onSummonOverlay: () -> Unit,
    private val onViewportChanged: () -> Unit,
) : PlayMouseCanvasCallback {
    override fun onToggleKeyboardGesture() = onToggleKeyboard()

    override fun onSummonOverlayGesture() = onSummonOverlay()

    override fun onViewportTransformChanged() = onViewportChanged()
}

internal class PlayOverlaySyncTargets(
    val binding: ActivityPlaySurfaceBinding,
    val overlay: PlaySurfacePillController,
    val quickSettings: PlayQuickSettingsController?,
    val audioStream: PlayAudioStreamController?,
    val multiStream: PlaySurfaceMultiStreamController?,
    val chromeController: PlaySurfaceChromeController?,
    val onReconcilePointerCapture: () -> Unit,
)

internal fun syncPlayOverlayViewsFromStack(
    targets: PlayOverlaySyncTargets,
    stack: PlayOverlayStackState,
    effects: List<PlayOverlayEffect>,
) {
    val top = stack.top
    val restoreFocus = effects.filterIsInstance<PlayOverlayEffect.RestoreCommandFocus>().lastOrNull()?.action
    closeStaleChildOverlays(targets, top)
    applyTopPlayOverlayFrame(targets, top, stack.hasParent, restoreFocus)
    applyPlayOverlayEffects(targets, effects)
}

private fun closeStaleChildOverlays(
    targets: PlayOverlaySyncTargets,
    top: PlayOverlayFrame?,
) {
    if (top !is PlayOverlayFrame.VideoStream && targets.quickSettings?.isOpen == true) {
        targets.quickSettings.close(targets.binding.playQuickSettingsContainer)
    }
    if (top !is PlayOverlayFrame.AudioStream && targets.audioStream?.isOpen == true) {
        targets.audioStream.close(targets.binding.playAudioStreamContainer)
    }
    val multiOpen = targets.multiStream?.isAnyOpen == true
    val isMultiFrame = top is PlayOverlayFrame.MoveScreen || top is PlayOverlayFrame.ViewersRoster
    if (!isMultiFrame && multiOpen) {
        targets.multiStream.closeAll(targets.binding.playDestinationContainer, targets.binding.playRosterContainer)
    }
}

private fun applyTopPlayOverlayFrame(
    targets: PlayOverlaySyncTargets,
    top: PlayOverlayFrame?,
    hasParent: Boolean,
    restoreFocus: PlayOverlayAction?,
) {
    when (top) {
        is PlayOverlayFrame.CommandOverlay -> targets.overlay.summonOverlay(restoreFocus ?: top.focusedAction)
        PlayOverlayFrame.VideoStream -> {
            targets.overlay.dismissOverlay(notifyHost = false)
            targets.quickSettings?.open(targets.binding.playQuickSettingsContainer, hasParent)
        }
        PlayOverlayFrame.AudioStream -> {
            targets.overlay.dismissOverlay(notifyHost = false)
            targets.audioStream?.open(targets.binding.playAudioStreamContainer, hasParent)
        }
        PlayOverlayFrame.MoveScreen -> {
            targets.overlay.dismissOverlay(notifyHost = false)
            targets.multiStream?.openDestination(targets.binding.playDestinationContainer)
        }
        PlayOverlayFrame.ViewersRoster -> {
            targets.overlay.dismissOverlay(notifyHost = false)
            targets.multiStream?.openRoster(targets.binding.playRosterContainer)
        }
        PlayOverlayFrame.ControlsQuickPill -> {
            targets.overlay.dismissOverlay(notifyHost = false)
            targets.chromeController?.openControlsStrip()
        }
        null -> targets.overlay.dismissOverlay(notifyHost = false)
        else -> Unit
    }
}

internal fun animateAutoHideTouchControlsForPeripheral(
    context: Context,
    binding: ActivityPlaySurfaceBinding,
    gamepadRegistry: PhysicalGamepadRegistry,
    hasPad: Boolean,
    fadeMs: Long,
    onHideComplete: () -> Unit,
) {
    binding.playGamepadLayer.animate().cancel()
    binding.playGamepadLayer
        .animate()
        .alpha(0f)
        .setDuration(fadeMs)
        .withEndAction {
            onHideComplete()
            binding.playGamepadLayer.alpha = 1f
        }.start()
    if (!hasPad) return
    val padName =
        gamepadRegistry.devices.value.values
            .firstOrNull { !it.isDisconnecting }
            ?.name
            ?.takeIf(String::isNotBlank)
            ?: context.getString(R.string.nav_controllers)
    Toast
        .makeText(
            context,
            context.getString(R.string.dish_touch_controls_hidden_controller_connected, padName),
            Toast.LENGTH_SHORT,
        ).show()
}

internal fun applyPlayOverlayEffects(
    targets: PlayOverlaySyncTargets,
    effects: List<PlayOverlayEffect>,
) {
    for (effect in effects) {
        when (effect) {
            PlayOverlayEffect.CancelAutoHideTimer -> targets.overlay.cancelAutoHide()
            PlayOverlayEffect.ResetAutoHideTimer -> targets.overlay.resetAutoHide()
            PlayOverlayEffect.ReconcilePointerCaptureAndIntercept -> targets.onReconcilePointerCapture()
            is PlayOverlayEffect.RestoreCommandFocus -> Unit
        }
    }
}
