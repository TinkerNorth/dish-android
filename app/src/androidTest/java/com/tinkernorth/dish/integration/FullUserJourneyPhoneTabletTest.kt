// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.DimTimeout
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end phone & tablet critical-flow user journey test:
 * - Walks all 4 primary tabs (Home, Controllers, Connections, Settings).
 * - Pairs a discovered Satellite PC directly from Found on network without navigating away or
 *   losing the 4-digit Path B code; verifies PC stays in Found on network until pairing completes;
 *   verifies a wrong Path A PIN leaves Path B approval alive; verifies approval auto-dismisses the
 *   sheet and transitions the PC into Paired.
 * - Opens PcDetailScreen for the paired PC, verifies Screen and sound section, binds a controller,
 *   verifies active binding on Home, and verifies Settings persistence.
 */
@RunWith(AndroidJUnit4::class)
class FullUserJourneyPhoneTabletTest : DirectPadDeviceTest() {
    @Test
    fun fullPhoneTabletJourneyTabsPairingContinuityDetailBindingAndSettings() {
        assumeFalse("Google TV flows are verified in TvCriticalFlowE2eTest", context.isTelevision())
        // Drives a streaming MainActivity solely via accessibility clicks; disable auto-dim so the
        // 15s + 5s OLED dimmer cannot hide the shell mid-journey on slow emulators.
        AppSingletons.dimTimeout.setTimeout(DimTimeout.NEVER)
        val satellite = FakeSatellite(operatorPin = "4321")
        val session = FakeScreenSession(satellite)
        val server = satellite.announce("Studio PC")
        val id = satelliteConnectionIdFor(server)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                walkPrimaryTabs()
                verifyPairingContinuityOnConnections(satellite, server.name, id)
                verifyPcDetailBindingAndSettings(server.name, id)
            }
        } finally {
            session.close()
            satellite.close()
        }
    }

    private fun walkPrimaryTabs() {
        assertTrue(
            "Home tab should render on launch",
            await { hasUiTextForTest(instrumentation, context, context.getString(R.string.nav_home)) },
        )
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.nav_controllers))
        assertTrue(
            "Controllers tab should display empty state when no controllers are bound yet",
            await {
                hasUiTextForTest(instrumentation, context, context.getString(R.string.dish_no_controllers_yet)) &&
                    hasUiTextForTest(instrumentation, context, context.getString(R.string.dish_add_a_controller))
            },
        )
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.nav_settings))
        assertTrue(
            "Settings tab should display This device section at top of screen",
            await {
                hasUiTextForTest(
                    instrumentation,
                    context,
                    context.getString(R.string.settings_section_this_device),
                    ignoreCase = true,
                ) &&
                    hasUiTextForTest(instrumentation, context, context.getString(R.string.settings_device_name_label))
            },
        )
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.nav_connections))
        assertTrue(
            "Connections tab should show Found on network heading",
            await {
                hasUiTextForTest(
                    instrumentation,
                    context,
                    context.getString(R.string.connections_found_on_network),
                    ignoreCase = true,
                )
            },
        )
    }

    private fun verifyPairingContinuityOnConnections(
        satellite: FakeSatellite,
        pcName: String,
        id: String,
    ) {
        assertTrue(
            "Discovered PC should appear in Found on network",
            await { hasUiTextForTest(instrumentation, context, pcName) },
        )
        assertTrue(
            "Discovered unpaired PC must not appear in Paired before pairing completes",
            AppSingletons.store.remembered().none { it.id == id },
        )

        clickUiLabelForTest(instrumentation, context, context.getString(R.string.pc_action_pair))
        assertTrue(
            "Pairing sheet should open and submit a 4-digit Path B code",
            await {
                val pin = satellite.lastClientPin
                pin != null &&
                    pin.length == 4 &&
                    hasUiTextForTest(instrumentation, context, context.getString(R.string.pair_dialog_title)) &&
                    hasUiTextForTest(instrumentation, context, pin)
            },
        )
        val activePin = checkNotNull(satellite.lastClientPin)
        assertTrue(
            "PC must remain unpaired in storage while Path B approval is pending",
            AppSingletons.store.remembered().none { it.id == id },
        )

        // Wrong Path A PIN must NOT kill the active Path B approval poll or wipe the 4-digit code.
        AppSingletons.satellite.pairWithPin(satellite.server(name = pcName), "0000")
        assertTrue(
            "Path B 4-digit code should remain visible after wrong Path A PIN",
            await { hasUiTextForTest(instrumentation, context, activePin) },
        )
        assertEquals("Path B code must remain active until approval or retry", activePin, satellite.lastClientPin)

        satellite.approveClientPin()
        assertTrue(
            "Session should reach Live after Path B approval",
            await {
                AppSingletons.satellite
                    .get(id)
                    ?.state
                    ?.value == SatelliteSessionState.Live
            },
        )
        assertTrue(
            "Pairing sheet should auto-dismiss once paired",
            await { !hasUiTextForTest(instrumentation, context, context.getString(R.string.pair_dialog_title)) },
        )
        assertNotNull(
            "Paired PC should be persisted in ConnectionStore after approval",
            AppSingletons.store.remembered().firstOrNull { it.id == id },
        )
    }

    private fun verifyPcDetailBindingAndSettings(
        pcName: String,
        id: String,
    ) {
        assertTrue(
            "Paired PC should be visible on Connections",
            await { hasUiTextForTest(instrumentation, context, pcName) },
        )
        clickUiLabelForTest(instrumentation, context, pcName)
        assertTrue(
            "PcDetailScreen should show Screen and sound or Session controls for paired PC",
            await {
                hasUiTextForTest(
                    instrumentation,
                    context,
                    context.getString(R.string.dish_screen_and_sound),
                    ignoreCase = true,
                ) ||
                    hasUiTextForTest(
                        instrumentation,
                        context,
                        context.getString(R.string.dish_session),
                        ignoreCase = true,
                    )
            },
        )
        assertTrue(
            "Binding on-screen controller to paired PC should succeed",
            AppSingletons.hub.bind(VIRTUAL_SLOT_ID, id, CONTROLLER_TYPE_XBOX),
        )
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.nav_controllers))
        assertTrue(
            "Controllers tab should show bound on-screen controller card",
            await { hasUiTextForTest(instrumentation, context, context.getString(R.string.default_virtual_controller_name)) },
        )
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.nav_home))
        assertTrue(
            "Home should display active binding for paired PC",
            await { hasUiTextForTest(instrumentation, context, pcName) },
        )

        clickUiLabelForTest(instrumentation, context, context.getString(R.string.nav_settings))
        choose(LeaveBehavior.PAUSE)
        assertEquals(LeaveBehavior.PAUSE, AppSingletons.leaveBehavior.state.value)
        assertFalse(
            "Telemetry HUD remains off by default until opted in",
            context
                .getSharedPreferences("user_preferences", android.content.Context.MODE_PRIVATE)
                .getBoolean("play_telemetry_hud_enabled", false),
        )
    }
}
