// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.tinkernorth.dish.core.model.ScannedBluetoothDevice
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BluetoothDeviceScannerTest {
    private lateinit var context: Context
    private lateinit var adapter: BluetoothAdapter
    private lateinit var scanner: BluetoothDeviceScanner

    private val devices: List<ScannedBluetoothDevice> get() = scanner.state.value.devices
    private val scanning: Boolean get() = scanner.state.value.scanning

    @Before
    fun setUp() {
        mockkStatic(IntentCompat::class)
        context = mockk(relaxed = true)
        adapter = mockk(relaxed = true)
        every { adapter.bondedDevices } returns emptySet()
        every { adapter.startDiscovery() } returns true
        every { adapter.cancelDiscovery() } returns true
        scanner = BluetoothDeviceScanner(context) { adapter }
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun deviceMock(
        mac: String?,
        name: String?,
    ): BluetoothDevice {
        val device = mockk<BluetoothDevice>(relaxed = true)
        every { device.address } returns mac
        every { device.name } returns name
        return device
    }

    // The scanner reads the device through IntentCompat, so the compat entry point is what the
    // intent mock answers: the JVM stub cannot carry a real Parcelable extra.
    private fun foundIntent(device: BluetoothDevice?): Intent {
        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns BluetoothDevice.ACTION_FOUND
        every { IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) } returns device
        return intent
    }

    private fun discoveryFinishedIntent(): Intent {
        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns BluetoothAdapter.ACTION_DISCOVERY_FINISHED
        return intent
    }

    private fun receiverField(): BroadcastReceiver? {
        val field = BluetoothDeviceScanner::class.java.getDeclaredField("receiver")
        field.isAccessible = true
        return field.get(scanner) as BroadcastReceiver?
    }

    private fun fire(intent: Intent) {
        (receiverField() ?: error("no receiver registered")).onReceive(context, intent)
    }

    @Test
    fun `initial state is empty and not scanning`() {
        assertTrue(devices.isEmpty())
        assertFalse(scanning)
    }

    @Test
    fun `start with canScan false seeds bonded devices without scanning`() {
        every { adapter.bondedDevices } returns setOf(deviceMock("AA", "Xbox"))

        scanner.start(canScan = false)

        assertEquals(1, devices.size)
        val device = devices[0]
        assertTrue(device.bonded)
        assertEquals("Xbox", device.name)
        assertFalse(scanning)
        verify(exactly = 0) { adapter.startDiscovery() }
    }

    @Test
    fun `start with canScan false does not register a receiver`() {
        scanner.start(canScan = false)

        assertNull(receiverField())
    }

    @Test
    fun `start with canScan true starts discovery and reports scanning`() {
        every { adapter.startDiscovery() } returns true

        scanner.start(canScan = true)

        assertTrue(scanning)
        verify { adapter.startDiscovery() }
    }

    @Test
    fun `start reports not scanning when startDiscovery returns false`() {
        every { adapter.startDiscovery() } returns false

        scanner.start(canScan = true)

        assertFalse(scanning)
    }

    @Test
    fun `start degrades to not scanning when startDiscovery throws`() {
        every { adapter.startDiscovery() } throws SecurityException("scan permission revoked")

        scanner.start(canScan = true)

        assertFalse(scanning)
    }

    @Test
    fun `start degrades to no bonded devices when bondedDevices throws`() {
        every { adapter.bondedDevices } throws SecurityException("connect permission revoked")

        scanner.start(canScan = true)

        assertTrue(devices.isEmpty())
    }

    @Test
    fun `start with no adapter does not crash and reports not scanning`() {
        val noAdapter = BluetoothDeviceScanner(context) { null }

        noAdapter.start(canScan = true)

        val state = noAdapter.state.value
        assertFalse(state.scanning)
        assertTrue(state.devices.isEmpty())
    }

    @Test
    fun `bonded devices are sorted before discovered and then by name`() {
        every { adapter.bondedDevices } returns
            linkedSetOf(deviceMock("BB", "Zeta"), deviceMock("AA", "Alpha"))

        scanner.start(canScan = true)
        fire(foundIntent(deviceMock("CC", "Mid")))

        assertEquals(listOf("Alpha", "Zeta", "Mid"), devices.map { it.name })
    }

    @Test
    fun `discovered device is appended as not bonded and keeps scanning true`() {
        scanner.start(canScan = true)

        fire(foundIntent(deviceMock("CC", "Controller")))

        val device = devices.single { it.mac == "CC" }
        assertFalse(device.bonded)
        assertEquals("Controller", device.name)
        assertTrue(scanning)
    }

    @Test
    fun `discovery does not downgrade a bonded entry`() {
        every { adapter.bondedDevices } returns setOf(deviceMock("AA", "Paired Xbox"))

        scanner.start(canScan = true)
        fire(foundIntent(deviceMock("AA", "AA")))

        val device = devices.single { it.mac == "AA" }
        assertTrue(device.bonded)
        assertEquals("Paired Xbox", device.name)
    }

    @Test
    fun `duplicate discovery keeps a single entry and updates the name`() {
        scanner.start(canScan = true)

        fire(foundIntent(deviceMock("CC", "First")))
        fire(foundIntent(deviceMock("CC", "Second")))

        val matches = devices.filter { it.mac == "CC" }
        assertEquals(1, matches.size)
        assertEquals("Second", matches[0].name)
    }

    @Test
    fun `found intent without a device is ignored`() {
        scanner.start(canScan = true)

        fire(foundIntent(device = null))

        assertTrue(devices.isEmpty())
    }

    @Test
    fun `found intent with a null address is ignored`() {
        scanner.start(canScan = true)

        fire(foundIntent(deviceMock(mac = null, name = "Nameless")))

        assertTrue(devices.isEmpty())
    }

    @Test
    fun `discovered device with an unreadable name is added with a null name`() {
        val device = mockk<BluetoothDevice>(relaxed = true)
        every { device.address } returns "CC"
        every { device.name } throws SecurityException("connect permission revoked")

        scanner.start(canScan = true)
        fire(foundIntent(device))

        assertNull(devices.single { it.mac == "CC" }.name)
    }

    @Test
    fun `discovery finished clears scanning but keeps devices`() {
        scanner.start(canScan = true)
        fire(foundIntent(deviceMock("CC", "Controller")))

        fire(discoveryFinishedIntent())

        assertFalse(scanning)
        assertEquals(1, devices.size)
    }

    @Test
    fun `stop clears devices and resets scanning`() {
        every { adapter.bondedDevices } returns setOf(deviceMock("AA", "Xbox"))
        scanner.start(canScan = true)

        scanner.stop()

        assertTrue(devices.isEmpty())
        assertFalse(scanning)
    }

    // Discovery and bond broadcasts arrive from com.android.bluetooth (BLUETOOTH_UID), so
    // Android 14+ requires RECEIVER_EXPORTED to deliver them.
    @Test
    fun `the discovery receiver is registered exported for system Bluetooth broadcasts`() {
        mockkStatic(ContextCompat::class)
        every { ContextCompat.registerReceiver(any(), any(), any(), any()) } returns null

        scanner.start(canScan = true)

        val registered = requireNotNull(receiverField())
        verify(exactly = 1) {
            ContextCompat.registerReceiver(context, registered, any(), ContextCompat.RECEIVER_EXPORTED)
        }
    }

    @Test
    fun `stop unregisters the receiver and cancels discovery`() {
        scanner.start(canScan = true)
        val registered = requireNotNull(receiverField())

        scanner.stop()

        verify { context.unregisterReceiver(registered) }
        verify { adapter.cancelDiscovery() }
        assertNull(receiverField())
    }

    @Test
    fun `a broadcast delivered after stop is ignored`() {
        scanner.start(canScan = true)
        val stale = requireNotNull(receiverField())
        scanner.stop()

        stale.onReceive(context, foundIntent(deviceMock("CC", "Late")))

        assertTrue(devices.isEmpty())
    }

    @Test
    fun `start is idempotent and tears down the previous receiver`() {
        scanner.start(canScan = true)
        val first = requireNotNull(receiverField())

        scanner.start(canScan = true)
        val second = requireNotNull(receiverField())

        verify { context.unregisterReceiver(first) }
        assertNotSame(first, second)
    }

    @Test
    fun `restart reseeds from the current bonded set`() {
        every { adapter.bondedDevices } returns setOf(deviceMock("AA", "Xbox"))
        scanner.start(canScan = true)
        fire(foundIntent(deviceMock("CC", "Controller")))
        assertEquals(2, devices.size)

        every { adapter.bondedDevices } returns setOf(deviceMock("BB", "PlayStation"))
        scanner.start(canScan = true)

        assertEquals(listOf("BB"), devices.map { it.mac })
    }

    @Test
    fun `state flow publishes updates to collectors`() =
        runTest {
            every { adapter.bondedDevices } returns setOf(deviceMock("AA", "Xbox"))
            val seen = mutableListOf<BluetoothDeviceScanner.State>()
            val job =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    scanner.state.collect { seen += it }
                }

            scanner.start(canScan = true)
            fire(foundIntent(deviceMock("CC", "Controller")))

            val last = seen.last()
            assertEquals(scanner.state.value, last)
            assertTrue(last.devices.any { it.mac == "CC" })
            job.cancel()
        }

    @Test
    fun `when startDiscovery returns false receiver is unregistered immediately and scanning stays false`() {
        every { adapter.startDiscovery() } returns false

        scanner.start(canScan = true)

        assertFalse(scanning)
        assertNull(receiverField())
        verify(atLeast = 1) { context.unregisterReceiver(any()) }
    }

    @Test
    fun `createBond registers exported receiver and emits Bonded or Failed on state change`() =
        runTest {
            mockkStatic(ContextCompat::class)
            every { ContextCompat.registerReceiver(any(), any(), any(), any()) } returns null
            val remote = deviceMock("DD:EE:FF", "Desk")
            every { remote.bondState } returns BluetoothDevice.BOND_NONE
            every { remote.createBond() } returns true
            every { adapter.getRemoteDevice("DD:EE:FF") } returns remote

            val events = mutableListOf<BluetoothDeviceScanner.BondEvent>()
            val job =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    scanner.bondEvents.collect { events += it }
                }

            assertTrue(scanner.createBond("DD:EE:FF"))
            val rxField = BluetoothDeviceScanner::class.java.getDeclaredField("bondReceiver")
            rxField.isAccessible = true
            val bondRx = requireNotNull(rxField.get(scanner) as BroadcastReceiver?)
            verify(exactly = 1) {
                ContextCompat.registerReceiver(context, bondRx, any(), ContextCompat.RECEIVER_EXPORTED)
            }

            val bondedIntent = mockk<Intent>(relaxed = true)
            every { bondedIntent.action } returns BluetoothDevice.ACTION_BOND_STATE_CHANGED
            every {
                IntentCompat.getParcelableExtra(bondedIntent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } returns remote
            every {
                bondedIntent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
            } returns BluetoothDevice.BOND_BONDED
            bondRx.onReceive(context, bondedIntent)

            assertEquals(listOf<BluetoothDeviceScanner.BondEvent>(BluetoothDeviceScanner.BondEvent.Bonded("DD:EE:FF")), events)
            assertNull(rxField.get(scanner))
            job.cancel()
        }

    @Test
    fun `createBond unregisters receiver and returns false when device createBond fails`() {
        mockkStatic(ContextCompat::class)
        every { ContextCompat.registerReceiver(any(), any(), any(), any()) } returns null
        val remote = deviceMock("DD:EE:FF", "Desk")
        every { remote.bondState } returns BluetoothDevice.BOND_NONE
        every { remote.createBond() } returns false
        every { adapter.getRemoteDevice("DD:EE:FF") } returns remote

        assertFalse(scanner.createBond("DD:EE:FF"))
        verify(atLeast = 1) { context.unregisterReceiver(any()) }
    }
}
