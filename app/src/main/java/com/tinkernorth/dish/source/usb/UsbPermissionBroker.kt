// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.notification.DishNotifications
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal interface UsbBroadcastCallbacks {
    fun onUsbAttached(device: UsbDevice)

    fun onUsbDetached(device: UsbDevice)

    fun onUsbPermissionResult(
        device: UsbDevice,
        granted: Boolean,
    )
}

/**
 * Registers the Android USB attach/detach/permission broadcast receiver, issues system USB
 * permission prompts, and posts user-facing Direct-USB transition notices for [UsbGamepadManager].
 */
internal class UsbPermissionBroker(
    private val context: Context,
    private val usbManager: UsbManager?,
    private val notifications: DishNotifications,
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher,
    private val callbacks: UsbBroadcastCallbacks,
) {
    private val receiver = UsbSystemBroadcastReceiver()

    fun register() {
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
    }

    fun requestPermission(device: UsbDevice) {
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val flags = usbPermissionIntentFlags(Build.VERSION.SDK_INT)
        val pending = PendingIntent.getBroadcast(context, device.deviceId, intent, flags)
        scope.launch(mainDispatcher) { usbManager?.requestPermission(device, pending) }
    }

    fun notify(
        controller: UsbController,
        notice: UsbNotice,
    ) {
        val titleRes =
            when (notice) {
                UsbNotice.SwitchToDirectFailed -> R.string.direct_failed
                UsbNotice.NeedsReplug -> R.string.direct_restore_failed
                UsbNotice.RolledBackToDirect -> R.string.direct_revert_to_direct
                UsbNotice.RestoreFailed -> R.string.direct_restore_failed
            }
        val body = if (notice == UsbNotice.SwitchToDirectFailed) controller.failure?.let(::directFailureText) else null
        notifications.warn(
            glyph = R.drawable.ic_gamepad,
            title = context.getString(titleRes, controller.name),
            body = body,
            key = "direct-result:${controller.vendorId.toHex4()}:${controller.productId.toHex4()}",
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

    private inner class UsbSystemBroadcastReceiver : BroadcastReceiver() {
        override fun onReceive(
            ctx: Context,
            intent: Intent,
        ) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> callbacks.onUsbAttached(device)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> callbacks.onUsbDetached(device)
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    callbacks.onUsbPermissionResult(device, granted)
                }
            }
        }
    }

    private companion object {
        const val ACTION_USB_PERMISSION = "com.tinkernorth.dish.USB_PERMISSION"
    }
}
