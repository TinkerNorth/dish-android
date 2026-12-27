// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.bluetooth

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.freshAppInstanceOf
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBt
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.function.LongSupplier

class BluetoothGamepadRegistryTest {
    private lateinit var fake: FakeHidProxyClient
    private lateinit var session: BluetoothHidSession
    private lateinit var store: ConnectionStore
    private lateinit var registry: BluetoothGamepadRegistry

    @Before
    fun setUp() {
        fake = FakeHidProxyClient()
        session = BluetoothHidSession { fake }
        store =
            mockk(relaxed = true) {
                every { rememberedBt() } returns emptyList()
            }
        registry = BluetoothGamepadRegistry(store, session)
    }

    private fun driveToConnected(
        connId: String,
        mac: String,
        name: String?,
    ) {
        registry.start(connId, GamepadProfile.XBOX)
        fake.fireAcquired()
        fake.fireAppRegistered()
        fake.fireHostConnected(mac, name)
    }

    @Test
    fun `initial states map is empty`() {
        assertEquals(emptyMap<String, BluetoothGamepadRegistry.SlotState>(), registry.states.value)
        assertFalse(registry.isConnected("any"))
        assertEquals(BluetoothGamepadRegistry.SlotState(), registry.state("any"))
    }

    @Test
    fun `bluetoothConnectionIdFor derives bt-mac id`() {
        assertEquals("bt:AA:BB:CC", bluetoothConnectionIdFor("AA:BB:CC"))
    }

    @Test
    fun `start seeds the slot with profile name and clears live flags`() {
        registry.start("bt-pending-1", GamepadProfile.PLAYSTATION)

        val s = registry.state("bt-pending-1")
        assertEquals("PlayStation", s.profileName)
        assertFalse(s.registered)
        assertFalse(s.connected)
        assertFalse(s.autoReconnecting)
    }

    @Test
    fun `start sets acquiring=true so the UI can show progress before Registered fires`() {
        registry.start("bt-pending-1", GamepadProfile.XBOX)

        assertTrue(registry.state("bt-pending-1").acquiring)
    }

    @Test
    fun `onAppRegistered clears acquiring`() {
        registry.start("bt-pending-1", GamepadProfile.XBOX)
        fake.fireAcquired()
        fake.fireAppRegistered()

        assertFalse(registry.state("bt-pending-1").acquiring)
        assertTrue(registry.state("bt-pending-1").registered)
    }

    @Test
    fun `Connected clears acquiring on the re-keyed slot`() {
        registry.start("bt-pending-1", GamepadProfile.XBOX)
        fake.fireAcquired()
        fake.fireHostConnected("AA:BB", "Xbox")

        assertFalse(registry.state("bt:AA:BB").acquiring)
    }

    @Test
    fun `Failed clears acquiring and drops transient pending slot`() {
        registry.start("bt-pending-1", GamepadProfile.XBOX)

        fake.fireError("HID profile unavailable")

        assertNull(registry.states.value["bt-pending-1"])
        val s = registry.state("bt-pending-1")
        assertFalse(s.acquiring)
        assertFalse(s.registered)
        assertFalse(s.connected)
    }

    @Test
    fun `framework release clears acquiring and drops transient pending slot`() {
        registry.start("bt-pending-1", GamepadProfile.XBOX)

        fake.fireReleased()

        assertNull(registry.states.value["bt-pending-1"])
        assertFalse(registry.state("bt-pending-1").acquiring)
    }

    @Test
    fun `errors flow emits the message on Failed`() =
        runBlocking {
            registry.start("bt-pending-1", GamepadProfile.XBOX)

            val first = async { registry.errors.first() }
            kotlinx.coroutines.yield()
            fake.fireError("adapter disabled")

            assertEquals("adapter disabled", first.await())
        }

    @Test
    fun `errors flow does not emit on framework release`() =
        runBlocking {
            registry.start("bt-pending-1", GamepadProfile.XBOX)
            var emitted: String? = null
            val job = launch { registry.errors.collect { emitted = it } }

            fake.fireReleased()
            kotlinx.coroutines.yield()

            assertEquals(null, emitted)
            job.cancel()
        }

    @Test
    fun `start with autoConnectMac marks the slot autoReconnecting`() {
        registry.start("bt:AA", GamepadProfile.XBOX, autoConnectMac = "AA")

        assertTrue(registry.state("bt:AA").autoReconnecting)
        assertTrue(registry.isAutoReconnecting("bt:AA"))
    }

    @Test
    fun `onAppRegistered flips the active slot to registered=true`() {
        registry.start("bt-pending-1", GamepadProfile.XBOX)
        fake.fireAcquired()
        fake.fireAppRegistered()

        assertTrue(registry.state("bt-pending-1").registered)
        assertFalse(registry.state("bt-pending-1").connected)
    }

    @Test
    fun `Connected re-keys slot from temp id to bt-mac id and removes temp entry`() {
        registry.start("bt-pending-42", GamepadProfile.XBOX)
        fake.fireAcquired()
        fake.fireAppRegistered()

        fake.fireHostConnected("AA:BB:CC", "Xbox One")

        assertNull(registry.states.value["bt-pending-42"])
        val s = registry.state("bt:AA:BB:CC")
        assertTrue(s.connected)
        assertTrue(s.registered)
        assertEquals("Xbox One", s.connectedName)
        assertEquals("Xbox", s.profileName)
        assertFalse(s.autoReconnecting)
    }

    @Test
    fun `Connected persists the host under the stable id`() {
        registry.start("bt-pending-9", GamepadProfile.PLAYSTATION)
        fake.fireAcquired()
        fake.fireAppRegistered()

        val captured = slot<RememberedBt>()
        every { store.rememberBt(capture(captured)) } returns Unit

        fake.fireHostConnected("11:22:33", "PS5")

        assertEquals("bt:11:22:33", captured.captured.id)
        assertEquals("PS5", captured.captured.name)
        assertEquals("11:22:33", captured.captured.mac)
        assertEquals(GamepadProfile.PLAYSTATION.profileName, captured.captured.profileName)
    }

    @Test
    fun `Connected without a name falls back to the MAC address`() {
        registry.start("bt-pending-7", GamepadProfile.XBOX)
        fake.fireAcquired()
        fake.fireAppRegistered()

        val captured = slot<RememberedBt>()
        every { store.rememberBt(capture(captured)) } returns Unit

        fake.fireHostConnected("DE:AD:BE", name = null)

        assertEquals("DE:AD:BE", captured.captured.name)
        assertEquals("DE:AD:BE", registry.state("bt:DE:AD:BE").connectedName)
    }

    @Test
    fun `Connected with a stable connId does not churn the states map`() {
        registry.start("bt:AA", GamepadProfile.XBOX, autoConnectMac = "AA")
        fake.fireAcquired()
        fake.fireAppRegistered()

        fake.fireHostConnected("AA", "Xbox")

        assertEquals(1, registry.states.value.size)
        assertTrue(registry.state("bt:AA").connected)
    }

    @Test
    fun `host disconnect while autoReconnecting in Registered clears autoReconnecting and acquiring`() {
        registry.start("bt:AA:BB", GamepadProfile.XBOX, autoConnectMac = "AA:BB")
        fake.fireAcquired()
        fake.fireAppRegistered()
        assertTrue(registry.state("bt:AA:BB").autoReconnecting)

        fake.fireHostDisconnected("AA:BB")

        val s = registry.state("bt:AA:BB")
        assertFalse(s.connected)
        assertFalse(s.registered)
        assertFalse(s.autoReconnecting)
        assertFalse(s.acquiring)
        assertFalse(registry.isActive("bt:AA:BB"))
    }

    @Test
    fun `host disconnect transitions slot down and clears registered state`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")

        fake.fireHostDisconnected("AA:BB")

        val s = registry.state("bt:AA:BB")
        assertFalse(s.connected)
        assertFalse(s.registered)
        assertNull(s.connectedName)
    }

    @Test
    fun `disconnect on transient bt-pending id removes state without recording closedByThePerson`() {
        registry.start("bt-pending-9", GamepadProfile.XBOX)

        registry.disconnect("bt-pending-9")

        assertNull(registry.states.value["bt-pending-9"])
        assertFalse("bt-pending-9" in registry.closedByThePerson.value)
    }

    @Test
    fun `stop of the active slot stops the session and removes the slot`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")

        registry.stop("bt:AA:BB")

        assertNull(registry.states.value["bt:AA:BB"])
        assertTrue(fake.calls.any { it is FakeHidProxyClient.Call.UnregisterAndRelease })
    }

    @Test
    fun `stop of a non-active slot only evicts its state entry`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")
        val callsBefore = fake.calls.size

        registry.stop("bt:OTHER")

        assertEquals(callsBefore, fake.calls.size)
        assertTrue(registry.state("bt:AA:BB").connected)
    }

    @Test
    fun `starting a different slot evicts the prior slot entry`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")

        registry.start("bt-pending-2", GamepadProfile.PLAYSTATION)

        assertNull(registry.states.value["bt:AA:BB"])
        assertEquals("PlayStation", registry.state("bt-pending-2").profileName)
    }

    @Test
    fun `stopAll clears every slot and stops the session`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")

        registry.stopAll()

        assertTrue(registry.states.value.isEmpty())
        assertTrue(fake.calls.any { it is FakeHidProxyClient.Call.UnregisterAndRelease })
    }

    // The person's disconnect (Stop, or Disconnect on the Connections screen): nothing brings the
    // session back before its next start, so no pad waits for it in between.
    @Test
    fun `a person's disconnect stops the session and says it is closed by them`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")

        registry.disconnect("bt:AA:BB")

        assertNull(registry.states.value["bt:AA:BB"])
        assertTrue(fake.calls.any { it is FakeHidProxyClient.Call.UnregisterAndRelease })
        assertEquals(setOf("bt:AA:BB"), registry.closedByThePerson.value)
    }

    @Test
    fun `starting the session again opens it`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")
        registry.disconnect("bt:AA:BB")

        registry.start("bt:AA:BB", GamepadProfile.XBOX)

        assertEquals(emptySet<String>(), registry.closedByThePerson.value)
    }

    @Test
    fun `a stop Dish makes itself closes nothing`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")

        registry.stop("bt:AA:BB")

        assertEquals(emptySet<String>(), registry.closedByThePerson.value)
    }

    @Test
    fun `disconnecting every session closes each one the registry tracks`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")

        registry.disconnectAll()

        assertTrue(registry.states.value.isEmpty())
        assertTrue(fake.calls.any { it is FakeHidProxyClient.Call.UnregisterAndRelease })
        assertEquals(setOf("bt:AA:BB"), registry.closedByThePerson.value)
    }

    @Test
    fun `framework release clears the active slot flags`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")

        fake.fireReleased()

        val s = registry.state("bt:AA:BB")
        assertFalse(s.registered)
        assertFalse(s.connected)
    }

    @Test
    fun `session error clears autoReconnecting on the active slot`() {
        registry.start("bt:AA", GamepadProfile.XBOX, autoConnectMac = "AA")

        fake.fireError("boom")

        assertFalse(registry.state("bt:AA").autoReconnecting)
    }

    @Test
    fun `sendReport is dropped when the slot is not connected`() {
        registry.start("bt-pending-1", GamepadProfile.XBOX)
        fake.fireAcquired()
        fake.fireAppRegistered()

        registry.sendReport("bt-pending-1", ByteArray(14))

        assertTrue(fake.calls.none { it is FakeHidProxyClient.Call.SendReport })
    }

    @Test
    fun `sendReport forwards to the session when the active slot is connected`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")

        registry.sendReport("bt:AA:BB", ByteArray(14) { 0x01 })

        assertTrue(fake.calls.any { it is FakeHidProxyClient.Call.SendReport })
    }

    @Test
    fun `sendReport on a non-active connId does not reach the session`() {
        driveToConnected("bt-pending-1", "AA:BB", "Xbox")
        val before = fake.calls.count { it is FakeHidProxyClient.Call.SendReport }

        registry.sendReport("bt:NOT_ACTIVE", ByteArray(14))

        val after = fake.calls.count { it is FakeHidProxyClient.Call.SendReport }
        assertEquals(before, after)
    }

    @Test
    fun `buildReport returns bytes only for the active connected slot`() {
        assertNull(registry.buildReport("bt:AA:BB", 0, 0, 0, 0, 0, 0, 0, 0))

        driveToConnected("bt-pending-1", "AA:BB", "Xbox")

        assertNull(registry.buildReport("bt:OTHER", 0, 0, 0, 0, 0, 0, 0, 0))
        val bytes = registry.buildReport("bt:AA:BB", 0, 0, 0, 0, 0, 0, 0, 0)
        assertTrue(bytes != null && bytes.size == 14)
    }

    @Test
    fun `tryAutoReconnect returns null when the connId is not remembered`() {
        every { store.rememberedBt() } returns emptyList()

        assertNull(registry.tryAutoReconnect("bt:MISSING"))
    }

    @Test
    fun `tryAutoReconnect starts the session with the remembered profile and mac`() {
        every { store.rememberedBt() } returns
            listOf(
                RememberedBt(id = "bt:AA", name = "Xbox", mac = "AA", profileName = "Xbox"),
            )

        val profile = registry.tryAutoReconnect("bt:AA")

        assertEquals(GamepadProfile.XBOX, profile)
        assertTrue(registry.state("bt:AA").autoReconnecting)
        assertTrue(fake.calls.any { it is FakeHidProxyClient.Call.Acquire })
    }

    @Test
    fun `tryAutoReconnect accepts the legacy enum-name persisted by older builds`() {
        every { store.rememberedBt() } returns
            listOf(
                RememberedBt(id = "bt:AA", name = "Xbox", mac = "AA", profileName = "XBOX"),
            )

        val profile = registry.tryAutoReconnect("bt:AA")

        assertEquals(GamepadProfile.XBOX, profile)
    }

    @Test
    fun `tryAutoReconnect is a no-op when the slot is already registered`() {
        every { store.rememberedBt() } returns
            listOf(
                RememberedBt(id = "bt:AA", name = "Xbox", mac = "AA", profileName = "XBOX"),
            )
        registry.start("bt:AA", GamepadProfile.XBOX, autoConnectMac = "AA")
        fake.fireAcquired()
        fake.fireAppRegistered()
        val before = fake.calls.size

        registry.tryAutoReconnect("bt:AA")

        assertEquals(before, fake.calls.size)
    }

    @Test
    fun `tryAutoReconnect drops entries whose profileName no longer maps`() {
        every { store.rememberedBt() } returns
            listOf(
                RememberedBt(id = "bt:AA", name = "Xbox", mac = "AA", profileName = "UNKNOWN"),
            )

        assertNull(registry.tryAutoReconnect("bt:AA"))
    }

    @Test
    fun `states StateFlow reflects the latest registry snapshot`() {
        registry.start("bt-pending-1", GamepadProfile.XBOX)
        fake.fireAcquired()
        fake.fireAppRegistered()
        fake.fireHostConnected("AA", "Xbox")

        val snapshot = registry.states.value
        assertEquals(1, snapshot.size)
        assertEquals(true, snapshot["bt:AA"]?.connected)
    }

    @Test
    fun `store rememberBt is not called on an unexpected early Connected before start`() {
        fake.fireHostConnected("AA", "X")
        verify(exactly = 0) { store.rememberBt(any()) }
    }

    @Test
    fun `markStale records the reason on the staleBtIds flow`() {
        registry.markStale("bt:AA", BtStaleReason.KEY_MISSING)

        assertEquals(BtStaleReason.KEY_MISSING, registry.staleBtIds.value["bt:AA"])
        assertEquals(BtStaleReason.KEY_MISSING, registry.staleReasonFor("bt:AA"))
    }

    @Test
    fun `clearStale removes a host from staleBtIds`() {
        registry.markStale("bt:AA", BtStaleReason.BOND_REMOVED)
        registry.clearStale("bt:AA")

        assertFalse(registry.staleBtIds.value.containsKey("bt:AA"))
        assertNull(registry.staleReasonFor("bt:AA"))
    }

    @Test
    fun `markStale is idempotent for the same reason`() {
        registry.markStale("bt:AA", BtStaleReason.KEY_MISSING)
        registry.markStale("bt:AA", BtStaleReason.KEY_MISSING)
        assertEquals(BtStaleReason.KEY_MISSING, registry.staleBtIds.value["bt:AA"])
        assertEquals(1, registry.staleBtIds.value.size)
    }

    @Test
    fun `KEY_MISSING takes precedence over later BOND_REMOVED`() {
        registry.markStale("bt:AA", BtStaleReason.KEY_MISSING)
        registry.markStale("bt:AA", BtStaleReason.BOND_REMOVED)

        assertEquals(BtStaleReason.KEY_MISSING, registry.staleBtIds.value["bt:AA"])
    }

    @Test
    fun `BOND_REMOVED is upgraded by a later KEY_MISSING`() {
        registry.markStale("bt:AA", BtStaleReason.BOND_REMOVED)
        registry.markStale("bt:AA", BtStaleReason.KEY_MISSING)

        assertEquals(BtStaleReason.KEY_MISSING, registry.staleBtIds.value["bt:AA"])
    }

    @Test
    fun `successful Connected clears the Stale marker`() {
        registry.markStale("bt:AA", BtStaleReason.KEY_MISSING)
        driveToConnected("bt-pending-1", "AA", "Xbox")

        assertNull(registry.staleReasonFor("bt:AA"))
    }

    @Test
    fun `tryAutoReconnect while an acquire is in flight does not restart the handshake`() {
        every { store.rememberedBt() } returns
            listOf(RememberedBt(id = "bt:AA", name = "Xbox", mac = "AA", profileName = "Xbox"))
        registry.start("bt:AA", GamepadProfile.XBOX, autoConnectMac = "AA")
        assertTrue(registry.state("bt:AA").autoReconnecting)
        val before = fake.calls.size

        assertEquals(GamepadProfile.XBOX, registry.tryAutoReconnect("bt:AA"))

        assertEquals(before, fake.calls.size)
    }

    @Test
    fun `reportsSent counts only reports the session accepted`() {
        driveToConnected("bt-pending-1", "AA", "Xbox")
        registry.sendReport("bt:AA", ByteArray(14))
        fake.sendReportReturns = false

        registry.sendReport("bt:AA", ByteArray(14))

        assertEquals(1L, registry.reportsSent("bt:AA"))
    }

    @Test
    fun `reportsSent for an unknown id is zero`() {
        assertEquals(0L, registry.reportsSent("bt:GHOST"))
    }

    @Test
    fun `dispatchHidReport sends reports lock-free and without heap allocation`() {
        val cycle = freshAppInstanceOf(BluetoothHidDispatchCycle::class.java)
        val run = cycle as Runnable
        repeat(WARMUP_CYCLES) { run.run() }

        val allocated = fewestAllocatedBytesDuring(MEASURED_RUNS, run::run)

        assertTrue("HID reports dispatched", (cycle as LongSupplier).asLong > 0L)
        assertEquals("expected zero bytes allocated on dispatchHidReport", 0L, allocated)
    }

    @Test
    fun `a report dropped before the session counts nothing`() {
        registry.start("bt-pending-1", GamepadProfile.XBOX)

        registry.sendReport("bt-pending-1", ByteArray(14))

        assertEquals(0L, registry.reportsSent("bt-pending-1"))
    }

    private companion object {
        const val WARMUP_CYCLES = 20
        const val MEASURED_RUNS = 3
    }
}

private const val BT_DISPATCH_CYCLES = 1000
private const val BT_CONN_ID = "bt:AA:BB"

private class CountingHidProxyClient : HidProxyClient {
    var sent = 0L
    private var events: HidProxyClient.Events? = null

    override fun acquire(events: HidProxyClient.Events) {
        this.events = events
        events.onAcquired()
    }

    override fun registerApp(profile: GamepadProfile) {
        events?.onAppRegistered()
    }

    override fun connectToHost(mac: String) = Unit

    override fun isAdapterEnabled(): Boolean = true

    override fun disconnectCurrentHost() = Unit

    override fun findOsConnectedHost(mac: String): String? = null

    override fun sendReport(report: ByteArray): Boolean {
        sent++
        return true
    }

    override fun unregisterAndRelease() = Unit

    fun connectHost(mac: String) {
        events?.onHostConnected(mac, "Host")
    }
}

internal class BluetoothHidDispatchCycle :
    Runnable,
    LongSupplier {
    private val proxy = CountingHidProxyClient()
    private val session = BluetoothHidSession { proxy }
    private val registry = BluetoothGamepadRegistry(mockk(relaxed = true), session)

    init {
        registry.start("bt-pending-1", GamepadProfile.XBOX)
        proxy.connectHost("AA:BB")
    }

    override fun run() {
        repeat(BT_DISPATCH_CYCLES) { i ->
            registry.dispatchHidReport(
                BT_CONN_ID,
                i and 0xFF,
                0,
                i.toShort(),
                (-i).toShort(),
                0,
                0,
                i and 0xFF,
                0,
            )
        }
    }

    override fun getAsLong(): Long = proxy.sent
}
