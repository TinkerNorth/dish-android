// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.source.bluetooth.BluetoothDeviceScanner
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.ui.common.openBluetoothSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val BT_PICKER_MS_PER_SECOND = 1000L
private const val BT_PICKER_COUNTDOWN_TICK_MS = 500L

internal data class PendingBtRegistration(
    val tempId: String,
    val profile: GamepadProfile,
    val autoConnectMac: String? = null,
)

internal interface BluetoothPickerCallbacks {
    fun requestDiscoverable(onResult: (granted: Boolean, durationSec: Int) -> Unit)

    fun armDiscoverabilityExpiryTimer(connId: String)
}

internal class BluetoothDevicePickerSession(
    private val activity: AppCompatActivity,
    private val btRegistry: BluetoothGamepadRegistry,
    private val btScanner: BluetoothDeviceScanner,
    btPermissionState: BluetoothPermissionStateObserver,
    private val callbacks: BluetoothPickerCallbacks,
    private val profile: GamepadProfile,
    private val tempId: String,
    initialDiscoverableUntilMs: Long?,
) {
    // Inflated against the activity's content root so layout params resolve without attaching.
    private val view =
        activity.layoutInflater.inflate(
            R.layout.dialog_bt_device_picker,
            activity.findViewById<ViewGroup>(android.R.id.content),
            false,
        )
    private val container = view.findViewById<LinearLayout>(R.id.deviceContainer)
    private val progress = view.findViewById<TextView>(R.id.scanProgress)
    private val empty = view.findViewById<TextView>(R.id.deviceEmpty)
    private val discovery = hostDiscoveryFor(Build.VERSION.SDK_INT, btPermissionState.state.value)
    private var discoverableUntilMs = initialDiscoverableUntilMs

    // Hosts already linked before this attempt; a newly connected id means our host arrived.
    private var baselineConnected = connectedIds()

    private val dialog = pickerDialogBuilder().create()

    fun show() {
        showDiscoveryNote()
        val job =
            activity.lifecycleScope.launch {
                launch { collectScan() }
                launch { tickCountdown() }
                launch { dismissOnConnect() }
            }
        dialog.setOnDismissListener { job.cancel() }
        dialog.setOnShowListener { onWaitDialogShown() }
        dialog.show()
    }

    private fun pickerDialogBuilder(): MaterialAlertDialogBuilder {
        val builder =
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.dialog_bt_device_title)
                .setView(view)
                .setNeutralButton(R.string.bt_wait_for_host, null)
                .setNegativeButton(R.string.action_cancel, null)
        if (discovery.offersBluetoothSettings) builder.setPositiveButton(R.string.bt_open_bluetooth_settings, null)
        return builder
    }

    private fun showDiscoveryNote() {
        val note = view.findViewById<TextView>(R.id.scanNote)
        val text = hostDiscoveryNote(discovery)
        note.isVisible = text != null
        if (text != null) note.setText(text)
    }

    // The neutral and positive buttons are wired after show() so they can be pressed without
    // closing the dialog.
    private fun onWaitDialogShown() {
        refreshWaitButton()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { onWaitForHostClicked() }
        if (discovery.offersBluetoothSettings) {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { activity.openBluetoothSettings() }
        }
    }

    private fun connectedIds(): Set<String> =
        btRegistry.states.value
            .filterValues { it.connected }
            .keys

    private fun remainingSeconds(): Int = secondsLeft(discoverableUntilMs, System.currentTimeMillis())

    private fun refreshWaitButton() {
        val button = dialog.getButton(AlertDialog.BUTTON_NEUTRAL) ?: return
        if (remainingSeconds() > 0) {
            button.isEnabled = false
            button.text = activity.getString(R.string.bt_waiting_for_host_timer, remainingSeconds())
        } else {
            discoverableUntilMs = null
            button.isEnabled = true
            button.text = activity.getString(R.string.bt_wait_for_host)
        }
    }

    private fun beginRegistration(
        autoConnectMac: String?,
        durationSec: Int,
    ) {
        discoverableUntilMs = System.currentTimeMillis() + durationSec * BT_PICKER_MS_PER_SECOND
        btRegistry.start(tempId, profile, autoConnectMac)
        callbacks.armDiscoverabilityExpiryTimer(tempId)
        baselineConnected = connectedIds()
        refreshWaitButton()
    }

    private fun onWaitForHostClicked() {
        callbacks.requestDiscoverable(::onWaitDiscoverable)
    }

    private fun onWaitDiscoverable(
        granted: Boolean,
        durationSec: Int,
    ) {
        if (granted) beginRegistration(autoConnectMac = null, durationSec) else refreshWaitButton()
    }

    private fun onDevicePicked(mac: String) {
        if (remainingSeconds() > 0) {
            btRegistry.start(tempId, profile, mac)
            dialog.dismiss()
            return
        }
        callbacks.requestDiscoverable { granted, durationSec -> onDeviceDiscoverable(mac, granted, durationSec) }
    }

    private fun onDeviceDiscoverable(
        mac: String,
        granted: Boolean,
        durationSec: Int,
    ) {
        if (granted) {
            beginRegistration(mac, durationSec)
            dialog.dismiss()
        } else {
            refreshWaitButton()
        }
    }

    private suspend fun collectScan() {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            btScanner.start(discovery.scansInApp)
            try {
                btScanner.state.collect(::renderScan)
            } finally {
                btScanner.stop()
            }
        }
    }

    private fun renderScan(state: BluetoothDeviceScanner.State) {
        progress.visibility = if (state.scanning) View.VISIBLE else View.GONE
        empty.visibility = if (state.devices.isEmpty() && !state.scanning) View.VISIBLE else View.GONE
        renderDeviceRows(state.devices)
    }

    private fun renderDeviceRows(devices: List<BluetoothDeviceScanner.Device>) {
        container.removeAllViews()
        for (device in devices) {
            val row = activity.layoutInflater.inflate(R.layout.row_bt_device, container, false)
            row.findViewById<TextView>(R.id.tvDeviceName).text =
                device.name?.takeIf { it.isNotBlank() } ?: device.mac
            row.findViewById<TextView>(R.id.tvDeviceTag).setText(
                if (device.bonded) R.string.bt_device_tag_paired else R.string.bt_device_tag_available,
            )
            row.setOnClickListener { onDevicePicked(device.mac) }
            container.addView(row)
        }
    }

    private suspend fun tickCountdown() {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                refreshWaitButton()
                delay(BT_PICKER_COUNTDOWN_TICK_MS)
            }
        }
    }

    private suspend fun dismissOnConnect() {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            btRegistry.states.collect(::dismissIfNewConnection)
        }
    }

    private fun dismissIfNewConnection(states: Map<String, BluetoothGamepadRegistry.SlotState>) {
        val connectedNow = states.filterValues { it.connected }.keys
        if ((connectedNow - baselineConnected).isNotEmpty()) dialog.dismiss()
    }
}
