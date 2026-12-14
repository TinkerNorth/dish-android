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
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.source.bluetooth.BluetoothDeviceScanner
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.ui.common.openBluetoothSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shared Bluetooth Host pairing & prerequisite actions used by both `MainActivity` (in-shell
 * Connections) and `ConnectionsActivity`. Must be constructed during `onCreate` before `STARTED`
 * because it registers Activity Result launchers.
 */
internal class BluetoothHostPairingFlow(
    private val activity: ComponentActivity,
    private val btRegistry: BluetoothGamepadRegistry,
    private val btScanner: BluetoothDeviceScanner,
    private val btPermissionState: BluetoothPermissionStateObserver,
    private val notifications: DishNotifications,
) : BluetoothPickerCallbacks {
    private var pendingBtRegistration: PendingBtRegistration? = null
    private var addAfterPermission = false
    private var discoverabilityExpiryJob: Job? = null
    private var discoverableCallback: ((granted: Boolean, durationSec: Int) -> Unit)? = null

    private val btPermissionLauncher =
        activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onBtPermissionResult() }

    private val btDiscoverableLauncher =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::onDiscoverableResult)

    fun startAddBluetoothHost() = requestPermissions(continueToAdd = true)

    fun requestPermissions(continueToAdd: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val needed =
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
                    .filter { ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED }
            if (needed.isNotEmpty()) {
                addAfterPermission = continueToAdd
                btPermissionLauncher.launch(needed.toTypedArray())
                return
            }
        }
        if (continueToAdd) showProfilePicker()
    }

    fun handleBlockerAction(
        blockerId: String,
        blockerFeed: ConnectionsBlockerFeed,
    ) {
        when {
            blockerId == BLOCKER_NETWORK_NONE || blockerId == BLOCKER_NETWORK_CELLULAR -> openWifiSettings()
            blockerId == BLOCKER_BT_PERMISSION -> requestPermissions(continueToAdd = false)
            blockerId == BLOCKER_BT_ADAPTER_OFF -> requestEnableBt()
            blockerId.startsWith(BLOCKER_BT_STALE_PREFIX) ->
                blockerFeed.staleBtMacForBlocker(blockerId)?.let(::openBluetoothDeviceDetails)
                    ?: activity.openBluetoothSettings()
            else -> Unit
        }
    }

    fun openAppDetailsSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { data = "package:${activity.packageName}".toUri() }
        runCatching { activity.startActivity(intent) }.onFailure { activity.startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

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

    private fun onBtPermissionResult() {
        btPermissionState.refresh()
        val continueToAdd = addAfterPermission
        addAfterPermission = false
        if (continueToAdd && !btPermissionState.state.value.connectMissing) showProfilePicker()
    }

    private fun onDiscoverableResult(result: ActivityResult) {
        val granted = result.resultCode != Activity.RESULT_CANCELED
        val durationSec = if (result.resultCode > 0) result.resultCode else DISCOVERABLE_SECONDS
        val callback = discoverableCallback
        discoverableCallback = null
        if (callback != null) {
            callback(granted, durationSec)
            return
        }
        val pending = pendingBtRegistration
        pendingBtRegistration = null
        if (!granted || pending == null) {
            btRegistry.stopAll()
            return
        }
        btRegistry.start(pending.tempId, pending.profile, pending.autoConnectMac)
        armDiscoverabilityExpiryTimer(pending.tempId)
    }

    private fun showProfilePicker() {
        val profiles = GamepadProfile.entries
        val names = profiles.map { it.profileName }.toTypedArray()
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.dialog_controller_profile_title)
            .setItems(names) { _, which -> onBtProfileChosen(profiles[which]) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun onBtProfileChosen(profile: GamepadProfile) {
        val tempId = "bt-pending-${System.currentTimeMillis()}"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            pendingBtRegistration = PendingBtRegistration(tempId, profile, null)
            launchDiscoverableIntent()
            return
        }
        requestDiscoverable { granted, durationSec -> onPickerDiscoverable(profile, tempId, granted, durationSec) }
    }

    private fun onPickerDiscoverable(
        profile: GamepadProfile,
        tempId: String,
        granted: Boolean,
        durationSec: Int,
    ) {
        val untilMs =
            if (granted) {
                btRegistry.start(tempId, profile, autoConnectMac = null)
                armDiscoverabilityExpiryTimer(tempId)
                System.currentTimeMillis() + durationSec * MS_PER_SECOND
            } else {
                null
            }
        BluetoothDevicePickerSession(activity, btRegistry, btScanner, btPermissionState, this, profile, tempId, untilMs).show()
    }

    override fun requestDiscoverable(onResult: (granted: Boolean, durationSec: Int) -> Unit) {
        discoverableCallback = onResult
        launchDiscoverableIntent()
    }

    private fun launchDiscoverableIntent() {
        val intent =
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
            }
        btDiscoverableLauncher.launch(intent)
    }

    override fun armDiscoverabilityExpiryTimer(connId: String) {
        discoverabilityExpiryJob?.cancel()
        discoverabilityExpiryJob =
            activity.lifecycleScope.launch {
                delay(DISCOVERABLE_SECONDS * MS_PER_SECOND)
                val slots = btRegistry.states.value.values
                if (slots.any { it.connected }) return@launch
                notifications.warn(
                    glyph = R.drawable.ic_bluetooth_off,
                    title = activity.getString(R.string.notif_discoverability_expired_title),
                    body = activity.getString(R.string.notif_discoverability_expired_body),
                    key = "bt-discoverability-expired:$connId",
                )
            }
    }

    private companion object {
        const val TAG = "BluetoothHostPairing"
        const val DISCOVERABLE_SECONDS = 120
        const val MS_PER_SECOND = 1000L
        const val ACTION_BT_DEVICE_DETAILS = "android.settings.BLUETOOTH_DEVICE_DETAILS_SETTINGS"
        const val EXTRA_DEVICE_ADDRESS = "device_address"
    }
}
