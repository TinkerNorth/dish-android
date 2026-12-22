// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.ControllerApplyDto
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostFeatureGrantDto
import com.tinkernorth.dish.core.model.HostFeaturesDto
import com.tinkernorth.dish.core.model.SessionMotionDto
import com.tinkernorth.dish.core.model.SessionViewControllerDto
import com.tinkernorth.dish.core.model.SessionViewDto
import com.tinkernorth.dish.core.model.packHeartbeatAck
import com.tinkernorth.dish.core.net.ControllerDescriptor
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SatelliteMotionBackendStatusStore
import io.mockk.Runs
import io.mockk.clearAllMocks
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
class SatelliteConnectionTest {
    private val server =
        DiscoveredServer(
            name = "Pc",
            ip = "10.0.0.5",
            udpPort = 9876,
            pairPort = 9443,
            httpPort = 9443,
            machineId = "abc123",
        )
    private lateinit var repo: ControllerRepository
    private lateinit var scope: TestScope
    private val features = SatelliteHostFeaturesStore()
    private lateinit var conn: SatelliteConnection
    private val slotSyncs = mutableListOf<String>()
    private val slotRemovals = mutableListOf<Int>()

    private fun okApply(
        ctrlIdx: Int,
        appliedType: Int = 0,
        sinkSupported: Boolean = false,
        backendOk: Boolean = true,
        backend: String? = null,
    ) = ControllerApplyDto(
        ctrlIdx = ctrlIdx,
        result = ControllerApplyDto.APPLY_OK,
        appliedType = appliedType,
        backend = backend,
        motion = SessionMotionDto(sinkSupportedForType = sinkSupported, backendOk = backendOk),
    )

    private fun failedApply(
        ctrlIdx: Int,
        result: String = "backendUnavailable",
    ) = ControllerApplyDto(ctrlIdx = ctrlIdx, result = result)

    // Descriptor touchpad modes are PULLED per slot (like the caps bits); tests drive this map.
    private val touchpadModes = mutableMapOf<String, String>()

    private fun newConnection(
        wireCapsFor: (String) -> Int = { SatelliteConnection.DEFAULT_WIRE_CAPABILITIES },
        store: SatelliteMotionBackendStatusStore? = null,
    ): SatelliteConnection =
        SatelliteConnection(
            id = satelliteConnectionIdFor(server),
            server = server,
            scope = scope,
            controllerRepo = repo,
            hooks =
                SatelliteConnection.Hooks(
                    wireCapsFor = wireCapsFor,
                    touchpadModeFor = { touchpadModes[it] ?: ControllerDescriptor.TOUCHPAD_MODE_OFF },
                    onSlotChanged = slotSyncs::add,
                    onSlotRemoved = slotRemovals::add,
                ),
            motionBackendStatusStore = store,
            hostFeaturesStore = features,
        )

    @Before
    fun setUp() {
        repo = mockk(relaxed = true)
        // No enriched ack / close-notify seen unless a test says otherwise.
        every { repo.getPackedHeartbeatAck(any()) } returns 0L
        every { repo.getSessionCloseReason(any()) } returns -1
        scope = TestScope(StandardTestDispatcher())
        slotSyncs.clear()
        slotRemovals.clear()
        touchpadModes.clear()
        conn = newConnection()
    }

    @After
    fun tearDown() {
        conn.markDisconnected()
        scope.cancel()
        clearAllMocks()
    }

    private fun connectLive(
        target: SatelliteConnection = conn,
        handle: Int = 7,
        epoch: Int = 1,
        applied: List<ControllerApplyDto> = emptyList(),
        mouseControlGranted: Boolean = false,
        callbacks: SatelliteConnection.SessionCallbacks = callbacks(),
    ) {
        target.markConnecting()
        val adopted =
            target.markConnected(
                SatelliteConnection.SessionGrant(
                    handle = handle,
                    connectionId = "conn_abc",
                    epoch = epoch,
                    applied = applied,
                    descriptors = target.desiredDescriptors(),
                    mouseControlGranted = mouseControlGranted,
                ),
                callbacks,
            )
        assertTrue("a Linking connection takes the grant", adopted)
    }

    // Every callback defaults to a no-op here: a test wires only the one it watches.
    private fun callbacks(
        onDead: () -> Unit = {},
        onClosedByServer: (Int) -> Unit = {},
        onReconcileNeeded: () -> Unit = {},
        onRekeyNeeded: () -> Unit = {},
        onApplyFailures: (List<ControllerApplyDto>) -> Unit = {},
    ) = SatelliteConnection.SessionCallbacks(
        onDead = onDead,
        onClosedByServer = onClosedByServer,
        onReconcileNeeded = onReconcileNeeded,
        onRekeyNeeded = onRekeyNeeded,
        onApplyFailures = onApplyFailures,
    )

    // The alive-poll loop never goes idle on its own, so a connected test MUST
    // stop the connection before the body returns: runTest drains the shared
    // scheduler until idle, and an undisconnected poll spins virtual time
    // forever while MockK records every stubbed call (OOM, not a failure).
    private fun connTest(block: suspend TestScope.() -> Unit) =
        runTest(scope.testScheduler) {
            try {
                block()
            } finally {
                conn.markDisconnected()
            }
        }

    @Test
    fun `satelliteConnectionIdFor derives stable id from the machineId`() {
        assertEquals("satellite:mid:abc123", satelliteConnectionIdFor(server))
    }

    @Test
    fun `initial state is IDLE with no handle, connectionId or slots`() {
        assertEquals(SatelliteSessionState.Idle, conn.state.value)
        assertEquals(-1, conn.handle)
        assertNull(conn.connectionId)
        assertTrue(conn.slots.value.isEmpty())
    }

    @Test
    fun `markConnected stores handle, epoch and applied results, starts heartbeat`() {
        every { repo.startHeartbeat(any()) } just Runs
        every { repo.isConnectionAlive(any()) } returns true

        conn.attachSlot("slot-1", controllerType = 1)
        connectLive(handle = 7, epoch = 5, applied = listOf(okApply(0, appliedType = 1)))

        assertEquals(SatelliteSessionState.Live, conn.state.value)
        assertEquals(7, conn.handle)
        assertEquals("conn_abc", conn.connectionId)
        assertEquals(5, conn.lastAppliedEpoch)
        assertEquals(true, conn.slots.value["slot-1"]?.registered)
        verify { repo.startHeartbeat(7) }
    }

    @Test
    fun `markDisconnected tears down heartbeat, clears handle and unregisters slots`() {
        every { repo.startHeartbeat(any()) } just Runs
        every { repo.isConnectionAlive(any()) } returns true

        conn.attachSlot("slot-1", controllerType = 0)
        connectLive(handle = 3, applied = listOf(okApply(0)))
        conn.markDisconnected()

        assertEquals(SatelliteSessionState.Idle, conn.state.value)
        assertEquals(-1, conn.handle)
        assertNull(conn.connectionId)
        assertEquals(-1, conn.lastAppliedEpoch)
        verify { repo.stopHeartbeat(3) }
        verify { repo.closeSocket(3) }
        assertEquals(false, conn.slots.value["slot-1"]?.registered)
    }

    @Test
    fun `attachSlot records the full descriptor without any default-type phase`() {
        touchpadModes["slot-1"] = "ds4"
        conn.attachSlot("slot-1", controllerType = 1)

        val descriptor = conn.descriptorFor("slot-1")
        assertEquals(1, descriptor?.type)
        assertEquals("ds4", descriptor?.touchpadMode)
        assertEquals(0, descriptor?.ctrlIdx)
        // Idle: nothing to sync against yet. It rides the session PUT.
        assertTrue(slotSyncs.isEmpty())
    }

    @Test
    fun `desiredDescriptors carries caps from the per-slot capability lambda`() {
        val perSlot =
            newConnection(
                wireCapsFor = { slot ->
                    if (slot == "slot-A") BASE_CAPS or ControllerDescriptor.CAP_MOTION else BASE_CAPS
                },
            )
        perSlot.attachSlot("slot-A", controllerType = 1)
        perSlot.attachSlot("slot-B", controllerType = 0)

        val descriptors = perSlot.desiredDescriptors().associateBy { it.ctrlIdx }
        assertTrue((descriptors[0]!!.caps and ControllerDescriptor.CAP_MOTION) != 0)
        assertTrue((descriptors[1]!!.caps and ControllerDescriptor.CAP_MOTION) == 0)
        assertTrue((descriptors[1]!!.caps and ControllerDescriptor.CAP_RUMBLE) != 0)
        assertTrue((descriptors[1]!!.caps and ControllerDescriptor.CAP_ANALOG_TRIGGERS) != 0)
    }

    // The composer is the ONLY source of a descriptor's caps word: before this,
    // SatelliteConnection built one out of a hardcoded base plus the motion bit, so
    // CAP_LIGHTBAR / CAP_TRIGGER_EFFECTS / CAP_PLAYER_LEDS (and now MIC / SPEAKER)
    // were computed by CapabilityResolver, watched for change by the manager, and
    // then dropped on the floor before the wire. Nothing here may reconstruct any
    // part of the word locally.
    @Test
    fun `descriptorFor advertises every feedback and audio cap the composer resolves`() {
        val full =
            BASE_CAPS or ControllerDescriptor.CAP_MOTION or ControllerDescriptor.CAP_LIGHTBAR or
                ControllerDescriptor.CAP_TRIGGER_EFFECTS or ControllerDescriptor.CAP_PLAYER_LEDS or
                ControllerDescriptor.CAP_MIC or ControllerDescriptor.CAP_SPEAKER
        val conn = newConnection(wireCapsFor = { full })
        conn.attachSlot("slot-ds5", controllerType = 2)

        assertEquals(full, conn.descriptorFor("slot-ds5")?.caps)
    }

    @Test
    fun `descriptorFor degrades to exactly what the composer says, cap by cap`() {
        // Each cap dropped on its own: a descriptor that ORed in a local default
        // would keep advertising the one the composer just switched off.
        val everyCap =
            listOf(
                ControllerDescriptor.CAP_MOTION,
                ControllerDescriptor.CAP_LIGHTBAR,
                ControllerDescriptor.CAP_TRIGGER_EFFECTS,
                ControllerDescriptor.CAP_PLAYER_LEDS,
                ControllerDescriptor.CAP_MIC,
                ControllerDescriptor.CAP_SPEAKER,
            )
        val full = everyCap.fold(BASE_CAPS) { acc, cap -> acc or cap }
        for (dropped in everyCap) {
            val conn = newConnection(wireCapsFor = { full and dropped.inv() })
            conn.attachSlot("slot-1", controllerType = 2)
            assertEquals(full and dropped.inv(), conn.descriptorFor("slot-1")?.caps)
        }
    }

    @Test
    fun `descriptorFor carries the bare base when the composer resolves nothing else`() {
        val conn = newConnection(wireCapsFor = { BASE_CAPS })
        conn.attachSlot("slot-1", controllerType = 0)

        val caps = conn.descriptorFor("slot-1")?.caps
        assertEquals(BASE_CAPS, caps)
        assertEquals(0, caps!! and ControllerDescriptor.CAP_MIC)
        assertEquals(0, caps and ControllerDescriptor.CAP_SPEAKER)
    }

    @Test
    fun `the caps word reaches the descriptor JSON, not just the data class`() {
        // The JSON is what the satellite parses, and it names each cap separately:
        // a bit that stops at the data class would still never reach the host.
        val conn =
            newConnection(
                wireCapsFor = { BASE_CAPS or ControllerDescriptor.CAP_MIC or ControllerDescriptor.CAP_SPEAKER },
            )
        conn.attachSlot("slot-1", controllerType = 2)

        val json = conn.descriptorFor("slot-1")!!.toJson()
        assertTrue(json.contains("\"mic\":true"))
        assertTrue(json.contains("\"speaker\":true"))
        assertTrue(json.contains("\"playerLeds\":false"))
    }

    @Test
    fun `applyResults stamps the composer's caps so a later refresh sees no change`() {
        // lastAdvertisedCaps must be the SAME projection descriptorFor sends, or
        // refreshCapsIfChanged compares two different words and re-PUTs forever.
        every { repo.isConnectionAlive(any()) } returns true
        val full = BASE_CAPS or ControllerDescriptor.CAP_LIGHTBAR or ControllerDescriptor.CAP_MIC
        val conn = newConnection(wireCapsFor = { full })
        conn.attachSlot("slot-1", controllerType = 2)
        connectLive(target = conn, applied = listOf(okApply(0, appliedType = 2)))

        assertEquals(full, conn.slots.value["slot-1"]?.lastAdvertisedCaps)
        slotSyncs.clear()
        conn.refreshCapsIfChanged()
        assertTrue(slotSyncs.isEmpty())
        conn.markDisconnected()
    }

    @Test
    fun `an apply acknowledgement records the descriptor sent before settings changed`() {
        var caps = BASE_CAPS
        val target = newConnection(wireCapsFor = { caps })
        target.attachSlot("slot-1", controllerType = 1)
        val sent = target.desiredDescriptors()
        caps = BASE_CAPS or ControllerDescriptor.CAP_MOTION
        touchpadModes["slot-1"] = ControllerDescriptor.TOUCHPAD_MODE_DS4

        target.applyResults(listOf(okApply(0, appliedType = 1)), sent)

        val binding = target.slots.value.getValue("slot-1")
        assertEquals(BASE_CAPS, binding.lastAdvertisedCaps)
        assertEquals(ControllerDescriptor.TOUCHPAD_MODE_OFF, binding.lastAdvertisedTouchpadMode)
    }

    @Test
    fun `refreshCapsIfChanged reacts to an audio cap moving, not just motion`() {
        every { repo.isConnectionAlive(any()) } returns true
        var caps = BASE_CAPS or ControllerDescriptor.CAP_SPEAKER
        val conn = newConnection(wireCapsFor = { caps })
        conn.attachSlot("slot-1", controllerType = 2)
        connectLive(target = conn, applied = listOf(okApply(0, appliedType = 2)))
        slotSyncs.clear()

        caps = BASE_CAPS // the user turned controller sound off
        conn.refreshCapsIfChanged()

        assertEquals(listOf("slot-1"), slotSyncs)
        conn.markDisconnected()
    }

    @Test
    fun `attachSlot while live requests one slot sync`() {
        every { repo.isConnectionAlive(any()) } returns true
        connectLive()

        conn.attachSlot("slot-1", controllerType = 1)

        assertEquals(listOf("slot-1"), slotSyncs)
    }

    @Test
    fun `setControllerType updates the descriptor and requests a sync while live`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.attachSlot("slot-1", controllerType = 0)
        connectLive(applied = listOf(okApply(0)))
        slotSyncs.clear()

        conn.setControllerType("slot-1", controllerType = 1)

        assertEquals(1, conn.slots.value["slot-1"]?.controllerType)
        assertEquals(listOf("slot-1"), slotSyncs)
    }

    @Test
    fun `setControllerType while idle only updates local desired state`() {
        conn.attachSlot("slot-1", controllerType = 0)
        conn.setControllerType("slot-1", controllerType = 1)

        assertEquals(1, conn.slots.value["slot-1"]?.controllerType)
        assertTrue(slotSyncs.isEmpty())
    }

    @Test
    fun `setControllerType to the same value requests no sync`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.attachSlot("slot-1", controllerType = 1)
        connectLive(applied = listOf(okApply(0, appliedType = 1)))
        slotSyncs.clear()

        conn.setControllerType("slot-1", controllerType = 1)

        assertTrue(slotSyncs.isEmpty())
    }

    @Test
    fun `a touchpad pick change converges through refreshCapsIfChanged`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.attachSlot("slot-1", controllerType = 1)
        connectLive(applied = listOf(okApply(0, appliedType = 1)))
        slotSyncs.clear()

        touchpadModes["slot-1"] = "mouse"
        conn.refreshCapsIfChanged()

        assertEquals("mouse", conn.descriptorFor("slot-1")?.touchpadMode)
        assertEquals(listOf("slot-1"), slotSyncs)
        assertTrue(conn.wantsMouseControl())
    }

    @Test
    fun `declareSlot attaches when absent and updates the type when present`() {
        conn.declareSlot("slot-1", controllerType = 0)
        assertEquals(0, conn.slots.value["slot-1"]?.controllerType)

        touchpadModes["slot-1"] = "ds4"
        conn.declareSlot("slot-1", controllerType = 1)
        assertEquals(1, conn.slots.value["slot-1"]?.controllerType)
        assertEquals("ds4", conn.descriptorFor("slot-1")?.touchpadMode)
        assertEquals(1, conn.slots.value.size)
        assertEquals(0, conn.slots.value["slot-1"]?.controllerIndex)
    }

    @Test
    fun `detachSlot requests a slot removal only for an applied slot`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.attachSlot("slot-1", controllerType = 0)
        connectLive(applied = listOf(okApply(0)))

        conn.detachSlot("slot-1")

        assertEquals(listOf(0), slotRemovals)
        assertNull(conn.slots.value["slot-1"])
    }

    @Test
    fun `detachSlot for an unknown slot is a no-op`() {
        conn.detachSlot("ghost")
        assertTrue(slotRemovals.isEmpty())
    }

    @Test
    fun `applyResults flips registered and feeds the motion backend store`() {
        val store = SatelliteMotionBackendStatusStore()
        val withStore = newConnection(store = store)
        withStore.attachSlot("slot-1", controllerType = 1)

        withStore.applyResults(listOf(okApply(0, appliedType = 1, sinkSupported = true, backendOk = true)), withStore.desiredDescriptors())

        assertEquals(true, withStore.slots.value["slot-1"]?.registered)
        val status = store.statusFor(withStore.id, "slot-1")
        assertEquals(true, status?.sinkSupportedForType)
        assertEquals(true, status?.backendOk)
    }

    @Test
    fun `an apply acknowledgement records the type the satellite applied`() {
        conn.attachSlot("slot-1", controllerType = 1)

        conn.applyResults(listOf(okApply(0, appliedType = 2)), conn.desiredDescriptors())

        assertEquals(2, conn.slots.value["slot-1"]?.lastAppliedType)
    }

    @Test
    fun `an apply acknowledgement records the backend the satellite named`() {
        conn.attachSlot("slot-1", controllerType = 1)

        conn.applyResults(listOf(okApply(0, appliedType = 2, backend = "hidmaestro")), conn.desiredDescriptors())
        assertEquals("hidmaestro", conn.slots.value["slot-1"]?.lastBackend)

        conn.applyResults(listOf(failedApply(0, result = "noSlots")), conn.desiredDescriptors())
        assertEquals(null, conn.slots.value["slot-1"]?.lastBackend)
    }

    @Test
    fun `a failed apply leaves no applied type`() {
        conn.attachSlot("slot-1", controllerType = 1)

        conn.applyResults(listOf(failedApply(0, result = "noSlots")), conn.desiredDescriptors())

        assertEquals(null, conn.slots.value["slot-1"]?.lastAppliedType)
    }

    @Test
    fun `a failed apply keeps the slot unregistered and surfaces the failure`() {
        conn.attachSlot("slot-1", controllerType = 0)
        val recorder = SessionCallbackRecorder()

        conn.applyResults(
            listOf(failedApply(0, result = "noSlots")),
            conn.desiredDescriptors(),
            onApplyFailures = recorder::onApplyFailures,
        )

        assertEquals(false, conn.slots.value["slot-1"]?.registered)
        assertEquals("noSlots", recorder.applyFailures?.single()?.result)
    }

    @Test
    fun `replugFailed keeps streaming to the still-working previous pad`() {
        conn.attachSlot("slot-1", controllerType = 1) // wanted PlayStation
        val recorder = SessionCallbackRecorder()

        // The satellite kept the old Xbox pad (transactional replug failed).
        conn.applyResults(
            listOf(
                ControllerApplyDto(
                    ctrlIdx = 0,
                    result = ControllerApplyDto.APPLY_REPLUG_FAILED,
                    appliedType = 0,
                    motion = SessionMotionDto(sinkSupportedForType = false, backendOk = true),
                ),
            ),
            sent = conn.desiredDescriptors(),
            onApplyFailures = recorder::onApplyFailures,
        )

        assertEquals(true, conn.slots.value["slot-1"]?.registered)
        assertEquals(ControllerApplyDto.APPLY_REPLUG_FAILED, recorder.applyFailures?.single()?.result)
    }

    @Test
    fun `a failed replug keeps the previous acknowledged caps and touchpad mode`() {
        var caps = BASE_CAPS
        val target = newConnection(wireCapsFor = { caps })
        target.attachSlot("slot-1", controllerType = 0)
        target.applyResults(listOf(okApply(0)), target.desiredDescriptors())
        caps = BASE_CAPS or ControllerDescriptor.CAP_MOTION
        touchpadModes["slot-1"] = ControllerDescriptor.TOUCHPAD_MODE_DS4
        target.setControllerType("slot-1", 1)
        val failed = ControllerApplyDto(0, ControllerApplyDto.APPLY_REPLUG_FAILED, appliedType = 0)

        target.applyResults(listOf(failed), target.desiredDescriptors())

        val binding = target.slots.value.getValue("slot-1")
        assertTrue(binding.registered)
        assertEquals(BASE_CAPS, binding.lastAdvertisedCaps)
        assertEquals(ControllerDescriptor.TOUCHPAD_MODE_OFF, binding.lastAdvertisedTouchpadMode)
    }

    @Test
    fun `streams stay gated until the descriptor is applied`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.attachSlot("slot-1", controllerType = 0)
        connectLive(applied = emptyList()) // nothing confirmed yet

        conn.sendReport("slot-1", buttons = 1, lt = 0, rt = 0, lx = 0, ly = 0, rx = 0, ry = 0)
        verify(exactly = 0) { repo.sendReport(any(), any(), any(), any(), any(), any(), any(), any(), any()) }

        conn.applyResults(listOf(okApply(0)), conn.desiredDescriptors())
        conn.sendReport("slot-1", buttons = 0x42, lt = 10, rt = 20, lx = 30, ly = -40, rx = 50, ry = -60)
        verify { repo.sendReport(7, 0, 0x42, 10, 20, 30, -40, 50, -60) }
    }

    @Test
    fun `sendReport routes to the attached slot's controller index`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.attachSlot("slot-A", controllerType = 0)
        conn.attachSlot("slot-B", controllerType = 0)
        connectLive(handle = 11, applied = listOf(okApply(0), okApply(1)))

        conn.sendReport("slot-B", buttons = 1, lt = 0, rt = 0, lx = 0, ly = 0, rx = 0, ry = 0)

        verify { repo.sendReport(11, 1, 1, 0, 0, 0, 0, 0, 0) }
    }

    @Test
    fun `sendReport for an unknown slot is dropped`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.attachSlot("slot-1", controllerType = 0)
        connectLive(applied = listOf(okApply(0)))

        conn.sendReport("ghost", buttons = 1, lt = 0, rt = 0, lx = 0, ly = 0, rx = 0, ry = 0)

        verify(exactly = 0) { repo.sendReport(any(), eq(99), any(), any(), any(), any(), any(), any(), any()) }
    }

    // ── mic frames ─────────────────────────────────────────────────────────
    //
    // The last gate in front of the wire. Everything above it (toggle, permission, mute, capture)
    // is decided in the capture engine; what is asserted here is that the connection itself never
    // lets a frame past for a slot that has no live pad behind it.

    @Test
    fun `mic frames stay gated until the descriptor is applied`() {
        every { repo.isConnectionAlive(any()) } returns true
        every { repo.sendMicFrame(any(), any(), any()) } returns true
        conn.attachSlot("slot-1", controllerType = 2)
        connectLive(applied = emptyList())

        val window = ShortArray(MIC_FRAME_SAMPLES)
        assertFalse("an unapplied descriptor is a pad the host does not know", conn.sendMicFrame("slot-1", window))
        verify(exactly = 0) { repo.sendMicFrame(any(), any(), any()) }

        conn.applyResults(listOf(okApply(0)), conn.desiredDescriptors())
        assertTrue(conn.sendMicFrame("slot-1", window))
        verify(exactly = 1) { repo.sendMicFrame(7, 0, window) }
    }

    @Test
    fun `mic frames route to the slot's own controller index`() {
        every { repo.isConnectionAlive(any()) } returns true
        every { repo.sendMicFrame(any(), any(), any()) } returns true
        conn.attachSlot("slot-A", controllerType = 2)
        conn.attachSlot("slot-B", controllerType = 2)
        connectLive(handle = 11, applied = listOf(okApply(0), okApply(1)))

        val window = ShortArray(MIC_FRAME_SAMPLES)
        assertTrue(conn.sendMicFrame("slot-B", window))
        verify(exactly = 1) { repo.sendMicFrame(11, 1, window) }
    }

    @Test
    fun `a mic frame for an unknown slot or a dead session never reaches the wire`() {
        every { repo.isConnectionAlive(any()) } returns true
        every { repo.sendMicFrame(any(), any(), any()) } returns true
        conn.attachSlot("slot-1", controllerType = 2)

        val window = ShortArray(MIC_FRAME_SAMPLES)
        // Idle session: no handle to send on.
        assertFalse(conn.sendMicFrame("slot-1", window))

        connectLive(applied = listOf(okApply(0)))
        assertFalse("a slot this connection never had", conn.sendMicFrame("ghost", window))

        conn.markDisconnected()
        assertFalse("a disconnected session sends nothing", conn.sendMicFrame("slot-1", window))
        verify(exactly = 0) { repo.sendMicFrame(any(), any(), any()) }
    }

    @Test
    fun `a refusal below the JNI surface is reported, not swallowed`() {
        // False means nothing left the device (wrong window size, no encoder); the caller's own
        // privacy accounting depends on that being the truth rather than a delivery promise.
        every { repo.isConnectionAlive(any()) } returns true
        every { repo.sendMicFrame(any(), any(), any()) } returns false
        conn.attachSlot("slot-1", controllerType = 2)
        connectLive(applied = listOf(okApply(0)))

        assertFalse(conn.sendMicFrame("slot-1", ShortArray(MIC_FRAME_SAMPLES - 1)))
    }

    @Test
    fun `attaching a second slot allocates a fresh controller index`() {
        conn.attachSlot("slot-A", controllerType = 0)
        conn.attachSlot("slot-B", controllerType = 0)

        assertEquals(0, conn.slots.value["slot-A"]?.controllerIndex)
        assertEquals(1, conn.slots.value["slot-B"]?.controllerIndex)
    }

    @Test
    fun `detaching one slot frees its index for the next attach`() {
        conn.attachSlot("slot-A", controllerType = 0)
        conn.attachSlot("slot-B", controllerType = 0)
        conn.detachSlot("slot-A")

        conn.attachSlot("slot-C", controllerType = 0)
        assertEquals(0, conn.slots.value["slot-C"]?.controllerIndex)
    }

    @Test
    fun `attachSlot for an already-attached slot keeps the original descriptor`() {
        conn.attachSlot("slot-A", controllerType = 0)
        conn.attachSlot("slot-A", controllerType = 1)

        assertEquals(0, conn.slots.value["slot-A"]?.controllerType)
        assertEquals(1, conn.slots.value.size)
    }

    @Test
    fun `renameSlot re-keys a present slot, preserves its descriptor, and returns true`() {
        // The mode is pulled per slot id, not stored in the binding, so a migration keeps it
        // exactly when the provider's backing stores were re-keyed first (the coordinator does).
        touchpadModes["a"] = "ds4"
        touchpadModes["b"] = "ds4"
        conn.attachSlot("a", controllerType = 1)
        assertTrue(conn.renameSlot("a", "b"))
        assertTrue(conn.slots.value.containsKey("b"))
        assertFalse(conn.slots.value.containsKey("a"))
        assertEquals(1, conn.slots.value["b"]?.controllerType)
        assertEquals("ds4", conn.descriptorFor("b")?.touchpadMode)
    }

    @Test
    fun `renameSlot onto an already-present target does not merge`() {
        conn.attachSlot("a", controllerType = 0)
        conn.attachSlot("b", controllerType = 0)
        assertTrue(conn.renameSlot("a", "b"))
        assertTrue(conn.slots.value.containsKey("a"))
        assertTrue(conn.slots.value.containsKey("b"))
    }

    @Test
    fun `renameSlot of an absent source to an absent target returns false`() {
        assertFalse(conn.renameSlot("ghost", "new"))
        assertFalse(conn.slots.value.containsKey("new"))
    }

    @Test
    fun `refreshCapsIfChanged requests a sync when the capability lambda moved`() {
        every { repo.isConnectionAlive(any()) } returns true
        var capsBit = ControllerDescriptor.CAP_MOTION
        val reactive = newConnection(wireCapsFor = { capsBit })
        reactive.attachSlot("slot-1", controllerType = 1)
        connectLive(target = reactive, applied = listOf(okApply(0, appliedType = 1)))
        slotSyncs.clear()

        capsBit = 0
        reactive.refreshCapsIfChanged()

        assertEquals(listOf("slot-1"), slotSyncs)
        reactive.markDisconnected()
    }

    @Test
    fun `refreshCapsIfChanged is idempotent when nothing moved`() {
        every { repo.isConnectionAlive(any()) } returns true
        // A non-off mode proves applyResults stamped lastAdvertisedTouchpadMode: without the
        // stamp every refresh would see off != ds4 and re-sync forever.
        touchpadModes["slot-1"] = "ds4"
        val steady = newConnection(wireCapsFor = { SatelliteConnection.DEFAULT_WIRE_CAPABILITIES })
        steady.attachSlot("slot-1", controllerType = 1)
        connectLive(target = steady, applied = listOf(okApply(0, appliedType = 1)))
        slotSyncs.clear()

        steady.refreshCapsIfChanged()
        steady.refreshCapsIfChanged()

        assertTrue(slotSyncs.isEmpty())
        steady.markDisconnected()
    }

    @Test
    fun `refreshCapsIfChanged skips unapplied slots and idle sessions`() {
        var capsBit = ControllerDescriptor.CAP_MOTION
        val pending = newConnection(wireCapsFor = { capsBit })
        pending.attachSlot("slot-pending", controllerType = 0)

        capsBit = 0
        pending.refreshCapsIfChanged() // idle → no sync
        assertTrue(slotSyncs.isEmpty())
    }

    @Test
    fun `a poll interrupted by disconnect cannot restore the old occupancy or request reconciliation`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            every { repo.getPackedHeartbeatAck(any()) } returns
                packHeartbeatAck(backendAvailable = false, activeControllers = 1, epoch = 6, activeBitmap = 1)
            every { repo.isPointerRefused(any()) } answers {
                conn.markDisconnected()
                false
            }
            val recorder = SessionCallbackRecorder()
            connectLive(epoch = 5, callbacks = recorder.toCallbacks())

            scope.advanceTimeBy(1100)
            assertEquals(SatelliteSessionState.Idle, conn.state.value)
            assertNull(conn.occupancy.value)
            assertEquals(0, recorder.reconciles)
        }

    @Test
    fun `a reused handle cannot inherit a poll from its previous session`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            every { repo.getPackedHeartbeatAck(any()) } returns
                packHeartbeatAck(backendAvailable = false, activeControllers = 1, epoch = 6, activeBitmap = 1)
            every { repo.isPointerRefused(any()) } answers {
                conn.markDisconnected()
                connectLive(handle = 7, epoch = 8)
                false
            }
            val recorder = SessionCallbackRecorder()
            connectLive(handle = 7, epoch = 5, callbacks = recorder.toCallbacks())

            scope.advanceTimeBy(1100)
            assertEquals(8, conn.lastAppliedEpoch)
            assertNull(conn.occupancy.value)
            assertEquals(0, recorder.reconciles)
        }

    @Test
    fun `one poll reconciles against the same heartbeat that updates occupancy`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            val lost = packHeartbeatAck(backendAvailable = false, activeControllers = 0, epoch = 5, activeBitmap = 0)
            val restored = packHeartbeatAck(backendAvailable = true, activeControllers = 1, epoch = 5, activeBitmap = 1)
            every { repo.getPackedHeartbeatAck(any()) } returnsMany listOf(lost, restored)
            val recorder = SessionCallbackRecorder()
            conn.attachSlot("slot-1", controllerType = 0)
            connectLive(epoch = 5, applied = listOf(okApply(0)), callbacks = recorder.toCallbacks())

            scope.advanceTimeBy(1100)
            assertEquals(0, conn.occupancy.value?.activeBitmap)
            assertEquals(1, recorder.reconciles)
            scope.advanceTimeBy(1000)
            assertEquals(1, conn.occupancy.value?.activeBitmap)
            assertEquals(1, recorder.reconciles)
            verify(exactly = 2) { repo.getPackedHeartbeatAck(any()) }
        }

    @Test
    fun `a mixed session records a backend failure before notifying observers and only a success clears it`() {
        conn.attachSlot("a", controllerType = 0)
        conn.attachSlot("b", controllerType = 1)
        val mixed = listOf(okApply(0), failedApply(1))
        val sent = conn.desiredDescriptors()
        val recorder = SessionCallbackRecorder()

        fun recordFailure(failures: List<ControllerApplyDto>) {
            assertEquals(true, features.featuresFor(conn.id)?.backendUnavailable)
            recorder.onApplyFailures(failures)
        }

        conn.applyResults(mixed, sent, ::recordFailure)
        assertEquals(listOf(failedApply(1)), recorder.applyFailures)
        conn.applyResults(listOf(failedApply(1, "noSlots")), sent)
        assertEquals(true, features.featuresFor(conn.id)?.backendUnavailable)
        conn.applyResults(listOf(okApply(1)), sent)
        assertEquals(false, features.featuresFor(conn.id)?.backendUnavailable)
    }

    @Test
    fun `epoch mismatch in the heartbeat ack triggers a reconcile`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            every { repo.getPackedHeartbeatAck(any()) } returns
                packHeartbeatAck(backendAvailable = false, activeControllers = 0, epoch = 9, activeBitmap = 0)

            val recorder = SessionCallbackRecorder()
            conn.attachSlot("slot-1", controllerType = 0)
            connectLive(epoch = 5, applied = listOf(okApply(0)), callbacks = recorder.toCallbacks())

            scope.advanceTimeBy(1100)
            assertTrue(recorder.reconciles > 0)
        }

    @Test
    fun `bitmap mismatch triggers a reconcile even when the epoch matches`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            every { repo.getPackedHeartbeatAck(any()) } returns
                packHeartbeatAck(backendAvailable = false, activeControllers = 0, epoch = 5, activeBitmap = 0)

            val recorder = SessionCallbackRecorder()
            conn.attachSlot("slot-1", controllerType = 0)
            connectLive(epoch = 5, applied = listOf(okApply(0)), callbacks = recorder.toCallbacks())

            scope.advanceTimeBy(1100)
            assertTrue(recorder.reconciles > 0)
        }

    @Test
    fun `matching epoch and bitmap stays quiet`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            every { repo.getPackedHeartbeatAck(any()) } returns
                packHeartbeatAck(backendAvailable = true, activeControllers = 1, epoch = 5, activeBitmap = 1)

            val recorder = SessionCallbackRecorder()
            conn.attachSlot("slot-1", controllerType = 0)
            connectLive(epoch = 5, applied = listOf(okApply(0)), callbacks = recorder.toCallbacks())

            scope.advanceTimeBy(3100)
            assertEquals(0, recorder.reconciles)
        }

    @Test
    fun `no enriched ack yet means no reconcile`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            every { repo.getPackedHeartbeatAck(any()) } returns 0L

            val recorder = SessionCallbackRecorder()
            conn.attachSlot("slot-1", controllerType = 0)
            connectLive(epoch = 5, applied = listOf(okApply(0)), callbacks = recorder.toCallbacks())

            scope.advanceTimeBy(3100)
            assertEquals(0, recorder.reconciles)
        }

    @Test
    fun `counterNeedsRepush fires once the send counter crosses 0xF0000000`() {
        assertFalse(counterNeedsRepush(1L))
        assertFalse(counterNeedsRepush(0xEFFF_FFFFL))
        assertTrue(counterNeedsRepush(0xF000_0000L))
        assertTrue(counterNeedsRepush(0xFFFF_FFFFL))
    }

    @Test
    fun `send counter at the re-PUT threshold fires onRekeyNeeded exactly once`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            every { repo.getSendCounter(any()) } returns COUNTER_REPUSH_THRESHOLD

            val recorder = SessionCallbackRecorder()
            connectLive(callbacks = recorder.toCallbacks())

            // Several alive-poll ticks: the latch must not re-fire while the
            // rotation is still in flight (a re-PUT per tick would storm the server).
            scope.advanceTimeBy(4100)
            assertEquals(1, recorder.rekeys)
        }

    @Test
    fun `send counter below the re-PUT threshold never requests a re-key`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            every { repo.getSendCounter(any()) } returns COUNTER_REPUSH_THRESHOLD - 1

            val recorder = SessionCallbackRecorder()
            connectLive(callbacks = recorder.toCallbacks())

            scope.advanceTimeBy(3100)
            assertEquals(0, recorder.rekeys)
        }

    @Test
    fun `re-key latch re-arms only after the rotation restarts the counter`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            var counter = COUNTER_REPUSH_THRESHOLD
            every { repo.getSendCounter(any()) } answers { counter }

            val recorder = SessionCallbackRecorder()
            connectLive(callbacks = recorder.toCallbacks())

            scope.advanceTimeBy(2100)
            assertEquals(1, recorder.rekeys)

            counter = 1L // rotation installed fresh params, counter restarted
            scope.advanceTimeBy(1100)
            counter = COUNTER_REPUSH_THRESHOLD
            scope.advanceTimeBy(1100)
            assertEquals(2, recorder.rekeys)
        }

    @Test
    fun `close-notify fires onClosedByServer with the reason immediately`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            every { repo.getSessionCloseReason(any()) } returns SatelliteConnection.CLOSE_REASON_UNPAIRED

            val recorder = SessionCallbackRecorder()
            connectLive(callbacks = recorder.toCallbacks())

            // One alive-poll tick, not the 5-miss death window.
            scope.advanceTimeBy(1100)
            assertEquals(SatelliteConnection.CLOSE_REASON_UNPAIRED, recorder.closedReason)
            assertFalse(recorder.died)
        }

    @Test
    fun `heartbeat death still fires onDead after the miss window`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns false

            val recorder = SessionCallbackRecorder()
            connectLive(callbacks = recorder.toCallbacks())

            scope.advanceTimeBy(5100)
            assertTrue(recorder.died)
        }

    private class SessionCallbackRecorder {
        var died: Boolean = false
        var closedReason: Int = -1
        var reconciles: Int = 0
        var rekeys: Int = 0
        var applyFailures: List<ControllerApplyDto>? = null

        fun onDead() {
            died = true
        }

        fun onClosedByServer(reason: Int) {
            closedReason = reason
        }

        fun onReconcileNeeded() {
            reconciles++
        }

        fun onRekeyNeeded() {
            rekeys++
        }

        fun onApplyFailures(failures: List<ControllerApplyDto>) {
            applyFailures = failures
        }

        fun toCallbacks(): SatelliteConnection.SessionCallbacks =
            SatelliteConnection.SessionCallbacks(
                onDead = ::onDead,
                onClosedByServer = ::onClosedByServer,
                onReconcileNeeded = ::onReconcileNeeded,
                onRekeyNeeded = ::onRekeyNeeded,
                onApplyFailures = ::onApplyFailures,
            )
    }

    @Test
    fun `matchesAppliedView is true when applied set equals desired set`() {
        conn.attachSlot("slot-A", controllerType = 1)
        conn.attachSlot("slot-B", controllerType = 0)
        val view =
            SessionViewDto(
                connectionId = "conn_abc",
                epoch = 3,
                controllers =
                    listOf(
                        SessionViewControllerDto(ctrlIdx = 0, active = true, appliedType = 1),
                        SessionViewControllerDto(ctrlIdx = 1, active = true, appliedType = 0),
                    ),
            )
        assertTrue(conn.matchesAppliedView(view))
    }

    @Test
    fun `matchesAppliedView is false on a missing slot or a type divergence`() {
        conn.attachSlot("slot-A", controllerType = 1)
        val missing = SessionViewDto(controllers = emptyList())
        assertFalse(conn.matchesAppliedView(missing))

        val wrongType =
            SessionViewDto(
                controllers = listOf(SessionViewControllerDto(ctrlIdx = 0, active = true, appliedType = 0)),
            )
        assertFalse(conn.matchesAppliedView(wrongType))
    }

    @Test
    fun `matchesAppliedView is false when mouse is wanted but not granted`() {
        touchpadModes["slot-1"] = ControllerDescriptor.TOUCHPAD_MODE_MOUSE
        conn.attachSlot("slot-1", controllerType = 1)
        val view =
            SessionViewDto(
                connectionId = "conn_abc",
                epoch = 1,
                controllers = listOf(SessionViewControllerDto(ctrlIdx = 0, active = true, appliedType = 1)),
                hostFeatures = HostFeaturesDto(HostFeatureGrantDto(granted = false)),
            )
        assertFalse(conn.matchesAppliedView(view))
        val granted = view.copy(hostFeatures = HostFeaturesDto(HostFeatureGrantDto(granted = true)))
        assertTrue(conn.matchesAppliedView(granted))
    }

    @Test
    fun `markConnected records the mouse grant and markDisconnected clears it`() {
        every { repo.startHeartbeat(any()) } just Runs
        every { repo.isConnectionAlive(any()) } returns true

        conn.attachSlot("slot-1", controllerType = 0)
        connectLive(applied = listOf(okApply(0)), mouseControlGranted = true)
        assertTrue(conn.mouseControlGranted)

        conn.markDisconnected()
        assertFalse(conn.mouseControlGranted)
    }

    @Test
    fun `markConnected from IDLE is rejected and leaves state IDLE`() {
        val grant = SatelliteConnection.SessionGrant(handle = 11, connectionId = "c", epoch = 0, applied = emptyList())
        val adopted = conn.markConnected(grant, callbacks())

        assertFalse(adopted)
        assertEquals(SatelliteSessionState.Idle, conn.state.value)
        assertEquals(-1, conn.handle)
        verify(exactly = 0) { repo.startHeartbeat(any()) }
    }

    @Test
    fun `second markConnected while already CONNECTED preserves original handle`() {
        every { repo.isConnectionAlive(any()) } returns true

        connectLive(handle = 1)
        val adopted =
            conn.markConnected(
                SatelliteConnection.SessionGrant(handle = 2, connectionId = "second", epoch = 0, applied = emptyList()),
                callbacks(),
            )

        assertFalse(adopted)
        assertEquals(SatelliteSessionState.Live, conn.state.value)
        assertEquals(1, conn.handle)
        assertEquals("conn_abc", conn.connectionId)
        verify(exactly = 1) { repo.startHeartbeat(any()) }
    }

    @Test
    fun `markConnecting from CONNECTED is ignored so a live session isn't demoted`() {
        every { repo.isConnectionAlive(any()) } returns true
        connectLive(handle = 4)
        conn.markConnecting()

        assertEquals(SatelliteSessionState.Live, conn.state.value)
        assertEquals(4, conn.handle)
    }

    @Test
    fun `markDisconnected from IDLE is a no-op and touches no native handles`() {
        conn.markDisconnected()

        assertEquals(SatelliteSessionState.Idle, conn.state.value)
        verify(exactly = 0) { repo.stopHeartbeat(any()) }
        verify(exactly = 0) { repo.closeSocket(any()) }
    }

    @Test
    fun `updateServer replaces server snapshot`() {
        val newServer = server.copy(name = "Renamed")
        conn.updateServer(newServer)
        assertEquals("Renamed", conn.server.value.name)
    }

    @Test
    fun `adoptEpoch updates the reconcile reference`() {
        every { repo.isConnectionAlive(any()) } returns true
        connectLive(epoch = 1)
        conn.adoptEpoch(8)
        assertEquals(8, conn.lastAppliedEpoch)
    }

    @Test
    fun `applyDesired attaches every desired slot with its type`() {
        conn.applyDesired(mapOf("slot-A" to 1, "slot-B" to 0))

        assertEquals(1, conn.slots.value["slot-A"]?.controllerType)
        assertEquals(0, conn.slots.value["slot-B"]?.controllerType)
        assertEquals(
            setOf(0, 1),
            conn.slots.value.values
                .map { it.controllerIndex }
                .toSet(),
        )
    }

    @Test
    fun `applyDesired detaches slots absent from the desired set`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.applyDesired(mapOf("slot-A" to 0, "slot-B" to 0))
        connectLive(applied = listOf(okApply(0), okApply(1)))

        conn.applyDesired(mapOf("slot-A" to 0))

        assertNull(conn.slots.value["slot-B"])
        assertEquals(listOf(1), slotRemovals)
    }

    @Test
    fun `applyDesired updates a changed type in place`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.applyDesired(mapOf("slot-A" to 0))
        connectLive(applied = listOf(okApply(0)))
        slotSyncs.clear()

        conn.applyDesired(mapOf("slot-A" to 1))

        assertEquals(1, conn.slots.value["slot-A"]?.controllerType)
        assertEquals(listOf("slot-A"), slotSyncs)
    }

    @Test
    fun `applyDesired with an unchanged set is silent`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.applyDesired(mapOf("slot-A" to 1))
        connectLive(applied = listOf(okApply(0, appliedType = 1)))
        slotSyncs.clear()

        conn.applyDesired(mapOf("slot-A" to 1))

        assertTrue(slotSyncs.isEmpty())
        assertTrue(slotRemovals.isEmpty())
    }

    @Test
    fun `applyDesired treats a same-type remove+add pair as a rename that keeps the pad alive`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.applyDesired(mapOf("slot-fw" to 1))
        connectLive(applied = listOf(okApply(0, appliedType = 1)))
        slotSyncs.clear()

        conn.applyDesired(mapOf("slot-usb" to 1))

        val renamed = conn.slots.value["slot-usb"]
        assertEquals(0, renamed?.controllerIndex)
        assertTrue(renamed?.registered == true)
        assertNull(conn.slots.value["slot-fw"])
        assertTrue(slotSyncs.isEmpty())
        assertTrue(slotRemovals.isEmpty())
    }

    @Test
    fun `applyDesired re-key with a different type is a real detach and attach`() {
        every { repo.isConnectionAlive(any()) } returns true
        conn.applyDesired(mapOf("slot-fw" to 1))
        connectLive(applied = listOf(okApply(0, appliedType = 1)))
        slotSyncs.clear()

        conn.applyDesired(mapOf("slot-usb" to 0))

        assertEquals(listOf(0), slotRemovals)
        assertEquals(listOf("slot-usb"), slotSyncs)
        assertTrue(conn.slots.value["slot-usb"]?.registered == false)
    }

    @Test
    fun `applyDesired rename among unchanged siblings still renames`() {
        conn.applyDesired(mapOf("slot-fw" to 1, "virtual" to 0))
        val fwIndex = conn.slots.value["slot-fw"]!!.controllerIndex

        conn.applyDesired(mapOf("slot-usb" to 1, "virtual" to 0))

        assertEquals(fwIndex, conn.slots.value["slot-usb"]?.controllerIndex)
        assertEquals(2, conn.slots.value.size)
    }

    @Test
    fun `concurrent disconnects tear the native session down exactly once`() {
        repeat(50) { round ->
            val handle = 100 + round
            connectLive(handle = handle)
            val gate = CountDownLatch(1)
            val workers =
                List(4) {
                    thread {
                        gate.await()
                        conn.markDisconnected()
                    }
                }
            gate.countDown()
            workers.forEach { it.join() }
            assertEquals(SatelliteSessionState.Idle, conn.state.value)
            assertEquals(-1, conn.handle)
            verify(exactly = 1) { repo.stopHeartbeat(handle) }
            verify(exactly = 1) { repo.closeSocket(handle) }
        }
    }

    @Test
    fun `a repeated disconnect still settles the session without touching native twice`() {
        connectLive(handle = 9)
        conn.markDisconnected()
        conn.markDisconnected()
        assertEquals(SatelliteSessionState.Idle, conn.state.value)
        verify(exactly = 1) { repo.stopHeartbeat(9) }
        verify(exactly = 1) { repo.closeSocket(9) }
    }

    @Test
    fun `two missed heartbeats flip the session to Faltering`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns false
            connectLive()

            scope.advanceTimeBy(1100)
            assertEquals(SatelliteSessionState.Live, conn.state.value)

            scope.advanceTimeBy(1000)
            assertEquals(SatelliteSessionState.Faltering, conn.state.value)
        }

    @Test
    fun `an alive tick after Faltering returns to Live and resets the miss count`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns false
            val recorder = SessionCallbackRecorder()
            connectLive(callbacks = recorder.toCallbacks())
            scope.advanceTimeBy(2100)
            assertEquals(SatelliteSessionState.Faltering, conn.state.value)

            every { repo.isConnectionAlive(any()) } returns true
            scope.advanceTimeBy(1000)
            assertEquals(SatelliteSessionState.Live, conn.state.value)

            // One fresh miss is one miss, not the third: the session neither falters nor dies yet.
            every { repo.isConnectionAlive(any()) } returns false
            scope.advanceTimeBy(1000)
            assertEquals(SatelliteSessionState.Live, conn.state.value)
            scope.advanceTimeBy(2000)
            assertFalse(recorder.died)
        }

    @Test
    fun `going live starts the session's native receive thread once, before its heartbeat`() =
        connTest {
            val live = newConnection()
            try {
                connectLive(target = live, handle = 7)
                scope.advanceTimeBy(1100)

                verifyOrder {
                    repo.startReceive(7)
                    repo.startHeartbeat(7)
                }
                verify(exactly = 1) { repo.startReceive(7) }
            } finally {
                live.markDisconnected()
            }
        }

    @Test
    fun `renameSlot carries the motion backend status to the new id`() {
        val store = SatelliteMotionBackendStatusStore()
        val tracked = newConnection(store = store)
        val id = satelliteConnectionIdFor(server)
        val status =
            com.tinkernorth.dish.source.store
                .SatelliteMotionBackendStatus(sinkSupportedForType = true, backendOk = true)
        tracked.attachSlot("a", controllerType = 1)
        store.setStatus(id, "a", status)

        tracked.renameSlot("a", "b")

        assertEquals(status, store.statusFor(id, "b"))
        assertNull(store.statusFor(id, "a"))
    }

    @Test
    fun `renameSlot to itself is a no-op`() {
        conn.attachSlot("a", controllerType = 1)
        val before = conn.slots.value

        assertTrue(conn.renameSlot("a", "a"))
        assertFalse(conn.renameSlot("ghost", "ghost"))
        assertEquals(before, conn.slots.value)
    }

    @Test
    fun `detachSlot clears the slot's motion backend status`() {
        val store = SatelliteMotionBackendStatusStore()
        val tracked = newConnection(store = store)
        val id = satelliteConnectionIdFor(server)
        tracked.attachSlot("a", controllerType = 1)
        store.setStatus(
            id,
            "a",
            com.tinkernorth.dish.source.store
                .SatelliteMotionBackendStatus(true, true),
        )

        tracked.detachSlot("a")

        assertNull(store.statusFor(id, "a"))
    }

    @Test
    fun `markDisconnected clears every motion backend status of the connection`() {
        val store = SatelliteMotionBackendStatusStore()
        val tracked = newConnection(store = store)
        val id = satelliteConnectionIdFor(server)
        tracked.attachSlot("a", controllerType = 1)
        tracked.attachSlot("b", controllerType = 1)
        connectLive(target = tracked, applied = listOf(okApply(0, appliedType = 1), okApply(1, appliedType = 1)))
        assertEquals(2, store.slotStatusesFor(id, listOf("a", "b")).size)
        store.setStatus(
            "satellite:other",
            "a",
            com.tinkernorth.dish.source.store
                .SatelliteMotionBackendStatus(true, true),
        )

        tracked.markDisconnected()

        assertTrue(store.slotStatusesFor(id, listOf("a", "b")).isEmpty())
        assertEquals(1, store.slotStatusesFor("satellite:other", listOf("a")).size)
    }

    @Test
    fun `pollOccupancy reads packed atomic heartbeat ack tear-free across pre-ack, active, and idle`() =
        connTest {
            every { repo.isConnectionAlive(any()) } returns true
            every { repo.getPackedHeartbeatAck(any()) } returns 0L
            every { repo.isPointerRefused(any()) } returns false
            connectLive()

            scope.advanceTimeBy(1100)
            assertNull(conn.occupancy.value)

            every { repo.getPackedHeartbeatAck(any()) } returns
                packHeartbeatAck(backendAvailable = true, activeControllers = 1, epoch = 2, activeBitmap = 0b01)
            scope.advanceTimeBy(1000)
            assertEquals(
                SatelliteLiveOccupancy(
                    totalActiveControllers = 1,
                    activeBitmap = 0b01,
                    vigemAvailable = true,
                    pointerRefused = false,
                ),
                conn.occupancy.value,
            )

            every { repo.getPackedHeartbeatAck(any()) } returns
                packHeartbeatAck(backendAvailable = false, activeControllers = 0, epoch = 3, activeBitmap = 0)
            scope.advanceTimeBy(1000)
            assertEquals(
                SatelliteLiveOccupancy(
                    totalActiveControllers = 0,
                    activeBitmap = 0,
                    vigemAvailable = false,
                    pointerRefused = false,
                ),
                conn.occupancy.value,
            )
        }

    @Test
    fun `lowestFreeIndex takes the first gap and zero for an empty set`() {
        assertEquals(0, lowestFreeIndex(emptyList()))
        assertEquals(1, lowestFreeIndex(listOf(0, 2)))
        assertEquals(3, lowestFreeIndex(listOf(2, 0, 1)))
    }

    private companion object {
        // What wireCaps gives every pad; the tests build caps
        // words on top of it the way the composer does.
        const val BASE_CAPS =
            ControllerDescriptor.CAP_ANALOG_TRIGGERS or ControllerDescriptor.CAP_RUMBLE

        // 20 ms of mono at 48 kHz, the only window MSG_MIC_AUDIO carries.
        const val MIC_FRAME_SAMPLES = 960
    }
}
