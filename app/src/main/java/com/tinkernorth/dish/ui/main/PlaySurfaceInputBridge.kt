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
import com.tinkernorth.dish.composer.VMOUSE_BTN_LEFT
import com.tinkernorth.dish.composer.VMOUSE_BTN_MIDDLE
import com.tinkernorth.dish.composer.VMOUSE_BTN_RIGHT
import com.tinkernorth.dish.composer.VMOUSE_BTN_X1
import com.tinkernorth.dish.composer.VMOUSE_BTN_X2
import com.tinkernorth.dish.composer.VirtualMouseFrame
import com.tinkernorth.dish.core.jni.SessionNative
import com.tinkernorth.dish.core.jni.SlotReportNative
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.core.model.sessionModeOfCode
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_LEFT
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_MIDDLE
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_RIGHT
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_X1
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_X2
import com.tinkernorth.dish.core.net.moonlight.androidKeyCodeToHidUsage
import com.tinkernorth.dish.core.net.moonlight.hidUsageToWin32Vk
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.HardwareCursorState
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.ui.tv.PlayChordEvent
import com.tinkernorth.dish.ui.tv.PlayChordTracker
import com.tinkernorth.dish.ui.tv.isGamepadButtonKeyCode

/**
 * Bridges D-97/D-99/D-100 Play surface input features cleanly out of [PlaySurfaceActivity] across
 * BOTH Satellite (Protocol 7) and Moonlight/Sunshine/Apollo/Wolf hosts with zero steady-state
 * allocations on 60 Hz polling and virtual-mouse frames.
 */
internal class PlaySurfaceInputBridge(
    private val connectionId: String,
    private val rootView: View,
    private val cursorOverlay: PlayCursorOverlayView,
    private val satellite: SatelliteConnectionManager,
    private val moonlight: MoonlightConnectionManager,
    private val screenController: ScreenController,
    private val onSummonOverlay: () -> Unit,
    private val onSessionModeChanged: (SessionMode, Boolean) -> Unit,
) {
    private val isMoonlight: Boolean = connectionId.startsWith(MoonlightConnection.ID_PREFIX)
    private val chordTracker = PlayChordTracker()
    private val virtualMouse = PlayVirtualMouseController()
    private val cursorState = HardwareCursorState()
    private val cursorRgbaScratch = ByteArray(CURSOR_RGBA_SCRATCH_BYTES)

    private var lastPackedSessionMode: Long = 0L
    private var lastMoonlightButtons: Int = 0
    private var keyboardSeq: Int = 0
    private var pointerSeq: Int = 0
    private var lastStickSampleMs: Long = 0L

    val sessionMode: SessionMode get() = virtualMouse.sessionMode

    fun reset() {
        chordTracker.reset()
        cursorState.reset()
        lastMoonlightButtons = 0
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
        if (!isMoonlight) {
            val handle = satellite.get(connectionId)?.handle ?: -1
            if (handle >= 0) {
                val epoch =
                    screenController.screens
                        .screenOf(connectionId)
                        ?.state
                        ?.epoch ?: 0L
                SlotReportNative.sendSessionMode(handle, next.wireCode, SESSION_MODE_REASON_USER, 0, epoch)
            }
        }
        if (next == SessionMode.DESKTOP) {
            cursorOverlay.updateVirtualMouse(true, virtualMouse.normX, virtualMouse.normY)
        } else {
            lastMoonlightButtons = 0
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
        if (hidUsage == 0 || !isKeyEdge) return false
        val isDown = event.action == KeyEvent.ACTION_DOWN
        return if (isMoonlight) {
            forwardMoonlightKey(isDown, hidUsage, event)
        } else {
            forwardSatelliteKey(isDown, hidUsage, event)
        }
    }

    private fun forwardMoonlightKey(
        isDown: Boolean,
        hidUsage: Int,
        event: KeyEvent,
    ): Boolean {
        val conn = moonlight.get(connectionId) ?: return false
        val vk = hidUsageToWin32Vk(hidUsage)
        if (vk == 0) return false
        conn.sendKeyEvent(isDown, vk, moonlightModifierMask(event))
        return true
    }

    private fun forwardSatelliteKey(
        isDown: Boolean,
        hidUsage: Int,
        event: KeyEvent,
    ): Boolean {
        val handle = satellite.get(connectionId)?.handle ?: -1
        if (handle < 0) return false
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
        if (isMoonlight) return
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
        if (virtualMouse.sessionMode != SessionMode.DESKTOP &&
            screenController.readCursorInto(connectionId, cursorState, cursorRgbaScratch)
        ) {
            cursorOverlay.updateHardwareCursor(cursorState)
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
        if (isMoonlight) {
            dispatchMoonlightVirtualMouse(frame)
            return
        }
        val handle = satellite.get(connectionId)?.handle ?: return
        if (handle < 0) return
        val seq = ++pointerSeq and 0xFFFF
        val nowUs = SystemClock.elapsedRealtimeNanos() / NS_PER_US
        SlotReportNative.sendPointerAbs(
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
    }

    private fun dispatchMoonlightVirtualMouse(frame: VirtualMouseFrame) {
        val conn = moonlight.get(connectionId) ?: return
        conn.sendMouseMoveAbs(
            x = frame.normX ushr 1,
            y = frame.normY ushr 1,
            referenceWidth = MOONLIGHT_ABS_REF,
            referenceHeight = MOONLIGHT_ABS_REF,
        )
        val prev = lastMoonlightButtons
        val next = frame.buttonsMask
        if (prev != next) {
            lastMoonlightButtons = next
            sendMoonlightButtonEdge(conn, prev, next, VMOUSE_BTN_LEFT, MOUSE_BUTTON_LEFT)
            sendMoonlightButtonEdge(conn, prev, next, VMOUSE_BTN_RIGHT, MOUSE_BUTTON_RIGHT)
            sendMoonlightButtonEdge(conn, prev, next, VMOUSE_BTN_MIDDLE, MOUSE_BUTTON_MIDDLE)
            sendMoonlightButtonEdge(conn, prev, next, VMOUSE_BTN_X1, MOUSE_BUTTON_X1)
            sendMoonlightButtonEdge(conn, prev, next, VMOUSE_BTN_X2, MOUSE_BUTTON_X2)
        }
        if (frame.scrollV != 0) conn.sendMouseScroll(frame.scrollV)
        if (frame.scrollH != 0) conn.sendMouseHScroll(frame.scrollH)
    }

    private fun sendMoonlightButtonEdge(
        conn: MoonlightConnection,
        prevMask: Int,
        nextMask: Int,
        bit: Int,
        moonlightButton: Int,
    ) {
        val wasDown = (prevMask and bit) != 0
        val isDown = (nextMask and bit) != 0
        if (wasDown != isDown) conn.sendMouseButton(isDown, moonlightButton)
    }

    private fun keyboardModifierMask(event: KeyEvent): Int {
        var mask = 0
        if (event.isCtrlPressed) mask = mask or 0x01
        if (event.isShiftPressed) mask = mask or 0x02
        if (event.isAltPressed) mask = mask or 0x04
        if (event.isMetaPressed) mask = mask or 0x08
        return mask
    }

    // Moonlight Win32 modifier mask: 0x01=Shift, 0x02=Ctrl, 0x04=Alt, 0x08=Meta.
    private fun moonlightModifierMask(event: KeyEvent): Int {
        var mask = 0
        if (event.isShiftPressed) mask = mask or 0x01
        if (event.isCtrlPressed) mask = mask or 0x02
        if (event.isAltPressed) mask = mask or 0x04
        if (event.isMetaPressed) mask = mask or 0x08
        return mask
    }

    private companion object {
        const val CURSOR_RGBA_SCRATCH_BYTES = 128 * 128 * 4
        const val SESSION_MODE_REASON_USER = 1
        const val MOONLIGHT_ABS_REF = 32_767
        const val NS_PER_US = 1_000L
    }
}
