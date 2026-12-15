// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log

private const val TAG = "BluetoothSettings"

/** Opens the system Bluetooth settings where peripherals are paired. */
fun Activity.openBluetoothSettings() {
    try {
        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "no Bluetooth settings screen on this device: ${e.message}")
    } catch (e: SecurityException) {
        Log.w(TAG, "the Bluetooth settings screen refused the request: ${e.message}")
    }
}

/** Opens Android's app-details settings page for Dish so revoked permissions can be re-enabled. */
fun Activity.openDishAppDetailsSettings() {
    val uri = Uri.fromParts("package", packageName, null)
    try {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "no app settings screen on this device: ${e.message}")
    }
}
