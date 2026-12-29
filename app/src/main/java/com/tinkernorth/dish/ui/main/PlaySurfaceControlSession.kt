// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.graphics.Rect
import android.os.Build
import android.view.View
import com.tinkernorth.dish.composer.PlayControlsChromeEvent
import com.tinkernorth.dish.composer.PlayOverlayEvent
import com.tinkernorth.dish.composer.PlayOverlayFrame
import com.tinkernorth.dish.composer.PlayOverlayStackState
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.hotpath.overlay.CaptureTransition
import com.tinkernorth.dish.ui.common.Posture

/**
 * Pure `Context` + `Window` controller owning [PlaySurfaceActivity]'s overlay effects, chrome
 * effects, IME/dock interactions, viewport zoom, pointer capture reconciliation, and PiP teardown.
 * Zero `PlaySurfaceActivity` coupling (passes Rule N4).
 */
internal class PlaySurfaceControlSession(
    private val deps: PlaySurfaceControlDeps,
    private val windowActions: PlaySurfaceWindowActions,
    private val currentActiveAppId: () -> String?,
) {
    var runtime: PlaySurfaceRuntime? = null
    var windowFocused: Boolean = false

    private val surfaceClipRect = Rect()
    private val surfaceClipInts = IntArray(4)
    private val dockAndIme = PlaySurfaceDockAndImeHelper(deps, { runtime }, ::reconcilePointerCapture)

    fun createHostHooks(): PlaySurfaceHostHooks =
        PlaySurfaceHostHooks(
            mediaHost =
                PlaySurfaceWindowMediaHost(
                    onSetPictureStill = windowActions.onSetPictureStill,
                    onSetPictureTargetMode = windowActions.onSetPictureTargetMode,
                    onClearPictureTargetMode = windowActions.onClearPictureTargetMode,
                    onVideoDims = ::onVideoDimensionsUpdated,
                    onFit = ::fitPictureVideo,
                    onSurfaceRate = ::applyPlaySurfaceFrameRate,
                    onHdrColorMode = ::applyHdrColorMode,
                    onClose = ::closePlaySurface,
                ),
            mouseCanvasCallback =
                PlaySurfaceMouseCallback(
                    onToggleKeyboard = dockAndIme::toggleSoftKeyboard,
                    onSummonOverlay = ::summonCommandOverlay,
                    onViewportChanged = ::applyCurrentViewportZoom,
                ),
            onLeaveStream = ::leaveAndStopPicture,
            onToggleSoftKeyboard = dockAndIme::toggleSoftKeyboard,
            onToggleArranging = ::toggleArranging,
            onResetZoom = ::resetZoom,
            onPulseMouseDock = dockAndIme::pulseMouseDockButton,
            onScrollMouseDock = dockAndIme::scrollMouseDock,
        )

    fun clearCallbacks(root: View) = dockAndIme.clearCallbacks(root)

    fun summonCommandOverlay() {
        deps.viewModel.dispatchOverlay(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))
    }

    fun dismissCommandOverlay() {
        deps.viewModel.dispatchOverlay(PlayOverlayEvent.DismissAll)
    }

    fun leaveAndStopPicture() {
        closePlaySurface(stopViewer = true)
    }

    fun toggleCommandOverlayFromSurface() {
        val event =
            if (deps.viewModel.overlayNav.value.isAnyOpen) {
                PlayOverlayEvent.DismissAll
            } else {
                PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay())
            }
        deps.viewModel.dispatchOverlay(event)
    }

    fun onBackPressed() {
        val rt = runtime ?: return
        when {
            rt.commandBar.isDialogOpen -> Unit
            deps.viewModel.overlayNav.value.isAnyOpen -> deps.viewModel.dispatchOverlay(PlayOverlayEvent.BackPressed)
            deps.viewModel.dispatchChrome(PlayControlsChromeEvent.CloseTransientChrome) -> Unit
            else -> deps.viewModel.dispatchOverlay(PlayOverlayEvent.BackPressed)
        }
    }

    fun pollFastSurfaceState() {
        val rt = runtime ?: return
        if (!rt.media.surfaceClosed) rt.inputBridge.pollFastState(isAnyBlockingChromeOpen())
    }

    fun onHardwareMouseChanged(connected: Boolean) {
        if (connected) Unit
        handlePeripheralChanged()
        reconcilePointerCapture()
    }

    fun onChromeInsetsChanged(
        topPx: Int,
        imeVisible: Boolean,
        imeBottomPx: Int,
    ) {
        deps.viewModel.dispatchChrome(PlayControlsChromeEvent.InsetsChanged(topPx, imeVisible, imeBottomPx))
    }

    fun applyFoldablePosture(posture: Posture) {
        val rt = runtime ?: return
        applyPlayFoldablePosture(rt.binding, posture)
        fitSurfaceToContainer()
    }

    fun handlePeripheralChanged() {
        if (deps.playDeps.tvFormFactor.isTelevision) return
        deps.viewModel.dispatchChrome(
            PlayControlsChromeEvent.PeripheralPresenceChanged(
                hasPhysicalGamepad = deps.gamepadRegistry.hasRealPhysicalGamepadNow(),
                hasHardwareMouse = deps.gamepadRegistry.hasHardwareMouse.value,
            ),
        )
    }

    fun syncCommandOverlayFromStack(stack: PlayOverlayStackState) {
        val rt = runtime ?: return
        val top = stack.top
        if (top is PlayOverlayFrame.CommandOverlay) {
            rt.commandBar.setCommandOverlayVisible(true, restoreFocus = top.focusedAction)
        } else {
            rt.commandBar.setCommandOverlayVisible(false)
        }
        syncUiAdpfFrameLoop()
    }

    fun handleVmEvent(event: PlaySurfaceVmEvent) {
        val rt = runtime ?: return
        when (event) {
            PlaySurfaceVmEvent.MovedToCast -> closePlaySurface(stopViewer = false)
            is PlaySurfaceVmEvent.LiveFormatReconfigure -> rt.media.onLiveFormatReconfigureStarted(event.resolved)
            is PlaySurfaceVmEvent.OverlayEffects -> applyPlayOverlayEffects(rt, event.effects, ::reconcilePointerCapture)
            is PlaySurfaceVmEvent.ChromeEffects ->
                applyPlayChromeEffects(
                    deps = deps,
                    rt = rt,
                    effects = event.effects,
                    applyControlMode = ::applyControlMode,
                    hideSoftKeyboard = dockAndIme::hideSoftKeyboard,
                    reconcilePointerCapture = ::reconcilePointerCapture,
                )
        }
    }

    fun isAnyBlockingChromeOpen(): Boolean {
        val rt = runtime ?: return deps.viewModel.overlayNav.value.isAnyOpen
        val chrome = deps.viewModel.controlsChrome.value
        return deps.viewModel.overlayNav.value.isAnyOpen ||
            rt.commandBar.isOverlayOpen ||
            rt.commandBar.isDialogOpen ||
            chrome.arranging ||
            chrome.imeVisible
    }

    fun reconcilePointerCapture() {
        val rt = runtime ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val transition =
            deps.captureArbiter.reconcile(
                windowHasFocus = windowFocused,
                padTouchpadNeedsCapture = windowActions.padTouchpadNeedsCapture(),
                hardwareMouseConnected = deps.gamepadRegistry.hasHardwareMouse.value,
                chromeOrImeBlocking = isAnyBlockingChromeOpen(),
            )
        when (transition) {
            CaptureTransition.REQUEST -> rt.binding.root.requestPointerCapture()
            CaptureTransition.RELEASE -> rt.binding.root.releasePointerCapture()
            CaptureTransition.NONE -> Unit
        }
        syncUiAdpfFrameLoop()
    }

    fun syncUiAdpfFrameLoop() {
        val rt = runtime
        windowActions.onSetUiAdpfFrameLoopEnabled((rt != null && rt.layers.activeMode != PlayControlMode.NONE) || isAnyBlockingChromeOpen())
    }

    fun fitSurfaceToContainer() {
        val rt = runtime ?: return
        deps.viewModel.updateCondensedHud(isPhonePortraitSurface(deps.context, deps.playDeps.tvFormFactor.isTelevision))
        rt.media.fitSurfaceToContainer()
        applyGestureExclusions()
    }

    fun applyGestureExclusions() {
        val rt = runtime ?: return
        val chrome = deps.viewModel.controlsChrome.value
        rt.exclusions?.apply(
            mode = chrome.activeMode,
            mouseDockVisible = deps.playDeps.controlModeStore.state.value.mouseDockVisible,
            isZoomed = chrome.isZoomed,
        )
    }

    fun handlePipChange(inPictureInPicture: Boolean) {
        val rt = runtime ?: return
        when (playSurfacePipActionFor(inPictureInPicture, rt.media.surfaceClosed)) {
            PlaySurfacePipAction.STOP_PICTURE_KEEP_TILE -> stopPlayPictureForPipTile(deps.window, windowActions, deps.viewModel, rt)
            PlaySurfacePipAction.FINISH_AFTER_PIP -> windowActions.onFinish()
            PlaySurfacePipAction.NONE -> Unit
        }
    }

    fun closePlaySurface(stopViewer: Boolean) {
        val rt = runtime ?: return
        if (rt.media.surfaceClosed) return
        teardownPlaySurfaceDisplayAndColor(deps.window, windowActions, rt)
        rt.binding.pictureSurfaceView.visibility = View.INVISIBLE
        if (stopViewer) rt.media.stopActiveStreamViewer()
        windowActions.onFinish()
    }

    private fun onVideoDimensionsUpdated(
        width: Int,
        height: Int,
    ) {
        runtime?.inputBridge?.updateVideoDimensions(width, height)
    }

    private fun fitPictureVideo(video: StreamVideo) {
        val rt = runtime ?: return
        fitPlayPictureSurface(rt.binding, video, deps.viewportMapper, surfaceClipRect, surfaceClipInts)
    }

    private fun applyHdrColorMode(hdr10: Boolean) = applyPlayWindowHdrColorMode(deps.window, hdr10)

    private fun applyControlMode(
        mode: PlayControlMode,
        persist: Boolean,
    ) {
        val rt = runtime ?: return
        rt.layers.setMode(mode)
        rt.commandBar.onLayerChanged(rt.layers.activeLayer)
        applyGestureExclusions()
        syncUiAdpfFrameLoop()
        if (persist) deps.playDeps.controlModeStore.setModeFor(deps.connectionId, currentActiveAppId(), mode)
    }

    private fun toggleArranging(enabled: Boolean) {
        runtime?.layers?.setArranging(enabled)
        deps.viewModel.dispatchChrome(PlayControlsChromeEvent.SetArranging(enabled))
    }

    private fun resetZoom() {
        deps.viewportMapper.resetZoom()
        deps.viewModel.dispatchChrome(PlayControlsChromeEvent.SetZoomed(false))
        applyCurrentViewportZoom()
    }

    private fun applyCurrentViewportZoom() {
        val rt = runtime ?: return
        applyPlayViewportZoom(
            binding = rt.binding,
            mapper = deps.viewportMapper,
            surfaceW = rt.binding.pictureSurfaceView.width,
            surfaceH = rt.binding.pictureSurfaceView.height,
            clipScratch = surfaceClipRect,
            clipIntScratch = surfaceClipInts,
        )
        deps.viewModel.dispatchChrome(PlayControlsChromeEvent.SetZoomed(deps.viewportMapper.isZoomed))
        applyGestureExclusions()
    }
}
