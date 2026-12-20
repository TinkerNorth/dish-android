// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BluetoothConnectionsTest {
    private val context = mockk<Context>(relaxed = true)
    private val receiverSlot = slot<BroadcastReceiver>()
    private lateinit var connections: BluetoothConnections
    private var changes = 0

    @Before
    fun setUp() {
        mockkStatic(ContextCompat::class, IntentCompat::class)
        every {
            ContextCompat.registerReceiver(context, capture(receiverSlot), any(), ContextCompat.RECEIVER_EXPORTED)
        } returns null
        changes = 0
        connections = BluetoothConnections(context)
        connections.start { changes++ }
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    // The receiver reads the device through IntentCompat, so the compat entry point is what the
    // intent mock answers: the JVM stub cannot carry a real Parcelable extra.
    private fun aclEvent(
        action: String,
        deviceName: String?,
    ): Intent {
        val device = mockk<BluetoothDevice> { every { name } returns deviceName }
        val intent = mockk<Intent> { every { this@mockk.action } returns action }
        every { IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) } returns device
        return intent
    }

    private fun deliver(
        action: String,
        deviceName: String?,
    ) = receiverSlot.captured.onReceive(context, aclEvent(action, deviceName))

    // ACL broadcasts originate from com.android.bluetooth (BLUETOOTH_UID), so Android 14+ requires
    // RECEIVER_EXPORTED to receive them.
    @Test
    fun `the ACL receiver is registered exported for system Bluetooth broadcasts`() {
        verify(exactly = 1) {
            ContextCompat.registerReceiver(context, receiverSlot.captured, any(), ContextCompat.RECEIVER_EXPORTED)
        }
    }

    @Test
    fun `nothing is connected before any broadcast`() {
        assertFalse(connections.isConnected("Xbox Wireless Controller"))
    }

    @Test
    fun `a connected device matches by name ignoring case and surrounding space`() {
        deliver(BluetoothDevice.ACTION_ACL_CONNECTED, "Xbox Wireless Controller")

        assertTrue(connections.isConnected("xbox wireless controller"))
        assertTrue(connections.isConnected("  Xbox Wireless Controller  "))
        assertFalse(connections.isConnected("DualSense Wireless Controller"))
    }

    @Test
    fun `a disconnected device stops matching`() {
        deliver(BluetoothDevice.ACTION_ACL_CONNECTED, "DualSense Wireless Controller")
        deliver(BluetoothDevice.ACTION_ACL_DISCONNECTED, "DualSense Wireless Controller")

        assertFalse(connections.isConnected("DualSense Wireless Controller"))
    }

    @Test
    fun `each handled broadcast notifies the listener`() {
        deliver(BluetoothDevice.ACTION_ACL_CONNECTED, "Xbox Wireless Controller")
        deliver(BluetoothDevice.ACTION_ACL_DISCONNECTED, "Xbox Wireless Controller")

        assertEquals(2, changes)
    }

    @Test
    fun `a broadcast without a device name is ignored`() {
        deliver(BluetoothDevice.ACTION_ACL_CONNECTED, null)

        assertFalse(connections.isConnected("Xbox Wireless Controller"))
        assertEquals(0, changes)
    }

    @Test
    fun `a blank query never matches`() {
        deliver(BluetoothDevice.ACTION_ACL_CONNECTED, "Xbox Wireless Controller")

        assertFalse(connections.isConnected("   "))
    }

    private fun adapterStateIntent(state: Int): Intent =
        mockk {
            every { action } returns BluetoothAdapter.ACTION_STATE_CHANGED
            every { getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) } returns state
        }

    @Test
    fun `Bluetooth adapter turning off clears connected names and notifies listener without requiring BLUETOOTH_CONNECT`() {
        deliver(BluetoothDevice.ACTION_ACL_CONNECTED, "DualSense Wireless Controller")
        assertTrue(connections.isConnected("DualSense Wireless Controller"))
        val changesBefore = changes

        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        receiverSlot.captured.onReceive(context, adapterStateIntent(BluetoothAdapter.STATE_TURNING_OFF))

        assertFalse(connections.isConnected("DualSense Wireless Controller"))
        assertEquals(changesBefore + 1, changes)
    }

    @Test
    fun `Bluetooth adapter off clears connected names and notifies listener`() {
        deliver(BluetoothDevice.ACTION_ACL_CONNECTED, "Xbox Wireless Controller")
        val changesBefore = changes

        receiverSlot.captured.onReceive(context, adapterStateIntent(BluetoothAdapter.STATE_OFF))

        assertFalse(connections.isConnected("Xbox Wireless Controller"))
        assertEquals(changesBefore + 1, changes)
    }

    @Test
    fun `Bluetooth adapter on leaves connected names intact and does not notify`() {
        deliver(BluetoothDevice.ACTION_ACL_CONNECTED, "Xbox Wireless Controller")
        val changesBefore = changes

        receiverSlot.captured.onReceive(context, adapterStateIntent(BluetoothAdapter.STATE_ON))

        assertTrue(connections.isConnected("Xbox Wireless Controller"))
        assertEquals(changesBefore, changes)
    }
}
