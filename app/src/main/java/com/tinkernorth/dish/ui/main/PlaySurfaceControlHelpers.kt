// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.Window
import android.view.inputmethod.InputMethodManager
import com.tinkernorth.dish.composer.PlayAppCloseState
import com.tinkernorth.dish.composer.PlayControlsChromeEffect
import com.tinkernorth.dish.composer.PlayControlsChromeEvent
import com.tinkernorth.dish.composer.PlayOverlayEffect
import com.tinkernorth.dish.core.model.CastTargets
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.overlay.PointerCaptureArbiter
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_LEFT
import com.tinkernorth.dish.hotpath.overlay.ViewportCoordinateMapper
import com.tinkernorth.dish.source.screen.castTargets
import kotlinx.coroutines.flow.Flow

internal fun PlaySurfaceViewModel.castTargetsFlow(connectionId: String): Flow<ScreenAnswer<CastTargets>> =
    deps.screenController.castTargets(connectionId)

internal class PlaySurfaceWindowActions(
    val onSetPictureStill: (Boolean) -> Unit,
    val onSetPictureTargetMode: (Int, Int, Int, Boolean) -> Unit,
    val onClearPictureTargetMode: () -> Unit,
    val onSetUiAdpfFrameLoopEnabled: (Boolean) -> Unit,
    val padTouchpadNeedsCapture: () -> Boolean,
    val onFinish: () -> Unit,
)

internal class PlaySurfaceControlDeps(
    val context: Context,
    val window: Window,
    val connectionId: String,
    val viewModel: PlaySurfaceViewModel,
    val playDeps: PlaySurfaceActivityDeps,
    val gamepadRegistry: PhysicalGamepadRegistry,
    val viewportMapper: ViewportCoordinateMapper,
    val captureArbiter: PointerCaptureArbiter,
)

internal fun applyPlayOverlayEffects(
    rt: PlaySurfaceRuntime,
    effects: List<PlayOverlayEffect>,
    reconcilePointerCapture: () -> Unit,
) {
    for (effect in effects) {
        when (effect) {
            PlayOverlayEffect.CancelAutoHideTimer -> rt.commandBar.cancelAutoHide()
            PlayOverlayEffect.ResetAutoHideTimer -> rt.commandBar.resetAutoHide()
            PlayOverlayEffect.ReconcilePointerCaptureAndIntercept -> reconcilePointerCapture()
            is PlayOverlayEffect.RestoreCommandFocus -> rt.commandBar.setCommandOverlayVisible(true, effect.action)
        }
    }
}

internal fun applyPlayChromeEffects(
    deps: PlaySurfaceControlDeps,
    rt: PlaySurfaceRuntime,
    effects: List<PlayControlsChromeEffect>,
    applyControlMode: (PlayControlMode, Boolean) -> Unit,
    hideSoftKeyboard: (PlaySurfaceRuntime) -> Unit,
    reconcilePointerCapture: () -> Unit,
) {
    for (effect in effects) {
        when (effect) {
            is PlayControlsChromeEffect.PersistMode -> applyControlMode(effect.mode, true)
            is PlayControlsChromeEffect.AnimateAutoHideForPeripheral ->
                animateAutoHideTouchControlsForPeripheral(
                    context = deps.context,
                    binding = rt.binding,
                    gamepadRegistry = deps.gamepadRegistry,
                    hasPad = effect.hasPhysicalGamepad,
                    fadeMs = PAD_AUTO_HIDE_FADE_MS,
                ) {
                    deps.viewModel.dispatchChrome(PlayControlsChromeEvent.ApplyModeTransient(PlayControlMode.NONE))
                    applyControlMode(PlayControlMode.NONE, false)
                }
            is PlayControlsChromeEffect.RestoreAutoHiddenMode -> {
                val padLayer = rt.binding.playGamepadLayer
                padLayer.animate().cancel()
                padLayer.alpha = 1f
                applyControlMode(effect.mode, false)
            }
            PlayControlsChromeEffect.ReleaseAllStickyModifiers -> rt.inputBridge.releaseAllStickyModifiers()
            PlayControlsChromeEffect.HideSoftKeyboard -> hideSoftKeyboard(rt)
            PlayControlsChromeEffect.ReconcilePointerCapture -> reconcilePointerCapture()
            is PlayControlsChromeEffect.SyncDragLock ->
                rt.mouseEngine.setDragLocked(effect.locked, SystemClock.elapsedRealtimeNanos() / NS_PER_US)
        }
    }
}

internal class PlaySurfaceDockAndImeHelper(
    private val deps: PlaySurfaceControlDeps,
    private val runtimeProvider: () -> PlaySurfaceRuntime?,
    private val reconcilePointerCapture: () -> Unit,
) {
    private var dockPulseBit: Int = 0
    private val releaseDockPulseRunnable = Runnable(::releaseDockPulse)

    fun clearCallbacks(root: View) {
        root.removeCallbacks(releaseDockPulseRunnable)
    }

    fun toggleSoftKeyboard() {
        val rt = runtimeProvider() ?: return
        if (deps.viewModel.controlsChrome.value.imeVisible) {
            hideSoftKeyboard(rt)
        } else {
            val proxy = rt.binding.playImeProxy
            proxy.requestFocus()
            val shown = deps.context.getSystemService(InputMethodManager::class.java)?.showSoftInput(proxy, 0) ?: false
            if (shown) Unit
        }
    }

    fun hideSoftKeyboard(rt: PlaySurfaceRuntime) {
        rt.inputBridge.releaseAllStickyModifiers()
        val imm = deps.context.getSystemService(InputMethodManager::class.java)
        val hidden = imm?.hideSoftInputFromWindow(rt.binding.playImeProxy.windowToken, 0) ?: false
        if (hidden) Unit
        reconcilePointerCapture()
    }

    fun pulseMouseDockButton(buttonBit: Int) {
        val rt = runtimeProvider() ?: return
        dockPulseBit = buttonBit
        rt.mouseEngine.setDockButtons(buttonBit, SystemClock.elapsedRealtimeNanos() / NS_PER_US)
        rt.binding.root.removeCallbacks(releaseDockPulseRunnable)
        rt.binding.root.postDelayed(releaseDockPulseRunnable, DOCK_PULSE_MS)
    }

    fun scrollMouseDock(delta120: Int) {
        val buttons = if (deps.viewModel.controlsChrome.value.dragLocked) ROUTER_MOUSE_BTN_LEFT else 0
        val sent =
            runtimeProvider()?.inputBridge?.router?.sendPointerRel(
                dx = 0,
                dy = 0,
                buttons = buttons,
                wheelV = delta120,
                wheelH = 0,
                rawGame = false,
                eventTimeUs = SystemClock.elapsedRealtimeNanos() / NS_PER_US,
            ) == true
        if (sent) Unit
    }

    private fun releaseDockPulse() {
        if (dockPulseBit == 0) return
        dockPulseBit = 0
        runtimeProvider()?.mouseEngine?.setDockButtons(0, SystemClock.elapsedRealtimeNanos() / NS_PER_US)
    }
}

internal fun teardownPlaySurfaceDisplayAndColor(
    window: Window,
    windowActions: PlaySurfaceWindowActions,
    rt: PlaySurfaceRuntime,
) {
    rt.media.surfaceClosed = true
    applyPlayDisplayLowLatency(window, false)
    windowActions.onClearPictureTargetMode()
    rt.media.applyWindowColorMode(hdr10 = false)
    rt.media.detachSurface()
}

internal fun stopPlayPictureForPipTile(
    window: Window,
    windowActions: PlaySurfaceWindowActions,
    viewModel: PlaySurfaceViewModel,
    rt: PlaySurfaceRuntime,
) {
    if (rt.media.surfaceClosed) return
    teardownPlaySurfaceDisplayAndColor(window, windowActions, rt)
    rt.commandBar.dismissPopups()
    viewModel.clearOverlayStackOnStop()
    rt.layers.onStop()
    hidePlayChromeForPipTile(rt.binding)
    rt.media.stopActiveStreamViewer()
}

internal fun canMoveScreenFromSurface(
    isMoonlight: Boolean,
    screen: PcScreen?,
): Boolean = !isMoonlight && screen?.grant?.granted == true && screen.state?.video !is ScreenPlace.Cast

internal fun reconcileCloseState(
    currentState: PlayAppCloseState,
    tracked: ScreenApp?,
    screen: PcScreen?,
): Pair<PlayAppCloseState, ScreenApp?> {
    val activeAppId = screen?.state?.app?.id
    val trackedRow = tracked?.let { t -> screen?.state?.apps?.firstOrNull { it.id == t.id } }
    val currentRow = activeAppId?.let { id -> screen.state.apps.firstOrNull { it.id == id } }
    return when {
        currentState != PlayAppCloseState.IDLE && (activeAppId == null || (trackedRow != null && !trackedRow.running)) ->
            PlayAppCloseState.IDLE to null
        trackedRow?.isStillRunning == true || currentRow?.isStillRunning == true ->
            PlayAppCloseState.STILL_RUNNING to (trackedRow ?: currentRow)
        else -> currentState to tracked
    }
}

private const val DOCK_PULSE_MS = 45L
private const val PAD_AUTO_HIDE_FADE_MS = 200L
private const val NS_PER_US = 1_000L
