// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.SoftKeyboardModifierState
import com.tinkernorth.dish.composer.StickyModifierKey
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.PlayControlPreferences
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.overlay.GestureExclusionPlanner
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_LEFT
import com.tinkernorth.dish.hotpath.overlay.ScreenMouseTouchEngine
import com.tinkernorth.dish.hotpath.overlay.ViewportCoordinateMapper
import com.tinkernorth.dish.source.store.PlayControlModeStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class PlayChromeCallbacks(
    val onSelectMode: (PlayControlMode) -> Unit,
    val onSetArranging: (Boolean) -> Unit,
    val onSummonOverlay: () -> Unit,
    val onViewportReset: () -> Unit,
    val onReconcileCapture: () -> Unit,
)

/**
 * Coordinates the Phone/Tablet translucent Play controls chrome (`PlayControlsChromeOverlay`),
 * soft keyboard IME proxy, Mouse Action Dock pulses, and API 29+ `<= 200 dp` system gesture
 * exclusion rectangles (D-106). Strictly omitted on Android TV.
 */
internal class PlaySurfaceChromeController(
    private val activity: PlaySurfaceActivity,
    private val binding: ActivityPlaySurfaceBinding,
    private val controlModeStore: PlayControlModeStore,
    private val themePreferenceStore: ThemePreferenceStore,
    private val mapper: ViewportCoordinateMapper,
    private val mouseEngine: ScreenMouseTouchEngine,
    private val inputBridge: PlaySurfaceInputBridge,
    private val chromeCallbacks: PlayChromeCallbacks,
) {
    private val stateFlow = MutableStateFlow(PlayControlsChromeState(prefs = controlModeStore.state.value))
    private val exclusionPlanner = GestureExclusionPlanner()
    private val exclusionInts = IntArray(EXCLUSION_INTS_LEN)
    private val exclusionRectPool = Array(MAX_EXCLUSION_RECTS) { Rect() }
    private val exclusionRectList = ArrayList<Rect>(MAX_EXCLUSION_RECTS)

    private var dockPulseBit: Int = 0
    private val releaseDockPulseRunnable = Runnable(::releaseDockPulse)

    val isArranging: Boolean get() = stateFlow.value.arranging
    val isImeVisible: Boolean get() = stateFlow.value.imeVisible
    val isPillExpanded: Boolean get() = stateFlow.value.pillExpanded

    fun install(initialMode: PlayControlMode) {
        stateFlow.update { it.copy(activeMode = initialMode, prefs = controlModeStore.state.value) }
        binding.playControlsChrome.isVisible = true
        binding.playControlsChrome.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        val callbacks =
            PlayControlsChromeCallbacks(
                pill =
                    PlayQuickPillCallbacks(
                        onSelectMode = ::selectModeFromChrome,
                        onSetPillExpanded = ::setPillExpanded,
                        onToggleKeyboard = ::toggleSoftKeyboard,
                        onSummonCommandOverlay = chromeCallbacks.onSummonOverlay,
                        onToggleMouseDock = ::toggleMouseDock,
                        onToggleNativeTouch = ::toggleNativeTouch,
                        onToggleArranging = ::toggleArranging,
                        onResetZoom = ::resetZoom,
                    ),
                arrange =
                    PlayArrangeCallbacks(
                        onSetOpacity = controlModeStore::setPadOverlayOpacity,
                        onSetStickBehavior = controlModeStore::setStickBehavior,
                        onSetHaptics = controlModeStore::setPadHapticsEnabled,
                        onSetHybridPreset = controlModeStore::setHybridPreset,
                        onResetOverlayDefaults = controlModeStore::resetOverlayDefaults,
                        onFinishArranging = ::finishArranging,
                    ),
                input =
                    PlayInputBarCallbacks(
                        onMouseDockButtonPulse = ::pulseMouseDockButton,
                        onMouseDockScroll = ::scrollMouseDock,
                        onToggleDragLock = ::toggleDragLock,
                        onTapStickyModifier = ::tapStickyModifier,
                        onSendSpecialKey = inputBridge::sendSpecialKeyTap,
                        onSendChordShortcut = inputBridge::sendChordShortcut,
                        onToggleKeyboard = ::toggleSoftKeyboard,
                    ),
            )
        binding.playControlsChrome.setContent {
            val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
            val ui by stateFlow.collectAsStateWithLifecycle()
            DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
                PlayControlsChromeOverlay(state = ui, callbacks = callbacks)
            }
        }
        applyGestureExclusions()
    }

    fun updatePreferences(prefs: PlayControlPreferences) {
        stateFlow.update { it.copy(prefs = prefs) }
        applyGestureExclusions()
    }

    fun updateActiveMode(mode: PlayControlMode) {
        stateFlow.update { it.copy(activeMode = mode) }
        applyGestureExclusions()
    }

    fun updateOverlayOpen(open: Boolean) {
        stateFlow.update { it.copy(overlayOpen = open, pillExpanded = if (open) false else it.pillExpanded) }
    }

    fun updateZoomState(isZoomed: Boolean) {
        if (stateFlow.value.isZoomed == isZoomed) return
        stateFlow.update { it.copy(isZoomed = isZoomed) }
        applyGestureExclusions()
    }

    fun updateInsets(
        topInsetPx: Int,
        imeVisible: Boolean,
        imeBottomPx: Int,
    ) {
        val wasImeVisible = stateFlow.value.imeVisible
        if (wasImeVisible && !imeVisible) {
            inputBridge.releaseAllStickyModifiers()
        }
        stateFlow.update {
            it.copy(
                topInsetPx = topInsetPx,
                imeVisible = imeVisible,
                imeBottomPx = imeBottomPx,
            )
        }
        if (wasImeVisible != imeVisible) chromeCallbacks.onReconcileCapture()
    }

    fun updateModifierState(mods: SoftKeyboardModifierState) {
        val ui = PlayStickyModifiersUi(ctrl = mods.ctrl, alt = mods.alt, shift = mods.shift, meta = mods.meta)
        stateFlow.update { it.copy(modifierState = ui) }
    }

    fun openControlsStrip() {
        stateFlow.update { it.copy(pillExpanded = true) }
    }

    fun closeTransientChrome(): Boolean {
        val cur = stateFlow.value
        if (cur.arranging) {
            toggleArranging(false)
            return true
        }
        if (cur.imeVisible) {
            hideSoftKeyboard()
            return true
        }
        if (cur.pillExpanded) {
            setPillExpanded(false)
            return true
        }
        return false
    }

    fun toggleSoftKeyboard() {
        if (stateFlow.value.imeVisible) hideSoftKeyboard() else showSoftKeyboard()
    }

    fun showSoftKeyboard() {
        val proxy = binding.playImeProxy
        proxy.requestFocus()
        val imm = activity.getSystemService(InputMethodManager::class.java)
        val shown = imm?.showSoftInput(proxy, 0) ?: false
        if (shown) Unit
    }

    fun hideSoftKeyboard() {
        inputBridge.releaseAllStickyModifiers()
        val imm = activity.getSystemService(InputMethodManager::class.java)
        val hidden = imm?.hideSoftInputFromWindow(binding.playImeProxy.windowToken, 0) ?: false
        if (hidden) Unit
        stateFlow.update { it.copy(imeVisible = false, imeBottomPx = 0) }
        chromeCallbacks.onReconcileCapture()
    }

    fun applyGestureExclusions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val container = binding.layerContainer
        val w = container.width
        val h = container.height
        if (w <= 0 || h <= 0) return
        val res = activity.resources
        val edgePx = res.getDimensionPixelSize(R.dimen.play_gesture_exclusion_edge)
        val maxBudgetPx = res.getDimensionPixelSize(R.dimen.play_gesture_exclusion_max_budget)
        val cur = stateFlow.value
        exclusionPlanner.setDockState(
            visible = cur.prefs.mouseDockVisible,
            onRight = true,
            topPx = h / 4,
            bottomPx = (h * 3) / 4,
        )
        val count =
            exclusionPlanner.computeBands(
                mode = cur.activeMode,
                widthPx = w,
                heightPx = h,
                edgeWidthPx = edgePx,
                maxBudgetPerSidePx = maxBudgetPx,
                isZoomed = cur.isZoomed,
                outRects16 = exclusionInts,
            )
        exclusionRectList.clear()
        var i = 0
        while (i < count) {
            val base = i * 4
            val rect = exclusionRectPool[i]
            rect.set(exclusionInts[base], exclusionInts[base + 1], exclusionInts[base + 2], exclusionInts[base + 3])
            exclusionRectList += rect
            i += 1
        }
        ViewCompat.setSystemGestureExclusionRects(container, exclusionRectList)
    }

    fun dispose() {
        binding.root.removeCallbacks(releaseDockPulseRunnable)
    }

    private fun selectModeFromChrome(mode: PlayControlMode) {
        chromeCallbacks.onSelectMode(mode)
        stateFlow.update { it.copy(activeMode = mode, pillExpanded = false) }
        applyGestureExclusions()
    }

    private fun finishArranging() {
        toggleArranging(false)
    }

    private fun setPillExpanded(expanded: Boolean) {
        stateFlow.update { it.copy(pillExpanded = expanded) }
    }

    private fun toggleMouseDock() {
        val next = !controlModeStore.state.value.mouseDockVisible
        controlModeStore.setMouseDockVisible(next)
    }

    private fun toggleNativeTouch() {
        val next = !controlModeStore.state.value.nativeMultiTouchEnabled
        controlModeStore.setNativeMultiTouchEnabled(next)
    }

    private fun toggleArranging(enabled: Boolean) {
        stateFlow.update { it.copy(arranging = enabled, pillExpanded = false) }
        chromeCallbacks.onSetArranging(enabled)
        chromeCallbacks.onReconcileCapture()
    }

    private fun resetZoom() {
        mapper.resetZoom()
        updateZoomState(false)
        chromeCallbacks.onViewportReset()
    }

    private fun pulseMouseDockButton(buttonBit: Int) {
        val nowUs = SystemClock.elapsedRealtimeNanos() / NS_PER_US
        dockPulseBit = buttonBit
        mouseEngine.setDockButtons(buttonBit, nowUs)
        binding.root.removeCallbacks(releaseDockPulseRunnable)
        binding.root.postDelayed(releaseDockPulseRunnable, DOCK_PULSE_MS)
    }

    private fun releaseDockPulse() {
        if (dockPulseBit == 0) return
        dockPulseBit = 0
        mouseEngine.setDockButtons(0, SystemClock.elapsedRealtimeNanos() / NS_PER_US)
    }

    private fun scrollMouseDock(delta120: Int) {
        val sent =
            inputBridge.router.sendPointerRel(
                dx = 0,
                dy = 0,
                buttons = if (stateFlow.value.dragLocked) ROUTER_MOUSE_BTN_LEFT else 0,
                wheelV = delta120,
                wheelH = 0,
                rawGame = false,
                eventTimeUs = SystemClock.elapsedRealtimeNanos() / NS_PER_US,
            )
        if (sent) Unit
    }

    private fun toggleDragLock() {
        val next = !stateFlow.value.dragLocked
        stateFlow.update { it.copy(dragLocked = next) }
        mouseEngine.setDragLocked(next, SystemClock.elapsedRealtimeNanos() / NS_PER_US)
    }

    private fun tapStickyModifier(key: StickyModifierKey) {
        inputBridge.tapStickyModifier(key)
    }

    private companion object {
        const val EXCLUSION_INTS_LEN = 16
        const val MAX_EXCLUSION_RECTS = 4
        const val DOCK_PULSE_MS = 45L
        const val NS_PER_US = 1_000L
    }
}
