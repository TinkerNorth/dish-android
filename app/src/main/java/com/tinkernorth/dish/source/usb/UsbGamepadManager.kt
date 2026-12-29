// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.usb

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.core.input.vidPidKey
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.di.MainDispatcher
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.store.LightBarEnabledStore
import com.tinkernorth.dish.source.store.UsbDefaultPathStore
import com.tinkernorth.dish.source.store.UsbPathPreferenceStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class UsbGamepadStores
    @Inject
    constructor(
        val pathPrefs: UsbPathPreferenceStore,
        val defaultPath: UsbDefaultPathStore,
        val descriptors: UsbDescriptorStore,
        val hardware: UsbHardwareStore,
        val lightBar: LightBarEnabledStore,
    ) {
        internal constructor(
            pathPrefs: UsbPathPreferenceStore,
            defaultPath: UsbDefaultPathStore,
            descriptors: UsbDescriptorStore,
            hardware: UsbHardwareStore,
        ) : this(pathPrefs, defaultPath, descriptors, hardware, LightBarEnabledStore(null))
    }

// Drives one UsbPathMachine (the pure, exhaustively-tested FSM in UsbPathMachine.kt) per physical device.
// All FSM mutation runs on the main thread so events apply in order and never race InputManager callbacks.
@Singleton
class UsbGamepadManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val registry: PhysicalGamepadRegistry,
        private val connectionHubProvider: Provider<ConnectionCoordinator>,
        private val notifications: DishNotifications,
        private val scope: CoroutineScope,
        private val native: PhysicalInputNative,
        private val stores: UsbGamepadStores,
        @param:MainDispatcher private val mainDispatcher: CoroutineDispatcher,
    ) {
        internal constructor(
            context: Context,
            registry: PhysicalGamepadRegistry,
            connectionHubProvider: Provider<ConnectionCoordinator>,
            notifications: DishNotifications,
            scope: CoroutineScope,
            native: PhysicalInputNative,
            stores: UsbGamepadStores,
        ) : this(
            context = context,
            registry = registry,
            connectionHubProvider = connectionHubProvider,
            notifications = notifications,
            scope = scope,
            native = native,
            stores = stores,
            mainDispatcher = scope.coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
        )

        private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager

        private val _controllersByUnit = MutableStateFlow<Map<UsbUnitKey, UsbController>>(emptyMap())
        val controllersByUnit: StateFlow<Map<UsbUnitKey, UsbController>> = _controllersByUnit.asStateFlow()

        private val _controllers = MutableStateFlow<Map<Int, UsbController>>(emptyMap())
        val controllers: StateFlow<Map<Int, UsbController>> = _controllers.asStateFlow()

        private val usbDevices = HashMap<UsbUnitKey, UsbDevice>()
        private val lastFrameworkId = HashMap<UsbUnitKey, Int?>()
        private val timeouts = HashMap<UsbUnitKey, Job>()

        private val receiverTracker =
            UsbReceiverSlotTracker(
                scope = scope,
                mainDispatcher = mainDispatcher,
                native = native,
                registry = registry,
                connectionHubProvider = connectionHubProvider,
                host = ReceiverSlotHostImpl(),
            )

        private val claimBridge =
            UsbDirectClaimBridge(
                usbManager = usbManager,
                registry = registry,
                connectionHubProvider = connectionHubProvider,
                native = native,
                stores = stores,
                receiverTracker = receiverTracker,
                host = ClaimBridgeHostImpl(),
            )

        private val permissionBroker =
            UsbPermissionBroker(
                context = context,
                usbManager = usbManager,
                notifications = notifications,
                scope = scope,
                mainDispatcher = mainDispatcher,
                callbacks = BroadcastCallbacksImpl(),
            )

        @Volatile private var installed = false

        fun install() {
            if (installed) return
            installed = true
            permissionBroker.register()
            registry.devices
                .map(::frameworkDevicesForSync)
                .distinctUntilChanged()
                .onEach(::dispatchSyncFromRegistry)
                .launchIn(scope)
            stores.defaultPath.state
                .drop(1)
                .distinctUntilChanged()
                .onEach { reconsiderOnMain() }
                .launchIn(scope)
            reconcileForeground()
        }

        private suspend fun dispatchSyncFromRegistry(devices: Map<Int, PhysicalGamepadRegistry.Device>) =
            withContext(mainDispatcher) { syncFromRegistry(devices) }

        private suspend fun reconsiderOnMain() = withContext(mainDispatcher) { reconsiderUnclaimed() }

        fun reconsiderUnclaimed() {
            for ((key, c) in _controllersByUnit.value) {
                if (c.phase != UsbPhase.Routed) continue
                val resolved = resolvePath(c.vendorId, c.productId)
                if (resolved != c.desired) applyEvent(key, UsbEvent.Choose(resolved, userInitiated = false))
            }
        }

        fun reconcileForeground() {
            for (device in usbManager?.deviceList?.values.orEmpty()) onUsbPresent(device, refreshTransports = false)
            registry.refreshTransports()
        }

        fun tryDirectMode(
            vendorId: Int,
            productId: Int,
        ) = setPathChoice(vendorId, productId, PathChoice.Direct)

        fun setPathChoice(
            vendorId: Int,
            productId: Int,
            choice: PathChoice,
        ) {
            stores.pathPrefs.setChoice(vendorId, productId, choice)
            val attached =
                usbManager
                    ?.deviceList
                    ?.values
                    .orEmpty()
                    .filter { it.vendorId == vendorId && it.productId == productId }
            attached.forEach { onUsbPresent(it, refreshTransports = false) }
            if (attached.isNotEmpty()) registry.refreshTransports()
            val model = vidPidKey(vendorId, productId)
            val devices = _controllersByUnit.value.keys.filter { it.model == model }
            devices.forEach { applyEvent(it, UsbEvent.Choose(choice, userInitiated = true)) }
        }

        fun releaseAllDirect() {
            for ((key, c) in _controllersByUnit.value) {
                if (c.phase == UsbPhase.Direct) applyEvent(key, UsbEvent.Choose(PathChoice.Standard, userInitiated = true))
            }
        }

        fun claimedPadFor(syntheticId: Int): Pair<UsbDeviceConnection, UsbInterface>? = claimBridge.claimedPadFor(syntheticId)

        private fun onUsbPresent(
            device: UsbDevice,
            refreshTransports: Boolean = true,
        ) {
            if (!isGamepadShaped(device)) return
            if (refreshTransports) registry.refreshTransports()
            val key = unitKeyOf(device, usbDevices)
            usbDevices[key] = device
            noteEndpointFacts(device)
            stores.hardware.note(hardwareFactsOf(device, findInterruptInPair(device)))

            val existing = _controllersByUnit.value[key]
            if (existing == null) {
                trackNewController(key, device)
                return
            }
            val permissionJustArrived = usbManager?.hasPermission(device) == true && !existing.hasPermission
            if (permissionJustArrived) applyEvent(key, UsbEvent.PermissionGranted)
        }

        private fun noteEndpointFacts(device: UsbDevice) {
            val pair = findInterruptInPair(device) ?: return
            val (intf, epIn, epOut) = pair
            stores.descriptors.note(
                device.vendorId,
                device.productId,
                UsbEndpointFacts(
                    intervalRaw = epIn.interval,
                    maxPacketSize = epIn.maxPacketSize,
                    pollRateHz = computeUsbPollRateHz(epIn.interval, epIn.maxPacketSize),
                    highSpeed = epIn.maxPacketSize > FULL_SPEED_MAX_PACKET,
                    interfaceClass = intf.interfaceClass,
                    hasOutEndpoint = epOut != null,
                ),
            )
        }

        private fun trackNewController(
            key: UsbUnitKey,
            device: UsbDevice,
        ) {
            val vid = device.vendorId
            val pid = device.productId
            val fwId = liveFrameworkFor(registry.devices.value, vid, pid)
            updateControllers { it + (key to newUsbController(device, fwId)) }
            lastFrameworkId[key] = fwId
            applyEvent(key, UsbEvent.Choose(resolvePath(vid, pid), userInitiated = false))
        }

        private fun newUsbController(
            device: UsbDevice,
            frameworkId: Int?,
        ): UsbController {
            val vid = device.vendorId
            val pid = device.productId
            return UsbController(
                vendorId = vid,
                productId = pid,
                name = friendlyName(device),
                phase = UsbPhase.Routed,
                usbPresent = true,
                frameworkId = frameworkId,
                hasPermission = usbManager?.hasPermission(device) == true,
                desired = resolvePath(vid, pid),
                frameworkExpected = native.modelExpectsFrameworkGamepad(vid, pid),
                receiver = receiverSlotsOf(vid, pid) != null,
            ).withCapturedBinding(frameworkId)
        }

        private fun onUsbGone(device: UsbDevice) {
            val key = trackedKeyOf(device, usbDevices)
            if (key != null) {
                applyEvent(key, UsbEvent.UsbUnplugged)
                usbDevices.remove(key)
                timeouts.remove(key)?.cancel()
                lastFrameworkId.remove(key)
                claimBridge.onUnplugged(key, device.vendorId, device.productId)
            }
            registry.refreshTransports()
        }

        private fun syncFromRegistry(devices: Map<Int, PhysicalGamepadRegistry.Device>) {
            for ((key, c) in _controllersByUnit.value) {
                val fwId = liveFrameworkFor(devices, c.vendorId, c.productId, trackedFrameworkId = c.frameworkId)
                if (fwId != lastFrameworkId[key]) {
                    lastFrameworkId[key] = fwId
                    applyEvent(key, if (fwId != null) UsbEvent.FrameworkUp(fwId) else UsbEvent.FrameworkDown)
                }
            }
            for (dev in devices.values) {
                if (dev.isUsbSynthetic || dev.vendorId == 0 || dev.productId == 0) continue
                if (vidPidKey(dev.vendorId, dev.productId) in _controllers.value) continue
                usbManager
                    ?.deviceList
                    ?.values
                    ?.firstOrNull { it.vendorId == dev.vendorId && it.productId == dev.productId }
                    ?.let { onUsbPresent(it) }
            }
        }

        private fun applyEvent(
            key: UsbUnitKey,
            event: UsbEvent,
        ) {
            val cur = _controllersByUnit.value[key] ?: return
            val (next, effects) = reduce(cur, event)
            updateControllers { if (next == null) it - key else it + (key to next) }
            val ctx = next ?: cur
            for (fx in effects) execute(key, ctx, fx)
            if (_controllersByUnit.value[key]?.phase != UsbPhase.AwaitingFramework) timeouts.remove(key)?.cancel()
        }

        private inline fun updateControllers(transform: (Map<UsbUnitKey, UsbController>) -> Map<UsbUnitKey, UsbController>) {
            val byUnit = _controllersByUnit.updateAndGet(transform)
            _controllers.value = firstOfEachModel(byUnit)
        }

        private fun execute(
            key: UsbUnitKey,
            c: UsbController,
            fx: UsbEffect,
        ) {
            when (fx) {
                UsbEffect.Claim -> claimBridge.runClaim(key)
                UsbEffect.Reclaim -> claimBridge.runReclaim(key, c)
                UsbEffect.Release -> claimBridge.releaseToFramework(key)
                UsbEffect.RequestPermission -> usbDevices[key]?.let(permissionBroker::requestPermission)
                is UsbEffect.BindFramework -> claimBridge.bindFrameworkTwin(key, fx.frameworkId, c.connId, c.type)
                is UsbEffect.RemoveSynthetic -> claimBridge.removeSynthetic(key, fx.syntheticId)
                UsbEffect.BeginHold -> registry.beginModelTransition(c.vendorId, c.productId)
                UsbEffect.EndHold -> registry.endModelTransition(c.vendorId, c.productId)
                UsbEffect.MarkNeedsReplug -> registry.markNeedsReplug(c.vendorId, c.productId)
                UsbEffect.MarkRestoreStuck -> registry.markRestoreStuck(c.vendorId, c.productId)
                UsbEffect.ClearRestoreStuck -> registry.clearRestoreStuck(c.vendorId, c.productId)
                UsbEffect.StartTimeout -> startTimeout(key)
                is UsbEffect.Notify -> permissionBroker.notify(c, fx.notice)
                is UsbEffect.SetPref -> stores.pathPrefs.setChoice(c.vendorId, c.productId, fx.choice)
                is UsbEffect.MarkFailure -> claimBridge.markFailure(key, c, fx.reason)
                UsbEffect.ClearFailure -> claimBridge.forgetFailure(key, c.vendorId, c.productId)
            }
        }

        private fun startTimeout(key: UsbUnitKey) {
            timeouts.remove(key)?.cancel()
            timeouts[key] =
                scope.launch {
                    delay(TRANSITION_TIMEOUT_MS)
                    withContext(mainDispatcher) {
                        timeouts.remove(key)
                        applyEvent(key, UsbEvent.Timeout)
                    }
                }
        }

        private fun resolvePath(
            vendorId: Int,
            productId: Int,
        ): PathChoice =
            resolvePathChoice(
                stored = stores.pathPrefs.choiceFor(vendorId, productId),
                isFastLaneModel = native.isKnownFastLaneModel(vendorId, productId),
                priorFailure = registry.directFailureFor(vendorId, productId),
                prefs = stores.defaultPath.state.value,
            )

        private fun UsbController.withCapturedBinding(frameworkId: Int?): UsbController {
            frameworkId ?: return this
            val hub = connectionHubProvider.get()
            val slot = frameworkId.toString()
            val connId = hub.bindings.value[slot] ?: return this
            return copy(connId = connId, type = hub.satTypes.value[connId to slot])
        }

        private fun friendlyName(device: UsbDevice): String =
            friendlyUsbName(
                knownModelName = native.lookupKnownModelName(device.vendorId, device.productId),
                deviceName = device::getDeviceName,
                productName = device::getProductName,
            )

        private inner class BroadcastCallbacksImpl : UsbBroadcastCallbacks {
            override fun onUsbAttached(device: UsbDevice) = onUsbPresent(device)

            override fun onUsbDetached(device: UsbDevice) = onUsbGone(device)

            override fun onUsbPermissionResult(
                device: UsbDevice,
                granted: Boolean,
            ) {
                if (granted) {
                    onUsbPresent(device)
                    trackedKeyOf(device, usbDevices)?.let { applyEvent(it, UsbEvent.PermissionGranted) }
                } else {
                    trackedKeyOf(device, usbDevices)?.let { applyEvent(it, UsbEvent.PermissionDenied) }
                }
            }
        }

        private inner class ClaimBridgeHostImpl : UsbClaimBridgeHost {
            override fun controllerFor(key: UsbUnitKey): UsbController? = _controllersByUnit.value[key]

            override fun deviceFor(key: UsbUnitKey): UsbDevice? = usbDevices[key]

            override fun friendlyName(device: UsbDevice): String = this@UsbGamepadManager.friendlyName(device)

            override fun updateController(
                key: UsbUnitKey,
                transform: (UsbController) -> UsbController,
            ) {
                updateControllers { map -> map[key]?.let { map + (key to transform(it)) } ?: map }
            }

            override fun dispatchEvent(
                key: UsbUnitKey,
                event: UsbEvent,
            ) = applyEvent(key, event)
        }

        private inner class ReceiverSlotHostImpl : UsbReceiverSlotHost {
            override fun deviceFor(key: UsbUnitKey): UsbDevice? = usbDevices[key]

            override fun friendlyName(device: UsbDevice): String = this@UsbGamepadManager.friendlyName(device)

            override fun bindTo(
                deviceId: Int,
                connId: String?,
                type: Int?,
            ) = claimBridge.bindTo(deviceId, connId, type)

            override fun publishSlotPads(
                key: UsbUnitKey,
                pads: List<Int>,
            ) {
                updateControllers { map -> map[key]?.let { map + (key to it.copy(slotPads = pads)) } ?: map }
            }
        }

        private companion object {
            const val TRANSITION_TIMEOUT_MS = 4000L
        }
    }

private fun frameworkDevicesForSync(devices: Map<Int, PhysicalGamepadRegistry.Device>): Map<Int, PhysicalGamepadRegistry.Device> =
    devices.filterValues { !it.isUsbSynthetic }
