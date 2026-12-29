// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.input

import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.tinkernorth.dish.core.input.ReportedAxes
import com.tinkernorth.dish.core.input.resolveGamepadQuirk
import java.util.Locale

// Pointer capture, the only way to read a pad's touch surface as fingers, arrived in this release.
internal const val POINTER_CAPTURE_SDK = Build.VERSION_CODES.O

private data class LoggedAxis(
    val code: Int,
    val label: String,
)

private val LOGGED_AXES =
    listOf(
        LoggedAxis(MotionEvent.AXIS_X, "X"),
        LoggedAxis(MotionEvent.AXIS_Y, "Y"),
        LoggedAxis(MotionEvent.AXIS_Z, "Z"),
        LoggedAxis(MotionEvent.AXIS_RZ, "RZ"),
        LoggedAxis(MotionEvent.AXIS_RX, "RX"),
        LoggedAxis(MotionEvent.AXIS_RY, "RY"),
        LoggedAxis(MotionEvent.AXIS_HAT_X, "HX"),
        LoggedAxis(MotionEvent.AXIS_HAT_Y, "HY"),
        LoggedAxis(MotionEvent.AXIS_LTRIGGER, "LT"),
        LoggedAxis(MotionEvent.AXIS_RTRIGGER, "RT"),
        LoggedAxis(MotionEvent.AXIS_BRAKE, "BR"),
        LoggedAxis(MotionEvent.AXIS_GAS, "GS"),
    )

// What decides whether another InputDevice is a pad's separately enumerated touch surface.
internal data class SiblingDevice(
    val id: Int,
    val sources: Int,
    val isGamepad: Boolean,
    val vendorId: Int,
    val productId: Int,
)

// What a re-probe of a framework pad found, compared against the card the registry holds.
internal data class ProbedCapabilities(
    val hasGyro: Boolean,
    val hasRumble: Boolean,
    val hasLightbar: Boolean,
    val touchpadDeviceId: Int?,
    val transport: Transport = Transport.Usb,
)

// Attach-time InputDevice probe helpers used only on device add / change, never per input event.
internal class FrameworkInputProber {
    fun vendorIdOrZero(dev: InputDevice): Int = runCatching { dev.vendorId }.getOrDefault(0)

    fun productIdOrZero(dev: InputDevice): Int = runCatching { dev.productId }.getOrDefault(0)

    fun quirkFor(dev: InputDevice): Int = resolveGamepadQuirk(vendorIdOrZero(dev), productIdOrZero(dev), reportedAxesOf(dev))

    fun reportedAxesOf(dev: InputDevice): ReportedAxes {
        fun reports(axis: Int): Boolean = dev.getMotionRange(axis, InputDevice.SOURCE_JOYSTICK) != null
        return ReportedAxes(
            z = reports(MotionEvent.AXIS_Z),
            rz = reports(MotionEvent.AXIS_RZ),
            rx = reports(MotionEvent.AXIS_RX),
            ry = reports(MotionEvent.AXIS_RY),
            lTrigger = reports(MotionEvent.AXIS_LTRIGGER),
            rTrigger = reports(MotionEvent.AXIS_RTRIGGER),
            brake = reports(MotionEvent.AXIS_BRAKE),
            gas = reports(MotionEvent.AXIS_GAS),
        )
    }

    // Every InputDevice Android lists, flattened to the facts the surface resolution reads.
    fun siblingInputDevices(
        sdkInt: Int = Build.VERSION.SDK_INT,
        isTelevision: Boolean = false,
    ): List<SiblingDevice> =
        buildList {
            for (id in InputDevice.getDeviceIds()) {
                val dev = InputDevice.getDevice(id) ?: continue
                add(
                    SiblingDevice(
                        id = dev.id,
                        sources = dev.sources,
                        isGamepad = isPhysicalGamepadDevice(classificationFactsOf(dev, sdkInt, isTelevision)),
                        vendorId = vendorIdOrZero(dev),
                        productId = productIdOrZero(dev),
                    ),
                )
            }
        }

    fun classificationFactsOf(
        dev: InputDevice,
        sdkInt: Int,
        isTelevision: Boolean,
    ): InputDeviceClassificationFacts {
        val hasJoystickRange =
            dev.getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_JOYSTICK) != null ||
                dev.getMotionRange(MotionEvent.AXIS_Y, InputDevice.SOURCE_JOYSTICK) != null ||
                dev.getMotionRange(MotionEvent.AXIS_HAT_X, InputDevice.SOURCE_JOYSTICK) != null
        val tvKeys =
            runCatching {
                dev.hasKeys(
                    KeyEvent.KEYCODE_TV,
                    KeyEvent.KEYCODE_CHANNEL_UP,
                    KeyEvent.KEYCODE_GUIDE,
                    KeyEvent.KEYCODE_F1,
                    KeyEvent.KEYCODE_SEARCH,
                )
            }.getOrDefault(BooleanArray(0))
        val padKeys =
            runCatching {
                dev.hasKeys(
                    KeyEvent.KEYCODE_BUTTON_START,
                    KeyEvent.KEYCODE_BUTTON_L1,
                    KeyEvent.KEYCODE_BUTTON_R1,
                )
            }.getOrDefault(BooleanArray(0))
        return InputDeviceClassificationFacts(
            id = dev.id,
            name = dev.name.orEmpty(),
            sources = dev.sources,
            isVirtual = dev.isVirtual,
            isExternal =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sdkInt >= Build.VERSION_CODES.Q) {
                    dev.isExternal
                } else {
                    null
                },
            vendorId = vendorIdOrZero(dev),
            productId = productIdOrZero(dev),
            hasJoystickMotionRange = hasJoystickRange,
            hasTvOrFunctionKeys = tvKeys.any { it },
            hasStartOrShoulderKeys = padKeys.any { it },
            isTelevision = isTelevision,
        )
    }

    fun deviceCapabilitiesLine(dev: InputDevice): String =
        buildString {
            append("DEVCAPS id=").append(dev.id)
            append(" name=\"").append(dev.name).append('"')
            append(" sources=0x").append(Integer.toHexString(dev.sources))
            append(" ranges=[").append(motionRangesLine(dev)).append(']')
        }

    private fun motionRangesLine(dev: InputDevice): String =
        LOGGED_AXES
            .mapNotNull { axis ->
                val range = dev.getMotionRange(axis.code, InputDevice.SOURCE_JOYSTICK)
                range?.let { "${axis.label}(${it.min}..${it.max},flat=${it.flat})" }
            }.joinToString(",")
}

// A Direct-claimed pad is registered under a negative synthetic id; framework ids are Android's own.
internal fun isSyntheticId(deviceId: Int): Boolean = deviceId < 0

// A device Android reads as a pointer: a touchpad in its default (system mouse) mode reports
// SOURCE_MOUSE, and only switches to SOURCE_TOUCHPAD while a view holds pointer capture, so the
// mouse bit is the presence test and the touchpad bit the captured-event test. Lifted out so it
// is JVM-testable like the gamepad classifier.
internal fun hasPointerSource(sources: Int): Boolean =
    (sources and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
        (sources and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD

// Lifted out so the classifier is JVM-testable without mocking InputDevice (final class with many native methods).
internal fun isGamepadDeviceFromCapabilities(sources: Int): Boolean =
    (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
        (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

internal data class InputDeviceClassificationFacts(
    val id: Int,
    val name: String,
    val sources: Int,
    val isVirtual: Boolean,
    val isExternal: Boolean?,
    val vendorId: Int,
    val productId: Int,
    val hasJoystickMotionRange: Boolean,
    val hasTvOrFunctionKeys: Boolean,
    val hasStartOrShoulderKeys: Boolean,
    val isTelevision: Boolean,
)

private const val AOSP_VIRTUAL_REMOTE_VID = 0x18D1
private const val AOSP_VIRTUAL_REMOTE_PID = 0x0100

private val VIRTUAL_REMOTE_NAME_MARKERS =
    listOf(
        "virtual-remote",
        "virtual-search",
        "shield-ask-remote",
        "ipcontrol_upnp_remoteservice",
        "android-tv-remote",
        "google-tv-remote",
        "hdmi-cec",
        "hdmi cec",
    )

private fun isVirtualOrSystemRemoteName(name: String): Boolean {
    val lower = name.trim().lowercase(Locale.ROOT)
    if (lower.isEmpty()) return false
    if (VIRTUAL_REMOTE_NAME_MARKERS.any { lower.contains(it) }) return true
    return lower == "cec" ||
        lower.startsWith("cec ") ||
        lower.startsWith("cec-") ||
        lower.startsWith("cec_")
}

// Pure physical gamepad classifier (PAD-1): rejects Shield/Android TV virtual uinput remotes,
// CEC bridges, and 0-axis TV remote keyboards that declare SOURCE_GAMEPAD, while preserving
// genuine BT/USB pads, retro D-pad pads (e.g. 8BitDo Zero 2), and built-in Android handheld pads.
internal fun isPhysicalGamepadDevice(facts: InputDeviceClassificationFacts): Boolean {
    val isCandidate =
        isGamepadDeviceFromCapabilities(facts.sources) &&
            !facts.isVirtual &&
            facts.id >= 0 &&
            !(facts.vendorId == AOSP_VIRTUAL_REMOTE_VID && facts.productId == AOSP_VIRTUAL_REMOTE_PID) &&
            !isVirtualOrSystemRemoteName(facts.name)
    val hasJoystickSource = (facts.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    val hasKeyboard = (facts.sources and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
    val zeroAxisRemote =
        !hasJoystickSource &&
            !facts.hasJoystickMotionRange &&
            (
                (facts.isTelevision && facts.isExternal == false) ||
                    facts.hasTvOrFunctionKeys ||
                    (hasKeyboard && !facts.hasStartOrShoulderKeys)
            )
    return isCandidate && !zeroAxisRemote
}

// A null isExternal is a release before API 29, where InputDevice.isExternal does not exist.
internal fun isListableIgnoredDevice(
    isVirtual: Boolean,
    isExternal: Boolean?,
    vendorId: Int,
    productId: Int,
): Boolean {
    if (isVirtual) return false
    return isExternal ?: (vendorId != 0 || productId != 0)
}

// The pad's own surface: the merged device first (the common case), then a sibling device of the
// same identity, enumerated through [siblings] only when the first two answers are not enough.
// Before pointer capture the surface stays a system mouse and the app reports none, so nothing
// offers what it cannot read.
internal fun resolveTouchpadSurface(
    sdkInt: Int,
    deviceId: Int,
    sources: Int,
    vendorId: Int,
    productId: Int,
    siblings: () -> List<SiblingDevice>,
): Int? {
    if (sdkInt < POINTER_CAPTURE_SDK) return null
    if (hasPointerSource(sources)) return deviceId
    val hasNoIdentity = vendorId == 0 && productId == 0
    if (hasNoIdentity) return null
    return siblings().firstOrNull { isSiblingSurfaceOf(it, deviceId, vendorId, productId) }?.id
}

private fun isSiblingSurfaceOf(
    other: SiblingDevice,
    deviceId: Int,
    vendorId: Int,
    productId: Int,
): Boolean {
    val isAnotherDevice = other.id != deviceId
    val hasPointer = hasPointerSource(other.sources)
    val isNotAPad = !other.isGamepad
    val sameIdentity = other.vendorId == vendorId && other.productId == productId
    return isAnotherDevice && hasPointer && isNotAPad && sameIdentity
}

// Whether a re-probe warrants republishing the pad's card: a pad the registry does not hold yet, a
// renamed one, one mid-way through a disconnect countdown, a transport flip, or a capability that
// enumerated late.
internal fun frameworkPadChanged(
    current: PhysicalGamepadRegistry.Device?,
    name: String,
    probed: ProbedCapabilities,
): Boolean {
    if (current == null) return true
    val renamed = current.name != name
    val gyroChanged = current.hasGyro != probed.hasGyro
    val rumbleChanged = current.hasRumble != probed.hasRumble
    val lightbarChanged = current.hasLightbar != probed.hasLightbar
    val surfaceChanged = current.touchpadDeviceId != probed.touchpadDeviceId
    val transportChanged = current.transport != probed.transport
    val probeChanged = gyroChanged || rumbleChanged || lightbarChanged || surfaceChanged || transportChanged
    return renamed || current.isDisconnecting || probeChanged
}

// Pure projection of a device's transient ("placeholder") fields plus the identity flag that gates
// them. Mutators compute the next value via placeholderTransition and copy it back onto the Device
// unchanged.
internal data class PlaceholderState(
    val transitioning: Boolean,
    val needsReplug: Boolean,
    val restoreStuck: Boolean,
    val disconnectingTimeLeftSec: Int?,
    val isUsbSynthetic: Boolean,
)

internal sealed interface PlaceholderEvent {
    // A removed framework device held as a loader placeholder rather than reaped.
    data object HoldAsTransitioning : PlaceholderEvent

    // setUsbSyntheticTransitioning(value): flips only the loader flag.
    data class SetSyntheticTransitioning(
        val value: Boolean,
    ) : PlaceholderEvent

    // The OS never returned a held framework device: settle the loader into a replug card.
    data object MarkNeedsReplug : PlaceholderEvent

    // A held synthetic's return-to-Standard never re-enumerated: keep it actionable.
    data object MarkRestoreStuck : PlaceholderEvent

    // Retry: drop the stuck look and go back to the held-loader look.
    data object ClearRestoreStuck : PlaceholderEvent
}

// Pure (state, event) -> state for the per-device placeholder phase. No StateFlow, native, or map
// access. Each imperative mutator matches the same device subset it did before and applies this
// result; events are never dispatched to a device the mutator's filter excludes.
internal fun placeholderTransition(
    current: PlaceholderState,
    event: PlaceholderEvent,
): PlaceholderState =
    when (event) {
        PlaceholderEvent.HoldAsTransitioning ->
            current.copy(transitioning = true, disconnectingTimeLeftSec = null)

        is PlaceholderEvent.SetSyntheticTransitioning ->
            current.copy(transitioning = event.value)

        PlaceholderEvent.MarkNeedsReplug ->
            current.copy(transitioning = false, needsReplug = true)

        PlaceholderEvent.MarkRestoreStuck ->
            if (current.isUsbSynthetic) {
                current.copy(transitioning = false, restoreStuck = true)
            } else {
                current
            }

        PlaceholderEvent.ClearRestoreStuck ->
            if (current.isUsbSynthetic) {
                current.copy(restoreStuck = false, transitioning = true)
            } else {
                current
            }
    }
