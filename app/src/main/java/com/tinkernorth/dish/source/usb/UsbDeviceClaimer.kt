// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.jni.UsbInterfaceClaim

// One interface a claim holds, and the pad native attached it as.
internal data class ClaimedPad(
    val intf: UsbInterface,
    val syntheticId: Int,
    val pollRateHz: Int,
)

internal data class ClaimedConn(
    val connection: UsbDeviceConnection,
    val pads: List<ClaimedPad>,
)

internal sealed interface ClaimOutcome {
    data class Ok(
        val syntheticId: Int,
    ) : ClaimOutcome

    data class Fail(
        val reason: DirectClaimFailure,
        val frameworkStolen: Boolean,
    ) : ClaimOutcome
}

// The open+claim step's answer: a connection that holds the interface, or why not.
internal sealed interface OpenedUsb {
    data class Ready(
        val connection: UsbDeviceConnection,
    ) : OpenedUsb

    data class Refused(
        val outcome: ClaimOutcome.Fail,
    ) : OpenedUsb
}

// The endpoints of an interface a claim targets, as claimTargetsOf picked them.
internal class ClaimTarget(
    val intf: UsbInterface,
    val epIn: UsbEndpoint,
    val epOut: UsbEndpoint?,
)

// Opens a USB device, claims its game interfaces atomically, and attaches them to native.
internal class UsbDeviceClaimer(
    private val native: PhysicalInputNative,
) {
    fun openAndClaim(
        usb: UsbManager,
        device: UsbDevice,
        interfaces: List<UsbInterface>,
    ): OpenedUsb {
        val conn =
            try {
                usb.openDevice(device)
            } catch (e: SecurityException) {
                Log.w(TAG, "openDevice denied for ${modelOf(device)}", e)
                return OpenedUsb.Refused(ClaimOutcome.Fail(DirectClaimFailure.PermissionDenied, frameworkStolen = false))
            } ?: return OpenedUsb.Refused(ClaimOutcome.Fail(DirectClaimFailure.Busy, frameworkStolen = false))
        if (!claimAll(conn, interfaces)) {
            conn.close()
            return OpenedUsb.Refused(ClaimOutcome.Fail(DirectClaimFailure.Busy, frameworkStolen = false))
        }
        return OpenedUsb.Ready(conn)
    }

    // All of them or none: a refused interface hands back the ones claimed before it.
    private fun claimAll(
        conn: UsbDeviceConnection,
        interfaces: List<UsbInterface>,
    ): Boolean {
        val claimed = interfaces.takeWhile { conn.claimInterface(it, true) }
        val allClaimed = claimed.size == interfaces.size
        if (!allClaimed) bestEffort { claimed.forEach { conn.releaseInterface(it) } }
        return allClaimed
    }

    // Each target under a synthetic id of its own, or none: a refused one detaches those before it.
    fun attachAll(
        device: UsbDevice,
        conn: UsbDeviceConnection,
        targets: List<ClaimTarget>,
        receiver: Boolean,
    ): List<ClaimedPad>? {
        val pads =
            targets
                .asSequence()
                .map { attachTarget(device, conn, it, receiver) }
                .takeWhile { it != null }
                .filterNotNull()
                .toList()
        val allAttached = pads.size == targets.size
        if (allAttached) return pads
        pads.forEach { native.detachUsbDevice(it.syntheticId) }
        return null
    }

    // Null when native refused the interface.
    private fun attachTarget(
        device: UsbDevice,
        conn: UsbDeviceConnection,
        target: ClaimTarget,
        receiverSlot: Boolean,
    ): ClaimedPad? {
        val intf = target.intf
        val epIn = target.epIn
        val synthetic =
            native.attachUsbDevice(
                fd = conn.fileDescriptor,
                vendorId = device.vendorId,
                productId = device.productId,
                claim =
                    UsbInterfaceClaim(
                        interfaceNumber = intf.id,
                        endpointIn = epIn.address,
                        endpointInMaxPacket = epIn.maxPacketSize,
                        endpointOut = target.epOut?.address ?: 0,
                        interfaceClass = intf.interfaceClass,
                        interfaceSubclass = intf.interfaceSubclass,
                        interfaceProtocol = intf.interfaceProtocol,
                        receiverSlot = receiverSlot,
                    ),
            )
        if (synthetic == 0) return null
        return ClaimedPad(intf, synthetic, computeUsbPollRateHz(epIn.interval, epIn.maxPacketSize))
    }

    private companion object {
        const val TAG = "UsbGamepadManager"
    }
}
