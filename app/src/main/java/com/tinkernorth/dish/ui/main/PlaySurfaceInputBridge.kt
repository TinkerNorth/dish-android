// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.tinkernorth.dish.composer.ModifierLatchState
import com.tinkernorth.dish.composer.PlayVirtualMouseController
import com.tinkernorth.dish.composer.SoftKeyboardModifierState
import com.tinkernorth.dish.composer.StickyModifierKey
import com.tinkernorth.dish.composer.VirtualMouseFrame
import com.tinkernorth.dish.core.jni.NATIVE_CHORD_EVENT_OVERLAY
import com.tinkernorth.dish.core.jni.NATIVE_CHORD_EVENT_TOGGLE_MODE
import com.tinkernorth.dish.core.jni.PlayInterceptNativeGateway
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.core.model.inputOwnershipPolicyFor
import com.tinkernorth.dish.core.model.sessionModeOfCode
import com.tinkernorth.dish.core.net.moonlight.androidKeyCodeToHidUsage
import com.tinkernorth.dish.hotpath.overlay.POINTER_ABS_FLAGS_ALL
import com.tinkernorth.dish.hotpath.overlay.PlayInputRouter
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_LEFT
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_MIDDLE
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_RIGHT
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_X1
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_X2
import com.tinkernorth.dish.hotpath.overlay.ViewportCoordinateMapper
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.screen.HardwareCursorState
import com.tinkernorth.dish.ui.tv.isGamepadButtonKeyCode
import kotlin.math.roundToInt

/** Narrow host seam decoupling [PlaySurfaceInputBridge] from `SatelliteConnectionManager`/`ScreenController`. */
internal interface PlaySessionHandleSource {
    fun sessionHandle(connectionId: String): Int

    fun screenEpoch(connectionId: String): Long

    fun readCursorInto(
        connectionId: String,
        into: HardwareCursorState,
        rgbaScratch: ByteArray,
    ): Boolean
}

internal class PlayInputBridgeCallbacks(
    val onSummonOverlay: () -> Unit,
    val onSessionModeChanged: (SessionMode, Boolean) -> Unit,
    val onRequestToggleKeyboard: () -> Unit,
    val onModifierStateChanged: (SoftKeyboardModifierState) -> Unit,
    val onPerformContextClickHaptic: () -> Unit = {},
)

internal class PlayBridgeClocks(
    val elapsedNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    val uptimeMs: () -> Long = SystemClock::uptimeMillis,
)

/**
 * Bridges D-97/D-99/D-100/D-106 Play surface input features cleanly out of [PlaySurfaceActivity]
 * across BOTH Satellite (Protocol 7/8) AND Moonlight/Sunshine/Apollo/Wolf via [PlayInterceptNativeGateway]
 * (0 raw `*Native` imports, 0 `UnsatisfiedLinkError` catches, 100% JVM-testable).
 */
internal class PlaySurfaceInputBridge(
    private val connectionId: String,
    isTelevision: Boolean,
    private val cursorSink: PlayCursorSink,
    private val mapper: ViewportCoordinateMapper,
    val router: PlayInputRouter,
    private val nativeGateway: PlayInterceptNativeGateway,
    private val sessionSource: PlaySessionHandleSource,
    private val callbacks: PlayInputBridgeCallbacks,
    private val clocks: PlayBridgeClocks = PlayBridgeClocks(),
) : PlayImeInputListener {
    private val isMoonlight: Boolean = connectionId.startsWith(MoonlightConnection.ID_PREFIX)
    private val inputPolicy = inputOwnershipPolicyFor(isTelevision)
    private val virtualMouse = PlayVirtualMouseController()
    private val cursorState = HardwareCursorState()
    private val cursorRgbaScratch = ByteArray(CURSOR_RGBA_SCRATCH_BYTES)
    private val nativePadScratch = IntArray(DESKTOP_PAD_SNAPSHOT_LEN)
    private val normScratch = IntArray(2)

    private var lastPackedSessionMode: Long = 0L
    private var lastNativePollMs: Long = 0L
    private var nativeInterceptActive: Boolean = false
    private var lastInterceptOverlayOpen: Boolean = false
    private var modifierState: SoftKeyboardModifierState = SoftKeyboardModifierState()

    val sessionMode: SessionMode get() = virtualMouse.sessionMode
    val currentModifierState: SoftKeyboardModifierState get() = modifierState

    fun setSurfaceActive(
        active: Boolean,
        overlayOpen: Boolean,
    ) {
        nativeInterceptActive = active
        lastInterceptOverlayOpen = overlayOpen
        syncNativeInterceptFlags(active = active, desktopMode = virtualMouse.sessionMode == SessionMode.DESKTOP, overlayOpen = overlayOpen)
    }

    fun reset() {
        setSurfaceActive(active = false, overlayOpen = false)
        releaseAllStickyModifiers()
        cursorState.reset()
        router.resetButtonEdges()
        lastNativePollMs = 0L
    }

    fun updateVideoDimensions(
        width: Int,
        height: Int,
    ) {
        router.streamRefWidth = width.coerceAtLeast(1)
        router.streamRefHeight = height.coerceAtLeast(1)
    }

    fun toggleSessionMode(): SessionMode {
        val next = virtualMouse.toggleSessionMode()
        callbacks.onPerformContextClickHaptic()
        if (!isMoonlight) {
            val handle = sessionSource.sessionHandle(connectionId)
            if (handle >= 0) {
                val epoch = sessionSource.screenEpoch(connectionId)
                val sent = nativeGateway.sendSessionMode(handle, next.wireCode, SESSION_MODE_REASON_USER, 0, epoch)
                if (sent) Unit
            }
        }
        syncNativeInterceptFlags(
            active = nativeInterceptActive,
            desktopMode = next == SessionMode.DESKTOP,
            overlayOpen = lastInterceptOverlayOpen,
        )
        if (next == SessionMode.DESKTOP) {
            cursorSink.updateVirtualMouse(true, virtualMouse.normX, virtualMouse.normY)
        } else {
            router.resetButtonEdges()
            cursorSink.clearCursor()
        }
        return next
    }

    fun tryHandleHardwareMouseMotion(
        event: MotionEvent,
        isCaptured: Boolean,
    ): Boolean {
        val src = event.source
        val isRelSource =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                (src and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
        val isRel = isCaptured || isRelSource
        val isMouse = (src and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
        if (!isRel && !isMouse) return false
        val buttons = androidMouseButtonMask(event.buttonState)
        val scrollV = (event.getAxisValue(MotionEvent.AXIS_VSCROLL) * WHEEL_NOTCH).roundToInt()
        val scrollH = (event.getAxisValue(MotionEvent.AXIS_HSCROLL) * WHEEL_NOTCH).roundToInt()
        val nowUs = clocks.elapsedNanos() / NS_PER_US
        return if (isRel) {
            sendCapturedMouseMotion(event, isCaptured, buttons, scrollV, scrollH, nowUs)
        } else {
            sendAbsoluteMouseMotion(event, buttons, scrollV, scrollH, nowUs)
        }
    }

    private fun sendCapturedMouseMotion(
        event: MotionEvent,
        isCaptured: Boolean,
        buttons: Int,
        scrollV: Int,
        scrollH: Int,
        nowUs: Long,
    ): Boolean {
        val dx = event.x.roundToInt()
        val dy = event.y.roundToInt()
        val noDelta = dx == 0 && dy == 0 && scrollV == 0 && scrollH == 0
        if (noDelta && event.actionMasked == MotionEvent.ACTION_MOVE) return true
        val sent =
            router.sendPointerRel(
                dx = dx,
                dy = dy,
                buttons = buttons,
                wheelV = scrollV,
                wheelH = scrollH,
                rawGame = virtualMouse.sessionMode == SessionMode.GAME,
                eventTimeUs = nowUs,
            )
        return sent || isCaptured
    }

    private fun sendAbsoluteMouseMotion(
        event: MotionEvent,
        buttons: Int,
        scrollV: Int,
        scrollH: Int,
        nowUs: Long,
    ): Boolean {
        if (!mapper.inverseTouchToNorm(event.x, event.y, bezelGuardPx = 0f, clampDuringDrag = true, outNorm2 = normScratch)) {
            return false
        }
        return router.sendPointerAbs(
            normX = normScratch[0],
            normY = normScratch[1],
            buttons = buttons,
            flags = POINTER_ABS_FLAGS_ALL,
            wheelV = scrollV,
            wheelH = scrollH,
            eventTimeUs = nowUs,
        )
    }

    fun tryForwardHardwareKeyboardKey(event: KeyEvent): Boolean {
        val isKeyboard = (event.source and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val isKeyAction = isDown || event.action == KeyEvent.ACTION_UP
        if (!isKeyboard || isGamepadButtonKeyCode(event.keyCode) || !isKeyAction) return false
        if (tryHandleHardwareKeyboardChord(event, isDown)) return true
        val hidUsage = androidKeyCodeToHidUsage(event.keyCode)
        val nowUs = clocks.elapsedNanos() / NS_PER_US
        return hidUsage != 0 &&
            router.sendKey(
                down = isDown,
                hidUsage = hidUsage,
                satModifiers = keyboardModifierMask(event) or modifierState.satelliteMask,
                mlModifiers = moonlightModifierMask(event) or modifierState.moonlightMask,
                repeat = event.repeatCount > 0,
                eventTimeUs = nowUs,
            )
    }

    private fun tryHandleHardwareKeyboardChord(
        event: KeyEvent,
        isDown: Boolean,
    ): Boolean {
        if (!event.isCtrlPressed || !event.isAltPressed || !event.isShiftPressed) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_Q -> {
                if (isDown && event.repeatCount == 0) callbacks.onSummonOverlay()
                true
            }
            KeyEvent.KEYCODE_M -> {
                if (isDown && event.repeatCount == 0) {
                    val next = toggleSessionMode()
                    callbacks.onSessionModeChanged(next, true)
                }
                true
            }
            else -> false
        }
    }

    fun tapStickyModifier(key: StickyModifierKey) {
        val before = modifierState.stateOf(key)
        modifierState = modifierState.tap(key)
        val after = modifierState.stateOf(key)
        val nowUs = clocks.elapsedNanos() / NS_PER_US
        val latchedOn = before == ModifierLatchState.OFF && after != ModifierLatchState.OFF
        val latchedOff = before != ModifierLatchState.OFF && after == ModifierLatchState.OFF
        if (latchedOn) {
            val sent = router.sendKey(true, key.hidUsage, modifierState.satelliteMask, modifierState.moonlightMask, false, nowUs)
            if (sent) Unit
        } else if (latchedOff) {
            val sent = router.sendKey(false, key.hidUsage, modifierState.satelliteMask, modifierState.moonlightMask, false, nowUs)
            if (sent) Unit
        }
        callbacks.onModifierStateChanged(modifierState)
    }

    fun releaseAllStickyModifiers() {
        val active = modifierState.activeKeys()
        if (active.isEmpty()) return
        modifierState = SoftKeyboardModifierState()
        val nowUs = clocks.elapsedNanos() / NS_PER_US
        for (key in active) {
            val sent = router.sendKey(false, key.hidUsage, 0, 0, false, nowUs)
            if (sent) Unit
        }
        callbacks.onModifierStateChanged(modifierState)
    }

    fun sendSpecialKeyTap(hidUsage: Int) {
        val nowUs = clocks.elapsedNanos() / NS_PER_US
        val satMods = modifierState.satelliteMask
        val mlMods = modifierState.moonlightMask
        val downSent = router.sendKey(true, hidUsage, satMods, mlMods, false, nowUs)
        val upSent = router.sendKey(false, hidUsage, satMods, mlMods, false, nowUs + KEY_TAP_STEP_US)
        if (downSent || upSent) Unit
        consumeOneShotModifiers(nowUs + KEY_TAP_STEP_US * 2L)
    }

    fun sendChordShortcut(
        hidUsage: Int,
        satMods: Int,
        mlMods: Int,
    ) {
        val nowUs = clocks.elapsedNanos() / NS_PER_US
        val downSent = router.sendKey(true, hidUsage, satMods, mlMods, false, nowUs)
        val upSent = router.sendKey(false, hidUsage, satMods, mlMods, false, nowUs + KEY_TAP_STEP_US)
        if (downSent || upSent) Unit
    }

    override fun onImeCommitText(text: CharSequence) {
        val raw = text.toString()
        if (raw.isEmpty()) return
        val nowUs = clocks.elapsedNanos() / NS_PER_US
        if (modifierState.hasAnyActive && raw.length == 1) {
            val hid = asciiCharToHidUsage(raw[0])
            if (hid != 0) {
                sendSpecialKeyTap(hid)
                return
            }
        }
        val sent = router.sendText(raw.toByteArray(Charsets.UTF_8))
        if (sent) Unit
        consumeOneShotModifiers(nowUs)
    }

    override fun onImeBackspace() {
        sendSpecialKeyTap(HID_BACKSPACE)
    }

    override fun onImeKeyEvent(
        down: Boolean,
        hidUsage: Int,
        repeat: Boolean,
        eventTimeUs: Long,
    ) {
        val sent =
            router.sendKey(
                down = down,
                hidUsage = hidUsage,
                satModifiers = modifierState.satelliteMask,
                mlModifiers = modifierState.moonlightMask,
                repeat = repeat,
                eventTimeUs = eventTimeUs,
            )
        if (sent) Unit
        if (!down) consumeOneShotModifiers(eventTimeUs)
    }

    fun pollFastState(overlayOrDialogOpen: Boolean) {
        if (overlayOrDialogOpen != lastInterceptOverlayOpen) {
            lastInterceptOverlayOpen = overlayOrDialogOpen
            syncNativeInterceptFlags(
                active = nativeInterceptActive,
                desktopMode = virtualMouse.sessionMode == SessionMode.DESKTOP,
                overlayOpen = overlayOrDialogOpen,
            )
        }
        if (!overlayOrDialogOpen && handleNativePlayChordsAndDesktop()) return
        if (isMoonlight) return
        pollHostSessionModeAndCursor(overlayOrDialogOpen)
    }

    private fun pollHostSessionModeAndCursor(overlayOrDialogOpen: Boolean) {
        val handle = sessionSource.sessionHandle(connectionId)
        if (handle >= 0) {
            val packedMode = nativeGateway.getPackedSessionMode(handle)
            if (packedMode != 0L && packedMode != lastPackedSessionMode) {
                lastPackedSessionMode = packedMode
                val nextMode = sessionModeOfCode(((packedMode ushr 48) and 0xFFL).toInt())
                if (nextMode != virtualMouse.sessionMode) {
                    virtualMouse.setSessionMode(nextMode)
                    syncNativeInterceptFlags(
                        active = nativeInterceptActive,
                        desktopMode = nextMode == SessionMode.DESKTOP,
                        overlayOpen = overlayOrDialogOpen,
                    )
                    callbacks.onSessionModeChanged(nextMode, false)
                }
            }
        }
        if (virtualMouse.sessionMode != SessionMode.DESKTOP &&
            sessionSource.readCursorInto(connectionId, cursorState, cursorRgbaScratch)
        ) {
            cursorSink.updateHardwareCursor(cursorState)
        }
    }

    private fun handleNativePlayChordsAndDesktop(): Boolean {
        val events = nativeGateway.pollPlayChordAndTimers(0L)
        if ((events and NATIVE_CHORD_EVENT_OVERLAY) != 0) {
            callbacks.onSummonOverlay()
            return true
        }
        if ((events and NATIVE_CHORD_EVENT_TOGGLE_MODE) != 0) {
            val next = toggleSessionMode()
            callbacks.onSessionModeChanged(next, true)
            return true
        }
        if (virtualMouse.sessionMode == SessionMode.DESKTOP) {
            pollDesktopPadSnapshot()
        }
        return false
    }

    private fun pollDesktopPadSnapshot() {
        if (!nativeGateway.readDesktopPadSnapshot(nativePadScratch)) return
        val nowMs = clocks.uptimeMs()
        val dtMs = if (lastNativePollMs > 0L) (nowMs - lastNativePollMs).coerceIn(1L, 50L) else 16L
        lastNativePollMs = nowMs
        val frame =
            virtualMouse.onNativeDesktopSnapshot(
                wButtons = nativePadScratch[0],
                bLT = nativePadScratch[1],
                bRT = nativePadScratch[2],
                sLX = nativePadScratch[3],
                sLY = nativePadScratch[4],
                sRX = nativePadScratch[5],
                sRY = nativePadScratch[6],
                dtMs = dtMs,
            ) ?: return
        dispatchVirtualMouseFrame(frame)
    }

    private fun dispatchVirtualMouseFrame(frame: VirtualMouseFrame) {
        cursorSink.updateVirtualMouse(true, frame.normX, frame.normY)
        if (frame.toggleOsk) callbacks.onRequestToggleKeyboard()
        val nowUs = clocks.elapsedNanos() / NS_PER_US
        val sent =
            router.sendPointerAbs(
                normX = frame.normX,
                normY = frame.normY,
                buttons = frame.buttonsMask,
                flags = POINTER_ABS_FLAGS_ALL,
                wheelV = frame.scrollV,
                wheelH = frame.scrollH,
                eventTimeUs = nowUs,
            )
        if (sent) Unit
    }

    private fun consumeOneShotModifiers(eventTimeUs: Long) {
        val before = modifierState
        val after = before.consumeArmed()
        if (before == after) return
        modifierState = after
        for (key in StickyModifierKey.entries) {
            if (before.stateOf(key) == ModifierLatchState.ARMED && after.stateOf(key) == ModifierLatchState.OFF) {
                val sent = router.sendKey(false, key.hidUsage, after.satelliteMask, after.moonlightMask, false, eventTimeUs)
                if (sent) Unit
            }
        }
        callbacks.onModifierStateChanged(after)
    }

    private fun syncNativeInterceptFlags(
        active: Boolean,
        desktopMode: Boolean,
        overlayOpen: Boolean,
    ) {
        val flags =
            inputPolicy.nativePlayInterceptFlags(
                surfaceActive = active,
                sessionMode = if (desktopMode) SessionMode.DESKTOP else SessionMode.GAME,
                overlayOpen = overlayOpen,
            )
        nativeGateway.setPlayInterceptFlags(flags.active, flags.desktopMode, flags.overlayOpen)
    }

    private fun androidMouseButtonMask(buttonState: Int): Int {
        var mask = 0
        if ((buttonState and MotionEvent.BUTTON_PRIMARY) != 0) mask = mask or ROUTER_MOUSE_BTN_LEFT
        if ((buttonState and MotionEvent.BUTTON_SECONDARY) != 0) mask = mask or ROUTER_MOUSE_BTN_RIGHT
        if ((buttonState and MotionEvent.BUTTON_TERTIARY) != 0) mask = mask or ROUTER_MOUSE_BTN_MIDDLE
        if ((buttonState and MotionEvent.BUTTON_BACK) != 0) mask = mask or ROUTER_MOUSE_BTN_X1
        if ((buttonState and MotionEvent.BUTTON_FORWARD) != 0) mask = mask or ROUTER_MOUSE_BTN_X2
        return mask
    }

    private fun keyboardModifierMask(event: KeyEvent): Int {
        var mask = 0
        if (event.isCtrlPressed) mask = mask or 0x01
        if (event.isShiftPressed) mask = mask or 0x02
        if (event.isAltPressed) mask = mask or 0x04
        if (event.isMetaPressed) mask = mask or 0x08
        return mask
    }

    private fun moonlightModifierMask(event: KeyEvent): Int {
        var mask = 0
        if (event.isShiftPressed) mask = mask or 0x01
        if (event.isCtrlPressed) mask = mask or 0x02
        if (event.isAltPressed) mask = mask or 0x04
        if (event.isMetaPressed) mask = mask or 0x08
        return mask
    }

    private fun asciiCharToHidUsage(ch: Char): Int {
        val lower = ch.lowercaseChar()
        return when {
            lower in 'a'..'z' -> 0x04 + (lower - 'a')
            lower in '1'..'9' -> 0x1E + (lower - '1')
            lower == '0' -> 0x27
            lower == ' ' -> 0x2C
            else -> 0
        }
    }

    private companion object {
        const val CURSOR_RGBA_SCRATCH_BYTES = 128 * 128 * 4
        const val DESKTOP_PAD_SNAPSHOT_LEN = 7
        const val SESSION_MODE_REASON_USER = 1
        const val WHEEL_NOTCH = 120f
        const val HID_BACKSPACE = 0x2A
        const val KEY_TAP_STEP_US = 500L
        const val NS_PER_US = 1_000L
    }
}
