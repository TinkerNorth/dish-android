// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayOverlayMediaSnapshot
import com.tinkernorth.dish.composer.parsePlayLayer
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.parsePlayControlMode
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.overlay.GestureExclusionPlanner
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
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

private const val EXCLUSION_INTS_LEN = 16
private const val MAX_EXCLUSION_RECTS = 4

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
    commandBar: PlaySurfaceCommandBarBinder?,
    onChromeInsets: (topPx: Int, imeVisible: Boolean, imeBottomPx: Int) -> Unit,
    view: View,
    insets: WindowInsetsCompat,
): WindowInsetsCompat {
    if (!isTelevision && commandBar != null) {
        applyPlayCutoutInsets(view, insets, commandBar)
        val cutoutTop = insets.getInsets(WindowInsetsCompat.Type.displayCutout()).top
        val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
        val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        onChromeInsets(cutoutTop, imeVisible, imeBottom)
    }
    return insets
}

internal fun routePlaySurfaceKeyEvent(
    event: KeyEvent,
    isTelevision: Boolean,
    childSheetOpen: Boolean,
    commandBar: PlaySurfaceCommandBarBinder,
    inputBridge: PlaySurfaceInputBridge,
    onSummonOverlay: () -> Unit,
    onDismissOverlay: () -> Unit,
    onLeave: () -> Unit,
    superDispatch: () -> Boolean,
): Boolean {
    val gamepad = isGamepadButtonKeyCode(event.keyCode)
    val tvHwKeyboard = isTelevision && !isTvRemoteControlKey(event.keyCode) && !gamepad
    return when {
        childSheetOpen || commandBar.isDialogOpen -> superDispatch()
        commandBar.isOverlayOpen ->
            if (isTelevision) {
                handlePlayTvOverlayKey(event, commandBar, onDismissOverlay, onLeave, superDispatch)
            } else {
                superDispatch()
            }
        tvHwKeyboard && inputBridge.tryForwardHardwareKeyboardKey(event) -> true
        isTelevision -> handlePlayTvKey(event, onSummonOverlay, onLeave, superDispatch)
        !gamepad && inputBridge.tryForwardHardwareKeyboardKey(event) -> true
        else -> superDispatch()
    }
}

internal fun startPlayControlSurfaceObservers(
    owner: LifecycleOwner,
    controlModeStore: PlayControlModeStore,
    foldAwareSession: FoldAwareSession,
    gamepadRegistry: PhysicalGamepadRegistry,
    onPreferencesChanged: () -> Unit,
    onPosture: (Posture) -> Unit,
    onPeripheralChanged: () -> Unit,
    onHardwareMouseChanged: (Boolean) -> Unit,
) {
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { controlModeStore.state.collect { onPreferencesChanged() } }
    }
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { foldAwareSession.posture.collect(onPosture) }
    }
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { gamepadRegistry.devices.collect { onPeripheralChanged() } }
    }
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { gamepadRegistry.hasHardwareMouse.collect(onHardwareMouseChanged) }
    }
}

internal fun startPlayMediaObservers(
    owner: LifecycleOwner,
    isMoonlightSession: Boolean,
    connectionId: String,
    moonlight: MoonlightConnectionManager,
    screenController: ScreenController,
    media: PlaySurfaceMediaAdapter,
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

internal class PlayGestureExclusionBinder(
    private val context: Context,
    private val container: View,
) {
    private val planner = GestureExclusionPlanner()
    private val ints = IntArray(EXCLUSION_INTS_LEN)
    private val rectPool = Array(MAX_EXCLUSION_RECTS) { Rect() }
    private val rectList = ArrayList<Rect>(MAX_EXCLUSION_RECTS)

    fun apply(
        mode: PlayControlMode,
        mouseDockVisible: Boolean,
        isZoomed: Boolean,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val w = container.width
        val h = container.height
        if (w <= 0 || h <= 0) return
        val edgePx = context.resources.getDimensionPixelSize(R.dimen.play_gesture_exclusion_edge)
        val maxBudgetPx = context.resources.getDimensionPixelSize(R.dimen.play_gesture_exclusion_max_budget)
        planner.setDockState(visible = mouseDockVisible, onRight = true, topPx = h / 4, bottomPx = (h * 3) / 4)
        val count = planner.computeBands(mode, w, h, edgePx, maxBudgetPx, isZoomed, ints)
        rectList.clear()
        var i = 0
        while (i < count) {
            val base = i * 4
            val rect = rectPool[i]
            rect.set(ints[base], ints[base + 1], ints[base + 2], ints[base + 3])
            rectList += rect
            i += 1
        }
        ViewCompat.setSystemGestureExclusionRects(container, rectList)
    }
}

internal fun applyPlayFoldablePosture(
    binding: ActivityPlaySurfaceBinding,
    posture: Posture,
) {
    val lp = binding.pictureFrame.layoutParams
    if (posture is Posture.Tabletop) {
        val hingeTop = posture.hingeBounds.top.coerceAtLeast(1)
        val hingeBottom = posture.hingeBounds.bottom.coerceAtLeast(hingeTop)
        if (lp.height != hingeTop) {
            lp.height = hingeTop
            binding.pictureFrame.layoutParams = lp
        }
        binding.layerContainer.updatePadding(top = hingeBottom)
    } else {
        if (lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            binding.pictureFrame.layoutParams = lp
        }
        if (binding.layerContainer.paddingTop != 0) {
            binding.layerContainer.updatePadding(top = 0)
        }
    }
}

internal fun buildMoonlightOverlaySnapshot(
    conn: MoonlightConnection?,
    activeVideo: StreamVideo?,
): PlayOverlayMediaSnapshot {
    val mlApp =
        conn?.sessionAppName?.takeIf(String::isNotBlank)?.let { name ->
            ScreenApp(id = conn.sessionAppId.orEmpty(), kind = ScreenAppKind.OTHER, name = name, running = true)
        }
    return PlayOverlayMediaSnapshot(
        video = activeVideo,
        runningApp = mlApp,
        soundActive = conn?.isSoundEnabled == true,
        audioChannels = conn?.sessionAudioChannels ?: SOUND_CHANNELS,
    )
}

internal fun hasVideoFormatChanged(
    previous: StreamVideo?,
    next: StreamVideo,
): Boolean {
    if (previous == null) return false
    val sizeChanged = previous.width != next.width || previous.height != next.height
    return sizeChanged || previous.isHdr10 != next.isHdr10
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
