// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.hotpath.input

import android.content.Context
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.InputDevice
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.store.FeedbackActivityStore
import com.tinkernorth.dish.source.store.FeedbackKind
import com.tinkernorth.dish.source.store.GlobalFeatureSettingsStore
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import com.tinkernorth.dish.source.store.feedbackPair
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import javax.inject.Inject
import javax.inject.Singleton

sealed interface RumbleTarget {
    object Phone : RumbleTarget

    data class Framework(
        val deviceId: Int,
    ) : RumbleTarget

    data class DirectUsb(
        val deviceId: Int,
    ) : RumbleTarget

    object None : RumbleTarget
}

private class HapticWorkerThreadFactory : ThreadFactory {
    override fun newThread(runnable: Runnable): Thread =
        Thread(runnable, "dish-haptic").apply {
            isDaemon = true
        }
}

internal class DirectHapticExecutor : Executor {
    override fun execute(command: Runnable) = command.run()
}

internal interface DirectUsbRumbleSink {
    fun sendUsbRumble(
        deviceId: Int,
        strong: Int,
        weak: Int,
        durationMs: Int,
    )

    fun sendUsbTriggerRumble(
        deviceId: Int,
        leftMagnitude: Int,
        rightMagnitude: Int,
        durationMs: Int,
    )
}

private class NativeDirectUsbRumbleSink(
    private val native: PhysicalInputNative,
) : DirectUsbRumbleSink {
    override fun sendUsbRumble(
        deviceId: Int,
        strong: Int,
        weak: Int,
        durationMs: Int,
    ) = native.sendUsbRumble(deviceId, strong, weak, durationMs)

    override fun sendUsbTriggerRumble(
        deviceId: Int,
        leftMagnitude: Int,
        rightMagnitude: Int,
        durationMs: Int,
    ) = native.sendUsbTriggerRumble(deviceId, leftMagnitude, rightMagnitude, durationMs)
}

// Lock-free 64-bit packed haptic command: non-zero whenever pending.
// Bit 63: dirty sentinel (always 1) | Bit 62: cancel | Bits 32..47: durationMs |
// Bits 16..31: strong | Bits 0..15: weak.
private const val HAPTIC_FLAG_DIRTY: Long = 1L shl 63
private const val HAPTIC_FLAG_CANCEL: Long = 1L shl 62
private const val HAPTIC_DURATION_SHIFT = 32
private const val HAPTIC_STRONG_SHIFT = 16
private const val HAPTIC_U16_MASK = 0xFFFFL
private const val MAX_FRAMEWORK_SLOTS = 16
private const val UNASSIGNED_DEVICE_ID = Int.MIN_VALUE

private fun packHapticCommand(
    cancel: Boolean,
    strong: Int,
    weak: Int,
    durationMs: Long,
): Long {
    val flags = if (cancel) HAPTIC_FLAG_DIRTY or HAPTIC_FLAG_CANCEL else HAPTIC_FLAG_DIRTY
    val durBits = (durationMs and HAPTIC_U16_MASK) shl HAPTIC_DURATION_SHIFT
    val strongBits = (strong.toLong() and HAPTIC_U16_MASK) shl HAPTIC_STRONG_SHIFT
    val weakBits = weak.toLong() and HAPTIC_U16_MASK
    return flags or durBits or strongBits or weakBits
}

@Singleton
class RumbleRouter
    internal constructor(
        context: Context,
        private val usbSink: DirectUsbRumbleSink,
        private val rumbleEnabled: RumbleEnabledStore,
        private val feedbackActivity: FeedbackActivityStore,
        private val sdkInt: Int,
        private val globalFeatures: GlobalFeatureSettingsStore? = null,
        private val hapticExecutor: Executor = DirectHapticExecutor(),
        private val routes: FeedbackRouteCache,
    ) {
        internal constructor(
            context: Context,
            satellite: SatelliteConnectionManager,
            native: PhysicalInputNative,
            rumbleEnabled: RumbleEnabledStore,
            feedbackActivity: FeedbackActivityStore,
            sdkInt: Int,
            globalFeatures: GlobalFeatureSettingsStore? = null,
            hapticExecutor: Executor = DirectHapticExecutor(),
            routes: FeedbackRouteCache = FeedbackRouteCache(satellite),
        ) : this(
            context = context,
            usbSink = NativeDirectUsbRumbleSink(native),
            rumbleEnabled = rumbleEnabled,
            feedbackActivity = feedbackActivity,
            sdkInt = sdkInt,
            globalFeatures = globalFeatures,
            hapticExecutor = hapticExecutor,
            routes = routes,
        )

        @Inject
        constructor(
            @ApplicationContext context: Context,
            satellite: SatelliteConnectionManager,
            native: PhysicalInputNative,
            rumbleEnabled: RumbleEnabledStore,
            feedbackActivity: FeedbackActivityStore,
            globalFeatures: GlobalFeatureSettingsStore,
        ) : this(
            context = context,
            usbSink = NativeDirectUsbRumbleSink(native),
            rumbleEnabled = rumbleEnabled,
            feedbackActivity = feedbackActivity,
            sdkInt = Build.VERSION.SDK_INT,
            globalFeatures = globalFeatures,
            hapticExecutor = Executors.newSingleThreadExecutor(HapticWorkerThreadFactory()),
            routes = FeedbackRouteCache(satellite),
        )

        // Lock-free coalescing mailbox for Phone + Framework Binder vibrators; DirectUsb bypasses
        // it entirely and posts straight to the native lock-free OutputWorker with native durationMs.
        private val phonePending = AtomicLong(0L)
        private val frameworkDeviceIds =
            AtomicIntegerArray(MAX_FRAMEWORK_SLOTS).apply {
                for (i in 0 until MAX_FRAMEWORK_SLOTS) set(i, UNASSIGNED_DEVICE_ID)
            }
        private val frameworkPending = AtomicLongArray(MAX_FRAMEWORK_SLOTS)
        private val directUsbDeviceIds =
            AtomicIntegerArray(MAX_FRAMEWORK_SLOTS).apply {
                for (i in 0 until MAX_FRAMEWORK_SLOTS) set(i, UNASSIGNED_DEVICE_ID)
            }
        private val drainScheduled = AtomicBoolean(false)
        private val drainHapticsRunnable = Runnable(::drainHaptics)
        private val actuator = HapticActuator(context, sdkInt)

        // Diagnostics-only: drive the slot's actuator directly, bypassing the session resolve
        // (there may be no session) and the per-slot delivery toggle (the user just pressed
        // "test"), but never the physical routing rules.
        fun testBuzz(
            slotId: String,
            strongMagnitude: Int,
            weakMagnitude: Int,
            durationMs: Int,
        ) {
            val target = classifyTarget(slotId)
            if (target is RumbleTarget.None) return
            actuate(target, strongMagnitude, weakMagnitude, rumbleSafeDurationMs(durationMs))
        }

        // A claimed pad's trigger motors hold a level until the next write, and a host that went
        // away writes no stop of its own: native OutputWorker enforces the holdMs stop deadline
        // directly on the device's output thread without launching a Kotlin coroutine.
        fun driveDirectTriggers(
            deviceId: Int,
            leftMagnitude: Int,
            rightMagnitude: Int,
            holdMs: Int,
        ) {
            val isStop = leftMagnitude == TRIGGERS_OFF && rightMagnitude == TRIGGERS_OFF
            if (!isStop) findOrClaimSlot(directUsbDeviceIds, deviceId)
            val safeDuration = if (isStop) 0 else rumbleSafeDurationMs(holdMs)
            usbSink.sendUsbTriggerRumble(deviceId, leftMagnitude, rightMagnitude, safeDuration)
        }

        /** Stops all motors (main and triggers) on [slotId] without allocating. */
        fun cancelSlot(slotId: String) {
            if (slotId == VIRTUAL_SLOT_ID) {
                enqueueHaptic(isPhone = true, deviceId = 0, cancel = true, strong = 0, weak = 0, durationMs = 0L)
                return
            }
            val deviceId = parseSlotDeviceId(slotId)
            if (deviceId == UNASSIGNED_DEVICE_ID) return
            if (deviceId < 0) {
                usbSink.sendUsbRumble(deviceId, 0, 0, 0)
                usbSink.sendUsbTriggerRumble(deviceId, 0, 0, 0)
            } else {
                enqueueHaptic(isPhone = false, deviceId = deviceId, cancel = true, strong = 0, weak = 0, durationMs = 0L)
            }
        }

        /** Stops the phone vibrator and every tracked framework and Direct USB pad motor without allocating. */
        fun cancelAll() {
            enqueueHaptic(isPhone = true, deviceId = 0, cancel = true, strong = 0, weak = 0, durationMs = 0L)
            for (i in 0 until MAX_FRAMEWORK_SLOTS) {
                val fwId = frameworkDeviceIds.get(i)
                if (fwId != UNASSIGNED_DEVICE_ID) {
                    enqueueHaptic(isPhone = false, deviceId = fwId, cancel = true, strong = 0, weak = 0, durationMs = 0L)
                }
                val usbId = directUsbDeviceIds.get(i)
                if (usbId != UNASSIGNED_DEVICE_ID) {
                    usbSink.sendUsbRumble(usbId, 0, 0, 0)
                    usbSink.sendUsbTriggerRumble(usbId, 0, 0, 0)
                }
            }
        }

        /** Releases a detached Direct USB synthetic id so repeated replugs never exhaust tracked slots. */
        fun forgetDirectUsb(deviceId: Int) {
            if (deviceId >= 0 || deviceId == UNASSIGNED_DEVICE_ID) return
            for (i in 0 until MAX_FRAMEWORK_SLOTS) {
                if (directUsbDeviceIds.get(i) == deviceId) {
                    directUsbDeviceIds.compareAndSet(i, deviceId, UNASSIGNED_DEVICE_ID)
                    return
                }
            }
        }

        fun dispatch(
            sessionHandle: Int,
            controllerIndex: Int,
            strongMagnitude: Int,
            weakMagnitude: Int,
            durationMs: Int,
        ) {
            val route = routes.current().routeFor(sessionHandle, controllerIndex) ?: return
            deliver(route.target, route.slotId, strongMagnitude, weakMagnitude, durationMs)
        }

        /**
         * The same delivery for a path that already knows the slot. A Moonlight
         * session names its pads by controller number and the connection resolves
         * that to the slot bound to it, so there is no satellite handle to look up.
         */
        fun dispatchToSlot(
            slotId: String,
            strongMagnitude: Int,
            weakMagnitude: Int,
            durationMs: Int,
        ) {
            deliver(classifyTarget(slotId), slotId, strongMagnitude, weakMagnitude, durationMs)
        }

        /** Allocation-free delivery for callers that cache a pre-classified [FeedbackRoute]. */
        fun dispatchToRoute(
            route: FeedbackRoute,
            strongMagnitude: Int,
            weakMagnitude: Int,
            durationMs: Int,
        ) {
            deliver(route.target, route.slotId, strongMagnitude, weakMagnitude, durationMs)
        }

        private fun deliver(
            target: RumbleTarget,
            slotId: String,
            strongMagnitude: Int,
            weakMagnitude: Int,
            durationMs: Int,
        ) {
            if (target is RumbleTarget.None) return
            feedbackActivity.note(slotId, FeedbackKind.RUMBLE, feedbackPair(strongMagnitude, weakMagnitude))
            if (globalFeatures?.rumbleAllowed == false || !rumbleEnabled.isEnabled(slotId)) return
            if (isRumbleStop(strongMagnitude, weakMagnitude, durationMs)) {
                cancel(target)
                return
            }
            actuate(target, strongMagnitude, weakMagnitude, rumbleSafeDurationMs(durationMs))
        }

        private fun actuate(
            target: RumbleTarget,
            strongMagnitude: Int,
            weakMagnitude: Int,
            durationMs: Int,
        ) {
            when (target) {
                is RumbleTarget.Phone ->
                    enqueueHaptic(
                        isPhone = true,
                        deviceId = 0,
                        cancel = false,
                        strong = strongMagnitude,
                        weak = weakMagnitude,
                        durationMs = durationMs.toLong(),
                    )
                is RumbleTarget.Framework ->
                    enqueueHaptic(
                        isPhone = false,
                        deviceId = target.deviceId,
                        cancel = false,
                        strong = strongMagnitude,
                        weak = weakMagnitude,
                        durationMs = durationMs.toLong(),
                    )
                is RumbleTarget.DirectUsb -> {
                    findOrClaimSlot(directUsbDeviceIds, target.deviceId)
                    usbSink.sendUsbRumble(target.deviceId, strongMagnitude, weakMagnitude, durationMs)
                }
                is RumbleTarget.None -> Unit
            }
        }

        private fun cancel(target: RumbleTarget) {
            when (target) {
                is RumbleTarget.Phone ->
                    enqueueHaptic(isPhone = true, deviceId = 0, cancel = true, strong = 0, weak = 0, durationMs = 0L)
                is RumbleTarget.Framework ->
                    enqueueHaptic(
                        isPhone = false,
                        deviceId = target.deviceId,
                        cancel = true,
                        strong = 0,
                        weak = 0,
                        durationMs = 0L,
                    )
                is RumbleTarget.DirectUsb -> usbSink.sendUsbRumble(target.deviceId, 0, 0, 0)
                is RumbleTarget.None -> Unit
            }
        }

        private fun enqueueHaptic(
            isPhone: Boolean,
            deviceId: Int,
            cancel: Boolean,
            strong: Int,
            weak: Int,
            durationMs: Long,
        ) {
            val packed = packHapticCommand(cancel, strong, weak, durationMs)
            if (isPhone) {
                phonePending.set(packed)
            } else {
                val slot = findOrClaimSlot(frameworkDeviceIds, deviceId)
                if (slot < 0) return
                frameworkPending.set(slot, packed)
            }
            if (drainScheduled.compareAndSet(false, true)) {
                hapticExecutor.execute(drainHapticsRunnable)
            }
        }

        private fun findOrClaimSlot(
            slots: AtomicIntegerArray,
            deviceId: Int,
        ): Int {
            for (i in 0 until MAX_FRAMEWORK_SLOTS) {
                val current = slots.get(i)
                if (current == deviceId) return i
                if (current == UNASSIGNED_DEVICE_ID &&
                    slots.compareAndSet(i, UNASSIGNED_DEVICE_ID, deviceId)
                ) {
                    return i
                }
                if (slots.get(i) == deviceId) return i
            }
            return -1
        }

        // Runs on hapticExecutor: atomically exchanges packed haptic commands without locking and
        // performs the Android Vibrator/VibratorManager Binder IPC directly.
        private fun drainHaptics() {
            while (true) {
                var didWork = false
                val phoneCmd = phonePending.getAndSet(0L)
                if (phoneCmd != 0L) {
                    didWork = true
                    applyPhoneHaptic(phoneCmd)
                }
                for (i in 0 until MAX_FRAMEWORK_SLOTS) {
                    val devId = frameworkDeviceIds.get(i)
                    if (devId == UNASSIGNED_DEVICE_ID) continue
                    val cmd = frameworkPending.getAndSet(i, 0L)
                    if (cmd != 0L) {
                        didWork = true
                        applyFrameworkHaptic(devId, cmd)
                    }
                }
                if (!didWork) {
                    drainScheduled.set(false)
                    if (!hasPendingHaptics() || !drainScheduled.compareAndSet(false, true)) return
                }
            }
        }

        private fun hasPendingHaptics(): Boolean {
            if (phonePending.get() != 0L) return true
            for (i in 0 until MAX_FRAMEWORK_SLOTS) {
                if (frameworkPending.get(i) != 0L) return true
            }
            return false
        }

        private fun applyPhoneHaptic(cmd: Long) {
            if ((cmd and HAPTIC_FLAG_CANCEL) != 0L) {
                actuator.cancelPhone()
            } else {
                val strong = ((cmd ushr HAPTIC_STRONG_SHIFT) and HAPTIC_U16_MASK).toInt()
                val weak = (cmd and HAPTIC_U16_MASK).toInt()
                val durationMs = (cmd ushr HAPTIC_DURATION_SHIFT) and HAPTIC_U16_MASK
                actuator.actuatePhone(strong, weak, durationMs)
            }
        }

        private fun applyFrameworkHaptic(
            deviceId: Int,
            cmd: Long,
        ) {
            if ((cmd and HAPTIC_FLAG_CANCEL) != 0L) {
                actuator.cancelFramework(deviceId)
            } else {
                val strong = ((cmd ushr HAPTIC_STRONG_SHIFT) and HAPTIC_U16_MASK).toInt()
                val weak = (cmd and HAPTIC_U16_MASK).toInt()
                val durationMs = (cmd ushr HAPTIC_DURATION_SHIFT) and HAPTIC_U16_MASK
                actuator.actuateFramework(deviceId, strong, weak, durationMs)
            }
        }
    }

private class HapticActuator(
    context: Context,
    private val sdkInt: Int,
) {
    private val phoneVibratorManager: VibratorManager? =
        if (atLeast(Build.VERSION_CODES.S)) {
            context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager?
        } else {
            null
        }

    private val phoneVibrator: Vibrator? =
        if (atLeast(Build.VERSION_CODES.S)) {
            null
        } else {
            context.getSystemService(Vibrator::class.java)
        }

    fun actuatePhone(
        strongMagnitude: Int,
        weakMagnitude: Int,
        durationMs: Long,
    ) {
        if (atLeast(Build.VERSION_CODES.S)) {
            phoneVibratorManager?.let { vibrateManager(it, strongMagnitude, weakMagnitude, durationMs) }
        } else {
            phoneVibrator?.let { vibrateSingle(it, strongMagnitude, weakMagnitude, durationMs) }
        }
    }

    fun actuateFramework(
        deviceId: Int,
        strongMagnitude: Int,
        weakMagnitude: Int,
        durationMs: Long,
    ) {
        val dev = InputDevice.getDevice(deviceId) ?: return
        if (atLeast(Build.VERSION_CODES.S)) {
            vibrateManager(dev.vibratorManager, strongMagnitude, weakMagnitude, durationMs)
        } else {
            dev.legacyVibrator()?.let { vibrateSingle(it, strongMagnitude, weakMagnitude, durationMs) }
        }
    }

    fun cancelPhone() {
        if (atLeast(Build.VERSION_CODES.S)) {
            phoneVibratorManager?.cancel()
        } else {
            phoneVibrator?.cancel()
        }
    }

    fun cancelFramework(deviceId: Int) {
        val dev = InputDevice.getDevice(deviceId) ?: return
        if (atLeast(Build.VERSION_CODES.S)) {
            dev.vibratorManager.cancel()
        } else {
            dev.legacyVibrator()?.cancel()
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun vibrateManager(
        mgr: VibratorManager,
        strongMagnitude: Int,
        weakMagnitude: Int,
        durationMs: Long,
    ) {
        val ids = mgr.vibratorIds
        if (ids.isEmpty()) return
        val strongAmp = rumbleMagnitudeTo255(strongMagnitude)
        val weakAmp = rumbleMagnitudeTo255(weakMagnitude)
        val combinedBuilder = CombinedVibration.startParallel()
        var added = false
        if (ids.size >= 2) {
            if (strongAmp > 0) {
                combinedBuilder.addVibrator(ids[0], VibrationEffect.createOneShot(durationMs, strongAmp))
                added = true
            }
            if (weakAmp > 0) {
                combinedBuilder.addVibrator(ids[1], VibrationEffect.createOneShot(durationMs, weakAmp))
                added = true
            }
        } else {
            val amp = maxOf(strongAmp, weakAmp)
            if (amp > 0) {
                combinedBuilder.addVibrator(ids[0], VibrationEffect.createOneShot(durationMs, amp))
                added = true
            }
        }
        if (!added) return
        try {
            mgr.vibrate(combinedBuilder.combine())
        } catch (_: IllegalStateException) {
        }
    }

    private fun vibrateSingle(
        vibrator: Vibrator,
        strongMagnitude: Int,
        weakMagnitude: Int,
        durationMs: Long,
    ) {
        if (!vibrator.hasVibrator()) return
        val amp = rumbleMagnitudeTo255(maxOf(strongMagnitude, weakMagnitude))
        if (amp == 0) return
        if (atLeast(Build.VERSION_CODES.O)) {
            vibrator.vibrate(VibrationEffect.createOneShot(durationMs, amp))
        } else {
            vibrateLegacy(vibrator, durationMs)
        }
    }

    // Marker: Vibrator.vibrate(long) is deprecated from 26, where VibrationEffect (the branch
    // above) replaces it. On 24 and 25 every vibrate overload is this deprecated family and
    // no AndroidX compat wraps it. The right fix is a minSdk of 26, which would drop the
    // Android 7 devices; until then the deprecated call lives here and nowhere else.
    @Suppress("DEPRECATION")
    private fun vibrateLegacy(
        vibrator: Vibrator,
        durationMs: Long,
    ) {
        vibrator.vibrate(durationMs)
    }

    // Every vibrator API branch reads the release through here: lint takes it as the gate,
    // and a test can build the router for any release.
    @ChecksSdkIntAtLeast(parameter = 0)
    private fun atLeast(api: Int): Boolean = sdkInt >= api
}

// Flat, immutable view of one connection, captured once per change of the sessions (FeedbackRoutes)
// so resolveRumble stays pure.
data class RumbleConnectionSnapshot(
    val connectionId: String,
    val handle: Int,
    val connected: Boolean,
    val slots: Map<String, SatelliteConnection.SlotBinding>,
)

// The connection a session handle names. Collision rule: a connected match wins over a
// non-connected one with the same handle so a stale session can't steal a live controller's
// feedback; among equally-connected matches the first wins (deterministic over the snapshot order).
fun connectionForHandle(
    connections: List<RumbleConnectionSnapshot>,
    sessionHandle: Int,
): RumbleConnectionSnapshot? {
    if (sessionHandle < 0) return null
    val matches = connections.filter { it.handle == sessionHandle }
    return matches.firstOrNull { it.connected } ?: matches.firstOrNull()
}

// Zero duration or zero strong+weak means stop/cancel, never a positive vibration.
internal fun isRumbleStop(
    strongMagnitude: Int,
    weakMagnitude: Int,
    durationMs: Int,
): Boolean = durationMs == 0 || (strongMagnitude == 0 && weakMagnitude == 0)

internal fun resolveSlotId(
    slots: Map<String, SatelliteConnection.SlotBinding>,
    controllerIndex: Int,
): String? = slots.entries.firstOrNull { it.value.controllerIndex == controllerIndex }?.key

internal fun classifyTarget(slotId: String): RumbleTarget {
    if (slotId == VIRTUAL_SLOT_ID) return RumbleTarget.Phone
    val id = slotId.toIntOrNull() ?: return RumbleTarget.None
    return if (id < 0) RumbleTarget.DirectUsb(id) else RumbleTarget.Framework(id)
}

// Returns 0 only for exact zero; tiny magnitudes clamp to 1 so on/off response matches a physical pad.
internal fun rumbleMagnitudeTo255(magnitude: Int): Int {
    val clamped = magnitude.coerceIn(0, WIRE_MAGNITUDE_MAX)
    if (clamped == 0) return 0
    val scaled = (clamped * MOTOR_MAX + ROUND_HALF) / WIRE_MAGNITUDE_MAX
    return scaled.coerceIn(1, MOTOR_MAX)
}

// Capped so a buggy/malicious satellite can't strand a multi-second buzz on the device.
internal fun rumbleSafeDurationMs(durationMs: Int): Int {
    if (durationMs == 0) return 0
    return durationMs.coerceIn(1, RUMBLE_MAX_MS)
}

private fun parseSlotDeviceId(slotId: String): Int {
    val len = slotId.length
    if (len == 0) return UNASSIGNED_DEVICE_ID
    val negative = slotId[0] == '-'
    val start = if (negative) 1 else 0
    if (start >= len || len - start > MAX_INT_DIGITS) return UNASSIGNED_DEVICE_ID
    var acc = 0L
    for (i in start until len) {
        val digit = slotId[i] - '0'
        if (digit !in 0..9) return UNASSIGNED_DEVICE_ID
        acc = acc * 10L + digit
    }
    val signed = if (negative) -acc else acc
    return if (signed in (Int.MIN_VALUE + 1L)..Int.MAX_VALUE.toLong()) signed.toInt() else UNASSIGNED_DEVICE_ID
}

private const val MAX_INT_DIGITS = 10

// The wire carries a 16-bit magnitude; a vibrator takes an 8-bit amplitude, rounded half up.
private const val WIRE_MAGNITUDE_MAX = 65535
private const val MOTOR_MAX = 255
private const val ROUND_HALF = WIRE_MAGNITUDE_MAX / 2

internal const val RUMBLE_MAX_MS = 1500

private const val TRIGGERS_OFF = 0
