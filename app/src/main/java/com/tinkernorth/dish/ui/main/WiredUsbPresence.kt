// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbPhase

internal fun wiredUsbPresentFor(
    device: PhysicalGamepadRegistry.Device,
    usbControllers: Collection<UsbController>,
): Boolean {
    if (device.transport != Transport.Bluetooth || device.isUsbSynthetic) return false
    return usbControllers.any { unrepresentedUsbTwinOf(device, it) }
}

/**
 * Resolves an unambiguous live Standard-mode (or actively claiming) USB twin of the exact same
 * `(vendorId, productId)` for a framework device currently misclassified as [Transport.Bluetooth].
 * Rejects cross-PID same-vendor pads (e.g. BT DS4 vs USB DualSense) and multi-pad same-model
 * setups (e.g. BT Pad A alongside USB Pad B) so a Bluetooth pad can never steal another
 * controller's USB Direct claim.
 */
internal fun inlineDirectUsbTwinFor(
    device: PhysicalGamepadRegistry.Device,
    allDevices: Collection<PhysicalGamepadRegistry.Device>,
    usbControllers: Collection<UsbController>,
): UsbController? {
    if (device.transport != Transport.Bluetooth || device.isUsbSynthetic) return null
    if (device.vendorId == 0 || device.productId == 0) return null
    val sameModelCount = sameModelFrameworkCount(device, allDevices)
    return usbControllers.firstOrNull { controller ->
        isInlineDirectTwinOf(device, controller, sameModelCount)
    }
}

private fun isInlineDirectTwinOf(
    device: PhysicalGamepadRegistry.Device,
    controller: UsbController,
    sameModelCount: Int,
): Boolean {
    val eligiblePhase = controller.phase == UsbPhase.Routed || controller.phase == UsbPhase.Claiming
    if (!eligiblePhase || !controller.usbPresent || controller.syntheticId != null) return false
    return matchesFrameworkUsbOwner(device, controller, sameModelCount)
}

internal fun isAlreadyPromotedSameSlot(
    current: LogicalControllerIdentity?,
    slotId: String,
    device: PhysicalGamepadRegistry.Device,
): Boolean {
    if (current == null || current.slotId != slotId) return false
    return current.transport == Transport.Usb && device.transport == Transport.Bluetooth
}

internal fun hasLiveUsbModel(
    device: PhysicalGamepadRegistry.Device,
    allDevices: Collection<PhysicalGamepadRegistry.Device>,
    usbControllers: Collection<UsbController>,
): Boolean {
    if (device.isUsbSynthetic || device.vendorId == 0 || device.productId == 0) return false
    val sameModelCount = sameModelFrameworkCount(device, allDevices)
    return usbControllers.any { it.usbPresent && matchesFrameworkUsbOwner(device, it, sameModelCount) }
}

private fun sameModelFrameworkCount(
    device: PhysicalGamepadRegistry.Device,
    allDevices: Collection<PhysicalGamepadRegistry.Device>,
): Int =
    allDevices.count {
        !it.isUsbSynthetic &&
            it.vendorId == device.vendorId &&
            it.productId == device.productId
    }

private fun matchesFrameworkUsbOwner(
    device: PhysicalGamepadRegistry.Device,
    controller: UsbController,
    sameModelCount: Int,
): Boolean {
    if (controller.vendorId != device.vendorId || controller.productId != device.productId) return false
    return controller.frameworkId == device.id || (controller.frameworkId == null && sameModelCount == 1)
}

internal fun resolveRefreshedIdentity(
    current: LogicalControllerIdentity?,
    slotId: String,
    devices: Map<Int, PhysicalGamepadRegistry.Device>,
    usbControllers: Collection<UsbController>,
): LogicalControllerIdentity? {
    val dev = slotId.toIntOrNull()?.let(devices::get) ?: return current
    val keepPromotedUsb =
        isAlreadyPromotedSameSlot(current, slotId, dev) && hasLiveUsbModel(dev, devices.values, usbControllers)
    val hasInlineTwin = keepPromotedUsb || inlineDirectUsbTwinFor(dev, devices.values, usbControllers) != null
    return current?.refreshedWith(slotId, dev, hasInlineTwin) ?: identityForDevice(slotId, dev, hasInlineTwin)
}

private fun unrepresentedUsbTwinOf(
    device: PhysicalGamepadRegistry.Device,
    controller: UsbController,
): Boolean {
    if (controller.phase != UsbPhase.Routed || !controller.usbPresent || controller.syntheticId != null) return false
    if (controller.vendorId != device.vendorId) return false
    return controller.frameworkId == null || controller.frameworkId == device.id
}
