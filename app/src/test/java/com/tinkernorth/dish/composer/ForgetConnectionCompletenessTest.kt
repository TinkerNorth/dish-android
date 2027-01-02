// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.PerGameSettingsKey
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.RememberedScreenApp
import com.tinkernorth.dish.core.model.RememberedScreenApps
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.net.HostProtocolKind
import com.tinkernorth.dish.core.net.WakeOnLanPort
import com.tinkernorth.dish.fakes.FakeConnectionDetailCopy
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.AppArtRepository
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBtRepository
import com.tinkernorth.dish.repository.RememberedSatelliteRepository
import com.tinkernorth.dish.repository.RememberedScreenAppsRepository
import com.tinkernorth.dish.repository.RememberedScreenGrant
import com.tinkernorth.dish.repository.RememberedScreenGrantRepository
import com.tinkernorth.dish.repository.ReversingSealer
import com.tinkernorth.dish.repository.SatelliteCapabilitiesRepository
import com.tinkernorth.dish.repository.SatelliteCatalogRepository
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.SatelliteSharedKeyRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.store.ControllerTypeStore
import com.tinkernorth.dish.source.store.LightBarEnabledStore
import com.tinkernorth.dish.source.store.PerGameStreamSettingsStore
import com.tinkernorth.dish.source.store.PlayControlModeStore
import com.tinkernorth.dish.source.store.RememberedMacStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SatelliteHostRuntime
import com.tinkernorth.dish.source.store.SatelliteHostRuntimeStore
import com.tinkernorth.dish.source.store.SatelliteMotionBackendStatus
import com.tinkernorth.dish.source.store.SatelliteMotionBackendStatusStore
import com.tinkernorth.dish.source.store.SatelliteScreenFacts
import com.tinkernorth.dish.source.store.ScreenAccess
import com.tinkernorth.dish.source.store.ScreenGrantStore
import com.tinkernorth.dish.source.store.ScreenNoticeStore
import com.tinkernorth.dish.source.store.SlotBindingStore
import com.tinkernorth.dish.source.store.StreamQuickSettingsStore
import com.tinkernorth.dish.source.store.parseStorageKey
import com.tinkernorth.dish.source.store.storageKeyOf
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * X-18 completeness guard: forgetting a Satellite or Moonlight PC must erase every per-PC
 * preference, cached fact, screen app/grant record, MAC/protocol override, stream quality override,
 * per-game override, per-(PC, app) play control mode, and artwork cache for that host while leaving
 * global preferences and sibling hosts untouched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ForgetConnectionCompletenessTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `forgetConnection wipes every per-PC store for a Satellite host and preserves sibling hosts`() {
        val f = Fixture()
        val victim = "satellite:mid:victim"
        val sibling = "satellite:mid:sibling"
        f.seedHost(victim, ip = "192.168.1.50", mac = "AA:BB:CC:DD:EE:01", appId = "steam")
        f.seedHost(sibling, ip = "192.168.1.51", mac = "AA:BB:CC:DD:EE:02", appId = "steam")
        f.playControlModes.setPadOverlayOpacity(0.65f)

        f.hub.forgetConnection(victim)

        f.assertHostCompletelyCleared(victim)
        verify(exactly = 1) { f.satellite.forget(victim) }
        verify(exactly = 1) { f.artRepo.evictHost(victim) }
        verify(exactly = 1) { f.catalog.clearConnection(victim) }
        verify(exactly = 1) { f.capabilities.clearConnection(victim) }
        assertEquals(listOf(victim), f.wakeOnLan.cancelledIds)

        f.assertHostStillPresent(sibling, mac = "AA:BB:CC:DD:EE:02", appId = "steam")
        assertEquals(0.65f, f.playControlModes.state.value.padOverlayOpacity, 0.001f)
    }

    @Test
    fun `forgetConnection wipes every per-PC store for a Moonlight host including screen apps and stream overrides`() {
        val f = Fixture()
        val victim = "moonlight:uid:victim"
        val sibling = "moonlight:uid:victim-2"
        f.seedHost(victim, ip = "192.168.1.60", mac = "11:22:33:44:55:01", appId = "cyberpunk")
        f.seedHost(sibling, ip = "192.168.1.61", mac = "11:22:33:44:55:02", appId = "cyberpunk")

        f.hub.forgetConnection(victim)

        f.assertHostCompletelyCleared(victim)
        verify(exactly = 1) { f.moonlight.forget(victim) }
        verify(exactly = 1) { f.artRepo.evictHost(victim) }
        assertEquals(listOf(victim), f.wakeOnLan.cancelledIds)

        // Ensure prefix-similar sibling ("moonlight:uid:victim-2") is never harmed by prefix cleanup.
        f.assertHostStillPresent(sibling, mac = "11:22:33:44:55:02", appId = "cyberpunk")
    }

    @Test
    fun `forgetConnection erases corrupt and unreadable per-game disk keys for the forgotten host`() {
        val victim = "satellite:mid:victim"
        val sibling = "satellite:mid:sibling"
        val victimCorruptKey = storageKeyOf(PerGameSettingsKey(victim, "broken-app"))
        val siblingCorruptKey = storageKeyOf(PerGameSettingsKey(sibling, "broken-app"))
        val f =
            Fixture(
                initialPerGameBacking =
                    mutableMapOf(
                        victimCorruptKey to "{corrupt per-game json",
                        siblingCorruptKey to "{corrupt sibling json",
                    ),
            )
        f.seedHost(victim, ip = "192.168.1.50", mac = "AA:BB:CC:DD:EE:01", appId = "steam")
        f.seedHost(sibling, ip = "192.168.1.51", mac = "AA:BB:CC:DD:EE:02", appId = "steam")

        f.hub.forgetConnection(victim)

        assertFalse("corrupt disk key for victim must be erased on Forget", victimCorruptKey in f.perGameBacking)
        assertEquals(
            "corrupt disk key for sibling host must stay untouched",
            "{corrupt sibling json",
            f.perGameBacking[siblingCorruptKey],
        )
    }

    private inner class Fixture(
        initialPerGameBacking: MutableMap<String, Any?> = mutableMapOf(),
    ) {
        private val connStorePrefs = mapBackedPrefs()
        private val macPrefs = mapBackedPrefs()
        private val quickPrefs = mapBackedPrefs()
        private val perGamePrefs = mapBackedPrefs(initialPerGameBacking)
        private val playModePrefs = mapBackedPrefs()
        val perGameBacking: MutableMap<String, Any?> get() = perGamePrefs.second

        val store =
            ConnectionStore(
                satellites = RememberedSatelliteRepository(connStorePrefs.first, json),
                bt = RememberedBtRepository(connStorePrefs.first, json),
                satelliteKeys = SatelliteSharedKeyRepository(connStorePrefs.first, ReversingSealer()),
                satellitePins = SatellitePinRepository(connStorePrefs.first),
                screenGrants = RememberedScreenGrantRepository(connStorePrefs.first, json),
                screenApps = RememberedScreenAppsRepository(connStorePrefs.first, json),
            )
        val macStore = RememberedMacStore(macPrefs.first)
        val quickStore = StreamQuickSettingsStore(quickPrefs.first)
        val perGameStore = PerGameStreamSettingsStore(perGamePrefs.first)
        val playControlModes = PlayControlModeStore(playModePrefs.first)
        val artRepo = mockk<AppArtRepository>(relaxed = true)
        val wakeOnLan = RecordingWakeOnLanPort()
        val features = SatelliteHostFeaturesStore()
        val runtime = SatelliteHostRuntimeStore()
        val motionBackend = SatelliteMotionBackendStatusStore()
        val screenGrantsStore = ScreenGrantStore()
        val catalog = mockk<SatelliteCatalogRepository>(relaxed = true)
        val capabilities = mockk<SatelliteCapabilitiesRepository>(relaxed = true)
        val bindingStore = SlotBindingStore()
        val typeStore = ControllerTypeStore()
        val satellite =
            mockk<SatelliteConnectionManager> {
                every { connections } returns MutableStateFlow(emptyMap())
                every { discoveredServers } returns MutableStateFlow(emptyList())
                every { staleSatelliteIds } returns MutableStateFlow(emptySet())
                every { closedByThePerson } returns MutableStateFlow(emptySet())
                justRun { forget(any()) }
            }
        val bt =
            mockk<BluetoothGamepadRegistry>(relaxed = true) {
                every { states } returns MutableStateFlow(emptyMap())
                every { staleBtIds } returns MutableStateFlow(emptyMap())
                every { closedByThePerson } returns MutableStateFlow(emptySet())
            }
        val moonlight =
            mockk<MoonlightConnectionManager> {
                every { connections } returns MutableStateFlow(emptyMap())
                every { discovered } returns MutableStateFlow(emptyList())
                every { remembered } returns MutableStateFlow(emptyList())
                justRun { forget(any()) }
            }
        private val registry =
            mockk<PhysicalGamepadRegistry>(relaxed = true) {
                every { devices } returns MutableStateFlow(emptyMap())
            }
        private val scope = TestScope(StandardTestDispatcher())

        val hub: ConnectionCoordinator =
            ConnectionCoordinator(
                satellite = satellite,
                bt = bt,
                moonlight = moonlight,
                store = store,
                slotStores = SlotBindingStores(bindingStore, typeStore, LightBarEnabledStore(null)),
                hostFacts =
                    SatelliteHostFacts(
                        features = features,
                        runtime = runtime,
                        motionBackend = motionBackend,
                        catalog = catalog,
                        capabilities = capabilities,
                        screen = SatelliteScreenFacts(screenGrantsStore, ScreenNoticeStore()),
                    ),
                composer =
                    ConnectionsComposer(
                        copy = FakeConnectionDetailCopy(),
                        satellite = satellite,
                        bt = bt,
                        moonlight = moonlight,
                        store = store,
                        bindingStore = bindingStore,
                        typeStore = typeStore,
                        scope = scope,
                    ),
                gamepadRegistry = registry,
                hostCleanup =
                    HostStateCleanup(
                        appArtRepository = artRepo,
                        rememberedMacStore = macStore,
                        streamQuickSettingsStore = quickStore,
                        perGameStreamSettingsStore = perGameStore,
                        playControlModeStore = playControlModes,
                        wakeOnLan = wakeOnLan,
                    ),
            )

        fun seedHost(
            hostId: String,
            ip: String,
            mac: String,
            appId: String,
        ) {
            if (hostId.startsWith("satellite:")) {
                store.rememberSatellite(
                    DiscoveredServer("PC-$hostId", ip, 9876, 9443, 9443, hostId.removePrefix("satellite:mid:")),
                )
            }
            bindingStore.bind("virtual", hostId)
            typeStore.setType(hostId, "virtual", CONTROLLER_TYPE_PLAYSTATION)
            features.setFeatures(hostId, HostFeatureSet.SATELLITE_DEFAULT)
            runtime.setRuntime(hostId, SatelliteHostRuntime(motionBackendOk = true))
            motionBackend.setStatus(hostId, "virtual", SatelliteMotionBackendStatus(sinkSupportedForType = true, backendOk = true))
            screenGrantsStore.setAccess(hostId, ScreenAccess(handle = 1, grant = ScreenGrant(asked = true, granted = true)))
            store.screenGrants.put(RememberedScreenGrant(hostId, granted = true))
            store.screenApps.put(
                RememberedScreenApps(hostId, listOf(RememberedScreenApp(appId, "other", "Game"))),
            )
            macStore.learnMac(hostId, mac)
            macStore.setPreferredProtocol(hostId, HostProtocolKind.SUNSHINE_APOLLO)
            quickStore.updateOverride(hostId, StreamSettingsOverride(bitrateMbps = 50))
            perGameStore.update(hostId, appId, StreamSettingsOverride(bitrateMbps = 80))
            playControlModes.setModeFor(hostId, appId, PlayControlMode.GAMEPAD)
            playControlModes.setModeFor(hostId, null, PlayControlMode.HYBRID)
        }

        fun assertHostCompletelyCleared(hostId: String) {
            assertTrue(bindingStore.slotsFor(hostId).isEmpty())
            assertNull(typeStore.typeFor(hostId, "virtual"))
            assertFalse(hostId in features.state.value)
            assertFalse(hostId in runtime.state.value)
            val motionKeys = motionBackend.state.value.keys
            assertFalse(motionKeys.any { it.first == hostId })
            assertFalse(hostId in screenGrantsStore.state.value)
            assertNull(store.screenGrants.get(hostId))
            assertNull(store.screenApps.get(hostId))
            assertNull(macStore.macFor(hostId))
            assertEquals(HostProtocolKind.AUTO, macStore.preferredProtocolFor(hostId))
            assertFalse(quickStore.hasOverrides(hostId))
            assertTrue(perGameStore.appIdsWithOverridesForHost(hostId).isEmpty())
            assertNull(playControlModes.modeFor(hostId, "steam"))
            assertNull(playControlModes.modeFor(hostId, "cyberpunk"))
            assertNull(playControlModes.modeFor(hostId, null))
            assertTrue(
                "no dish_host_network_prefs keys for $hostId",
                macPrefs.second.keys.none { it == "mac:$hostId" || it == "proto:$hostId" },
            )
            assertTrue(
                "no dish_stream_quick_settings keys for $hostId",
                quickPrefs.second.keys.none { it == "qs:$hostId" || it == "qso:$hostId" },
            )
            assertTrue(
                "no dish_per_game_stream_settings keys for $hostId",
                perGamePrefs.second.isEmpty() ||
                    perGamePrefs.second.keys.none { parseStorageKey(it)?.hostId == hostId },
            )
            assertTrue(
                "no dish_play_control_mode keys for $hostId",
                playModePrefs.second.keys.none { it.startsWith("mode:$hostId:") },
            )
        }

        fun assertHostStillPresent(
            hostId: String,
            mac: String,
            appId: String,
        ) {
            assertEquals(mac, macStore.macFor(hostId))
            assertEquals(HostProtocolKind.SUNSHINE_APOLLO, macStore.preferredProtocolFor(hostId))
            assertTrue(quickStore.hasOverrides(hostId))
            assertEquals(setOf(appId), perGameStore.appIdsWithOverridesForHost(hostId))
            assertEquals(PlayControlMode.GAMEPAD, playControlModes.modeFor(hostId, appId))
            assertEquals(PlayControlMode.HYBRID, playControlModes.modeFor(hostId, null))
            assertEquals(true, store.screenGrants.get(hostId)?.granted)
            val savedApps = store.screenApps.get(hostId)
            assertEquals(1, savedApps?.apps?.size)
        }
    }
}

private class RecordingWakeOnLanPort : WakeOnLanPort {
    val cancelledIds = mutableListOf<String>()
    override val wakingConnectionIds: StateFlow<Set<String>> = MutableStateFlow(emptySet())

    override fun wakePc(
        connectionId: String,
        macAddress: String,
        hostIp: String?,
        reconnect: (String) -> Unit,
        isReachable: (String) -> Boolean,
    ) = Unit

    override fun cancel(connectionId: String) {
        cancelledIds.add(connectionId)
    }
}
