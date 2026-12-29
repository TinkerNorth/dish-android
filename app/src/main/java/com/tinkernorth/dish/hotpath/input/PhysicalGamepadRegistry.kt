// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.hotpath.input

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.annotation.ChecksSdkIntAtLeast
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
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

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
        ) : this(context, scope, native, btConnections, Build.VERSION.SDK_INT, ::listenerThreadHandler)

        data class Device(
            val id: Int,
            val name: String,
            // InputDevice.descriptor: the pad's identity across reconnects and restarts, which the id is not.
            val descriptor: String = "",
            // Compat-only presence marker for disconnecting grace window (set once, never ticked at 1 Hz);
            // prefer `isDisconnecting`.
            val disconnectingTimeLeftSec: Int? = null,
            val hasGyro: Boolean = false,
            val hasRumble: Boolean = false,
            // Presence only. The lights API can write a uhid pad's LEDs and not a USB one's, so
            // the capability layer is what gates this on transport.
            val hasLightbar: Boolean = false,
            val touchpadDeviceId: Int? = null,
            val isUsbSynthetic: Boolean = false,
            val transitioning: Boolean = false,
            val needsReplug: Boolean = false,
            val restoreStuck: Boolean = false,
            val directFailure: DirectClaimFailure? = null,
            // Static nominal descriptor poll rate only (set once at attach, never mutated by PollRateSampler);
            // live measured poll rates live in PollRateStore.
            val pollRateHz: Int = 0,
            val vendorId: Int = 0,
            val productId: Int = 0,
            val quirk: Int = 0,
            val transport: Transport = Transport.Usb,
            val isReceiverSlot: Boolean = false,
        ) {
            val isDisconnecting: Boolean get() = disconnectingTimeLeftSec != null
        }

        // Last-seen Standard-mode capabilities for a model, kept so the path UI can still show what
        // Standard offers after the framework InputDevice has gone (claimed into Direct).
        data class FrameworkCaps(
            val hasGyro: Boolean,
            val hasRumble: Boolean,
            val hasLightbar: Boolean = false,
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

        private val isTelevision: Boolean =
            runCatching { context.packageManager?.hasSystemFeature(PackageManager.FEATURE_LEANBACK) == true }.getOrDefault(false)

        private val usbManager =
            context.getSystemService(Context.USB_SERVICE) as? UsbManager

        private val inputProber = FrameworkInputProber()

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

        private val _hasHardwareMouse = MutableStateFlow(false)
        val hasHardwareMouse: StateFlow<Boolean> = _hasHardwareMouse.asStateFlow()

        fun hasRealPhysicalGamepadNow(): Boolean = _devices.value.values.any { !it.isDisconnecting && !it.transitioning }

        @Volatile private var installed = false

        private val disconnectJobs = ConcurrentHashMap<Int, Job>()
        private val directFailed = ConcurrentHashMap<Int, DirectClaimFailure>()
        private val lastFrameworkCaps = ConcurrentHashMap<Int, FrameworkCaps>()
        private val transitioningModels = ConcurrentHashMap.newKeySet<Int>()

        fun install() {
            if (installed) return
            installed = true
            inputManager.registerInputDeviceListener(this, listenerHandler)
            onListenerThread(::syncAll)
            btConnections.start(::refreshTransports)
        }

        private fun onListenerThread(block: () -> Unit) {
            val handler = listenerHandler ?: return block()
            handler.post(ListenerWork(block))
        }

        private class ListenerWork(
            private val block: () -> Unit,
        ) : Runnable {
            override fun run() {
                block()
            }
        }

        private fun syncAll() {
            val enumerated = InputDevice.getDeviceIds().asList().mapNotNull { id -> InputDevice.getDevice(id)?.let { id to it } }
            val (pads, others) = enumerated.partition { (_, dev) -> isGamepad(dev) }
            val usbCounts = usbModelCountsSnapshot()
            pads.forEach { (_, dev) -> pushDeadzones(dev) }
            val routed = pads.associate { (id, dev) -> id to makeRoutedDevice(id, dev, usbCounts) }
            _devices.update { existing -> mergeSyncedDevices(existing, routed, usbCounts) }
            _ignoredInputDevices.value = others.mapNotNull { (id, dev) -> ignoredOf(id, dev) }.associateBy { it.id }
            _hasHardwareMouse.value = others.any { (_, dev) -> isDedicatedHardwareMouse(dev) }
        }

        override fun onInputDeviceAdded(deviceId: Int) {
            val dev = InputDevice.getDevice(deviceId) ?: return
            if (!isGamepad(dev)) {
                noteIgnored(deviceId, dev)
                if (isDedicatedHardwareMouse(dev)) _hasHardwareMouse.value = true
                if (hasPointerSource(dev.sources)) refreshTouchpadSurfaces()
                return
            }
            forgetIgnored(deviceId)
            pushDeadzones(dev)
            cancelDisconnect(deviceId)
            adopt(deviceId, makeRoutedDevice(deviceId, dev))
        }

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
            val vid = inputProber.vendorIdOrZero(dev)
            val pid = inputProber.productIdOrZero(dev)
            val listed = isListableIgnoredDevice(dev.isVirtual, externalOrUnknown(dev), vid, pid)
            return if (listed) IgnoredInputDevice(deviceId, dev.name, vid, pid, dev.sources, dev.keyboardType) else null
        }

        private fun externalOrUnknown(dev: InputDevice): Boolean? = if (atLeast(Build.VERSION_CODES.Q)) dev.isExternal else null

        private fun isFrameworkCardOfModel(
            d: Device,
            vendorId: Int,
            productId: Int,
        ): Boolean = !d.isUsbSynthetic && d.vendorId == vendorId && d.productId == productId

        private fun isSyntheticOfModel(
            d: Device,
            vendorId: Int,
            productId: Int,
        ): Boolean = d.isUsbSynthetic && d.vendorId == vendorId && d.productId == productId

        private fun isFrameworkPlaceholderOfModel(
            d: Device,
            vendorId: Int,
            productId: Int,
        ): Boolean = (d.transitioning || d.needsReplug) && isFrameworkCardOfModel(d, vendorId, productId)

        private fun makeRoutedDevice(
            deviceId: Int,
            dev: InputDevice,
            usbCounts: Map<Pair<Int, Int>, Int> = usbModelCountsSnapshot(),
        ): Device {
            val vid = inputProber.vendorIdOrZero(dev)
            val pid = inputProber.productIdOrZero(dev)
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
                quirk = inputProber.quirkFor(dev),
                transport = resolveTransport(dev.name, vid, pid, usbCounts),
            )
        }

        private fun touchpadSurfaceFor(
            deviceId: Int,
            dev: InputDevice,
            vid: Int,
            pid: Int,
        ): Int? =
            resolveTouchpadSurface(sdkInt, deviceId, dev.sources, vid, pid) {
                inputProber.siblingInputDevices(sdkInt, isTelevision)
            }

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
            val vid = inputProber.vendorIdOrZero(dev)
            val pid = inputProber.productIdOrZero(dev)
            if (native.modelFrameworkRumbleUnreliable(vid, pid)) return false
            return if (atLeast(Build.VERSION_CODES.S)) {
                dev.vibratorManager.vibratorIds.isNotEmpty()
            } else {
                dev.legacyVibrator()?.hasVibrator() == true
            }
        }

        @ChecksSdkIntAtLeast(parameter = 0)
        private fun atLeast(api: Int): Boolean = sdkInt >= api

        private fun usbModelCountsSnapshot(): Map<Pair<Int, Int>, Int> =
            usbManager
                ?.deviceList
                ?.values
                .orEmpty()
                .groupingBy { it.vendorId to it.productId }
                .eachCount()

        private fun resolveTransport(
            name: String,
            vendorId: Int,
            productId: Int,
            usbCounts: Map<Pair<Int, Int>, Int>,
        ): Transport =
            when {
                btConnections.isConnected(name) -> Transport.Bluetooth
                (vendorId != 0 || productId != 0) && (usbCounts[vendorId to productId] ?: 0) > 0 ->
                    Transport.Usb
                else -> Transport.Bluetooth
            }

        fun refreshTransports() {
            onListenerThread(::refreshTransportsOnListenerThread)
        }

        private fun refreshTransportsOnListenerThread() {
            val usbCounts = usbModelCountsSnapshot()
            _devices.update { map ->
                var changed = false
                val next =
                    map.mapValues { (_, d) ->
                        if (d.isUsbSynthetic) {
                            d
                        } else {
                            val resolved = resolveTransport(d.name, d.vendorId, d.productId, usbCounts)
                            if (resolved == d.transport) {
                                d
                            } else {
                                changed = true
                                d.copy(transport = resolved)
                            }
                        }
                    }
                if (changed) next else map
            }
        }

        fun frameworkCapsFor(
            vendorId: Int,
            productId: Int,
        ): FrameworkCaps? = lastFrameworkCaps[vidPidKey(vendorId, productId)]

        fun markDirectFailed(
            vendorId: Int,
            productId: Int,
            reason: DirectClaimFailure,
        ) {
            directFailed[vidPidKey(vendorId, productId)] = reason
            _devices.update { map ->
                map.mapValues { (_, d) ->
                    if (isFrameworkCardOfModel(d, vendorId, productId)) d.copy(directFailure = reason) else d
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
            refreshHardwareMouseFlag()
            val current = _devices.value[deviceId]
            if (current == null) {
                if (_devices.value.values.any { it.touchpadDeviceId == deviceId }) refreshTouchpadSurfaces()
                return
            }
            if (isModelTransitioning(current)) holdAsTransitioning(deviceId) else scheduleDisconnect(current)
        }

        private fun refreshHardwareMouseFlag() {
            val ids = InputDevice.getDeviceIds() ?: return
            var hasMouse = false
            for (id in ids) {
                val dev = InputDevice.getDevice(id)
                if (dev != null && !isGamepad(dev) && isDedicatedHardwareMouse(dev)) {
                    hasMouse = true
                    break
                }
            }
            _hasHardwareMouse.value = hasMouse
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
            val current = _devices.value[deviceId]
            val usbCounts = usbModelCountsSnapshot()
            val probed = probeCapabilities(deviceId, dev, usbCounts)
            if (!frameworkPadChanged(current, dev.name, probed)) return

            logReprobe(deviceId, dev, "hasGyro", current?.hasGyro, probed.hasGyro)
            logReprobe(deviceId, dev, "hasRumble", current?.hasRumble, probed.hasRumble)
            _devices.update { it + (deviceId to makeRoutedDevice(deviceId, dev, usbCounts)) }
        }

        private fun probeCapabilities(
            deviceId: Int,
            dev: InputDevice,
            usbCounts: Map<Pair<Int, Int>, Int>,
        ): ProbedCapabilities {
            val vid = inputProber.vendorIdOrZero(dev)
            val pid = inputProber.productIdOrZero(dev)
            return ProbedCapabilities(
                hasGyro = hasGyro(deviceId, sdkInt),
                hasRumble = probeRumble(dev),
                hasLightbar = hasLightbar(dev, sdkInt),
                touchpadDeviceId = touchpadSurfaceFor(deviceId, dev, vid, pid),
                transport = resolveTransport(dev.name, vid, pid, usbCounts),
            )
        }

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
            val snapshot =
                _devices.updateAndGet { map ->
                    val cur = map[device.id] ?: return@updateAndGet map
                    if (cur.isDisconnecting) {
                        map
                    } else {
                        map + (device.id to cur.copy(disconnectingTimeLeftSec = DISCONNECT_GRACE_SEC))
                    }
                }
            if (device.id !in snapshot) return
            disconnectJobs[device.id] =
                scope.launch {
                    val self = coroutineContext[Job]
                    try {
                        delay(DISCONNECT_GRACE_MS)
                        _devices.update { map ->
                            if (map[device.id]?.isDisconnecting == true) map - device.id else map
                        }
                    } finally {
                        if (self != null) {
                            disconnectJobs.remove(device.id, self)
                        }
                    }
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
            isReceiverSlot: Boolean = false,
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
                                isReceiverSlot = isReceiverSlot,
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
            native.setDeviceQuirk(dev.id, inputProber.quirkFor(dev))
            Log.i("SatelliteJNI", inputProber.deviceCapabilitiesLine(dev))
        }

        private fun isGamepad(d: InputDevice): Boolean = isPhysicalGamepadDevice(inputProber.classificationFactsOf(d, sdkInt, isTelevision))

        companion object {
            private const val TAG = "PhysicalGamepadRegistry"

            // Covers a USB cable jiggle / re-enumeration without holding state long enough that a real removal feels stuck.
            private const val DISCONNECT_GRACE_SEC = 5

            private const val DISCONNECT_GRACE_MS = 5000L
        }
    }

private const val LISTENER_THREAD = "dish-gamepad-registry"

private fun listenerThreadHandler(): Handler = Handler(HandlerThread(LISTENER_THREAD).apply { start() }.looper)

// Merges cold-start InputManager enumeration with any USB synthetics or transition placeholders
// already registered before syncAll() ran, without resurrecting a framework entry superseded by a
// live USB synthetic and without dropping a second identical USB pad.
internal fun mergeSyncedDevices(
    existing: Map<Int, PhysicalGamepadRegistry.Device>,
    enumerated: Map<Int, PhysicalGamepadRegistry.Device>,
    usbModelCounts: Map<Pair<Int, Int>, Int> = emptyMap(),
): Map<Int, PhysicalGamepadRegistry.Device> {
    val synthetics = existing.filterValues { it.isUsbSynthetic }
    val liveSynthetics = synthetics.values.filter { !it.transitioning && !it.restoreStuck && !it.isReceiverSlot }
    val liveSyntheticsByModel = liveSynthetics.groupBy { it.vendorId to it.productId }
    val nonPlaceholderEnumerated =
        enumerated.filter { (id, routed) ->
            val held = existing[id]
            val heldAsPlaceholder = held != null && !held.isUsbSynthetic && (held.transitioning || held.needsReplug)
            !heldAsPlaceholder && !matchesLiveSyntheticDescriptor(routed, liveSyntheticsByModel)
        }
    val keptEnumerated = dropExcessLingeringUsbFramework(nonPlaceholderEnumerated, liveSyntheticsByModel, usbModelCounts)
    val preservedPlaceholders =
        existing.filterValues { held ->
            !held.isUsbSynthetic &&
                (held.transitioning || held.needsReplug) &&
                keptEnumerated.values.none { routed ->
                    routed.id != held.id &&
                        routed.transport == held.transport &&
                        routed.vendorId == held.vendorId &&
                        routed.productId == held.productId
                }
        }
    return preservedPlaceholders + keptEnumerated + synthetics
}

private fun matchesLiveSyntheticDescriptor(
    routed: PhysicalGamepadRegistry.Device,
    liveSyntheticsByModel: Map<Pair<Int, Int>, List<PhysicalGamepadRegistry.Device>>,
): Boolean {
    if ((routed.vendorId == 0 && routed.productId == 0) || routed.transport == Transport.Bluetooth) return false
    if (routed.descriptor.isBlank()) return false
    val synthetics = liveSyntheticsByModel[routed.vendorId to routed.productId].orEmpty()
    return synthetics.any { it.descriptor.isNotBlank() && it.descriptor == routed.descriptor }
}

private fun dropExcessLingeringUsbFramework(
    enumerated: Map<Int, PhysicalGamepadRegistry.Device>,
    liveSyntheticsByModel: Map<Pair<Int, Int>, List<PhysicalGamepadRegistry.Device>>,
    usbModelCounts: Map<Pair<Int, Int>, Int>,
): Map<Int, PhysicalGamepadRegistry.Device> {
    if (liveSyntheticsByModel.isEmpty()) return enumerated
    val suppressedIds = hashSetOf<Int>()
    for ((model, synthetics) in liveSyntheticsByModel) {
        if (model.first == 0 && model.second == 0) continue
        val usbCount = usbModelCounts[model] ?: continue
        val usbRouted =
            enumerated.values
                .filter { it.transport != Transport.Bluetooth && it.vendorId == model.first && it.productId == model.second }
                .sortedBy { it.id }
        val maxUnclaimed = (usbCount - synthetics.size).coerceAtLeast(0)
        val excess = usbRouted.size - maxUnclaimed
        if (excess > 0) {
            usbRouted.take(excess).forEach { suppressedIds.add(it.id) }
        }
    }
    return if (suppressedIds.isEmpty()) enumerated else enumerated.filterKeys { it !in suppressedIds }
}

// Identifies real hardware mice (USB/Bluetooth) while excluding virtual devices and DS4/DualSense
// controller touchpads (which expose SOURCE_TOUCHPAD / Sony VID 0x054C).
private fun isDedicatedHardwareMouse(dev: InputDevice): Boolean {
    val sources = dev.sources
    val hasMouse = !dev.isVirtual && (sources and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
    val isTouchpad = (sources and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
    return hasMouse && !isTouchpad && dev.vendorId != SONY_VID
}

private const val SONY_VID = 0x054C
