// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.ui.common.openBluetoothSettings
import com.tinkernorth.dish.ui.common.openDishAppDetailsSettings

/**
 * Activity Result & system Settings bridge for Bluetooth host pairing and prerequisite blockers.
 * Registered during `onCreate` before `STARTED`; holds zero UI dialogs or pairing session state.
 */
internal class BluetoothHostPairingFlow(
    private val activity: ComponentActivity,
    private val btPermissionState: BluetoothPermissionStateObserver,
    private val onPermissionUpdated: (shouldShowRationale: Boolean) -> Unit,
    private val onDiscoverableUpdated: (granted: Boolean, durationSec: Int) -> Unit,
) {
    private val btPermissionLauncher =
        activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            btPermissionState.refresh()
            onPermissionUpdated(shouldShowBtRationale())
        }

    private val btDiscoverableLauncher =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::onDiscoverableResult)

    fun handleEvent(event: BluetoothHostPairingEvent) {
        when (event) {
            is BluetoothHostPairingEvent.RequestDiscoverable -> launchDiscoverableIntent(event.durationSec)
            BluetoothHostPairingEvent.RequestEnableBluetooth -> requestEnableBt()
            BluetoothHostPairingEvent.RequestPermissions -> requestPermissions()
            BluetoothHostPairingEvent.OpenAppSettings -> openAppDetailsSettings()
            BluetoothHostPairingEvent.OpenBluetoothSettings -> activity.openBluetoothSettings()
        }
    }

    fun requestPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val needed =
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
                    .filter { ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED }
            if (needed.isNotEmpty()) {
                btPermissionLauncher.launch(needed.toTypedArray())
                return
            }
        }
        btPermissionState.refresh()
        onPermissionUpdated(shouldShowBtRationale())
    }

    fun shouldShowBtRationale(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.BLUETOOTH_CONNECT) ||
            ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.BLUETOOTH_SCAN)
    }

    fun handleBlockerAction(
        blockerId: String,
        blockerFeed: ConnectionsBlockerFeed,
    ) {
        when {
            blockerId == BLOCKER_NETWORK_NONE || blockerId == BLOCKER_NETWORK_CELLULAR -> openWifiSettings()
            blockerId == BLOCKER_BT_PERMISSION -> requestPermissions()
            blockerId == BLOCKER_BT_ADAPTER_OFF -> requestEnableBt()
            blockerId.startsWith(BLOCKER_BT_STALE_PREFIX) ->
                blockerFeed.staleBtMacForBlocker(blockerId)?.let(::openBluetoothDeviceDetails)
                    ?: activity.openBluetoothSettings()
            else -> Unit
        }
    }

    fun openAppDetailsSettings() = activity.openDishAppDetailsSettings()

    fun requestEnableBt() {
        try {
            activity.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        } catch (e: SecurityException) {
            Log.w(TAG, "enable request refused: ${e.message}")
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "no activity for Bluetooth enable: ${e.message}")
        }
        activity.openBluetoothSettings()
    }

    fun openWifiSettings() {
        bestEffort { activity.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
    }

    fun openBluetoothDeviceDetails(mac: String) {
        val fallback = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            activity.startActivity(fallback)
            return
        }
        val deepLink =
            Intent(ACTION_BT_DEVICE_DETAILS).apply {
                putExtra(EXTRA_DEVICE_ADDRESS, mac)
                data = "bt-mac:$mac".toUri()
            }
        runCatching { activity.startActivity(deepLink) }.onFailure { activity.startActivity(fallback) }
    }

    private fun launchDiscoverableIntent(durationSec: Int) {
        val intent =
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, durationSec)
            }
        runCatching { btDiscoverableLauncher.launch(intent) }
            .onFailure { err ->
                Log.w(TAG, "discoverable request unavailable: ${err.message}")
                onDiscoverableUpdated(false, 0)
            }
    }

    private fun onDiscoverableResult(result: ActivityResult) {
        val granted = result.resultCode != Activity.RESULT_CANCELED
        val durationSec = if (result.resultCode > 0) result.resultCode else DEFAULT_DISCOVERABLE_SECONDS
        onDiscoverableUpdated(granted, durationSec)
    }

    private companion object {
        const val TAG = "BluetoothHostPairing"
        const val DEFAULT_DISCOVERABLE_SECONDS = 120
        const val ACTION_BT_DEVICE_DETAILS = "android.settings.BLUETOOTH_DEVICE_DETAILS_SETTINGS"
        const val EXTRA_DEVICE_ADDRESS = "device_address"
    }
}
