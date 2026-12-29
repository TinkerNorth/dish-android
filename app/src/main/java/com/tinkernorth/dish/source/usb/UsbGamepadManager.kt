// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.controllerdb.sha256Hex
import com.tinkernorth.dish.core.input.vidPidKey
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.di.MainDispatcher
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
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
// World signals (USB attach/detach, framework presence, permission, claim results, timeouts) become
// UsbEvents; `reduce` decides the next state and the effects; this class executes those effects
// against the real subsystems (native claim/detach, the registry, the connection hub). All FSM
// mutation runs on the main thread so events apply in order and never race InputManager callbacks.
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

        private val pathPrefs: UsbPathPreferenceStore get() = stores.pathPrefs
        private val defaultPath: UsbDefaultPathStore get() = stores.defaultPath
        private val descriptors: UsbDescriptorStore get() = stores.descriptors
        private val hardware: UsbHardwareStore get() = stores.hardware
        private val lightBar: LightBarEnabledStore get() = stores.lightBar
        private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
        private val claimer = UsbDeviceClaimer(native)

        // Single source of truth for USB controller path state, one controller per physical device.
        private val _controllersByUnit = MutableStateFlow<Map<UsbUnitKey, UsbController>>(emptyMap())
        val controllersByUnit: StateFlow<Map<UsbUnitKey, UsbController>> = _controllersByUnit.asStateFlow()

        // Each model's first device, keyed by vidPidKey: the path pick is the model's.
        private val _controllers = MutableStateFlow<Map<Int, UsbController>>(emptyMap())
        val controllers: StateFlow<Map<Int, UsbController>> = _controllers.asStateFlow()

        // Main-thread-confined bookkeeping the effects need.
        private val usbDevices = HashMap<UsbUnitKey, UsbDevice>()
        private val claimedConns = HashMap<UsbUnitKey, ClaimedConn>()
        private val lastFrameworkId = HashMap<UsbUnitKey, Int?>()
        private val releasedSyntheticId = HashMap<UsbUnitKey, Int>()
        private val timeouts = HashMap<UsbUnitKey, Job>()
        private val directFailures = HashMap<UsbUnitKey, DirectClaimFailure>()

        private val receiverTracker =
            UsbReceiverSlotTracker(
                scope = scope,
                mainDispatcher = mainDispatcher,
                native = native,
                registry = registry,
                connectionHubProvider = connectionHubProvider,
                host = ReceiverSlotHostImpl(),
            )

        @Volatile private var installed = false

        fun install() {
            if (installed) return
            installed = true
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter().apply {
                    addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                    addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                    addAction(ACTION_USB_PERMISSION)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            registry.devices
                .map(::frameworkDevicesForSync)
                .distinctUntilChanged()
                .onEach(::dispatchSyncFromRegistry)
                .launchIn(scope)
            defaultPath.state
                .drop(1)
                .distinctUntilChanged()
                .onEach { reconsiderOnMain() }
                .launchIn(scope)
            reconcileForeground()
        }

        private suspend fun dispatchSyncFromRegistry(devices: Map<Int, PhysicalGamepadRegistry.Device>) =
            withContext(mainDispatcher) { syncFromRegistry(devices) }

        private suspend fun reconsiderOnMain() = withContext(mainDispatcher) { reconsiderUnclaimed() }

        // The served rows or default-USB preferences changed: re-evaluate every unclaimed pad
        // without a per-model override. Main thread only.
        fun reconsiderUnclaimed() {
            for ((key, c) in _controllersByUnit.value) {
                if (c.phase != UsbPhase.Routed) continue
                val resolved = resolvePath(c.vendorId, c.productId)
                if (resolved != c.desired) applyEvent(key, UsbEvent.Choose(resolved, userInitiated = false))
            }
        }

        // Scan at install and again on foreground; idempotent (onUsbPresent only creates absent entries).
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
            pathPrefs.setChoice(vendorId, productId, choice)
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

        // The streaming notification's Stop action: release every held claim so each pad gets its
        // device-side restore and is handed back before the service exits. Main thread only.
        fun releaseAllDirect() {
            for ((key, c) in _controllersByUnit.value) {
                if (c.phase == UsbPhase.Direct) applyEvent(key, UsbEvent.Choose(PathChoice.Standard, userInitiated = true))
            }
        }

        // The Direct connection a claim holds for this pad, and the interface it reads, for
        // "Capture this controller"; null for a pad that is no Direct claim.
        fun claimedPadFor(syntheticId: Int): Pair<UsbDeviceConnection, UsbInterface>? =
            claimedConns.values.firstNotNullOfOrNull { held ->
                held.pads.firstOrNull { it.syntheticId == syntheticId }?.let { held.connection to it.intf }
            }

        private inner class UsbPermissionReceiver : BroadcastReceiver() {
            override fun onReceive(
                ctx: Context,
                intent: Intent,
            ) {
                val device = deviceFromIntent(intent) ?: return
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> onUsbPresent(device)
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> onUsbGone(device)
                    ACTION_USB_PERMISSION ->
                        if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                            onUsbPresent(device)
                            trackedKeyOf(device, usbDevices)?.let { applyEvent(it, UsbEvent.PermissionGranted) }
                        } else {
                            trackedKeyOf(device, usbDevices)?.let { applyEvent(it, UsbEvent.PermissionDenied) }
                        }
                }
            }
        }

        private val receiver = UsbPermissionReceiver()

        private fun onUsbPresent(
            device: UsbDevice,
            refreshTransports: Boolean = true,
        ) {
            if (!isGamepadShaped(device)) return
            if (refreshTransports) registry.refreshTransports()
            val key = unitKeyOf(device, usbDevices)
            usbDevices[key] = device
            noteEndpointFacts(device)
            hardware.note(hardwareFactsOf(device, findInterruptInPair(device)))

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
            descriptors.note(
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
                releasedSyntheticId.remove(key)
                claimedConns.remove(key)?.let { bestEffort { it.connection.close() } }
                forgetFailure(key, device.vendorId, device.productId)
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

        // A flat effect dispatch: many arms, each trivial.
        private fun execute(
            key: UsbUnitKey,
            c: UsbController,
            fx: UsbEffect,
        ) {
            when (fx) {
                UsbEffect.Claim -> runClaim(key)
                UsbEffect.Reclaim -> runReclaim(key, c)
                UsbEffect.Release -> releaseToFramework(key)
                UsbEffect.RequestPermission -> usbDevices[key]?.let { requestPermission(it) }
                is UsbEffect.BindFramework -> bindFrameworkTwin(key, fx.frameworkId, c.connId, c.type)
                is UsbEffect.RemoveSynthetic -> removeSynthetic(key, fx.syntheticId)
                UsbEffect.BeginHold -> registry.beginModelTransition(c.vendorId, c.productId)
                UsbEffect.EndHold -> registry.endModelTransition(c.vendorId, c.productId)
                UsbEffect.MarkNeedsReplug -> registry.markNeedsReplug(c.vendorId, c.productId)
                UsbEffect.MarkRestoreStuck -> registry.markRestoreStuck(c.vendorId, c.productId)
                UsbEffect.ClearRestoreStuck -> registry.clearRestoreStuck(c.vendorId, c.productId)
                UsbEffect.StartTimeout -> startTimeout(key)
                is UsbEffect.Notify -> notify(c, fx.notice)
                is UsbEffect.SetPref -> pathPrefs.setChoice(c.vendorId, c.productId, fx.choice)
                is UsbEffect.MarkFailure -> markFailure(key, c, fx.reason)
                UsbEffect.ClearFailure -> forgetFailure(key, c.vendorId, c.productId)
            }
        }

        private fun markFailure(
            key: UsbUnitKey,
            c: UsbController,
            reason: DirectClaimFailure,
        ) {
            directFailures[key] = reason
            registry.markDirectFailed(c.vendorId, c.productId, reason)
        }

        private fun forgetFailure(
            key: UsbUnitKey,
            vendorId: Int,
            productId: Int,
        ) {
            directFailures -= key
            val twinFailure = directFailures.filterKeys { it.model == key.model }.values.firstOrNull()
            if (twinFailure == null) {
                registry.clearDirectFailed(vendorId, productId)
            } else {
                registry.markDirectFailed(vendorId, productId, twinFailure)
            }
        }

        private fun removeSynthetic(
            key: UsbUnitKey,
            syntheticId: Int,
        ) {
            native.detachUsbDevice(syntheticId)
            claimedConns.remove(key)?.let { dropClaim(it, syntheticId) }
            registry.removeUsbSynthetic(syntheticId)
            receiverTracker.unlistReceiver(key)
        }

        private fun dropClaim(
            claimed: ClaimedConn,
            detached: Int,
        ) {
            claimed.pads
                .filter { it.syntheticId != detached }
                .forEach { native.detachUsbDevice(it.syntheticId) }
            bestEffort { claimed.connection.close() }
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

        private fun runClaim(key: UsbUnitKey) {
            when (val outcome = usbDevices[key]?.let { doClaim(key, it) }) {
                is ClaimOutcome.Ok -> applyEvent(key, UsbEvent.ClaimSucceeded(outcome.syntheticId))
                is ClaimOutcome.Fail -> applyEvent(key, UsbEvent.ClaimFailed(outcome.reason, outcome.frameworkStolen))
                null -> applyEvent(key, UsbEvent.ClaimFailed(DirectClaimFailure.Busy, frameworkStolen = false))
            }
        }

        private fun runReclaim(
            key: UsbUnitKey,
            c: UsbController,
        ) {
            val oldPlaceholder = c.syntheticId ?: releasedSyntheticId[key]
            val outcome = usbDevices[key]?.let { doClaim(key, it) }
            oldPlaceholder?.let { registry.removeUsbSynthetic(it) }
            when (outcome) {
                is ClaimOutcome.Ok -> {
                    oldPlaceholder?.let { lightBar.migrate(it.toString(), outcome.syntheticId.toString()) }
                    releasedSyntheticId.remove(key)
                    bindTo(outcome.syntheticId, c.connId, c.type)
                    applyEvent(key, UsbEvent.ClaimSucceeded(outcome.syntheticId))
                }
                is ClaimOutcome.Fail -> applyEvent(key, UsbEvent.ClaimFailed(outcome.reason, outcome.frameworkStolen))
                null -> applyEvent(key, UsbEvent.ClaimFailed(DirectClaimFailure.Busy, frameworkStolen = false))
            }
        }

        private fun doClaim(
            key: UsbUnitKey,
            device: UsbDevice,
        ): ClaimOutcome {
            val usb = usbManager ?: return ClaimOutcome.Fail(DirectClaimFailure.InitFailed, frameworkStolen = false)
            val targets = claimTargetsOf(device)
            if (targets.isEmpty()) return ClaimOutcome.Fail(DirectClaimFailure.InitFailed, frameworkStolen = false)
            val trackedFrameworkId = _controllersByUnit.value[key]?.frameworkId
            val devices = registry.devices.value
            val routedFrameworkId =
                trackedFrameworkId
                    ?.let(devices::get)
                    ?.takeIf { !it.isUsbSynthetic && it.vendorId == device.vendorId && it.productId == device.productId }
                    ?.id
                    ?: devices.values
                        .firstOrNull {
                            !it.isUsbSynthetic &&
                                it.transport == Transport.Usb &&
                                it.vendorId == device.vendorId &&
                                it.productId == device.productId
                        }?.id
            return when (val opened = claimer.openAndClaim(usb, device, targets.map { it.intf })) {
                is OpenedUsb.Refused -> opened.outcome
                is OpenedUsb.Ready -> attachClaimed(key, device, opened.connection, targets, routedFrameworkId)
            }
        }

        private fun attachClaimed(
            key: UsbUnitKey,
            device: UsbDevice,
            conn: UsbDeviceConnection,
            targets: List<ClaimTarget>,
            routedFrameworkId: Int?,
        ): ClaimOutcome {
            val receiver = receiverSlotsOf(device.vendorId, device.productId) != null
            val pads = claimer.attachAll(device, conn, targets, receiver)
            if (pads == null) {
                bestEffort {
                    targets.forEach { conn.releaseInterface(it.intf) }
                    conn.close()
                }
                return ClaimOutcome.Fail(DirectClaimFailure.InitFailed, frameworkStolen = true)
            }
            claimedConns[key] = ClaimedConn(conn, pads)
            conn.rawDescriptors?.let { hardware.noteDescriptors(device.vendorId, device.productId, sha256Hex(it), bcdDeviceOf(it)) }
            if (receiver) receiverTracker.listenOnSlots(key, pads) else listPad(device, pads.single(), routedFrameworkId)
            Log.i(TAG, "claimed ${modelOf(device)} → dev=${pads.map { it.syntheticId }}")
            return ClaimOutcome.Ok(pads.first().syntheticId)
        }

        private fun listPad(
            device: UsbDevice,
            pad: ClaimedPad,
            routedFrameworkId: Int?,
        ) {
            registry.addUsbSynthetic(
                deviceId = pad.syntheticId,
                name = friendlyName(device),
                descriptor = routedFrameworkId?.let { registry.devices.value[it]?.descriptor }.orEmpty(),
                hasGyro = native.modelHasImu(device.vendorId, device.productId),
                pollRateHz = pad.pollRateHz,
                vendorId = device.vendorId,
                productId = device.productId,
            )
            routedFrameworkId?.let { lightBar.migrate(it.toString(), pad.syntheticId.toString()) }
            connectionHubProvider.get().bindClaimedSynthetic(routedFrameworkId?.toString(), pad.syntheticId.toString())
            routedFrameworkId?.let { registry.forgetSupersededFramework(it) }
        }

        private fun releaseToFramework(key: UsbUnitKey) {
            val claimed = claimedConns.remove(key) ?: return
            claimed.pads.forEach { native.detachUsbDevice(it.syntheticId) }
            bestEffort {
                claimed.pads.forEach { claimed.connection.releaseInterface(it.intf) }
                claimed.connection.close()
            }
            if (receiverTracker.isReceiver(key)) {
                receiverTracker.unlistReceiver(key)
            } else {
                holdReleasedPad(key, claimed.pads.single().syntheticId)
            }
        }

        private fun holdReleasedPad(
            key: UsbUnitKey,
            syntheticId: Int,
        ) {
            releasedSyntheticId[key] = syntheticId
            val hub = connectionHubProvider.get()
            val synthSlot = syntheticId.toString()
            val connId = hub.bindings.value[synthSlot]
            val type = connId?.let { hub.satTypes.value[it to synthSlot] }
            updateControllers { map ->
                val c = map[key] ?: return@updateControllers map
                map + (key to c.copy(connId = connId, type = type))
            }
            registry.setUsbSyntheticTransitioning(syntheticId, true)
        }

        private fun bindFrameworkTwin(
            key: UsbUnitKey,
            frameworkId: Int,
            connId: String?,
            type: Int?,
        ) {
            releasedSyntheticId.remove(key)?.let { fromSynthetic ->
                lightBar.migrate(fromSynthetic.toString(), frameworkId.toString())
            }
            bindTo(frameworkId, connId, type)
        }

        private fun bindTo(
            deviceId: Int,
            connId: String?,
            type: Int?,
        ) {
            connId ?: return
            connectionHubProvider.get().bind(deviceId.toString(), connId, type ?: CONTROLLER_TYPE_XBOX)
        }

        private fun notify(
            c: UsbController,
            notice: UsbNotice,
        ) {
            val name = c.name
            val titleRes =
                when (notice) {
                    UsbNotice.SwitchToDirectFailed -> R.string.direct_failed
                    UsbNotice.NeedsReplug -> R.string.direct_restore_failed
                    UsbNotice.RolledBackToDirect -> R.string.direct_revert_to_direct
                    UsbNotice.RestoreFailed -> R.string.direct_restore_failed
                }
            val body = if (notice == UsbNotice.SwitchToDirectFailed) c.failure?.let { directFailureText(it) } else null
            notifications.warn(
                glyph = R.drawable.ic_gamepad,
                title = context.getString(titleRes, name),
                body = body,
                key = "direct-result:${c.vendorId.toHex4()}:${c.productId.toHex4()}",
            )
        }

        private fun directFailureText(reason: DirectClaimFailure): String =
            context.getString(
                when (reason) {
                    DirectClaimFailure.Busy -> R.string.path_reason_busy
                    DirectClaimFailure.InitFailed -> R.string.path_reason_init_failed
                    DirectClaimFailure.PermissionDenied -> R.string.path_reason_permission_denied
                    DirectClaimFailure.Dropped -> R.string.path_needs_replug
                },
            )

        private fun resolvePath(
            vendorId: Int,
            productId: Int,
        ): PathChoice =
            resolvePathChoice(
                stored = pathPrefs.choiceFor(vendorId, productId),
                isFastLaneModel = native.isKnownFastLaneModel(vendorId, productId),
                priorFailure = registry.directFailureFor(vendorId, productId),
                prefs = defaultPath.state.value,
            )

        private fun requestPermission(device: UsbDevice) {
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
            val flags = usbPermissionIntentFlags(Build.VERSION.SDK_INT)
            val pending = PendingIntent.getBroadcast(context, device.deviceId, intent, flags)
            scope.launch(mainDispatcher) { usbManager?.requestPermission(device, pending) }
        }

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

        private fun deviceFromIntent(intent: Intent): UsbDevice? =
            IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)

        private inner class ReceiverSlotHostImpl : UsbReceiverSlotHost {
            override fun deviceFor(key: UsbUnitKey): UsbDevice? = usbDevices[key]

            override fun friendlyName(device: UsbDevice): String = this@UsbGamepadManager.friendlyName(device)

            override fun bindTo(
                deviceId: Int,
                connId: String?,
                type: Int?,
            ) = this@UsbGamepadManager.bindTo(deviceId, connId, type)

            override fun publishSlotPads(
                key: UsbUnitKey,
                pads: List<Int>,
            ) {
                updateControllers { map -> map[key]?.let { map + (key to it.copy(slotPads = pads)) } ?: map }
            }
        }

        private companion object {
            const val TAG = "UsbGamepadManager"
            const val ACTION_USB_PERMISSION = "com.tinkernorth.dish.USB_PERMISSION"
            const val TRANSITION_TIMEOUT_MS = 4000L
        }
    }

private fun frameworkDevicesForSync(devices: Map<Int, PhysicalGamepadRegistry.Device>): Map<Int, PhysicalGamepadRegistry.Device> =
    devices.filterValues { !it.isUsbSynthetic }
