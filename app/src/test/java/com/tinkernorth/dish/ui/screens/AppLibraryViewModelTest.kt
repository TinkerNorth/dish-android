// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.resolveStreamSettings
import com.tinkernorth.dish.repository.RememberedScreenApp
import com.tinkernorth.dish.repository.RememberedScreenApps
import com.tinkernorth.dish.source.screen.PanelFacts
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.store.MoonlightHostFacts
import com.tinkernorth.dish.source.store.PerGameSettingsKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppLibraryViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    private class FakeDataStreams : AppLibraryDataStreams {
        override val screens = MutableStateFlow<Map<String, PcScreen>>(emptyMap())
        override val rememberedApps = MutableStateFlow<Map<String, RememberedScreenApps>>(emptyMap())
        override val hostFeatures = MutableStateFlow<Map<String, HostFeatureSet>>(emptyMap())
        override val moonlightFacts = MutableStateFlow<Map<String, MoonlightHostFacts>>(emptyMap())
        override val panelState = MutableStateFlow(PanelFacts(width = 1920, height = 1080, refreshHz = 60, hdr10 = false))
        override val perGameOverrides = MutableStateFlow<Map<PerGameSettingsKey, StreamSettingsOverride>>(emptyMap())
    }

    private class FakeAppLibraryGateway : AppLibraryGateway {
        override val streams = FakeDataStreams()
        var fetchedByHost: MutableMap<String, List<ScreenApp>> = mutableMapOf()
        var pcNames: MutableMap<String, String> = mutableMapOf()
        var moonlightLaunchLayer: PlayLayer? = PlayLayer.GAMEPAD
        val rememberedCalls = mutableListOf<Pair<String, List<ScreenApp>>>()
        val moonlightLaunches = mutableListOf<Triple<String, String, String>>()
        val closeCalls = mutableListOf<Triple<String, String, Boolean>>()
        val updatedOverrides = mutableListOf<Triple<String, String, StreamSettingsOverride>>()
        val resetOverrides = mutableListOf<Pair<String, String>>()

        override suspend fun fetchApps(
            connectionId: String,
            isMoonlight: Boolean,
        ): List<ScreenApp> = fetchedByHost[connectionId].orEmpty()

        override fun rememberLibraryApps(
            connectionId: String,
            apps: List<ScreenApp>,
        ) {
            rememberedCalls.add(connectionId to apps)
        }

        override fun pcNameFor(connectionId: String): String = pcNames[connectionId] ?: connectionId

        override fun capabilitiesFor(
            connectionId: String,
            isMoonlight: Boolean,
            hostFeatures: HostFeatureSet?,
            moonlightInfo: MoonlightHostFacts?,
        ): StreamCapabilitiesUi = StreamCapabilitiesUi()

        override fun resolveSettings(
            hostId: String,
            appId: String?,
            panel: PanelFacts,
        ): ResolvedStreamSettings =
            resolveStreamSettings(
                displayWidth = panel.width,
                displayHeight = panel.height,
                displayRefreshHz = panel.refreshHz,
                displayHdr10 = panel.hdr10,
            )

        override fun updatePerGameOverride(
            hostId: String,
            appId: String,
            override: StreamSettingsOverride,
        ) {
            updatedOverrides.add(Triple(hostId, appId, override))
            streams.perGameOverrides.value =
                streams.perGameOverrides.value + (PerGameSettingsKey(hostId, appId) to override)
        }

        override fun resetPerGameOverride(
            hostId: String,
            appId: String,
        ) {
            resetOverrides.add(hostId to appId)
            streams.perGameOverrides.value =
                streams.perGameOverrides.value - PerGameSettingsKey(hostId, appId)
        }

        override suspend fun launchMoonlightApp(
            hostId: String,
            appId: String,
            appName: String,
            resolved: ResolvedStreamSettings,
        ): PlayLayer? {
            moonlightLaunches.add(Triple(hostId, appId, appName))
            return moonlightLaunchLayer
        }

        override suspend fun closeApp(
            connectionId: String,
            appId: String,
            force: Boolean,
            isMoonlight: Boolean,
        ) {
            closeCalls.add(Triple(connectionId, appId, force))
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `openHost fetches apps, merges live and remembered state, strips hidden apps, and remembers library`() =
        runTest(dispatcher) {
            val gw = FakeAppLibraryGateway()
            gw.pcNames["sat:1"] = "Desk PC"
            gw.streams.rememberedApps.value =
                mapOf(
                    "sat:1" to
                        RememberedScreenApps(
                            id = "sat:1",
                            apps =
                                listOf(
                                    RememberedScreenApp(id = "app-old", kindWire = "", name = "Old Game"),
                                ),
                        ),
                )
            gw.streams.screens.value =
                mapOf(
                    "sat:1" to
                        PcScreen(
                            grant = ScreenGrant(granted = true),
                            state =
                                ScreenState(
                                    epoch = 1L,
                                    apps =
                                        listOf(
                                            ScreenApp(id = "app-live", kind = ScreenAppKind.OTHER, name = "Hades", running = true),
                                        ),
                                ),
                        ),
                )
            gw.fetchedByHost["sat:1"] =
                listOf(
                    ScreenApp(id = "app-live", kind = ScreenAppKind.OTHER, name = "Hades", running = false),
                    ScreenApp(id = "app-old", kind = ScreenAppKind.OTHER, name = "Old Game", running = false, hidden = true),
                    ScreenApp(id = "app-new", kind = ScreenAppKind.OTHER, name = "Celeste", running = false),
                )

            val vm = AppLibraryViewModel(gw)
            val events = mutableListOf<AppLibraryEvent>()
            val stateJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
            val eventJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect(events::add) }

            vm.openHost("sat:1")
            advanceUntilIdle()

            val ui = vm.state.value
            assertEquals("sat:1", ui.connectionId)
            assertEquals("Desk PC", ui.pcName)
            assertFalse(ui.isRefreshing)
            assertEquals(setOf("app-live", "app-new"), ui.items.map { it.id }.toSet())
            assertTrue(ui.items.first { it.id == "app-live" }.running)
            assertEquals(1, gw.rememberedCalls.size)
            assertTrue(events.contains(AppLibraryEvent.HostArtReady("sat:1")))

            stateJob.cancel()
            eventJob.cancel()
        }

    @Test
    fun `launchApp routes Satellite via PlaySatelliteApp event and Moonlight via viewModelScope OpenPlaySurface`() =
        runTest(dispatcher) {
            val gw = FakeAppLibraryGateway()
            gw.fetchedByHost["sat:1"] =
                listOf(ScreenApp(id = "steam", kind = ScreenAppKind.STEAM_BIG_PICTURE, name = "Steam", running = false))
            gw.fetchedByHost["moonlight:1"] =
                listOf(ScreenApp(id = "42", kind = ScreenAppKind.OTHER, name = "Cyberpunk", running = false))
            val vm = AppLibraryViewModel(gw)
            val events = mutableListOf<AppLibraryEvent>()
            val stateJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
            val eventJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect(events::add) }

            vm.openHost("sat:1")
            advanceUntilIdle()
            vm.launchApp("steam")
            advanceUntilIdle()
            assertTrue(events.contains(AppLibraryEvent.PlaySatelliteApp("sat:1", "steam")))

            vm.openHost("moonlight:1")
            advanceUntilIdle()
            vm.launchApp("42")
            advanceUntilIdle()
            assertEquals(listOf(Triple("moonlight:1", "42", "Cyberpunk")), gw.moonlightLaunches)
            assertTrue(events.contains(AppLibraryEvent.OpenPlaySurface("moonlight:1", PlayLayer.GAMEPAD)))

            vm.closeApp("42", force = true)
            advanceUntilIdle()
            assertEquals(listOf(Triple("moonlight:1", "42", true)), gw.closeCalls)

            stateJob.cancel()
            eventJob.cancel()
        }

    @Test
    fun `per-game override updates and resets persist through gateway`() =
        runTest(dispatcher) {
            val gw = FakeAppLibraryGateway()
            val vm = AppLibraryViewModel(gw)
            val stateJob = backgroundScope.launch { vm.state.collect {} }

            vm.openHost("sat:1")
            advanceUntilIdle()

            val custom = StreamSettingsOverride(refreshRateHz = 120)
            vm.updateGameOverride("g1", custom)
            assertEquals(custom, gw.streams.perGameOverrides.value[PerGameSettingsKey("sat:1", "g1")])

            vm.resetGameOverride("g1")
            assertEquals(listOf("sat:1" to "g1"), gw.resetOverrides)
            assertFalse(
                gw.streams.perGameOverrides.value
                    .containsKey(PerGameSettingsKey("sat:1", "g1")),
            )

            stateJob.cancel()
        }
}
