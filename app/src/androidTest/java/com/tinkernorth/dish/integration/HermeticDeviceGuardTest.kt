// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.DishApplication
import com.tinkernorth.dish.di.SessionObserversInitializer
import com.tinkernorth.dish.di.USER_PREFERENCES_NAME
import com.tinkernorth.dish.runtime.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.source.connection.DiscoveryGateway
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.UdpSatelliteBroadcastDiscovery
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightDiscoveryController
import com.tinkernorth.dish.source.store.ControllerDbPreferenceStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ProxySelector
import java.net.URI
import java.net.URL

/**
 * Verifies the device-side hermetic guard installed by [DishHermeticTestRunner] blocks outbound
 * LAN/internet HTTP requests, disables background internet updaters, removes mDNS sweeps, and
 * constrains Satellite UDP broadcast discovery to loopback while preserving [FakeSatellite.announce].
 */
@RunWith(AndroidJUnit4::class)
class HermeticDeviceGuardTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val targetContext: Context = instrumentation.targetContext

    @Test
    fun runnerInstallsHermeticProxySelectorAndIsolatesDiscovery() {
        assertTrue(
            "Expected DishHermeticTestRunner, got ${instrumentation.javaClass.name}",
            instrumentation is DishHermeticTestRunner,
        )
        val runner = instrumentation as DishHermeticTestRunner
        assertTrue("Expected DishHermeticTestRunner.isolated to be true", runner.isolated)
        assertSame(runner.proxySelector, ProxySelector.getDefault())

        val prefs = targetContext.getSharedPreferences(USER_PREFERENCES_NAME, Context.MODE_PRIVATE)
        assertFalse(
            "Controller DB background checks must be disabled in instrumented tests",
            prefs.getBoolean(ControllerDbPreferenceStore.KEY_CHECKS_ENABLED, true),
        )
        assertFalse(
            "GitHub release update checks must be disabled in instrumented tests",
            prefs.getBoolean("updates_check_enabled", true),
        )
    }

    @Test
    fun proxySelectorAllowsLoopbackAndEmulatorHostWhileBlockingLanAndInternet() {
        val selector = checkNotNull(ProxySelector.getDefault())
        assertTrue(selector.select(URI("https://127.0.0.1:9443/api/ping")).isNotEmpty())
        assertTrue(selector.select(URI("http://localhost:47989/serverinfo")).isNotEmpty())
        assertTrue(selector.select(URI("https://10.0.2.2:9443/api/ping")).isNotEmpty())

        for (blocked in listOf(
            "https://192.168.68.98:9877/api/ping",
            "https://dish.tinkernorth.com/controllers/v1/controllers.json",
            "https://github.com/TinkerNorth/dish-android/releases/latest",
        )) {
            assertBlocked("ProxySelector for $blocked") {
                selector.select(URI(blocked))
            }
        }

        assertBlocked("URL.openConnection().connect() to LAN Satellite") {
            URL("https://192.168.68.98:9877/api/ping").openConnection().connect()
        }
    }

    @Test
    fun discoverySourcesStayOnLoopbackAndHearFakeSatelliteBeaconsOnly() {
        val app = targetContext.applicationContext as DishApplication
        val sessionObservers =
            app.nativeInitializers
                .get()
                .filterIsInstance<SessionObserversInitializer>()
                .single()
        val coordinator =
            sessionObservers.fieldValue("foregroundDiscoveryCoordinator") as ForegroundDiscoveryCoordinator
        val satellite = coordinator.fieldValue("satellite") as SatelliteConnectionManager
        val gateway = satellite.fieldValue("discoveryRepo") as DiscoveryGateway
        assertTrue(
            "DiscoveryGateway.mdns must be replaced by NoOpLanDiscoverySource",
            gateway.fieldValue("mdns") is NoOpLanDiscoverySource,
        )

        val broadcast = gateway.fieldValue("broadcastDiscovery") as UdpSatelliteBroadcastDiscovery
        val bindAddress = broadcast.fieldValue("bindAddress") as InetAddress
        assertTrue(
            "Satellite broadcast discovery must bind strictly to loopback in tests, got $bindAddress",
            bindAddress.isLoopbackAddress,
        )

        val moonlight = coordinator.fieldValue("moonlight") as MoonlightConnectionManager
        val moonlightDiscovery =
            moonlight.fieldValue("discoveryController") as MoonlightDiscoveryController
        val punktfunkField =
            MoonlightDiscoveryController::class.java.getDeclaredField("discoverPunktfunk").apply {
                isAccessible = true
            }
        assertNull("Punktfunk mDNS discovery must be disabled in tests", punktfunkField.get(moonlightDiscovery))
        runBlocking {
            moonlightDiscovery.sweepDiscoveryOnce()
        }
        assertTrue(
            "Isolated Moonlight discovery must return no LAN hosts",
            moonlight.discovered.value.isEmpty(),
        )

        FakeSatellite().use { fake ->
            fake.announce("Hermetic Loopback PC")
            val found = runBlocking { gateway.discoverServers(port = 9879, timeoutMs = 4_000) }
            assertEquals(
                "Loopback-bound discovery must still hear FakeSatellite.announce on 127.0.0.1",
                listOf("Hermetic Loopback PC"),
                found.map { it.name },
            )
            assertEquals("127.0.0.1", found.single().ip)
        }
    }

    private fun assertBlocked(
        description: String,
        action: () -> Unit,
    ) {
        try {
            action()
            fail("Expected HermeticDeviceNetworkException for $description, but it succeeded")
        } catch (err: HermeticDeviceNetworkException) {
            assertTrue(err.message.orEmpty().contains("Hermetic device test guard blocked"))
        }
    }
}
