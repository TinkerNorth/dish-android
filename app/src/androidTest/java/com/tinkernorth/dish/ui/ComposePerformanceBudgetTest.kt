// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.DimTimeout
import com.tinkernorth.dish.source.store.GlobalFeatureSettings
import com.tinkernorth.dish.source.store.GlobalLightBarMode
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.store.UsbDefaultPath
import com.tinkernorth.dish.source.store.UsbInputPreferences
import com.tinkernorth.dish.ui.kit.DishActionUi
import com.tinkernorth.dish.ui.kit.DishCardFactRow
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishCollapsingExpandedTitle
import com.tinkernorth.dish.ui.kit.DishControllerCard
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishMediumTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishPcCard
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishListOf
import com.tinkernorth.dish.ui.kit.dishWindowMetricsFor
import com.tinkernorth.dish.ui.screens.DishAppChrome
import com.tinkernorth.dish.ui.screens.DishPlace
import com.tinkernorth.dish.ui.screens.DishRetainedTabHost
import com.tinkernorth.dish.ui.screens.HomeIntent
import com.tinkernorth.dish.ui.screens.HomeScreen
import com.tinkernorth.dish.ui.screens.HomeScreenUi
import com.tinkernorth.dish.ui.screens.SettingsIntent
import com.tinkernorth.dish.ui.screens.SettingsScreen
import com.tinkernorth.dish.ui.screens.SettingsScreenUi
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Deterministic Compose performance-budget assertions using integer recomposition counts and
 * unmerged semantics-node budgets (zero wall-clock timing thresholds).
 */
@RunWith(AndroidJUnit4::class)
class ComposePerformanceBudgetTest {
    @get:Rule
    val composeRule = createComposeRule()

    @OptIn(InternalComposeTracingApi::class)
    @Test
    fun homeControllerCardRecompositionStaysIsolatedToMutatedCard() {
        val tracer = ComposableInvocationTracer()
        val initialControllers = List(ISOLATION_CARD_COUNT) { index -> sampleControllerCard(index) }
        val initialPcs = List(ISOLATION_CARD_COUNT) { index -> samplePcCard(index) }
        val uiState =
            mutableStateOf(
                HomeScreenUi(
                    controllers = initialControllers,
                    connections = initialPcs,
                    showNoControllersEmpty = false,
                ),
            )
        val telemetryBySlot = initialControllers.associate { card -> card.id to mutableStateOf("250 Hz") }
        val controllerCounts = ConcurrentHashMap<String, AtomicInteger>()
        val pcCounts = ConcurrentHashMap<String, AtomicInteger>()

        Composer.setTracer(tracer)
        try {
            composeRule.setContent {
                HomeIsolationTestHost(uiState, telemetryBySlot, controllerCounts, pcCounts)
            }
            composeRule.waitForIdle()
            assertHomeInitialCounts(tracer, controllerCounts, pcCounts)

            // (a) Pure telemetry-tick isolation: 0 outer card recompositions for ALL 10 controllers and 10 PCs.
            composeRule.runOnIdle { telemetryBySlot.getValue("ctrl-0").value = "1000 Hz" }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("1000 Hz").assertExists()
            assertHomeTelemetryTickIsolated(tracer, controllerCounts, pcCounts)

            // (b) Single-card structural mutation: <= 1 recomposition for ctrl-0, 0 for all sibling cards.
            composeRule.runOnIdle {
                val updatedFirst =
                    initialControllers[0].copy(
                        name = "DualSense Edge #01",
                        transportLabel = "USB Direct · 1000 Hz",
                    )
                uiState.value = uiState.value.copy(controllers = listOf(updatedFirst) + initialControllers.drop(1))
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("DualSense Edge #01").assertExists()
            assertHomeStructuralMutationIsolated(tracer, controllerCounts, pcCounts)
        } finally {
            Composer.setTracer(null)
        }
    }

    @OptIn(InternalComposeTracingApi::class)
    @Test
    fun settingsDeviceNameEditDoesNotRecomposeSegmentedChoices() {
        val tracer = ComposableInvocationTracer()
        val uiState = mutableStateOf(sampleSettingsUi(deviceName = "Pixel 8"))

        Composer.setTracer(tracer)
        try {
            composeRule.setContent {
                SettingsIsolationTestHost(uiState = uiState)
            }
            composeRule.waitForIdle()

            assertEquals(1, tracer.countOf(SETTINGS_DEVICE_CARD_FQN))
            assertEquals(1, tracer.countOf(SETTINGS_APPEARANCE_CARD_FQN))
            assertEquals(1, tracer.countOf(SETTINGS_POWER_LEAVE_CARD_FQN))
            val initialSegmentedCount = tracer.countOf(DISH_SEGMENTED_CHOICE_FQN)
            assertTrue("Expected Settings segmented choices to compose", initialSegmentedCount >= 2)

            composeRule.runOnIdle {
                uiState.value = uiState.value.copy(deviceName = "Living Room Tablet")
            }
            composeRule.waitForIdle()

            assertTrue(
                "SettingsThisDeviceCard must recompose on deviceName update",
                tracer.countOf(SETTINGS_DEVICE_CARD_FQN) >= 2,
            )
            assertEquals(
                "SettingsAppearanceCard must skip when only deviceName changes",
                1,
                tracer.countOf(SETTINGS_APPEARANCE_CARD_FQN),
            )
            assertEquals(
                "SettingsPowerLeaveCard must skip when only deviceName changes",
                1,
                tracer.countOf(SETTINGS_POWER_LEAVE_CARD_FQN),
            )
            assertEquals(
                "DishSegmentedChoice instances must not recompose on deviceName update",
                initialSegmentedCount,
                tracer.countOf(DISH_SEGMENTED_CHOICE_FQN),
            )
        } finally {
            Composer.setTracer(null)
        }
    }

    @Test
    fun closedCardsComposeZeroPopupNodesAndStayWithinSemanticsBudget() {
        val menuResolveCalls = AtomicInteger(0)
        val controllerCard = sampleControllerCard(0)
        val pcCard = samplePcCard(0)

        composeRule.setContent {
            ClosedCardsBudgetTestHost(
                controllerCard = controllerCard,
                pcCard = pcCard,
                menuResolveCalls = menuResolveCalls,
            )
        }
        composeRule.waitForIdle()

        assertEquals("Closed cards must never invoke onResolveMenuItems at rest", 0, menuResolveCalls.get())
        composeRule.onAllNodes(isPopup(), useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText(CLOSED_MENU_ITEM_LABEL, useUnmergedTree = true).assertCountEquals(0)

        val controllerNodes =
            countChildSemanticsNodes(
                composeRule.onNodeWithTag(TAG_CONTROLLER_CARD, useUnmergedTree = true).fetchSemanticsNode(),
            )
        val pcNodes =
            countChildSemanticsNodes(
                composeRule.onNodeWithTag(TAG_PC_CARD, useUnmergedTree = true).fetchSemanticsNode(),
            )
        assertTrue(
            "DishControllerCard unmerged semantics nodes ($controllerNodes) exceeded budget ($MAX_SEMANTICS_PER_CARD)",
            controllerNodes in 1..MAX_SEMANTICS_PER_CARD,
        )
        assertTrue(
            "DishPcCard unmerged semantics nodes ($pcNodes) exceeded budget ($MAX_SEMANTICS_PER_CARD)",
            pcNodes in 1..MAX_SEMANTICS_PER_CARD,
        )
    }

    @Test
    fun hundredCardHomeVirtualizesVisibleItemsOnly() {
        val fiftyControllers = List(STRESS_PER_SECTION_COUNT) { index -> sampleControllerCard(index) }
        val fiftyPcs = List(STRESS_PER_SECTION_COUNT) { index -> samplePcCard(index) }
        val stressUi =
            HomeScreenUi(
                controllers = fiftyControllers,
                connections = fiftyPcs,
                showNoControllersEmpty = false,
            )

        composeRule.setContent {
            HundredCardHomeTestHost(stressUi = stressUi)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("DualSense #01").assertExists()
        composeRule.onAllNodesWithText("Gaming PC #50", useUnmergedTree = true).assertCountEquals(0)

        val totalUnmergedNodes = countSemanticsNodes(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())
        assertTrue(
            "100-card HomeScreen must virtualize visible items only " +
                "(found $totalUnmergedNodes unmerged nodes, budget < $MAX_VIRTUALIZED_HOME_NODES)",
            totalUnmergedNodes in MIN_VIRTUALIZED_HOME_NODES until MAX_VIRTUALIZED_HOME_NODES,
        )
    }

    @Test
    fun retainedTabHostClampsHiddenTabToCreatedAndSkipsRecomposition() {
        val activePlace = mutableStateOf(DishPlace.HOME)
        val tabAFlow = MutableStateFlow(1)
        val tabACompositions = AtomicInteger(0)
        val tabALifecycle = AtomicReference<Lifecycle?>(null)

        composeRule.setContent {
            RetainedTabBudgetTestHost(
                activePlace = activePlace,
                tabAFlow = tabAFlow,
                tabACompositions = tabACompositions,
                tabALifecycle = tabALifecycle,
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Tab A: 1").assertExists()
        assertTrue(
            "Active tab A must be at least STARTED",
            checkNotNull(tabALifecycle.get()).currentState.isAtLeast(Lifecycle.State.STARTED),
        )

        composeRule.runOnIdle { activePlace.value = DishPlace.CONTROLLERS }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Tab B").assertExists()
        assertEquals(
            "Hidden tab A must clamp LocalLifecycleOwner to CREATED",
            Lifecycle.State.CREATED,
            tabALifecycle.get()?.currentState,
        )
        val countWhileHidden = tabACompositions.get()

        composeRule.runOnIdle { tabAFlow.value = HIDDEN_TAB_NEXT_VALUE }
        composeRule.waitForIdle()

        assertEquals(
            "Hidden tab A must remain CREATED after flow emission",
            Lifecycle.State.CREATED,
            tabALifecycle.get()?.currentState,
        )
        assertEquals(
            "Mutating hidden tab A's flow must cause 0 recompositions while hidden",
            countWhileHidden,
            tabACompositions.get(),
        )

        composeRule.runOnIdle { activePlace.value = DishPlace.HOME }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Tab A: $HIDDEN_TAB_NEXT_VALUE").assertExists()
    }

    @OptIn(InternalComposeTracingApi::class)
    @Test
    fun mediumTopAppBarContainerDoesNotRecomposeScreenOnScroll() {
        val tracer = ComposableInvocationTracer()
        val listState = LazyListState()
        val scopeRef = AtomicReference<CoroutineScope?>(null)

        Composer.setTracer(tracer)
        try {
            composeRule.setContent {
                val scope = rememberCoroutineScope()
                SideEffect { scopeRef.set(scope) }
                MediumTopBarScrollTestHost(listState = listState)
            }
            composeRule.waitForIdle()

            assertEquals(1, tracer.countOf(DISH_MEDIUM_TOP_BAR_CONTAINER_FQN))
            assertEquals(1, tracer.countOf(MEDIUM_TOP_BAR_SCROLL_BODY_FQN))
            assertEquals(1, tracer.countOf(DISH_COLLAPSING_EXPANDED_TITLE_FQN))
            val initialPinnedBar = tracer.countOf(DISH_PINNED_MEDIUM_TOP_BAR_FQN)
            assertEquals(1, initialPinnedBar)

            val scrollScope = checkNotNull(scopeRef.get())
            for ((index, offset) in SCROLL_STEPS) {
                composeRule.runOnIdle {
                    val job = scrollScope.launch { listState.scrollToItem(index = index, scrollOffset = offset) }
                    assertTrue(job.isActive || job.isCompleted)
                }
                composeRule.waitForIdle()
            }

            assertTrue("LazyColumn must scroll past expanded title", listState.firstVisibleItemIndex >= MIN_SCROLLED_INDEX)
            assertEquals(
                "DishMediumTopAppBarContainer must have 0 recompositions during scroll ticks",
                1,
                tracer.countOf(DISH_MEDIUM_TOP_BAR_CONTAINER_FQN),
            )
            assertEquals(
                "Scrolling body must have 0 recompositions during scroll ticks",
                1,
                tracer.countOf(MEDIUM_TOP_BAR_SCROLL_BODY_FQN),
            )
            assertEquals(
                "DishCollapsingExpandedTitle must have 0 recompositions during scroll ticks",
                1,
                tracer.countOf(DISH_COLLAPSING_EXPANDED_TITLE_FQN),
            )
            val pinnedDelta = tracer.countOf(DISH_PINNED_MEDIUM_TOP_BAR_FQN) - initialPinnedBar
            assertTrue(
                "DishPinnedMediumTopBar may recompose at most once for pinned-title threshold flip (delta=$pinnedDelta)",
                pinnedDelta in 0..1,
            )
        } finally {
            Composer.setTracer(null)
        }
    }

    @OptIn(InternalComposeTracingApi::class)
    @Test
    fun dockHeightTransitionCausesZeroContentScreenRecompositions() {
        val tracer = ComposableInvocationTracer()
        val dockVisible = mutableStateOf(false)
        val homeUi =
            HomeScreenUi(
                controllers = listOf(sampleControllerCard(0)),
                connections = listOf(samplePcCard(0)),
                showNoControllersEmpty = false,
            )

        Composer.setTracer(tracer)
        try {
            composeRule.setContent {
                DockClearanceTransitionTestHost(dockVisible = dockVisible, homeUi = homeUi)
            }
            composeRule.waitForIdle()

            val initialHome = tracer.countOf(HOME_SCREEN_FQN)
            val initialCard = tracer.countOf(DISH_CONTROLLER_CARD_FQN)
            val initialClearanceProvider = tracer.countOf(BOTTOM_CHROME_CLEARANCE_PROVIDER_FQN)
            assertEquals(1, initialHome)
            assertEquals(1, initialCard)
            assertEquals(1, initialClearanceProvider)

            composeRule.runOnIdle { dockVisible.value = true }
            composeRule.waitForIdle()

            assertEquals(
                "Dock appearance must trigger 0 BottomChromeClearanceProvider recompositions",
                initialClearanceProvider,
                tracer.countOf(BOTTOM_CHROME_CLEARANCE_PROVIDER_FQN),
            )
            assertEquals(
                "Dock appearance must trigger 0 HomeScreen recompositions",
                initialHome,
                tracer.countOf(HOME_SCREEN_FQN),
            )
            assertEquals(
                "Dock appearance must trigger 0 DishControllerCard recompositions",
                initialCard,
                tracer.countOf(DISH_CONTROLLER_CARD_FQN),
            )

            composeRule.runOnIdle { dockVisible.value = false }
            composeRule.waitForIdle()

            assertEquals(
                "Dock dismissal must trigger 0 HomeScreen recompositions",
                initialHome,
                tracer.countOf(HOME_SCREEN_FQN),
            )
        } finally {
            Composer.setTracer(null)
        }
    }
}

private fun assertHomeInitialCounts(
    tracer: ComposableInvocationTracer,
    controllerCounts: ConcurrentHashMap<String, AtomicInteger>,
    pcCounts: ConcurrentHashMap<String, AtomicInteger>,
) {
    assertEquals("Initial DishControllerCard count", ISOLATION_CARD_COUNT, tracer.countOf(DISH_CONTROLLER_CARD_FQN))
    assertEquals("Initial DishPcCard count", ISOLATION_CARD_COUNT, tracer.countOf(DISH_PC_CARD_FQN))
    for (i in 0 until ISOLATION_CARD_COUNT) {
        assertEquals("ctrl-$i initial count", 1, controllerCounts["ctrl-$i"]?.get() ?: 0)
        assertEquals("pc-$i initial count", 1, pcCounts["pc-$i"]?.get() ?: 0)
    }
}

private fun assertHomeTelemetryTickIsolated(
    tracer: ComposableInvocationTracer,
    controllerCounts: ConcurrentHashMap<String, AtomicInteger>,
    pcCounts: ConcurrentHashMap<String, AtomicInteger>,
) {
    assertEquals(
        "Telemetry tick must cause 0 DishControllerCard recompositions",
        ISOLATION_CARD_COUNT,
        tracer.countOf(DISH_CONTROLLER_CARD_FQN),
    )
    assertEquals(
        "Telemetry tick must cause 0 DishPcCard recompositions",
        ISOLATION_CARD_COUNT,
        tracer.countOf(DISH_PC_CARD_FQN),
    )
    assertEquals("Only ctrl-0 telemetry leaf recomposes", 2, controllerCounts["ctrl-0"]?.get() ?: 0)
    assertSiblingLeafCountsUnchanged(controllerCounts, pcCounts)
}

private fun assertHomeStructuralMutationIsolated(
    tracer: ComposableInvocationTracer,
    controllerCounts: ConcurrentHashMap<String, AtomicInteger>,
    pcCounts: ConcurrentHashMap<String, AtomicInteger>,
) {
    assertEquals(
        "Structural edit to ctrl-0 must recompose only ctrl-0 (0 sibling controller cards)",
        ISOLATION_CARD_COUNT + 1,
        tracer.countOf(DISH_CONTROLLER_CARD_FQN),
    )
    assertEquals(
        "Structural edit to ctrl-0 must cause 0 DishPcCard recompositions",
        ISOLATION_CARD_COUNT,
        tracer.countOf(DISH_PC_CARD_FQN),
    )
    assertSiblingLeafCountsUnchanged(controllerCounts, pcCounts)
}

private fun assertSiblingLeafCountsUnchanged(
    controllerCounts: ConcurrentHashMap<String, AtomicInteger>,
    pcCounts: ConcurrentHashMap<String, AtomicInteger>,
) {
    for (i in 1 until ISOLATION_CARD_COUNT) {
        assertEquals("Unchanged controller ctrl-$i must not recompose", 1, controllerCounts["ctrl-$i"]?.get() ?: 0)
    }
    for (i in 0 until ISOLATION_CARD_COUNT) {
        assertEquals("Unchanged PC pc-$i must not recompose", 1, pcCounts["pc-$i"]?.get() ?: 0)
    }
}

@Composable
private fun HomeIsolationTestHost(
    uiState: MutableState<HomeScreenUi>,
    telemetryBySlot: Map<String, MutableState<String>>,
    controllerCounts: ConcurrentHashMap<String, AtomicInteger>,
    pcCounts: ConcurrentHashMap<String, AtomicInteger>,
) {
    val onIntent: (HomeIntent) -> Unit = remember { ::ignoreHomeIntent }
    DishTheme {
        CompositionLocalProvider(LocalDishWindowMetrics provides dishWindowMetricsFor(900.dp, 4000.dp)) {
            Box(modifier = Modifier.requiredSize(width = 900.dp, height = 4000.dp)) {
                HomeScreen(
                    ui = uiState.value,
                    onIntent = onIntent,
                    controllerTelemetryFooter = { slotId ->
                        TrackedControllerTelemetryLeaf(
                            slotId = slotId,
                            rateState = telemetryBySlot.getValue(slotId),
                            counts = controllerCounts,
                        )
                    },
                    connectionStatusSuffix = { connId ->
                        TrackedPcStatusLeaf(connId = connId, counts = pcCounts)
                    },
                )
            }
        }
    }
}

@Composable
private fun TrackedControllerTelemetryLeaf(
    slotId: String,
    rateState: MutableState<String>,
    counts: ConcurrentHashMap<String, AtomicInteger>,
) {
    val rate = rateState.value
    SideEffect { incrementCount(counts, slotId) }
    DishCardFactRow(fact = DishFactRowUi(label = "Rate", value = rate))
}

@Composable
private fun TrackedPcStatusLeaf(
    connId: String,
    counts: ConcurrentHashMap<String, AtomicInteger>,
) {
    SideEffect { incrementCount(counts, connId) }
    DishText(text = "LAN", style = DishType.caption)
}

@Composable
private fun SettingsIsolationTestHost(uiState: MutableState<SettingsScreenUi>) {
    val onIntent: (SettingsIntent) -> Unit = remember { ::ignoreSettingsIntent }
    DishTheme {
        CompositionLocalProvider(LocalDishWindowMetrics provides dishWindowMetricsFor(412.dp, 2400.dp)) {
            Box(modifier = Modifier.requiredSize(width = 412.dp, height = 2400.dp)) {
                SettingsScreen(
                    ui = uiState.value,
                    onIntent = onIntent,
                )
            }
        }
    }
}

@Composable
private fun ClosedCardsBudgetTestHost(
    controllerCard: DishControllerCardUi,
    pcCard: DishPcCardUi,
    menuResolveCalls: AtomicInteger,
) {
    DishTheme {
        Column(modifier = Modifier.requiredSize(width = 412.dp, height = 900.dp)) {
            Box(modifier = Modifier.testTag(TAG_CONTROLLER_CARD)) {
                DishControllerCard(
                    ui = controllerCard,
                    onOpenDetail = {},
                    onPrimaryAction = {},
                    onSecondaryAction = {},
                    onFixAction = {},
                    hasContextMenu = true,
                    onResolveMenuItems = { resolveClosedBenchMenu(menuResolveCalls) },
                    menuActionLabel = "More actions",
                )
            }
            Box(modifier = Modifier.testTag(TAG_PC_CARD)) {
                DishPcCard(
                    ui = pcCard,
                    onOpenDetail = {},
                    onPrimaryAction = {},
                    onSecondaryAction = {},
                    hasContextMenu = true,
                    onResolveMenuItems = { resolveClosedBenchMenu(menuResolveCalls) },
                    menuActionLabel = "More actions",
                )
            }
        }
    }
}

@Composable
private fun HundredCardHomeTestHost(stressUi: HomeScreenUi) {
    DishTheme {
        CompositionLocalProvider(LocalDishWindowMetrics provides dishWindowMetricsFor(412.dp, 800.dp)) {
            Box(modifier = Modifier.requiredSize(width = 412.dp, height = 800.dp)) {
                HomeScreen(
                    ui = stressUi,
                    onIntent = ::ignoreHomeIntent,
                )
            }
        }
    }
}

@Composable
private fun RetainedTabBudgetTestHost(
    activePlace: MutableState<DishPlace>,
    tabAFlow: MutableStateFlow<Int>,
    tabACompositions: AtomicInteger,
    tabALifecycle: AtomicReference<Lifecycle?>,
) {
    DishTheme {
        CompositionLocalProvider(LocalDishReduceMotion provides true) {
            Box(modifier = Modifier.requiredSize(width = 412.dp, height = 800.dp)) {
                DishRetainedTabHost(activePlace = activePlace.value) { place ->
                    when (place) {
                        DishPlace.HOME ->
                            TrackedRetainedTabA(
                                stateFlow = tabAFlow,
                                compositions = tabACompositions,
                                lifecycleRef = tabALifecycle,
                            )
                        else -> DishText(text = "Tab B", style = DishType.body)
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackedRetainedTabA(
    stateFlow: MutableStateFlow<Int>,
    compositions: AtomicInteger,
    lifecycleRef: AtomicReference<Lifecycle?>,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val value by stateFlow.collectAsStateWithLifecycle()
    SideEffect {
        lifecycleRef.set(lifecycle)
        incrementAtomic(compositions)
    }
    DishText(text = "Tab A: $value", style = DishType.body)
}

@Composable
private fun MediumTopBarScrollTestHost(listState: LazyListState) {
    DishTheme {
        Box(modifier = Modifier.requiredSize(width = 412.dp, height = 800.dp)) {
            DishMediumTopAppBarContainer(title = "Dish", listState = listState) {
                MediumTopBarScrollBody(listState = listState)
            }
        }
    }
}

@Composable
private fun MediumTopBarScrollBody(listState: LazyListState) {
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        item(key = "expanded_title", contentType = "expanded_title") {
            DishCollapsingExpandedTitle(title = "Dish", listState = listState)
        }
        items(
            count = SCROLL_ITEM_COUNT,
            key = { index -> "row-$index" },
            contentType = { "scroll_row" },
        ) { index ->
            Box(modifier = Modifier.fillMaxWidth().height(80.dp)) {
                DishText(text = "Row $index", style = DishType.body)
            }
        }
    }
}

@Composable
private fun DockClearanceTransitionTestHost(
    dockVisible: MutableState<Boolean>,
    homeUi: HomeScreenUi,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val onSelectPlace: (DishPlace) -> Unit = remember { ::ignoreDishPlace }
    val onIntent: (HomeIntent) -> Unit = remember { ::ignoreHomeIntent }
    DishTheme {
        CompositionLocalProvider(LocalDishWindowMetrics provides dishWindowMetricsFor(412.dp, 800.dp)) {
            Box(modifier = Modifier.requiredSize(width = 412.dp, height = 800.dp)) {
                DishAppChrome(
                    selectedPlace = DishPlace.HOME,
                    updateChip = null,
                    snackbarHostState = snackbarHostState,
                    onSelectPlace = onSelectPlace,
                    onOpenUpdate = {},
                    onDismissUpdate = {},
                    sessionBarContent = {
                        if (dockVisible.value) {
                            Box(modifier = Modifier.fillMaxWidth().height(72.dp))
                        }
                    },
                    content = {
                        HomeScreen(ui = homeUi, onIntent = onIntent)
                    },
                )
            }
        }
    }
}

private fun ignoreDishPlace(place: DishPlace) {
    check(place.name.isNotEmpty())
}

private fun incrementAtomic(counter: AtomicInteger) {
    val next = counter.incrementAndGet()
    check(next > 0)
}

@OptIn(InternalComposeTracingApi::class)
private class ComposableInvocationTracer : CompositionTracer {
    private val invocations = ConcurrentHashMap<String, AtomicInteger>()

    override fun isTraceInProgress(): Boolean = true

    override fun traceEventStart(
        key: Int,
        dirty1: Int,
        dirty2: Int,
        info: String,
    ) {
        val fqn = info.substringBefore(' ').trim()
        if (fqn.isNotEmpty()) {
            incrementCount(invocations, fqn)
        }
    }

    override fun traceEventEnd() = Unit

    fun countOf(fqn: String): Int = invocations[fqn]?.get() ?: 0
}

private fun incrementCount(
    map: ConcurrentHashMap<String, AtomicInteger>,
    key: String,
) {
    val counter = map.computeIfAbsent(key) { AtomicInteger(0) }
    val ignored = counter.incrementAndGet()
    check(ignored > 0)
}

private fun ignoreHomeIntent(intent: HomeIntent) {
    check(intent.toString().isNotEmpty())
}

private fun ignoreSettingsIntent(intent: SettingsIntent) {
    check(intent.toString().isNotEmpty())
}

private fun resolveClosedBenchMenu(counter: AtomicInteger): com.tinkernorth.dish.ui.kit.DishList<DishCardMenuItem> {
    val calls = counter.incrementAndGet()
    check(calls > 0)
    return dishListOf(DishCardMenuItem(id = "inspect", label = CLOSED_MENU_ITEM_LABEL))
}

private fun countChildSemanticsNodes(wrapper: SemanticsNode): Int = wrapper.children.sumOf(::countSemanticsNodes)

private fun countSemanticsNodes(node: SemanticsNode): Int = 1 + node.children.sumOf(::countSemanticsNodes)

private fun sampleControllerCard(index: Int): DishControllerCardUi {
    val displayNumber = (index + 1).toString().padStart(2, '0')
    return DishControllerCardUi(
        id = "ctrl-$index",
        name = "DualSense #$displayNumber",
        glyphRes = R.drawable.ic_ctrl_dualsense,
        transportLabel = "USB · 500 Hz",
        batteryText = "84%",
        batteryTone = DishTone.SUCCESS,
        status = DishStatusUi(mark = DishMarkKind.DOT, tone = DishTone.SUCCESS, label = "Ready"),
        sendsTo = DishFactRowUi(label = "Sends to", value = "Gaming PC #$displayNumber"),
        emulateAs = DishFactRowUi(label = "Emulate", value = "DualSense"),
        rates = DishFactRowUi(label = "Rate", value = "250 Hz"),
        primaryAction = DishActionUi(label = "Play", filled = true),
        secondaryAction = DishActionUi(label = "Configure", filled = false),
    )
}

private fun samplePcCard(index: Int): DishPcCardUi {
    val displayNumber = (index + 1).toString().padStart(2, '0')
    return DishPcCardUi(
        id = "pc-$index",
        name = "Gaming PC #$displayNumber",
        kindLabel = "Satellite",
        glyphRes = R.drawable.ic_satellite,
        address = "192.168.1.${10 + index}",
        status = DishStatusUi(mark = DishMarkKind.DOT, tone = DishTone.SUCCESS, label = "Connected", latencyText = "2 ms"),
        sessionFact = DishFactRowUi(label = "Session", value = "1 of 4 slots"),
        pointerFact = DishFactRowUi(label = "Pointer", value = "Touchpad ready"),
        ownSlots = 1,
        otherSlots = 0,
        maxSlots = 4,
        showSlotMeter = true,
        primaryAction = DishActionUi(label = "Connect", filled = true),
        secondaryAction = DishActionUi(label = "Mouse", filled = false),
    )
}

private fun sampleSettingsUi(deviceName: String): SettingsScreenUi =
    SettingsScreenUi(
        deviceName = deviceName,
        defaultDeviceName = "Pixel 8",
        themeMode = ThemeMode.DARK,
        globalFeatures = GlobalFeatureSettings(lightBarMode = GlobalLightBarMode.FOLLOW_GAME),
        anyPadHasMotion = true,
        anyPadHasRumble = true,
        anyPadHasTouchpad = true,
        anyPadHasLightBar = true,
        dimTimeout = DimTimeout.MIN_1,
        leaveBehavior = LeaveBehavior.PAUSE,
        canFloatTile = true,
        leaveDetailText = "Pauses input when leaving Dish.",
        usbPreferences = UsbInputPreferences(defaultPath = UsbDefaultPath.DIRECT, autoClaim = true),
        padTitleBarShown = true,
        appUpdatesSupported = true,
        appUpdateChecksEnabled = true,
        appUpdateTitle = "Check now",
        appUpdateBody = "Up to date",
        appUpdateActionable = true,
        controllerDbChecksEnabled = true,
        controllerDbStatusText = "Bundled database",
        controllerDbCheckActionable = true,
        notificationsStateText = "Enabled",
        notificationsActionText = "Manage",
        crashReportingEnabled = false,
        privacyPolicyHost = "tinkernorth.com",
        versionText = "1.0.0",
        supportDishBody = null,
        canRequestQuickSettingsTile = false,
    )

private const val ISOLATION_CARD_COUNT = 10
private const val STRESS_PER_SECTION_COUNT = 50
private const val MAX_SEMANTICS_PER_CARD = 25
private const val MIN_VIRTUALIZED_HOME_NODES = 15
private const val MAX_VIRTUALIZED_HOME_NODES = 250
private const val HIDDEN_TAB_NEXT_VALUE = 42
private const val SCROLL_ITEM_COUNT = 30
private const val MIN_SCROLLED_INDEX = 6
private const val TAG_CONTROLLER_CARD = "budget_controller_card"
private const val TAG_PC_CARD = "budget_pc_card"
private const val CLOSED_MENU_ITEM_LABEL = "Bench Menu Action"
private const val DISH_CONTROLLER_CARD_FQN = "com.tinkernorth.dish.ui.kit.DishControllerCard"
private const val DISH_PC_CARD_FQN = "com.tinkernorth.dish.ui.kit.DishPcCard"
private const val HOME_SCREEN_FQN = "com.tinkernorth.dish.ui.screens.HomeScreen"
private const val BOTTOM_CHROME_CLEARANCE_PROVIDER_FQN = "com.tinkernorth.dish.ui.screens.BottomChromeClearanceProvider"
private const val DISH_MEDIUM_TOP_BAR_CONTAINER_FQN = "com.tinkernorth.dish.ui.kit.DishMediumTopAppBarContainer"
private const val DISH_PINNED_MEDIUM_TOP_BAR_FQN = "com.tinkernorth.dish.ui.kit.DishPinnedMediumTopBar"
private const val DISH_COLLAPSING_EXPANDED_TITLE_FQN = "com.tinkernorth.dish.ui.kit.DishCollapsingExpandedTitle"
private const val MEDIUM_TOP_BAR_SCROLL_BODY_FQN = "com.tinkernorth.dish.ui.MediumTopBarScrollBody"
private const val SETTINGS_DEVICE_CARD_FQN = "com.tinkernorth.dish.ui.screens.SettingsThisDeviceCard"
private const val SETTINGS_APPEARANCE_CARD_FQN = "com.tinkernorth.dish.ui.screens.SettingsAppearanceCard"
private const val SETTINGS_POWER_LEAVE_CARD_FQN = "com.tinkernorth.dish.ui.screens.SettingsPowerLeaveCard"
private const val DISH_SEGMENTED_CHOICE_FQN = "com.tinkernorth.dish.ui.kit.DishSegmentedChoice"
private val SCROLL_STEPS =
    listOf(
        0 to 20,
        0 to 60,
        0 to 120,
        1 to 20,
        2 to 40,
        4 to 0,
        6 to 20,
        8 to 0,
    )
