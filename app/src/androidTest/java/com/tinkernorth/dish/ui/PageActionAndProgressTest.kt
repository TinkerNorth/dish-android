// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.source.bluetooth.BluetoothDeviceScanner
import com.tinkernorth.dish.ui.connections.BluetoothHostGate
import com.tinkernorth.dish.ui.connections.BluetoothHostRecoveryAction
import com.tinkernorth.dish.ui.connections.BluetoothHostSheetActions
import com.tinkernorth.dish.ui.connections.BluetoothHostSheetUi
import com.tinkernorth.dish.ui.kit.DishUpdateChip
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishWindowMetricsFor
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.screens.ConnectionsScreen
import com.tinkernorth.dish.ui.screens.ConnectionsScreenUi
import com.tinkernorth.dish.ui.screens.HomeIntent
import com.tinkernorth.dish.ui.screens.HomeScreen
import com.tinkernorth.dish.ui.screens.HomeScreenUi
import com.tinkernorth.dish.ui.screens.HostPairingContent
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PageActionAndProgressTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val add = context.getString(R.string.dish_add_a_binding)
    private val heading = hasText(context.getString(R.string.brand_name)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private val progress = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)
    private val pcs = List(16, ::samplePcCard)
    private val update = DishUpdateChipUi(visible = true, headline = "Update available")
    private val headerTaps = mutableListOf<String>()

    @Test
    fun homeKeepsOneLargeTitleAndOneAddOnTheSameRowWhileScrolling() {
        val ui = mutableStateOf(HomeScreenUi(connections = pcs.toDishList()))
        val actions = mutableListOf<HomeIntent>()
        compose.setContent {
            TestWindow {
                HomeScreen(ui.value, { actions += it }, homeTestCallbacks())
            }
        }
        val title =
            compose
                .onNode(heading)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val button =
            compose
                .onNodeWithText(add)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        assertLargeTitleFits()
        assertTrue(title.right < button.left)
        assertEquals(title.center.y, button.center.y, 1f)
        scrollToMiddle()
        assertEquals(title, compose.onNode(heading).fetchSemanticsNode().boundsInRoot)
        assertEquals(button, compose.onNodeWithText(add).fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithText(add).performClick()
        compose.runOnIdle { ui.value = HomeScreenUi() }
        compose.onNodeWithText(context.getString(R.string.dish_no_active_bindings)).assertIsDisplayed()
        compose.onNodeWithText(add).assertIsDisplayed().performClick()
        assertEquals(listOf(HomeIntent.AddBinding, HomeIntent.AddBinding), actions)
    }

    @Test
    fun narrowLargeTextKeepsTheTitleAndAnAccessiblePlus() {
        val actions = mutableListOf<HomeIntent>()
        val ui = HomeScreenUi(connections = pcs.toDishList())
        compose.setContent {
            TestWindow(width = 288.dp, fontScale = 2f) {
                HomeScreen(ui, { actions += it }, homeTestCallbacks())
            }
        }
        val title =
            compose
                .onNode(heading)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        assertLargeTitleFits()
        val plus = compose.onNodeWithContentDescription(add).assertIsDisplayed()
        assertTrue(title.right < plus.fetchSemanticsNode().boundsInRoot.left)
        plus.performClick()
        assertEquals(listOf(HomeIntent.AddBinding), actions)
    }

    @Test
    fun shortHomeKeepsTheUpdateAndAddButtonsReachable() {
        val ui = HomeScreenUi(connections = pcs.toDishList())
        compose.setContent {
            TestWindow(height = 400.dp) {
                HomeScreen(
                    ui = ui,
                    onIntent = ::recordAdd,
                    cards = homeTestCallbacks(),
                    headerAccessory = { CompactUpdate() },
                )
            }
        }
        // LH-AND-09: In CompactHeight, Home folds its compact title row into Item 0 (0 dp pinned
        // top chrome). All header actions are reachable at top, scroll cleanly out of the way
        // while browsing cards, and return immediately when scrolling back to Item 0.
        compose.onNode(heading).assertIsDisplayed()
        compose.onNodeWithText(update.headline).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Dismiss").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(add).assertIsDisplayed().performClick()
        assertEquals(listOf("Open", "Dismiss", add), headerTaps)
        scrollToMiddle()
        compose.onNode(heading).assertDoesNotExist()
        scrollTo(0)
        compose.onNode(heading).assertIsDisplayed()
    }

    @Test
    fun narrowShortHomeKeepsAddBesideTheTitleAndScrollsTheUpdate() {
        val ui = HomeScreenUi(connections = pcs.toDishList())
        compose.setContent {
            TestWindow(width = 232.dp, height = 400.dp, fontScale = 2f) {
                HomeScreen(
                    ui = ui,
                    onIntent = ::recordAdd,
                    cards = homeTestCallbacks(),
                    headerAccessory = { CompactUpdate() },
                )
            }
        }
        val title =
            compose
                .onNode(heading)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val plus = compose.onNodeWithContentDescription(add)
        val button = touchTarget(plus)
        assertTrue(title.right <= button.left)
        assertEquals(title.center.y, button.center.y, 1f)
        assertScrollingUpdateBelow(button)
        scrollTo(0)
        assertEquals(button, touchTarget(plus))
        plus.performClick()
        assertEquals(listOf("Open", "Dismiss", add), headerTaps)
    }

    @Test
    fun narrowShortConnectionsScrollsTheUpdateWhenIdleAndDuringDiscovery() {
        val ui = mutableStateOf(ConnectionsScreenUi(pairedCards = pcs))
        compose.setContent {
            TestWindow(width = 232.dp, height = 400.dp, fontScale = 2f) {
                TestConnections(ui.value) { CompactUpdate() }
            }
        }
        val title = compose.onNodeWithText(context.getString(R.string.nav_connections))
        assertScrollingUpdateBelow(title.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { ui.value = ui.value.copy(scanning = true) }
        scrollTo(0)
        val status = compose.onNode(progress and hasText(context.getString(R.string.connections_searching)))
        assertScrollingUpdateBelow(status.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        scrollTo(0)
        status.assertIsDisplayed()
        assertEquals(listOf("Open", "Dismiss", "Open", "Dismiss"), headerTaps)
    }

    @Composable
    private fun CompactUpdate() {
        DishUpdateChip(
            ui = update,
            dismissDescription = "Dismiss",
            onOpenUpdate = { headerTaps += "Open" },
            onDismiss = { headerTaps += "Dismiss" },
            compact = true,
        )
    }

    private fun recordAdd(intent: HomeIntent) {
        assertEquals(HomeIntent.AddBinding, intent)
        headerTaps += add
    }

    private fun assertScrollingUpdateBelow(header: Rect) {
        val open = compose.onNodeWithText(update.headline)
        val dismiss = compose.onNodeWithContentDescription("Dismiss")
        val openBounds = touchTarget(open)
        val dismissBounds = touchTarget(dismiss)
        assertTrue("Update targets overlap: $openBounds and $dismissBounds", openBounds.right <= dismissBounds.left + 1f)
        assertTrue("Update should sit below $header, was $openBounds", openBounds.top >= header.bottom)
        open.performClick()
        dismiss.performClick()
        scrollToMiddle()
        open.assertDoesNotExist()
        dismiss.assertDoesNotExist()
    }

    private fun touchTarget(button: SemanticsNodeInteraction): Rect {
        val bounds = button.assertIsDisplayed().fetchSemanticsNode().touchBoundsInRoot
        val minimum = with(compose.density) { DishSize.target.roundToPx() }
        assertTrue("Expected $minimum px target, was $bounds", bounds.width >= minimum - 1f && bounds.height >= minimum - 1f)
        return bounds
    }

    @Test
    fun oneLabelledScanStaysAbovePairedCardsThroughManualRefreshAndScroll() {
        val searching = context.getString(R.string.connections_searching)
        val looking = context.getString(R.string.connections_looking_for_network)
        val ui = mutableStateOf(ConnectionsScreenUi(pairedCards = pcs, scanning = true))
        compose.setContent { TestWindow { TestConnections(ui.value) } }
        val banner =
            compose
                .onNode(progress and hasText(searching))
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val title = compose.onNodeWithText(context.getString(R.string.nav_connections)).assertIsDisplayed()
        val initialTitle = title.fetchSemanticsNode().boundsInRoot
        assertTrue(initialTitle.bottom <= banner.top)
        scrollToMiddle()
        assertEquals(initialTitle, title.fetchSemanticsNode().boundsInRoot)
        assertEquals(banner, compose.onNode(progress and hasText(searching)).fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { ui.value = ui.value.copy(scanning = false, manualScanning = true) }
        compose.onNode(progress and hasText(searching)).assertIsDisplayed()
        compose.runOnIdle { ui.value = ui.value.copy(manualScanning = false) }
        compose.onNodeWithText(searching).assertDoesNotExist()
        compose.runOnIdle { ui.value = ConnectionsScreenUi(scanning = true) }
        compose.onNode(progress and hasText(looking)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.connections_no_connections_found_yet)).assertDoesNotExist()
        compose.runOnIdle { ui.value = ui.value.copy(localNetworkNeedsPermission = true, manualScanning = true) }
        compose.onNodeWithText(looking).assertDoesNotExist()
        compose.onNode(progress).assertDoesNotExist()
    }

    @Test
    fun shortWindowKeepsSearchBesideTheCompactHeading() {
        val ui = ConnectionsScreenUi(foundCards = pcs, scanning = true)
        compose.setContent { TestWindow(height = 360.dp) { TestConnections(ui) } }
        // LH-AND-16: CompactHeight folds Connections + inline scan into Item 0 so landscape
        // maximizes card viewport while scrolling, and keeps scan beside the compact heading at top.
        val title = compose.onNodeWithText(context.getString(R.string.nav_connections)).assertIsDisplayed()
        val banner = compose.onNode(progress and hasText(context.getString(R.string.connections_searching))).assertIsDisplayed()
        assertTrue(title.fetchSemanticsNode().boundsInRoot.right <= banner.fetchSemanticsNode().boundsInRoot.left)
        scrollToMiddle()
        compose.onNodeWithText(context.getString(R.string.nav_connections)).assertDoesNotExist()
        scrollTo(0)
        compose.onNodeWithText(context.getString(R.string.nav_connections)).assertIsDisplayed()
    }

    @Test
    fun largeTextInShortSplitViewMovesSearchBelowTheHeading() {
        val ui = ConnectionsScreenUi(pairedCards = pcs, scanning = true)
        compose.setContent {
            TestWindow(width = 232.dp, height = 400.dp, fontScale = 2f) { TestConnections(ui) }
        }
        val title = compose.onNodeWithText(context.getString(R.string.nav_connections)).assertIsDisplayed()
        val banner = compose.onNode(progress and hasText(context.getString(R.string.connections_searching))).assertIsDisplayed()
        val bounds = banner.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.top >= title.fetchSemanticsNode().boundsInRoot.bottom)
        assertTrue(bounds.width > title.fetchSemanticsNode().boundsInRoot.width)
        scrollToMiddle()
        compose.onNodeWithText(context.getString(R.string.nav_connections)).assertDoesNotExist()
    }

    @Test
    fun bluetoothSearchAndCancellableConnectionStayAboveBondedDevices() {
        val devices = List(16) { BluetoothDeviceScanner.Device("device-$it", "Device $it", true) }
        val ui = mutableStateOf(BluetoothHostSheetUi(devices = devices, scanning = true))
        val actions = HostActions()
        val scanning = context.getString(R.string.bt_sheet_scanning_devices)
        val connecting = context.getString(R.string.bt_sheet_connecting_host, "Den")
        compose.setContent { TestWindow { HostPairingContent(ui.value, actions) } }
        val initial =
            compose
                .onNode(progress and hasText(scanning))
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        scrollToMiddle()
        assertEquals(initial, compose.onNode(progress and hasText(scanning)).fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { ui.value = ui.value.copy(connectingHostName = "Den") }
        compose.onNodeWithText(scanning).assertDoesNotExist()
        compose.onNode(progress and hasText(connecting)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.dish_cancel)).performClick()
        assertEquals(listOf(BluetoothHostRecoveryAction.CANCEL_CONNECT), actions.recovery)
        compose.runOnIdle { ui.value = ui.value.copy(gate = BluetoothHostGate.ADAPTER_OFF) }
        compose.onNode(progress).assertDoesNotExist()
    }

    private fun assertLargeTitleFits() {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNode(heading).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(results)) }
        val title = results.single()
        assertEquals(DishType.display.fontSize, title.layoutInput.style.fontSize)
        val bounds = compose.onNode(heading).fetchSemanticsNode().boundsInRoot
        assertEquals(1, title.lineCount)
        assertFalse(title.isLineEllipsized(0))
        val textWidth = title.getLineRight(0) - title.getLineLeft(0)
        assertTrue("DISH needs $textWidth px in $bounds", textWidth <= bounds.width + 1f)
        assertTrue("DISH line exceeds $bounds", title.getLineBottom(0) <= bounds.height + 1f)
    }

    private fun scrollToMiddle() = scrollTo(9)

    private fun scrollTo(index: Int) {
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).performScrollToIndex(index)
    }
}

@Composable
private fun TestWindow(
    width: Dp = 360.dp,
    height: Dp = 640.dp,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    DishTheme {
        CompositionLocalProvider(
            LocalDishWindowMetrics provides dishWindowMetricsFor(width, height),
            LocalDensity provides Density(LocalDensity.current.density, fontScale),
            LocalDishReduceMotion provides true,
        ) {
            Box(Modifier.size(width, height)) { content() }
        }
    }
}

@Composable
private fun TestConnections(
    ui: ConnectionsScreenUi,
    headerAccessory: (@Composable () -> Unit)? = null,
) {
    ConnectionsScreen(
        ui = ui,
        onScan = {},
        onAddByAddress = {},
        onAddBluetooth = {},
        onBlockerAction = {},
        onSelectConnection = {},
        onPrimaryAction = {},
        onSecondaryAction = {},
        detailPane = { _, _ -> },
        headerAccessory = headerAccessory,
    )
}

private class HostActions : BluetoothHostSheetActions {
    val recovery = mutableListOf<BluetoothHostRecoveryAction>()

    override fun onRecovery(action: BluetoothHostRecoveryAction) {
        recovery += action
    }

    override fun onSelectProfile(profile: GamepadProfile) = Unit

    override fun onContinue() = Unit

    override fun onBackStep() = Unit

    override fun onDismiss() = Unit

    override fun onGrantPermission() = Unit

    override fun onTurnOnBluetooth() = Unit

    override fun onOpenBluetoothSettings() = Unit

    override fun onMakeDiscoverable() = Unit

    override fun onSelectDevice(device: BluetoothDeviceScanner.Device) = Unit
}
