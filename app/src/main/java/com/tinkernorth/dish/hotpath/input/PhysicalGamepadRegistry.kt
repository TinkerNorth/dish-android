// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.hotpath.input

import android.content.Context
import android.hardware.input.InputManager
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.annotation.ChecksSdkIntAtLeast
import com.tinkernorth.dish.core.input.ReportedAxes
import com.tinkernorth.dish.core.input.resolveGamepadQuirk
import com.tinkernorth.dish.core.input.vidPidKey
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.source.bluetooth.BluetoothConnections
import com.tinkernorth.dish.source.lights.hasLightbar
import com.tinkernorth.dish.source.sensor.hasGyro
import com.tinkernorth.dish.source.usb.DirectClaimFailure
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import javax.inject.Inject
import javax.inject.Singleton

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

@Singleton
class PhysicalGamepadRegistry
    internal constructor(
        context: Context,
        private val scope: CoroutineScope,
        private val native: PhysicalInputNative,
        private val btConnections: BluetoothConnections,
        private val sdkInt: Int,
        listenerHandler: () -> Handler?,
    ) : InputManager.InputDeviceListener {
        @Inject
        constructor(
            @ApplicationContext context: Context,
            scope: CoroutineScope,
            native: PhysicalInputNative,
            btConnections: BluetoothConnections,
        ) : this(context, scope, native, btConnections, Build.VERSION.SDK_INT, { listenerThreadHandler() })

        data class Device(
            val id: Int,
            val name: String,
            // InputDevice.descriptor: the pad's identity across reconnects and restarts, which the id is not.
            val descriptor: String = "",
            val disconnectingTimeLeftSec: Int? = null,
            val hasGyro: Boolean = false,
            val hasRumble: Boolean = false,
            // Presence only. The lights API can write a uhid pad's LEDs and not a USB one's, so
            // the capability layer is what gates this on transport.
            val hasLightbar: Boolean = false,
            // The pad's own touch surface on the framework path: its merged device where the
            // kernel driver folded the touchpad node in (hid-playstation, hid-sony share phys and
            // uniq, so Android merges them), a sibling of the same identity otherwise. Android
            // reads such a surface as a system mouse until a view captures the pointer, which is
            // how the app reads it as fingers (hotpath/overlay/PadTouchpadCapture).
            val touchpadDeviceId: Int? = null,
            val isUsbSynthetic: Boolean = false,
            val transitioning: Boolean = false,
            val needsReplug: Boolean = false,
            // The toggle stays live here so the user picks Direct / retry / replug rather than the
            // app silently reverting.
            val restoreStuck: Boolean = false,
            val directFailure: DirectClaimFailure? = null,
            val pollRateHz: Int = 0,
            val vendorId: Int = 0,
            val productId: Int = 0,
            val quirk: Int = 0,
            val transport: Transport = Transport.Usb,
        ) {
            val isDisconnecting: Boolean get() = disconnectingTimeLeftSec != null
        }

        // Last-seen Standard-mode capabilities for a model, kept so the path UI can still show what
        // Standard offers after the framework InputDevice has gone (claimed into Direct).
        data class FrameworkCaps(
            val hasGyro: Boolean,
            val hasRumble: Boolean,
            val hasLightbar: Boolean = false,
            // The framework exposed the pad's touch surface (see Device.touchpadDeviceId).
            val hasTouchpad: Boolean = false,
        )

        data class IgnoredInputDevice(
            val id: Int,
            val name: String,
            val vendorId: Int,
            val productId: Int,
            val sources: Int,
            val keyboardType: Int,
        )

        private fun Device.placeholderState(): PlaceholderState =
            PlaceholderState(
                transitioning = transitioning,
                needsReplug = needsReplug,
                restoreStuck = restoreStuck,
                disconnectingTimeLeftSec = disconnectingTimeLeftSec,
                isUsbSynthetic = isUsbSynthetic,
            )

        private fun Device.withPlaceholder(state: PlaceholderState): Device =
            copy(
                transitioning = state.transitioning,
                needsReplug = state.needsReplug,
                restoreStuck = state.restoreStuck,
                disconnectingTimeLeftSec = state.disconnectingTimeLeftSec,
            )

        private val inputManager =
            context.getSystemService(Context.INPUT_SERVICE) as InputManager

        private val usbManager =
            context.getSystemService(Context.USB_SERVICE) as? UsbManager

        private val listenerHandler: Handler? by lazy(listenerHandler)

        private val _devices = MutableStateFlow<Map<Int, Device>>(emptyMap())
        val devices: StateFlow<Map<Int, Device>> = _devices.asStateFlow()

        @Volatile private var knownIds = knownPadIdsOf(emptyMap<Int, Device>())

        /** [devices]' ids for the UI thread's per-event check, taken again on the first call after the map changes. */
        fun knownPadIds(): KnownPadIds {
            val current = _devices.value
            val cached = knownIds
            if (cached.isTakenFrom(current)) return cached
            return knownPadIdsOf(current).also { knownIds = it }
        }

        private val _ignoredInputDevices = MutableStateFlow<Map<Int, IgnoredInputDevice>>(emptyMap())
        val ignoredInputDevices: StateFlow<Map<Int, IgnoredInputDevice>> = _ignoredInputDevices.asStateFlow()

        @Volatile private var installed = false

        private val disconnectJobs = ConcurrentHashMap<Int, Job>()

        fun install() {
            if (installed) return
            installed = true
            inputManager.registerInputDeviceListener(this, listenerHandler)
            onListenerThread(::syncAll)
            btConnections.start(::refreshTransports)
        }

        private fun onListenerThread(block: () -> Unit) {
            val handler = listenerHandler ?: return block()
            val done = CountDownLatch(1)
            handler.post(LatchedWork(block, done))
            done.await()
        }

        private class LatchedWork(
            private val block: () -> Unit,
            private val done: CountDownLatch,
        ) : Runnable {
            override fun run() {
                block()
                done.countDown()
            }
        }

        private fun syncAll() {
            val enumerated = InputDevice.getDeviceIds().asList().mapNotNull { id -> InputDevice.getDevice(id)?.let { id to it } }
            val (pads, others) = enumerated.partition { (_, dev) -> isGamepad(dev) }
            pads.forEach { (_, dev) -> pushDeadzones(dev) }
            _devices.value = pads.associate { (id, dev) -> id to makeRoutedDevice(id, dev) }
            _ignoredInputDevices.value = others.mapNotNull { (id, dev) -> ignoredOf(id, dev) }.associateBy { it.id }
        }

        override fun onInputDeviceAdded(deviceId: Int) {
            val dev = InputDevice.getDevice(deviceId) ?: return
            if (!isGamepad(dev)) {
                noteIgnored(deviceId, dev)
                // A pad's touch surface can enumerate as a device of its own, a beat after the
                // pad: re-resolve the surfaces so the pad it belongs to picks it up.
                if (hasPointerSource(dev.sources)) refreshTouchpadSurfaces()
                return
            }
            forgetIgnored(deviceId)
            pushDeadzones(dev)
            cancelDisconnect(deviceId)
            adopt(deviceId, makeRoutedDevice(deviceId, dev))
        }

        // A pad that comes back under a new id takes over the placeholder its old id left behind,
        // so a model swap or a replug shows one pad rather than two.
        private fun adopt(
            deviceId: Int,
            device: Device,
        ) {
            _devices.update { map ->
                map.filterNot { (id, held) -> isStalePlaceholderFor(id, held, deviceId, device) } +
                    (deviceId to device)
            }
        }

        private fun isStalePlaceholderFor(
            id: Int,
            held: Device,
            deviceId: Int,
            device: Device,
        ): Boolean {
            val isAnotherSlot = id != deviceId
            val isAPlaceholder = held.transitioning || held.needsReplug
            val isTheSameModel =
                held.vendorId == device.vendorId && held.productId == device.productId
            return isAnotherSlot && isAPlaceholder && !held.isUsbSynthetic && isTheSameModel
        }

        private fun InputDevice.vendorIdOrZero(): Int = runCatching { vendorId }.getOrDefault(0)

        private fun InputDevice.productIdOrZero(): Int = runCatching { productId }.getOrDefault(0)

        private fun noteIgnored(
            deviceId: Int,
            dev: InputDevice,
        ) {
            val entry = ignoredOf(deviceId, dev)
            _ignoredInputDevices.update { if (entry == null) it - deviceId else it + (deviceId to entry) }
        }

        private fun forgetIgnored(deviceId: Int) {
            _ignoredInputDevices.update { it - deviceId }
        }

        private fun ignoredOf(
            deviceId: Int,
            dev: InputDevice,
        ): IgnoredInputDevice? {
            val vid = dev.vendorIdOrZero()
            val pid = dev.productIdOrZero()
            val listed = isListableIgnoredDevice(dev.isVirtual, externalOrUnknown(dev), vid, pid)
            return if (listed) IgnoredInputDevice(deviceId, dev.name, vid, pid, dev.sources, dev.keyboardType) else null
        }

        // InputDevice.isExternal arrived with API 29; older releases cannot say.
        private fun externalOrUnknown(dev: InputDevice): Boolean? = if (atLeast(Build.VERSION_CODES.Q)) dev.isExternal else null

        private fun isFrameworkCardOfModel(
            d: Device,
            vendorId: Int,
            productId: Int,
        ): Boolean {
            val isAFrameworkCard = !d.isUsbSynthetic
            val isTheModel = d.vendorId == vendorId && d.productId == productId
            return isAFrameworkCard && isTheModel
        }

        private fun isSyntheticOfModel(
            d: Device,
            vendorId: Int,
            productId: Int,
        ): Boolean {
            val isTheModel = d.vendorId == vendorId && d.productId == productId
            return d.isUsbSynthetic && isTheModel
        }

        // A framework card standing in for a device the OS took away: the loader or the replug ask.
        private fun isFrameworkPlaceholderOfModel(
            d: Device,
            vendorId: Int,
            productId: Int,
        ): Boolean {
            val isAPlaceholder = d.transitioning || d.needsReplug
            return isAPlaceholder && isFrameworkCardOfModel(d, vendorId, productId)
        }

        private fun makeRoutedDevice(
            deviceId: Int,
            dev: InputDevice,
        ): Device {
            val vid = dev.vendorIdOrZero()
            val pid = dev.productIdOrZero()
            val hasGyro = hasGyro(deviceId, sdkInt)
            val hasRumble = probeRumble(dev)
            val hasLightbar = hasLightbar(dev, sdkInt)
            val touchpadDeviceId = touchpadSurfaceFor(deviceId, dev, vid, pid)
            if (vid != 0 && pid != 0) {
                lastFrameworkCaps[vidPidKey(vid, pid)] =
                    FrameworkCaps(hasGyro, hasRumble, hasLightbar, hasTouchpad = touchpadDeviceId != null)
            }
            return Device(
                id = deviceId,
                name = dev.name,
                descriptor = dev.descriptor.orEmpty(),
                hasGyro = hasGyro,
                hasRumble = hasRumble,
                hasLightbar = hasLightbar,
                touchpadDeviceId = touchpadDeviceId,
                directFailure = directFailed[vidPidKey(vid, pid)],
                vendorId = vid,
                productId = pid,
                quirk = quirkFor(dev),
                transport = resolveTransport(dev.name, vid, pid),
            )
        }

        private fun quirkFor(dev: InputDevice): Int = resolveGamepadQuirk(dev.vendorIdOrZero(), dev.productIdOrZero(), reportedAxesOf(dev))

        private fun reportedAxesOf(dev: InputDevice): ReportedAxes {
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

        private fun touchpadSurfaceFor(
            deviceId: Int,
            dev: InputDevice,
            vid: Int,
            pid: Int,
        ): Int? = resolveTouchpadSurface(sdkInt, deviceId, dev.sources, vid, pid, ::siblingDevices)

        // Every InputDevice Android lists, flattened to the facts the surface resolution reads.
        private fun siblingDevices(): List<SiblingDevice> =
            buildList {
                for (id in InputDevice.getDeviceIds()) {
                    val dev = InputDevice.getDevice(id) ?: continue
                    add(siblingFacts(dev))
                }
            }

        private fun siblingFacts(dev: InputDevice): SiblingDevice =
            SiblingDevice(
                id = dev.id,
                sources = dev.sources,
                isGamepad = isGamepad(dev),
                vendorId = dev.vendorIdOrZero(),
                productId = dev.productIdOrZero(),
            )

        // Re-resolve every framework pad's surface; cheap (a few devices) and only on a
        // pointer-bearing device's arrival or departure.
        private fun refreshTouchpadSurfaces() {
            _devices.update { map ->
                map.mapValues { (id, d) ->
                    if (d.isUsbSynthetic || d.transitioning || d.needsReplug) return@mapValues d
                    val dev = InputDevice.getDevice(id) ?: return@mapValues d
                    val next = touchpadSurfaceFor(id, dev, d.vendorId, d.productId)
                    if (next == d.touchpadDeviceId) d else d.copy(touchpadDeviceId = next)
                }
            }
        }

        private fun probeRumble(dev: InputDevice): Boolean {
            val vid = dev.vendorIdOrZero()
            val pid = dev.productIdOrZero()
            // The Switch Pro protocol exposes a framework vibrator Android can't drive; only Direct can.
            if (native.modelFrameworkRumbleUnreliable(vid, pid)) return false
            return if (atLeast(Build.VERSION_CODES.S)) {
                dev.vibratorManager.vibratorIds.isNotEmpty()
            } else {
                dev.legacyVibrator()?.hasVibrator() == true
            }
        }

        // The release the probes branch on, through the one gate lint reads as an API check.
        @ChecksSdkIntAtLeast(parameter = 0)
        private fun atLeast(api: Int): Boolean = sdkInt >= api

        private fun resolveTransport(
            name: String,
            vendorId: Int,
            productId: Int,
        ): Transport =
            when {
                btConnections.isConnected(name) -> Transport.Bluetooth
                usbManager?.deviceList?.values?.any { it.vendorId == vendorId && it.productId == productId } == true ->
                    Transport.Usb
                else -> Transport.Bluetooth
            }

        private fun refreshTransports() {
            _devices.update { map ->
                map.mapValues { (_, d) ->
                    if (d.isUsbSynthetic) d else d.copy(transport = resolveTransport(d.name, d.vendorId, d.productId))
                }
            }
        }

        private val directFailed = ConcurrentHashMap<Int, DirectClaimFailure>()

        private val lastFrameworkCaps = ConcurrentHashMap<Int, FrameworkCaps>()

        fun frameworkCapsFor(
            vendorId: Int,
            productId: Int,
        ): FrameworkCaps? = lastFrameworkCaps[vidPidKey(vendorId, productId)]

        // Record why a Direct claim failed: shown on the model's card and consulted so the model is not
        // auto-retried into Direct on the next plug-in (an explicit user pick still claims).
        fun markDirectFailed(
            vendorId: Int,
            productId: Int,
            reason: DirectClaimFailure,
        ) {
            directFailed[vidPidKey(vendorId, productId)] = reason
            _devices.update { map ->
                map.mapValues { (_, d) ->
                    if (isFrameworkCardOfModel(d, vendorId, productId)) {
                        d.copy(directFailure = reason)
                    } else {
                        d
                    }
                }
            }
        }

        fun clearDirectFailed(
            vendorId: Int,
            productId: Int,
        ) {
            directFailed.remove(vidPidKey(vendorId, productId))
            _devices.update { map ->
                map.mapValues { (_, d) ->
                    if (d.directFailure != null && d.vendorId == vendorId && d.productId == productId) {
                        d.copy(directFailure = null)
                    } else {
                        d
                    }
                }
            }
        }

        fun directFailureFor(
            vendorId: Int,
            productId: Int,
        ): DirectClaimFailure? = directFailed[vidPidKey(vendorId, productId)]

        // The manager marks a model "transitioning" around a path switch so the disconnect reaper does
        // not silently remove the framework device when claiming force-detaches the kernel HID driver.
        // Instead the slot is held as a loader placeholder until the manager ends the transition.
        private val transitioningModels = ConcurrentHashMap.newKeySet<Int>()

        fun beginModelTransition(
            vendorId: Int,
            productId: Int,
        ) {
            transitioningModels.add(vidPidKey(vendorId, productId))
        }

        fun endModelTransition(
            vendorId: Int,
            productId: Int,
        ) {
            transitioningModels.remove(vidPidKey(vendorId, productId))
            _devices.update { map -> map.filterNot { (_, d) -> isFrameworkPlaceholderOfModel(d, vendorId, productId) } }
        }

        // Settle a held loader placeholder into a visible "needs replug" card (the OS never returned
        // the device). Kept until the device re-enumerates (onInputDeviceAdded) or is unplugged.
        fun markNeedsReplug(
            vendorId: Int,
            productId: Int,
        ) {
            transitioningModels.remove(vidPidKey(vendorId, productId))
            _devices.update { map ->
                map.mapValues { (_, d) ->
                    if (d.transitioning && isFrameworkCardOfModel(d, vendorId, productId)) {
                        d.withPlaceholder(placeholderTransition(d.placeholderState(), PlaceholderEvent.MarkNeedsReplug))
                    } else {
                        d
                    }
                }
            }
        }

        // A held synthetic whose return-to-Standard never came back: keep it visible as an actionable
        // "Standard isn't responding" card (toggle stays live) instead of silently re-claiming Direct.
        fun markRestoreStuck(
            vendorId: Int,
            productId: Int,
        ) {
            _devices.update { map ->
                map.mapValues { (_, d) ->
                    if (isSyntheticOfModel(d, vendorId, productId)) {
                        d.withPlaceholder(placeholderTransition(d.placeholderState(), PlaceholderEvent.MarkRestoreStuck))
                    } else {
                        d
                    }
                }
            }
        }

        // Back to the held-loader look while a retry waits for the framework device to re-enumerate.
        fun clearRestoreStuck(
            vendorId: Int,
            productId: Int,
        ) {
            _devices.update { map ->
                map.mapValues { (_, d) ->
                    if (isSyntheticOfModel(d, vendorId, productId)) {
                        d.withPlaceholder(placeholderTransition(d.placeholderState(), PlaceholderEvent.ClearRestoreStuck))
                    } else {
                        d
                    }
                }
            }
        }

        fun setUsbSyntheticTransitioning(
            deviceId: Int,
            value: Boolean,
        ) {
            _devices.update { map ->
                val cur = map[deviceId] ?: return@update map
                // Same idempotent short-circuit as before: if the flag is unchanged, do not re-emit.
                if (cur.transitioning == value) {
                    map
                } else {
                    val next =
                        cur.withPlaceholder(
                            placeholderTransition(cur.placeholderState(), PlaceholderEvent.SetSyntheticTransitioning(value)),
                        )
                    map + (deviceId to next)
                }
            }
        }

        private fun isModelTransitioning(d: Device): Boolean =
            d.vendorId != 0 && d.productId != 0 && vidPidKey(d.vendorId, d.productId) in transitioningModels

        // Hold a removed framework device as a visible loader placeholder instead of reaping it.
        private fun holdAsTransitioning(deviceId: Int) {
            disconnectJobs.remove(deviceId)?.cancel()
            _devices.update { map ->
                val cur = map[deviceId] ?: return@update map
                val next = cur.withPlaceholder(placeholderTransition(cur.placeholderState(), PlaceholderEvent.HoldAsTransitioning))
                map + (deviceId to next)
            }
        }

        override fun onInputDeviceRemoved(deviceId: Int) {
            forgetIgnored(deviceId)
            val current = _devices.value[deviceId]
            if (current == null) {
                // Not a pad: perhaps a pad's separately enumerated surface going away.
                if (_devices.value.values.any { it.touchpadDeviceId == deviceId }) refreshTouchpadSurfaces()
                return
            }
            if (isModelTransitioning(current)) holdAsTransitioning(deviceId) else scheduleDisconnect(current)
        }

        override fun onInputDeviceChanged(deviceId: Int) {
            val dev = InputDevice.getDevice(deviceId)
            if (dev == null || !isGamepad(dev)) {
                if (dev == null) forgetIgnored(deviceId) else noteIgnored(deviceId, dev)
                _devices.value[deviceId]?.let { cur ->
                    if (isModelTransitioning(cur)) holdAsTransitioning(deviceId) else scheduleDisconnect(cur)
                }
                return
            }
            forgetIgnored(deviceId)
            cancelDisconnect(deviceId)
            // Sensors and lights can enumerate after onInputDeviceAdded (a Bluetooth Switch Pro's
            // gyro; a pad's light bar as its merged device gains a sub-device), so re-probe.
            val current = _devices.value[deviceId]
            val probed = probeCapabilities(deviceId, dev, current)
            if (!frameworkPadChanged(current, dev.name, probed)) return

            logReprobe(deviceId, dev, "hasGyro", current?.hasGyro, probed.hasGyro)
            logReprobe(deviceId, dev, "hasRumble", current?.hasRumble, probed.hasRumble)
            _devices.update { it + (deviceId to makeRoutedDevice(deviceId, dev)) }
        }

        private fun probeCapabilities(
            deviceId: Int,
            dev: InputDevice,
            current: Device?,
        ) = ProbedCapabilities(
            hasGyro = hasGyro(deviceId, sdkInt),
            hasRumble = probeRumble(dev),
            hasLightbar = hasLightbar(dev, sdkInt),
            touchpadDeviceId =
                touchpadSurfaceFor(deviceId, dev, current?.vendorId ?: 0, current?.productId ?: 0),
        )

        private fun logReprobe(
            deviceId: Int,
            dev: InputDevice,
            capability: String,
            was: Boolean?,
            now: Boolean,
        ) {
            if (was == now) return
            Log.i(TAG, "pad $deviceId (${dev.name}) $capability re-probed: $was -> $now")
        }

        private fun scheduleDisconnect(device: Device) {
            disconnectJobs.remove(device.id)?.cancel()
            disconnectJobs[device.id] =
                scope.launch {
                    var remaining = DISCONNECT_GRACE_SEC
                    while (isActive && remaining > 0) {
                        val snapshot =
                            _devices.updateAndGet { map ->
                                val cur = map[device.id] ?: return@updateAndGet map
                                map + (device.id to cur.copy(disconnectingTimeLeftSec = remaining))
                            }
                        if (device.id !in snapshot) return@launch
                        delay(DISCONNECT_TICK_MS)
                        remaining -= 1
                    }
                    _devices.update { it - device.id }
                    disconnectJobs.remove(device.id)
                }
        }

        private fun cancelDisconnect(deviceId: Int) {
            disconnectJobs.remove(deviceId)?.cancel()
            _devices.update { map ->
                val cur = map[deviceId] ?: return@update map
                if (cur.isDisconnecting) map + (deviceId to cur.copy(disconnectingTimeLeftSec = null)) else map
            }
        }

        fun addUsbSynthetic(
            deviceId: Int,
            name: String,
            hasGyro: Boolean,
            pollRateHz: Int,
            vendorId: Int,
            productId: Int,
            descriptor: String = "",
            transport: Transport = Transport.Usb,
        ) {
            _devices.update { map ->
                map +
                    (
                        deviceId to
                            Device(
                                id = deviceId,
                                name = name,
                                descriptor = descriptor,
                                hasGyro = hasGyro,
                                isUsbSynthetic = true,
                                pollRateHz = pollRateHz,
                                vendorId = vendorId,
                                productId = productId,
                                transport = transport,
                            )
                    )
            }
        }

        fun removeUsbSynthetic(deviceId: Int) {
            _devices.update { it - deviceId }
        }

        fun forgetSupersededFramework(deviceId: Int) {
            disconnectJobs.remove(deviceId)?.cancel()
            _devices.update { it - deviceId }
        }

        fun updateMeasuredPollRate(
            deviceId: Int,
            rateHz: Int,
        ) {
            _devices.update { map ->
                val cur = map[deviceId] ?: return@update map
                if (cur.pollRateHz == rateHz) map else map + (deviceId to cur.copy(pollRateHz = rateHz))
            }
        }

        // Pushed at device-add time so the native input thread never crosses back into Java per event.
        private fun pushDeadzones(dev: InputDevice) {
            val src = InputDevice.SOURCE_JOYSTICK
            native.setDeviceDeadzones(
                dev.id,
                dev.getMotionRange(MotionEvent.AXIS_X, src)?.flat ?: 0f,
                dev.getMotionRange(MotionEvent.AXIS_Y, src)?.flat ?: 0f,
                dev.getMotionRange(MotionEvent.AXIS_Z, src)?.flat ?: 0f,
                dev.getMotionRange(MotionEvent.AXIS_RZ, src)?.flat ?: 0f,
            )
            native.setDeviceQuirk(dev.id, quirkFor(dev))
            logDeviceCapabilities(dev)
        }

        private fun logDeviceCapabilities(dev: InputDevice) {
            Log.i("SatelliteJNI", deviceCapabilitiesLine(dev))
        }

        private fun deviceCapabilitiesLine(dev: InputDevice): String =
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

        // Generic HID joysticks expose buttons as KEYCODE_BUTTON_1..16; gating on hasKeys would hide them.
        private fun isGamepad(d: InputDevice): Boolean = isGamepadDeviceFromCapabilities(d.sources)

        companion object {
            private const val TAG = "PhysicalGamepadRegistry"
            private const val LISTENER_THREAD = "dish-gamepad-registry"

            private fun listenerThreadHandler(): Handler = Handler(HandlerThread(LISTENER_THREAD).apply { start() }.looper)

            // Covers a USB cable jiggle / re-enumeration without holding state long enough that a real removal feels stuck.
            private const val DISCONNECT_GRACE_SEC = 5

            private const val DISCONNECT_TICK_MS = 1000L
        }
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

// Pure projection of a device's transient ("placeholder") fields plus the identity flag that gates
// them. Mutators compute the next value via placeholderTransition and copy it back onto the Device
// unchanged. Keeping the booleans (not a single enum) is deliberate: transitioning, needsReplug,
// restoreStuck and the disconnect countdown are independent fields on Device that consumers read
// directly, so collapsing them would be lossy.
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
        // Entering the loader look also clears any in-flight disconnect countdown, exactly as
        // holdAsTransitioning did inline.
        PlaceholderEvent.HoldAsTransitioning ->
            current.copy(transitioning = true, disconnectingTimeLeftSec = null)

        is PlaceholderEvent.SetSyntheticTransitioning ->
            current.copy(transitioning = event.value)

        // Contradictory-combo guard: a device cannot be both transitioning and needsReplug, so
        // settling to needsReplug clears the loader flag.
        PlaceholderEvent.MarkNeedsReplug ->
            current.copy(transitioning = false, needsReplug = true)

        // restoreStuck only applies to a synthetic; on anything else this is a no-op. Callers already
        // filter to synthetics, the guard makes the invariant explicit in the reducer.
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
