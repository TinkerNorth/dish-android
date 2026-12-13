// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.integration

import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.main.MainActivity
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end through the real MainActivity Compose shell + connection stack:
 * pair against an in-process satellite, then verify the live session reaches the Compose shell.
 */
@RunWith(AndroidJUnit4::class)
class DashboardIntegrationTest {
    private val manager get() = AppSingletons.satellite
    private var fake: FakeSatellite? = null

    @Before
    fun setUp() {
        AppSingletons.resetConnections()
    }

    @After
    fun tearDown() {
        AppSingletons.resetConnections()
        fake?.close()
        fake = null
    }

    @Test
    fun liveSession_hostsComposeMainShell_withLiveLink() {
        val satellite = FakeSatellite().also { fake = it }
        val server = satellite.server(name = "Fake Satellite")
        manager.pairWithPin(server, "1234")
        assertTrue(
            await { manager.get(satelliteConnectionIdFor(server))?.state?.value == SatelliteSessionState.Live },
        )

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                assertNotNull(activity.findViewById<View>(R.id.composeMainShell))
            }
            assertTrue(
                await(timeoutMs = 25_000) {
                    AppSingletons.hub.connections.value
                        .any { it.id == satelliteConnectionIdFor(server) }
                },
            )
        }
    }

    @Test
    fun noConnections_hostsComposeMainShell() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertNotNull(activity.findViewById<View>(R.id.composeMainShell))
            }
        }
    }
}
