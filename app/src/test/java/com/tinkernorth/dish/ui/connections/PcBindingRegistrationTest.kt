// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionsComposer
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.SlotTopologyComposer
import com.tinkernorth.dish.composer.SlotTopologyController
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.fakes.FakeConnectionDetailCopy
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteConnectionManagerFixture
import com.tinkernorth.dish.source.connection.SatelliteLiveOccupancy
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.store.ControllerTypeStore
import com.tinkernorth.dish.source.store.SlotBindingStore
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.ui.main.ApplyState
import com.tinkernorth.dish.ui.main.BindingDraft
import com.tinkernorth.dish.ui.main.BindingHost
import com.tinkernorth.dish.ui.main.BindingLink
import com.tinkernorth.dish.ui.main.BindingSnapshot
import com.tinkernorth.dish.ui.main.ConfigUiState
import com.tinkernorth.dish.ui.main.ConfigureBindingsApplier
import com.tinkernorth.dish.ui.screens.hostDestinationMetaMap
import com.tinkernorth.dish.ui.screens.mapSessionBar
import com.tinkernorth.dish.ui.screens.pcDetailUiFor
import com.tinkernorth.dish.ui.screens.satelliteKnownCardUiForPlatform
import com.tinkernorth.dish.ui.screens.sessionBarStringsFrom
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PcBindingRegistrationTest : SatelliteConnectionManagerFixture() {
    private val registry = mockk<PhysicalGamepadRegistry>()

    private fun bindingHub(manager: SatelliteConnectionManager): ConnectionCoordinator {
        every { registry.devices } returns MutableStateFlow(emptyMap())
        every { store.rememberedSatellitesFlow } returns MutableStateFlow(emptyList())
        every { store.rememberedBtFlow } returns MutableStateFlow(emptyList())
        every { store.satelliteSharedKeyIdsFlow } returns MutableStateFlow(emptySet())
        every { store.refusedSatelliteIdsFlow } returns MutableStateFlow(emptySet())
        every { store.rememberedBt() } returns emptyList()
        val bluetooth =
            mockk<BluetoothGamepadRegistry> {
                every { states } returns MutableStateFlow(emptyMap())
                every { staleBtIds } returns MutableStateFlow(emptyMap())
                every { closedByThePerson } returns MutableStateFlow(emptySet())
            }
        val moonlight =
            mockk<MoonlightConnectionManager> {
                every { connections } returns MutableStateFlow(emptyMap())
                every { discovered } returns MutableStateFlow(emptyList())
                every { remembered } returns MutableStateFlow(emptyList())
            }
        val bindings = SlotBindingStore()
        val types = ControllerTypeStore()
        val topology = SlotTopologyComposer(bindings, types, scope)
        SlotTopologyController(topology, manager, scope).onStart(mockk())
        val summaries = ConnectionsComposer(FakeConnectionDetailCopy(), manager, bluetooth, moonlight, store, bindings, types, scope)
        return ConnectionCoordinator(manager, bluetooth, moonlight, store, bindings, types, mockk(), summaries, registry)
    }

    private fun bindPhone(
        manager: SatelliteConnectionManager,
        hub: ConnectionCoordinator,
    ): ConfigureBindingsApplier {
        val pads = PhysicalPadSources(registry, mockk(), mockk(), mockk(), mockk())
        val applier = ConfigureBindingsApplier(context, scope, hub, pads, mockk(), manager)
        val host = BindingHost(serverId, server.name, ConnectionKind.SATELLITE)
        val snapshot = BindingSnapshot(VIRTUAL_SLOT_ID, "Phone", BindingLink.ONSCREEN, false, false, false)
        val draft = BindingDraft(serverId, CONTROLLER_TYPE_XBOX, directOn = false, motionOn = false)
        applier.apply(ConfigUiState(loaded = true, snapshot = snapshot, hosts = listOf(host), draft = draft))
        scope.testScheduler.runCurrent()
        return applier
    }

    private fun row(
        hub: ConnectionCoordinator,
        facts: SatelliteRowsContext = SatelliteRowsContext(),
    ): SatelliteRow.Known {
        val rows = satelliteRows(hub.connections.value, emptyList(), hostFeaturesStore.state.value, facts)
        return rows.single() as SatelliteRow.Known
    }

    private fun sessionBar(hub: ConnectionCoordinator) =
        mapSessionBar(
            hub.connections.value,
            hostFeaturesStore.state.value,
            MicIndicatorState.HIDDEN,
            PlayState.Idle,
            sessionBarStringsFrom(context),
        )

    @Test
    fun `a controller refused for lack of slots stays assigned but the PC only streams after a successful retry`() =
        runMgrTest { manager, _ ->
            stubLiveSession()
            coEvery {
                discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any())
            } returns ok("""{"epoch":2,"controller":{"ctrlIdx":0,"result":"noSlots"}}""") andThen
                ok("""{"epoch":3,"controller":{"ctrlIdx":0,"result":"ok","appliedType":0}}""")
            connectLive(manager)
            val hub = bindingHub(manager)
            val applier = bindPhone(manager, hub)
            scope.testScheduler.advanceTimeBy(AFTER_APPLY_TIMEOUT_MS)
            scope.testScheduler.runCurrent()

            assertTrue(applier.applyState.value is ApplyState.Finished)
            val connection = requireNotNull(manager.get(serverId))
            val refused = connection.slots.value.getValue(VIRTUAL_SLOT_ID)
            assertEquals("noSlots", refused.lastApplyResult)
            assertEquals(false, refused.registered)
            assertEquals(listOf(VIRTUAL_SLOT_ID), row(hub).summary.boundSlotIds)
            val card = mapSatelliteKnownCard(row(hub))
            assertEquals(R.string.pc_status_online, card.status.stateRes)
            assertEquals(R.plurals.dish_n_slots_free, card.session.text?.resId)

            connection.retrySlot(VIRTUAL_SLOT_ID)
            scope.testScheduler.runCurrent()
            assertEquals(R.string.pc_status_streaming, mapSatelliteKnownCard(row(hub)).status.stateRes)
            assertEquals(1, sessionBar(hub).entries.single().padCount)

            hub.unbind(VIRTUAL_SLOT_ID)
            scope.testScheduler.runCurrent()
            assertEquals(R.string.pc_status_online, mapSatelliteKnownCard(row(hub)).status.stateRes)
            assertFalse(sessionBar(hub).visible)
        }

    @Test
    fun `a pending controller never appears on the session bar and cancellation survives a late refusal`() =
        runMgrTest { manager, _ ->
            stubLiveSession()
            val answer = CompletableDeferred<Unit>()
            coEvery {
                discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any())
            } coAnswers {
                answer.await()
                ok("""{"epoch":2,"controller":{"ctrlIdx":0,"result":"noSlots"}}""")
            }
            connectLive(manager)
            val hub = bindingHub(manager)
            val applier = bindPhone(manager, hub)
            assertTrue(applier.applyState.value is ApplyState.Running)
            assertFalse(sessionBar(hub).visible)

            applier.cancelApply()
            answer.complete(Unit)
            scope.testScheduler.runCurrent()
            assertEquals(ApplyState.Idle, applier.applyState.value)
            assertTrue(row(hub).summary.boundSlotIds.isEmpty())
            assertFalse(sessionBar(hub).visible)
        }

    @Test
    fun `a refused controller stays editable on the PC without claiming a numbered slot`() =
        runMgrTest { manager, _ ->
            stubLiveSession()
            coEvery {
                discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any())
            } returns ok("""{"epoch":2,"controller":{"ctrlIdx":0,"result":"pluginFailed"}}""")
            every { context.getString(R.string.dish_waiting) } returns "Waiting"
            connectLive(manager)
            val hub = bindingHub(manager)
            bindPhone(manager, hub)
            val facts = SatelliteRowsContext(maxSlotsById = mapOf(serverId to 1))
            val state = ConnectionsUiState.Empty.copy(satelliteRows = listOf(row(hub, facts)))
            val detail = requireNotNull(pcDetailUiFor(context, state, serverId))

            assertTrue(detail.canBindController)
            assertEquals(0, detail.ownSlots)
            assertEquals(0, hostDestinationMetaMap(state).getValue(serverId).usedSlots)
            val item = detail.boundControllers.single()
            assertEquals(VIRTUAL_SLOT_ID, item.slotId)
            assertEquals("Waiting", item.detail)
        }

    @Test
    fun `a refused controller does not claim a peer slot or the name of another registered pad`() =
        runMgrTest { manager, _ ->
            stubLiveSession()
            coEvery {
                discoveryRepo.putController(any(), any(), any(), any(), any(), any(), any())
            } returns ok("""{"epoch":2,"controller":{"ctrlIdx":0,"result":"noSlots"}}""") andThen
                ok("""{"epoch":3,"controller":{"ctrlIdx":1,"result":"ok","appliedType":0}}""")
            connectLive(manager)
            val hub = bindingHub(manager)
            bindPhone(manager, hub)
            val peers = SatelliteLiveOccupancy(2, 0, true, false)
            val occupied = row(hub, SatelliteRowsContext(occupancyById = mapOf(serverId to peers)))
            assertEquals(2, occupied.otherSlots)
            assertEquals(0, satelliteKnownCardUiForPlatform(context, occupied).ownSlots)

            hub.bind("pad", serverId, CONTROLLER_TYPE_XBOX)
            scope.testScheduler.runCurrent()
            val names = mapOf(VIRTUAL_SLOT_ID to "Phone", "pad" to "Pad")
            val mixed = row(hub, SatelliteRowsContext(padNames = names))
            assertEquals(2, mixed.summary.boundSlotIds.size)
            assertEquals(1, satelliteKnownCardUiForPlatform(context, mixed).ownSlots)
            assertEquals("Pad", mapSatelliteKnownCard(mixed).session.text?.stringArg)
        }

    private companion object {
        const val AFTER_APPLY_TIMEOUT_MS = 8_001L
    }
}
