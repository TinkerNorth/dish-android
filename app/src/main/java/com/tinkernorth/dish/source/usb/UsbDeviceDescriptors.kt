// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.util.Log
import com.tinkernorth.dish.source.store.UsbDefaultPath
import com.tinkernorth.dish.source.store.UsbInputPreferences

// An explicit stored pick always wins; absent one, auto-Direct only when Settings allow Direct +
// auto-claim and the model is a verified fast-lane pad that has not just failed to claim.
internal fun resolvePathChoice(
    stored: PathChoice?,
    isFastLaneModel: Boolean,
    priorFailure: DirectClaimFailure?,
    prefs: UsbInputPreferences = UsbInputPreferences(),
): PathChoice {
    if (stored != null) return stored
    val autoDirectAllowed = prefs.defaultPath == UsbDefaultPath.DIRECT && prefs.autoClaim
    val eligibleModel = isFastLaneModel && priorFailure == null
    return if (autoDirectAllowed && eligibleModel) PathChoice.Direct else PathChoice.Standard
}

internal const val FULL_SPEED_MAX_PACKET = 64

internal fun isGamepadShaped(device: UsbDevice): Boolean = findInterruptInPair(device) != null

internal fun claimTargetsOf(device: UsbDevice): List<ClaimTarget> {
    val withEndpoints = interruptInPairs(device)
    val candidates =
        withEndpoints.map { (intf, _, _) ->
            UsbInterfaceCandidate(intf.id, UsbInterfaceFacts(intf.interfaceClass, intf.interfaceSubclass, intf.interfaceProtocol))
        }
    return interfacesToClaim(device.vendorId, device.productId, candidates)
        .map { withEndpoints[it] }
        .map { (intf, epIn, epOut) -> ClaimTarget(intf, epIn, epOut) }
}

// Ranked, not first-match: a composite 360 pad's audio/security interfaces also carry an interrupt-IN.
internal fun findInterruptInPair(device: UsbDevice): Triple<UsbInterface, UsbEndpoint, UsbEndpoint?>? {
    val withEndpoints = interruptInPairs(device)
    val candidates =
        withEndpoints.map { (intf, _, _) ->
            UsbInterfaceCandidate(intf.id, UsbInterfaceFacts(intf.interfaceClass, intf.interfaceSubclass, intf.interfaceProtocol))
        }
    val picked = pickGameInterface(device.vendorId, device.productId, candidates) ?: return null
    return withEndpoints[picked]
}

internal fun hardwareFactsOf(
    device: UsbDevice,
    pair: Triple<UsbInterface, UsbEndpoint, UsbEndpoint?>?,
): UsbHardwareFacts =
    UsbHardwareFacts(
        vendorId = device.vendorId,
        productId = device.productId,
        bcdDevice = bcdFromReleaseString(device.version),
        product = readDeviceString(device::getProductName),
        manufacturer = readDeviceString(device::getManufacturerName),
        interfaces =
            (0 until device.interfaceCount).map { idx ->
                val intf = device.getInterface(idx)
                UsbInterfaceSummary(intf.id, intf.interfaceClass, intf.interfaceSubclass, intf.interfaceProtocol)
            },
        endpointIn = pair?.second?.address,
        endpointOut = pair?.third?.address,
    )

internal fun Int.toHex4(): String = "%04x".format(this and 0xFFFF)

internal fun modelOf(device: UsbDevice): String = "${device.vendorId.toHex4()}:${device.productId.toHex4()}"

private fun interruptInOutOf(intf: UsbInterface): Pair<UsbEndpoint, UsbEndpoint?>? {
    var epIn: UsbEndpoint? = null
    var epOut: UsbEndpoint? = null
    for (e in 0 until intf.endpointCount) {
        val ep = intf.getEndpoint(e)
        if (ep.type != UsbConstants.USB_ENDPOINT_XFER_INT) continue
        if (ep.direction == UsbConstants.USB_DIR_IN && epIn == null) epIn = ep
        if (ep.direction == UsbConstants.USB_DIR_OUT && epOut == null) epOut = ep
    }
    return epIn?.let { it to epOut }
}

private fun interruptInPairs(device: UsbDevice): List<Triple<UsbInterface, UsbEndpoint, UsbEndpoint?>> =
    (0 until device.interfaceCount)
        .map(device::getInterface)
        .mapNotNull { intf -> interruptInOutOf(intf)?.let { Triple(intf, it.first, it.second) } }

private fun readDeviceString(read: () -> String?): String? =
    try {
        read()?.takeIf { it.isNotBlank() }
    } catch (e: SecurityException) {
        Log.i("UsbGamepadManager", "a USB device string needs a grant first", e)
        null
    }
