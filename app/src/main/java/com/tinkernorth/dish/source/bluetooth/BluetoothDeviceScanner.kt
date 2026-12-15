// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.tinkernorth.dish.core.bestEffort
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

class BluetoothDeviceScanner(
    private val context: Context,
    private val adapterProvider: () -> BluetoothAdapter?,
) {
    @Immutable
    data class Device(
        val mac: String,
        val name: String?,
        val bonded: Boolean,
    )

    data class State(
        val devices: List<Device> = emptyList(),
        val scanning: Boolean = false,
    )

    sealed interface BondEvent {
        val mac: String

        data class Bonded(
            override val mac: String,
        ) : BondEvent

        data class Failed(
            override val mac: String,
        ) : BondEvent
    }

    private val lock = Any()
    private val byMac = LinkedHashMap<String, Device>()
    private var receiver: BroadcastReceiver? = null
    private var bondReceiver: BroadcastReceiver? = null
    private var bondingMac: String? = null

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _bondEvents = MutableSharedFlow<BondEvent>(extraBufferCapacity = BOND_EVENT_BUFFER)
    val bondEvents: SharedFlow<BondEvent> = _bondEvents.asSharedFlow()

    fun start(canScan: Boolean) {
        synchronized(lock) {
            teardownLocked()
            byMac.clear()
            seedBondedLocked()
            if (!canScan) {
                emitLocked(scanning = false)
                return
            }
            val rx = registerReceiverLocked()
            val started = startDiscovery()
            if (started) {
                receiver = rx
            } else {
                bestEffort { context.unregisterReceiver(rx) }
                receiver = null
            }
            emitLocked(scanning = started)
        }
    }

    fun stop() {
        synchronized(lock) {
            teardownLocked()
            teardownBondReceiverLocked()
            byMac.clear()
            emitLocked(scanning = false)
        }
    }

    fun createBond(mac: String): Boolean {
        val alreadyBonded: Boolean
        val started: Boolean
        synchronized(lock) {
            teardownBondReceiverLocked()
            val adapter = adapterProvider() ?: return false
            cancelDiscovery()
            val device = remoteDeviceLocked(adapter, mac) ?: return false
            alreadyBonded = isDeviceBonded(device)
            if (alreadyBonded) {
                started = true
            } else {
                val rx = registerBondReceiverLocked()
                started = invokeCreateBond(device)
                if (started) {
                    bondReceiver = rx
                    bondingMac = mac
                } else {
                    bestEffort { context.unregisterReceiver(rx) }
                }
            }
        }
        if (alreadyBonded) _bondEvents.tryEmit(BondEvent.Bonded(mac))
        return started
    }

    private fun teardownLocked() {
        receiver?.let { rx -> runCatching { context.unregisterReceiver(rx) } }
        receiver = null
        cancelDiscovery()
    }

    private fun teardownBondReceiverLocked() {
        bondReceiver?.let { rx -> runCatching { context.unregisterReceiver(rx) } }
        bondReceiver = null
        bondingMac = null
    }

    private fun remoteDeviceLocked(
        adapter: BluetoothAdapter,
        mac: String,
    ): BluetoothDevice? =
        try {
            adapter.getRemoteDevice(mac)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "invalid Bluetooth address $mac: ${e.message}")
            null
        }

    private fun isDeviceBonded(device: BluetoothDevice): Boolean =
        try {
            device.bondState == BluetoothDevice.BOND_BONDED
        } catch (e: SecurityException) {
            Log.w(TAG, "bondState unavailable without BLUETOOTH_CONNECT: ${e.message}")
            false
        }

    private fun invokeCreateBond(device: BluetoothDevice): Boolean =
        try {
            device.createBond()
        } catch (e: SecurityException) {
            Log.w(TAG, "createBond unavailable without BLUETOOTH_CONNECT: ${e.message}")
            false
        }

    // The caller decides whether scanning is allowed; the reads below still answer a revoked
    // grant with what they can (no bonded seed, no name, no scan) instead of an exception.
    private fun seedBondedLocked() {
        val adapter = adapterProvider() ?: return
        val bonded =
            try {
                adapter.bondedDevices
            } catch (e: SecurityException) {
                Log.w(TAG, "bonded devices unavailable without BLUETOOTH_CONNECT: ${e.message}")
                null
            } ?: return
        for (device in bonded) {
            val mac = device.address ?: continue
            byMac[mac] = Device(mac, nameOf(device), bonded = true)
        }
    }

    private fun nameOf(device: BluetoothDevice): String? =
        try {
            device.name
        } catch (e: SecurityException) {
            Log.w(TAG, "device name unavailable without BLUETOOTH_CONNECT: ${e.message}")
            null
        }

    private fun startDiscovery(): Boolean {
        val adapter = adapterProvider() ?: return false
        return try {
            adapter.startDiscovery()
        } catch (e: SecurityException) {
            Log.w(TAG, "discovery unavailable without BLUETOOTH_SCAN: ${e.message}")
            false
        }
    }

    private fun cancelDiscovery() {
        val adapter = adapterProvider() ?: return
        try {
            adapter.cancelDiscovery()
        } catch (e: SecurityException) {
            // Nothing of ours is scanning without the grant, so there is nothing to cancel.
            Log.d(TAG, "cancelDiscovery without BLUETOOTH_SCAN: ${e.message}")
        }
    }

    private inner class DiscoveryReceiver : BroadcastReceiver() {
        override fun onReceive(
            ctx: Context,
            intent: Intent,
        ) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> onFound(intent)
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> onDiscoveryFinished()
            }
        }
    }

    private inner class BondReceiver : BroadcastReceiver() {
        override fun onReceive(
            ctx: Context,
            intent: Intent,
        ) {
            if (intent.action == BluetoothDevice.ACTION_BOND_STATE_CHANGED) {
                onBondStateChanged(intent)
            }
        }
    }

    private fun registerReceiverLocked(): BroadcastReceiver {
        val filter =
            IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            }
        val rx = DiscoveryReceiver()
        ContextCompat.registerReceiver(context, rx, filter, ContextCompat.RECEIVER_EXPORTED)
        return rx
    }

    private fun registerBondReceiverLocked(): BroadcastReceiver {
        val rx = BondReceiver()
        ContextCompat.registerReceiver(
            context,
            rx,
            IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        return rx
    }

    private fun onBondStateChanged(intent: Intent) {
        val mac = intentDevice(intent)?.address ?: return
        val nextState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
        val event =
            synchronized(lock) {
                val expectedMac = bondingMac
                if (expectedMac == null || !expectedMac.equals(mac, ignoreCase = true) || bondReceiver == null) {
                    null
                } else {
                    resolveBondTransitionLocked(mac, nextState)
                }
            }
        if (event != null) _bondEvents.tryEmit(event)
    }

    private fun resolveBondTransitionLocked(
        mac: String,
        nextState: Int,
    ): BondEvent? =
        when (nextState) {
            BluetoothDevice.BOND_BONDED -> {
                byMac[mac]?.let { existing -> byMac[mac] = existing.copy(bonded = true) }
                teardownBondReceiverLocked()
                BondEvent.Bonded(mac)
            }
            BluetoothDevice.BOND_NONE -> {
                teardownBondReceiverLocked()
                BondEvent.Failed(mac)
            }
            else -> null
        }

    private fun onFound(intent: Intent) {
        val device = intentDevice(intent) ?: return
        val mac = device.address ?: return
        val name = nameOf(device)
        synchronized(lock) {
            if (receiver == null) return
            // Bonded entries already carry the richer paired label; don't downgrade them.
            if (byMac[mac]?.bonded == true) return
            byMac[mac] = Device(mac, name, bonded = false)
            emitLocked(scanning = true)
        }
    }

    private fun onDiscoveryFinished() {
        synchronized(lock) {
            if (receiver == null) return
            emitLocked(scanning = false)
        }
    }

    private fun emitLocked(scanning: Boolean) {
        val ordered =
            byMac.values.sortedWith(
                compareByDescending<Device> { it.bonded }.thenBy { it.name ?: it.mac },
            )
        _state.value = State(ordered, scanning)
    }

    private fun intentDevice(intent: Intent): BluetoothDevice? =
        IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)

    private companion object {
        const val TAG = "BluetoothDeviceScanner"
        const val BOND_EVENT_BUFFER = 4
    }
}
