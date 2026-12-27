// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import com.tinkernorth.dish.composer.PlayVirtualMouseController
import com.tinkernorth.dish.composer.VirtualMouseFrame
import com.tinkernorth.dish.core.jni.SessionNative
import com.tinkernorth.dish.core.jni.SlotReportNative
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.core.model.sessionModeOfCode
import com.tinkernorth.dish.core.net.moonlight.androidKeyCodeToHidUsage
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.ui.tv.PlayChordEvent
import com.tinkernorth.dish.ui.tv.PlayChordTracker
import com.tinkernorth.dish.ui.tv.isGamepadButtonKeyCode

/**
 * Bridges D-97/D-99/D-100 Play surface input features cleanly out of [PlaySurfaceActivity]:
 * - Controller chords (`LB+RB+Select+Start` / `Hold Select+Start 600 ms` -> Overlay,
 *   `Hold Start 800 ms` -> Game ↔ Desktop Mode toggle with haptic confirmation).
 * - Desktop Mode Controller Virtual Mouse (right stick cursor, left stick scroll, face buttons
 *   click / OSK) forwarding over Protocol 7 `MSG_POINTER_ABS` (`0x001B`).
 * - Hardware keyboard forwarding over Protocol 7 `MSG_KEYBOARD` (`0x0019`).
 * - Live polling of Protocol 7 `MSG_SESSION_MODE` (`0x0020`) and hardware cursor (`0x07`).
 */
internal class PlaySurfaceInputBridge(
    private val connectionId: String,
    private val rootView: View,
    private val cursorOverlay: PlayCursorOverlayView,
    private val satellite: SatelliteConnectionManager,
    private val screenController: ScreenController,
    private val onSummonOverlay: () -> Unit,
    private val onSessionModeChanged: (SessionMode, Boolean) -> Unit,
) {
    private val chordTracker = PlayChordTracker()
    private val virtualMouse = PlayVirtualMouseController()
    private val cursorRgbaScratch = ByteArray(CURSOR_RGBA_SCRATCH_BYTES)

    private var lastPackedSessionMode: Long = 0L
    private var keyboardSeq: Int = 0
    private var pointerSeq: Int = 0
    private var lastStickSampleMs: Long = 0L

    val sessionMode: SessionMode get() = virtualMouse.sessionMode

    fun reset() {
        chordTracker.reset()
        lastStickSampleMs = 0L
    }

    fun handleGamepadChord(event: KeyEvent): Boolean {
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val isUp = event.action == KeyEvent.ACTION_UP
        if (!isDown && !isUp) return false
        return applyChordEvent(chordTracker.onKeyEvent(event.keyCode, isDown, SystemClock.uptimeMillis()))
    }

    fun toggleSessionMode(): SessionMode {
        val next = virtualMouse.toggleSessionMode()
        rootView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        val handle = satellite.get(connectionId)?.handle ?: -1
        if (handle >= 0) {
            val epoch =
                screenController.screens
                    .screenOf(connectionId)
                    ?.state
                    ?.epoch ?: 0L
            if (!SlotReportNative.sendSessionMode(handle, next.wireCode, SESSION_MODE_REASON_USER, 0, epoch)) {
                return next
            }
        }
        if (next == SessionMode.DESKTOP) {
            cursorOverlay.updateVirtualMouse(true, virtualMouse.normX, virtualMouse.normY)
        } else {
            cursorOverlay.clearCursor()
        }
        return next
    }

    fun handleDesktopVirtualMouseKey(event: KeyEvent): Boolean {
        if (virtualMouse.sessionMode != SessionMode.DESKTOP) return false
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val isUp = event.action == KeyEvent.ACTION_UP
        if (!isDown && !isUp) return false
        val frame = virtualMouse.onGamepadKey(event.keyCode, isDown) ?: return false
        dispatchVirtualMouseFrame(frame)
        return true
    }

    fun handleDesktopVirtualMouseMotion(event: MotionEvent): Boolean {
        if (virtualMouse.sessionMode != SessionMode.DESKTOP) return false
        val isJoystick = (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        if (!isJoystick || event.actionMasked != MotionEvent.ACTION_MOVE) return false
        val nowMs = SystemClock.uptimeMillis()
        val dtMs = if (lastStickSampleMs > 0L) (nowMs - lastStickSampleMs).coerceIn(1L, 50L) else 16L
        lastStickSampleMs = nowMs
        val frame =
            virtualMouse.onStickSample(
                rightX = event.getAxisValue(MotionEvent.AXIS_Z),
                rightY = event.getAxisValue(MotionEvent.AXIS_RZ),
                leftX = event.getAxisValue(MotionEvent.AXIS_X),
                leftY = event.getAxisValue(MotionEvent.AXIS_Y),
                dtMs = dtMs,
            ) ?: return true
        dispatchVirtualMouseFrame(frame)
        return true
    }

    fun tryForwardHardwareKeyboardKey(event: KeyEvent): Boolean {
        val isKeyboard = (event.source and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
        val hidUsage = if (isKeyboard && !isGamepadButtonKeyCode(event.keyCode)) androidKeyCodeToHidUsage(event.keyCode) else 0
        val isKeyEdge = event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP
        val handle = if (hidUsage != 0 && isKeyEdge) satellite.get(connectionId)?.handle ?: -1 else -1
        if (handle < 0) return false
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val flags = (if (isDown) 0x01 else 0x00) or (if (event.repeatCount > 0) 0x02 else 0x00)
        val seq = ++keyboardSeq and 0xFFFF
        val nowUs = SystemClock.elapsedRealtimeNanos() / NS_PER_US
        return SlotReportNative.sendKeyboard(handle, hidUsage, flags, keyboardModifierMask(event), seq, nowUs)
    }

    fun pollFastState(overlayOrDialogOpen: Boolean) {
        if (!overlayOrDialogOpen) {
            val chord = chordTracker.checkHoldTimers(SystemClock.uptimeMillis())
            if (chord != PlayChordEvent.NONE && !applyChordEvent(chord)) return
        }
        val handle = satellite.get(connectionId)?.handle ?: -1
        if (handle >= 0) {
            val packedMode = SessionNative.getPackedSessionMode(handle)
            if (packedMode != 0L && packedMode != lastPackedSessionMode) {
                lastPackedSessionMode = packedMode
                val nextMode = sessionModeOfCode(((packedMode ushr 48) and 0xFFL).toInt())
                if (nextMode != virtualMouse.sessionMode) {
                    virtualMouse.setSessionMode(nextMode)
                    onSessionModeChanged(nextMode, false)
                }
            }
        }
        val cursor = screenController.readCursor(connectionId, cursorRgbaScratch)
        if (cursor != null && virtualMouse.sessionMode != SessionMode.DESKTOP) {
            cursorOverlay.updateHardwareCursor(cursor)
        }
    }

    private fun applyChordEvent(chord: PlayChordEvent): Boolean =
        when (chord) {
            PlayChordEvent.NONE -> false
            PlayChordEvent.SUMMON_OVERLAY -> {
                onSummonOverlay()
                true
            }
            PlayChordEvent.TOGGLE_SESSION_MODE -> {
                val next = toggleSessionMode()
                onSessionModeChanged(next, true)
                true
            }
        }

    private fun dispatchVirtualMouseFrame(frame: VirtualMouseFrame) {
        cursorOverlay.updateVirtualMouse(true, frame.normX, frame.normY)
        if (frame.toggleOsk) {
            val imm = rootView.context.getSystemService(InputMethodManager::class.java)
            if (imm?.showSoftInput(rootView, 0) == false) {
                rootView.requestFocus()
            }
        }
        val handle = satellite.get(connectionId)?.handle ?: return
        if (handle < 0) return
        val seq = ++pointerSeq and 0xFFFF
        val nowUs = SystemClock.elapsedRealtimeNanos() / NS_PER_US
        if (
            !SlotReportNative.sendPointerAbs(
                handle = handle,
                normX = frame.normX,
                normY = frame.normY,
                buttons = frame.buttonsMask,
                flags = 0,
                wheelV = frame.scrollV,
                wheelH = frame.scrollH,
                seq = seq,
                eventTimeUs = nowUs,
            )
        ) {
            return
        }
    }

    private fun keyboardModifierMask(event: KeyEvent): Int {
        var mask = 0
        if (event.isCtrlPressed) mask = mask or 0x01
        if (event.isShiftPressed) mask = mask or 0x02
        if (event.isAltPressed) mask = mask or 0x04
        if (event.isMetaPressed) mask = mask or 0x08
        return mask
    }

    private companion object {
        const val CURSOR_RGBA_SCRATCH_BYTES = 128 * 128 * 4
        const val SESSION_MODE_REASON_USER = 1
        const val NS_PER_US = 1_000L
    }
}
