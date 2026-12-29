// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.usb

import android.hardware.usb.UsbDevice
import android.util.Log
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Provider

internal interface UsbReceiverSlotHost {
    fun deviceFor(key: UsbUnitKey): UsbDevice?

    fun friendlyName(device: UsbDevice): String

    fun bindTo(
        deviceId: Int,
        connId: String?,
        type: Int?,
    )

    fun publishSlotPads(
        key: UsbUnitKey,
        pads: List<Int>,
    )
}

// Polls wireless USB receiver slots (Xbox 360 wireless receiver, etc.) and lists/unlists
// synthetic pads as individual controllers link and unlink from the receiver.
internal class UsbReceiverSlotTracker(
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher,
    private val native: PhysicalInputNative,
    private val registry: PhysicalGamepadRegistry,
    private val connectionHubProvider: Provider<ConnectionCoordinator>,
    private val host: UsbReceiverSlotHost,
) {
    private val receiverSlots = HashMap<UsbUnitKey, List<ReceiverSlot>>()
    private var slotLinks: Job? = null

    fun isReceiver(key: UsbUnitKey): Boolean = receiverSlots.containsKey(key)

    // A receiver's slots are claimed to listen: each is a pad only while its controller is connected.
    fun listenOnSlots(
        key: UsbUnitKey,
        pads: List<ClaimedPad>,
    ) {
        receiverSlots[key] = pads.map { ReceiverSlot(it.intf.id, it.syntheticId, it.pollRateHz) }
        followSlotLinksOf(key)
        watchSlotLinks()
    }

    // The receiver's claim is over: every slot's pad comes off the list.
    fun unlistReceiver(key: UsbUnitKey) {
        val slots = receiverSlots.remove(key) ?: return
        slots.filter { it.listed }.forEach { registry.removeUsbSynthetic(it.syntheticId) }
        host.publishSlotPads(key, emptyList())
        if (receiverSlots.isNotEmpty()) return
        slotLinks?.cancel()
        slotLinks = null
    }

    private fun watchSlotLinks() {
        if (slotLinks != null) return
        slotLinks =
            scope.launch {
                while (true) {
                    delay(RECEIVER_LINK_POLL_MS)
                    withContext(mainDispatcher) { receiverSlots.keys.toList().forEach(::followSlotLinksOf) }
                }
            }
    }

    private fun followSlotLinksOf(key: UsbUnitKey) {
        val slots = receiverSlots[key] ?: return
        val device = host.deviceFor(key) ?: return
        val linked = slots.map { it.syntheticId }.filter(native::isUsbPadLinked).toSet()
        val follow = followSlotLinks(slots, linked, heldBindingsOf(slots))
        if (follow.effects.isEmpty()) return
        receiverSlots[key] = follow.slots
        follow.effects.forEach { applySlotEffect(device, it) }
        host.publishSlotPads(key, follow.slots.filter { it.listed }.map { it.syntheticId })
    }

    private fun heldBindingsOf(slots: List<ReceiverSlot>): Map<Int, HeldBinding> {
        val hub = connectionHubProvider.get()
        val bound = hub.bindings.value
        val types = hub.satTypes.value
        return slots
            .filter { it.listed }
            .mapNotNull { slot -> heldBindingOf(slot.syntheticId, bound, types) }
            .toMap()
    }

    private fun heldBindingOf(
        syntheticId: Int,
        bound: Map<String, String>,
        types: Map<Pair<String, String>, Int>,
    ): Pair<Int, HeldBinding>? {
        val slotId = syntheticId.toString()
        val connId = bound[slotId] ?: return null
        return syntheticId to HeldBinding(connId, types[connId to slotId])
    }

    private fun applySlotEffect(
        device: UsbDevice,
        effect: SlotEffect,
    ) {
        when (effect) {
            is SlotEffect.ListPad -> listSlotPad(device, effect.slot)
            is SlotEffect.UnlistPad -> unlistSlotPad(device, effect.slot)
        }
    }

    private fun listSlotPad(
        device: UsbDevice,
        slot: ReceiverSlot,
    ) {
        Log.i(TAG, "${modelOf(device)} slot ${slot.interfaceNumber} connected → dev=${slot.syntheticId}")
        registry.addUsbSynthetic(
            deviceId = slot.syntheticId,
            name = host.friendlyName(device),
            hasGyro = native.modelHasImu(device.vendorId, device.productId),
            pollRateHz = slot.pollRateHz,
            vendorId = device.vendorId,
            productId = device.productId,
            isReceiverSlot = true,
        )
        bindSlotPad(slot)
    }

    // Bound as it left, or the way a new claim is.
    private fun bindSlotPad(slot: ReceiverSlot) {
        val held = slot.heldBinding
        if (held == null) {
            connectionHubProvider.get().bindClaimedSynthetic(null, slot.syntheticId.toString())
        } else {
            host.bindTo(slot.syntheticId, held.connectionId, held.type)
        }
    }

    private fun unlistSlotPad(
        device: UsbDevice,
        slot: ReceiverSlot,
    ) {
        Log.i(TAG, "${modelOf(device)} slot ${slot.interfaceNumber} left → dev=${slot.syntheticId}")
        registry.removeUsbSynthetic(slot.syntheticId)
    }

    private companion object {
        const val TAG = "UsbGamepadManager"
    }
}
