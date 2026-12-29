// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.jni

/**
 * The HID interface a USB Direct claim hands to native: the interface number the app
 * claimed, its interrupt endpoints, and the class triple usb_parsers.cpp classifies the
 * pad by.
 *
 * [endpointOut] is 0 for a pad with no OUT endpoint. [receiverSlot] is one slot of a
 * wireless receiver, claimed to listen for the controller paired to it.
 */
data class UsbInterfaceClaim(
    val interfaceNumber: Int,
    val endpointIn: Int,
    val endpointInMaxPacket: Int,
    val endpointOut: Int,
    val interfaceClass: Int,
    val interfaceSubclass: Int,
    val interfaceProtocol: Int,
    val receiverSlot: Boolean,
) {
    // Packed field order mirrored by UsbDirectNative_attachUsbDevice in physical_usb_jni.cpp.
    internal fun toNativeFields(): IntArray =
        intArrayOf(
            interfaceNumber,
            endpointIn,
            endpointInMaxPacket,
            endpointOut,
            interfaceClass,
            interfaceSubclass,
            interfaceProtocol,
            if (receiverSlot) 1 else 0,
        )
}
