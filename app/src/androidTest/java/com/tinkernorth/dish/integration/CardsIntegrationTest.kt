// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.DimTimeout
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.main.MainActivity
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardsIntegrationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private var fake: FakeSatellite? = null

    @Before
    fun setUp() {
        AppSingletons.resetConnections()
        // CardsIntegrationTest drives a streaming MainActivity solely through accessibility
        // actions and Back keys (never dispatchTouchEvent). Disable OLED auto-dim so the default
        // 15s + 5s dimmer cannot hide the Compose shell mid-test on a loaded emulator; tearDown's
        // resetConnections() restores DimTimeoutStore.DEFAULT for LowPowerIntegrationTest.
        AppSingletons.dimTimeout.setTimeout(DimTimeout.NEVER)
    }

    @After
    fun tearDown() {
        AppSingletons.registry.removeUsbSynthetic(TEST_SYNTHETIC_PAD)
        AppSingletons.resetConnections()
        fake?.close()
        fake = null
    }

    @Test
    fun noBindings_showsBindingControllerAndConnectionActionsInTheirOwnTabs() {
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("Home should offer Add a binding", await(condition = ::isHomeEmptyStateReady))
            assertTrue("Controllers should open", await { clickComposeButton(R.string.nav_controllers) })
            assertTrue("Controllers should offer Add a controller", await(condition = ::isControllersEmptyStateReady))
            assertTrue("Connections should open", await { clickComposeButton(R.string.nav_connections) })
            assertTrue("Connections should offer both connection actions", await(condition = ::areConnectionActionsReady))
        }
    }

    @Test
    fun unboundPad_showsHardwareCardAndBindOnHomeAndControllers() {
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("Home should offer Add a binding", await(condition = ::isHomeEmptyStateReady))
            AppSingletons.registry.addUsbSynthetic(
                deviceId = TEST_SYNTHETIC_PAD,
                name = "Test USB Pad",
                hasGyro = false,
                pollRateHz = 0,
                vendorId = TEST_USB_VENDOR,
                productId = TEST_USB_PRODUCT,
            )
            assertTrue("Home should show the unbound hardware card and Bind", await(condition = ::isOnePadReadyToBind))
            assertTrue("Controllers should open", await { clickComposeButton(R.string.nav_controllers) })
            assertTrue(
                "The on-screen controller should show supported features, Not bound and Bind",
                await(condition = ::isUnboundVirtualControllerCardReady),
            )
        }
    }

    private fun isHomeEmptyStateReady(): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        return hasVisibleText(root, context.getString(R.string.dish_no_active_bindings)) &&
            findClickableButton(root, context.getString(R.string.dish_add_a_binding))?.isEnabled == true
    }

    private fun isControllersEmptyStateReady(): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        return hasVisibleText(root, context.getString(R.string.dish_no_controllers_yet)) &&
            findClickableButton(root, context.getString(R.string.dish_add_a_controller))?.isEnabled == true
    }

    private fun areConnectionActionsReady(): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        return findClickableButton(root, context.getString(R.string.dish_custom_connection))?.isEnabled == true &&
            findClickableButton(root, context.getString(R.string.dish_pair_bluetooth))?.isEnabled == true
    }

    private fun isOnePadReadyToBind(): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        val card = findClickableButton(root, "Test USB Pad") ?: return false
        return findClickableButton(card, context.getString(R.string.dish_bind))?.isEnabled == true &&
            findClickableButton(root, context.getString(R.string.dish_add_a_binding))?.isEnabled == true &&
            !hasVisibleText(root, context.getString(R.string.dish_no_active_bindings)) &&
            !hasVisibleText(root, context.getString(R.string.default_virtual_controller_name))
    }

    private fun isUnboundVirtualControllerCardReady(): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        val virtualName = context.getString(R.string.default_virtual_controller_name)
        val card = findClickableButton(root, virtualName) ?: return false
        return hasVisibleText(card, context.getString(R.string.dish_supports)) &&
            hasVisibleText(card, context.getString(R.string.dish_binding)) &&
            hasVisibleText(card, context.getString(R.string.dish_not_bound)) &&
            findClickableButton(card, context.getString(R.string.dish_bind))?.isEnabled == true &&
            findClickableButton(card, context.getString(R.string.dish_open_binding)) == null &&
            !hasVisibleText(card, context.getString(R.string.dish_rates))
    }

    @Test
    fun boundVirtualController_showsStreamingFactsAndOpensEditBinding() {
        val satellite = FakeSatellite().also { fake = it }
        val server = satellite.server(name = "Living Room PC")
        val id = satelliteConnectionIdFor(server)
        AppSingletons.satellite.pairWithPin(server, "1234")
        assertTrue(
            "Living Room PC session should reach Live before launching MainActivity " +
                "(state=${AppSingletons.satellite.get(id)?.state?.value})",
            await {
                AppSingletons.satellite
                    .get(id)
                    ?.state
                    ?.value == SatelliteSessionState.Live
            },
        )
        assertTrue(
            "hub should bind virtual controller to Living Room PC",
            AppSingletons.hub.bind(VIRTUAL_SLOT_ID, id, CONTROLLER_TYPE_XBOX),
        )

        ActivityScenario.launch(MainActivity::class.java).use {
            assertAwait(
                "The binding card should show streaming facts and only Edit binding",
                ::isBindingCardStreaming,
            )
            checkBindingCardBodyActions()
            assertAwait("Edit binding should open the binding editor") {
                clickComposeButton(R.string.dish_edit_binding)
            }
            assertAwait("The in-shell editor should show Living Room PC and Unbind") {
                isBindingEditorShowingHost("Living Room PC")
            }
        }

        val deepLinkBinding =
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("dish://bindings/$VIRTUAL_SLOT_ID"))
        ActivityScenario.launch<MainActivity>(deepLinkBinding).use {
            assertAwait("The deep-linked binding editor should show Living Room PC and Unbind") {
                isBindingEditorShowingHost("Living Room PC")
            }
        }
    }

    private fun checkBindingCardBodyActions() {
        val root = requireNotNull(activeWindowRoot(context.packageName))
        val card = requireNotNull(findClickableButton(root, context.getString(R.string.default_virtual_controller_name)))
        if (!card.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
            fail(
                "Long-clicking the binding card should open its context menu; " +
                    "${dumpWindowSummary()}; visible=${dumpVisibleText(context.packageName)}",
            )
        }
        assertAwait("The context menu retains play and unbind", ::bindingMenuVisible)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        // Wait for the DropdownMenu popup window itself to detach from WindowManager before
        // clicking the underlying binding card; checking only activeWindowRoot can fall back to the
        // activity window while the popup panel is still dismissing and eats the next click.
        assertAwait(
            "Back should dismiss the binding context menu and return focus to the streaming card",
            ::isBindingCardStreamingWithoutPanels,
        )
        assertAwait("The binding body opens the editor") {
            clickComposeButton(R.string.default_virtual_controller_name)
        }
        assertAwait("Clicking the binding card body should show the Living Room PC editor") {
            isBindingEditorShowingHost("Living Room PC")
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        assertAwait(
            "Back from the binding editor should return to the streaming binding card",
            ::isBindingCardStreaming,
        )
    }

    private fun assertAwait(
        message: String,
        condition: () -> Boolean,
    ) {
        if (!await(condition = condition)) {
            fail("$message; ${dumpWindowSummary()}; visible=${dumpVisibleText(context.packageName)}")
        }
    }

    private fun bindingMenuVisible(): Boolean =
        anyPackageWindowMatches(context.packageName) { root ->
            hasVisibleText(root, context.getString(R.string.dish_open_gamepad)) &&
                hasVisibleText(root, context.getString(R.string.dish_unbind))
        }

    private fun isBindingCardStreaming(): Boolean = activeWindowRoot(context.packageName)?.let(::isBindingCardStreamingIn) == true

    private fun isBindingCardStreamingWithoutPanels(): Boolean =
        applicationRootWithoutPanels(context.packageName)?.let(::isBindingCardStreamingIn) == true

    private fun isBindingCardStreamingIn(root: AccessibilityNodeInfo): Boolean {
        val card = findClickableButton(root, context.getString(R.string.default_virtual_controller_name)) ?: return false
        return hasVisibleText(card, context.getString(R.string.dish_streaming)) &&
            hasVisibleText(card, "Living Room PC") &&
            hasVisibleText(card, context.getString(R.string.dish_emulate_as)) &&
            hasVisibleText(card, context.getString(R.string.dish_slot)) &&
            hasVisibleText(card, context.getString(R.string.binding_to_pc)) &&
            hasVisibleText(card, context.getString(R.string.binding_from_pc)) &&
            hasVisibleText(card, context.getString(R.string.dish_rates)) &&
            findClickableButton(card, context.getString(R.string.dish_open_gamepad)) == null &&
            findClickableButton(card, context.getString(R.string.dish_edit_binding))?.isEnabled == true
    }

    private fun isBindingEditorShowingHost(hostName: String): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        return hasVisibleText(root, context.getString(R.string.edit_binding_title)) &&
            hasVisibleText(root, context.getString(R.string.dish_sends_to), ignoreCase = true) &&
            hasVisibleText(root, hostName) &&
            findClickableButton(root, context.getString(R.string.edit_binding_controller_settings))?.isEnabled == true &&
            findClickableButton(root, context.getString(R.string.dish_unbind))?.isEnabled == true
    }

    @Test
    fun satellitePcCard_transitionsBetweenLiveStoppedAndReconnectedOnConnectionsScreen() {
        val satellite = FakeSatellite().also { fake = it }
        val server = satellite.server(name = "Desk PC")
        val id = satelliteConnectionIdFor(server)
        AppSingletons.satellite.pairWithPin(server, "1234")
        assertTrue(
            "Desk PC session should reach Live before opening Connections " +
                "(state=${AppSingletons.satellite.get(id)?.state?.value})",
            await {
                AppSingletons.satellite
                    .get(id)
                    ?.state
                    ?.value == SatelliteSessionState.Live
            },
        )

        val connectionsIntent =
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("dish://connections"))
        ActivityScenario.launch<MainActivity>(connectionsIntent).use {
            assertAwait(
                "live satellite PC card should show host name and enabled Open mouse",
                ::isLiveSatellitePcCardReady,
            )

            AppSingletons.satellite.disconnect(id)

            assertTrue(
                "stopped satellite PC card should show Ready and enabled Connect",
                await(condition = ::isStoppedSatellitePcCardReady),
            )

            assertTrue(
                "Connect action should be clickable on Compose Connections card",
                await { clickComposeButton(R.string.pc_action_connect) },
            )

            assertTrue(
                "tapping Connect should bring the satellite back to Live",
                await {
                    AppSingletons.satellite
                        .get(id)
                        ?.state
                        ?.value == SatelliteSessionState.Live
                },
            )
            assertTrue(
                "reconnected satellite PC card should restore enabled Open mouse",
                await(condition = ::isReconnectedSatellitePcCardReady),
            )
        }
    }

    private fun isLiveSatellitePcCardReady(): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        val openMouse = context.getString(R.string.card_action_open_mouse)
        return hasVisibleText(root, "Desk PC") &&
            findClickableButton(root, openMouse)?.isEnabled == true
    }

    private fun isStoppedSatellitePcCardReady(): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        val readyStatus = context.getString(R.string.pc_status_ready)
        val connectLabel = context.getString(R.string.pc_action_connect)
        return hasVisibleText(root, "Desk PC") &&
            hasVisibleText(root, readyStatus) &&
            findClickableButton(root, connectLabel)?.isEnabled == true
    }

    private fun isReconnectedSatellitePcCardReady(): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        val openMouse = context.getString(R.string.card_action_open_mouse)
        return hasVisibleText(root, "Desk PC") &&
            findClickableButton(root, openMouse)?.isEnabled == true
    }

    private fun clickComposeButton(labelRes: Int): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        val button = findClickableButton(root, context.getString(labelRes)) ?: return false
        return button.isEnabled && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private companion object {
        const val TEST_SYNTHETIC_PAD = -1001
        const val TEST_USB_VENDOR = 0x045E
        const val TEST_USB_PRODUCT = 0x028E
    }
}
