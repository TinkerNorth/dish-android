// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.controllerdb.sha256Hex
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import javax.inject.Provider

internal interface UsbClaimBridgeHost {
    fun controllerFor(key: UsbUnitKey): UsbController?

    fun deviceFor(key: UsbUnitKey): UsbDevice?

    fun friendlyName(device: UsbDevice): String

    fun updateController(
        key: UsbUnitKey,
        transform: (UsbController) -> UsbController,
    )

    fun dispatchEvent(
        key: UsbUnitKey,
        event: UsbEvent,
    )
}

/**
 * Owns open Direct-USB interface claims, synthetic-pad attachment/release, light-bar migration,
 * and per-unit claim failure bookkeeping on behalf of [UsbGamepadManager].
 */
internal class UsbDirectClaimBridge(
    private val usbManager: UsbManager?,
    private val registry: PhysicalGamepadRegistry,
    private val connectionHubProvider: Provider<ConnectionCoordinator>,
    private val native: PhysicalInputNative,
    private val stores: UsbGamepadStores,
    private val receiverTracker: UsbReceiverSlotTracker,
    private val host: UsbClaimBridgeHost,
) {
    private val claimer = UsbDeviceClaimer(native)
    private val claimedConns = HashMap<UsbUnitKey, ClaimedConn>()
    private val releasedSyntheticId = HashMap<UsbUnitKey, Int>()
    private val directFailures = HashMap<UsbUnitKey, DirectClaimFailure>()

    fun claimedPadFor(syntheticId: Int): Pair<UsbDeviceConnection, UsbInterface>? =
        claimedConns.values.firstNotNullOfOrNull { held ->
            held.pads.firstOrNull { it.syntheticId == syntheticId }?.let { held.connection to it.intf }
        }

    fun onUnplugged(
        key: UsbUnitKey,
        vendorId: Int,
        productId: Int,
    ) {
        releasedSyntheticId.remove(key)
        claimedConns.remove(key)?.let { bestEffort { it.connection.close() } }
        forgetFailure(key, vendorId, productId)
    }

    fun markFailure(
        key: UsbUnitKey,
        c: UsbController,
        reason: DirectClaimFailure,
    ) {
        directFailures[key] = reason
        registry.markDirectFailed(c.vendorId, c.productId, reason)
    }

    fun forgetFailure(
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

    fun removeSynthetic(
        key: UsbUnitKey,
        syntheticId: Int,
    ) {
        native.detachUsbDevice(syntheticId)
        claimedConns.remove(key)?.let { dropClaim(it, syntheticId) }
        registry.removeUsbSynthetic(syntheticId)
        receiverTracker.unlistReceiver(key)
    }

    fun runClaim(key: UsbUnitKey) {
        when (val outcome = host.deviceFor(key)?.let { doClaim(key, it) }) {
            is ClaimOutcome.Ok -> host.dispatchEvent(key, UsbEvent.ClaimSucceeded(outcome.syntheticId))
            is ClaimOutcome.Fail -> host.dispatchEvent(key, UsbEvent.ClaimFailed(outcome.reason, outcome.frameworkStolen))
            null -> host.dispatchEvent(key, UsbEvent.ClaimFailed(DirectClaimFailure.Busy, frameworkStolen = false))
        }
    }

    fun runReclaim(
        key: UsbUnitKey,
        c: UsbController,
    ) {
        val oldPlaceholder = c.syntheticId ?: releasedSyntheticId[key]
        val outcome = host.deviceFor(key)?.let { doClaim(key, it) }
        oldPlaceholder?.let { registry.removeUsbSynthetic(it) }
        when (outcome) {
            is ClaimOutcome.Ok -> {
                oldPlaceholder?.let { stores.lightBar.migrate(it.toString(), outcome.syntheticId.toString()) }
                releasedSyntheticId.remove(key)
                bindTo(outcome.syntheticId, c.connId, c.type)
                host.dispatchEvent(key, UsbEvent.ClaimSucceeded(outcome.syntheticId))
            }
            is ClaimOutcome.Fail -> host.dispatchEvent(key, UsbEvent.ClaimFailed(outcome.reason, outcome.frameworkStolen))
            null -> host.dispatchEvent(key, UsbEvent.ClaimFailed(DirectClaimFailure.Busy, frameworkStolen = false))
        }
    }

    fun releaseToFramework(key: UsbUnitKey) {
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

    fun bindFrameworkTwin(
        key: UsbUnitKey,
        frameworkId: Int,
        connId: String?,
        type: Int?,
    ) {
        releasedSyntheticId.remove(key)?.let { fromSynthetic ->
            stores.lightBar.migrate(fromSynthetic.toString(), frameworkId.toString())
        }
        bindTo(frameworkId, connId, type)
    }

    fun bindTo(
        deviceId: Int,
        connId: String?,
        type: Int?,
    ) {
        connId ?: return
        connectionHubProvider.get().bind(deviceId.toString(), connId, type ?: CONTROLLER_TYPE_XBOX)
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

    private fun doClaim(
        key: UsbUnitKey,
        device: UsbDevice,
    ): ClaimOutcome {
        val usb = usbManager ?: return ClaimOutcome.Fail(DirectClaimFailure.InitFailed, frameworkStolen = false)
        val targets = claimTargetsOf(device)
        if (targets.isEmpty()) return ClaimOutcome.Fail(DirectClaimFailure.InitFailed, frameworkStolen = false)
        val trackedFrameworkId = host.controllerFor(key)?.frameworkId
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
        conn.rawDescriptors?.let { stores.hardware.noteDescriptors(device.vendorId, device.productId, sha256Hex(it), bcdDeviceOf(it)) }
        if (receiver) receiverTracker.listenOnSlots(key, pads) else listPad(device, pads.single(), routedFrameworkId)
        Log.i(TAG, "claimed ${modelOf(device)} -> dev=${pads.map { it.syntheticId }}")
        return ClaimOutcome.Ok(pads.first().syntheticId)
    }

    private fun listPad(
        device: UsbDevice,
        pad: ClaimedPad,
        routedFrameworkId: Int?,
    ) {
        registry.addUsbSynthetic(
            deviceId = pad.syntheticId,
            name = host.friendlyName(device),
            descriptor = routedFrameworkId?.let { registry.devices.value[it]?.descriptor }.orEmpty(),
            hasGyro = native.modelHasImu(device.vendorId, device.productId),
            pollRateHz = pad.pollRateHz,
            vendorId = device.vendorId,
            productId = device.productId,
        )
        routedFrameworkId?.let { stores.lightBar.migrate(it.toString(), pad.syntheticId.toString()) }
        connectionHubProvider.get().bindClaimedSynthetic(routedFrameworkId?.toString(), pad.syntheticId.toString())
        routedFrameworkId?.let { registry.forgetSupersededFramework(it) }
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
        host.updateController(key) { c -> c.copy(connId = connId, type = type) }
        registry.setUsbSyntheticTransitioning(syntheticId, true)
    }

    private companion object {
        const val TAG = "UsbDirectClaimBridge"
    }
}
