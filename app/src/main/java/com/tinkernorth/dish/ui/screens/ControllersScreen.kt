// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishCollapsingExpandedTitle
import com.tinkernorth.dish.ui.kit.DishControllerCard
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishEmptyCard
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishMediumTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTwoPaneListDetailScaffold
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.classifyListDetailTransition
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.kit.dishContentTransform
import com.tinkernorth.dish.ui.kit.dishUsesMediumTopAppBar
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Controllers place (D-62, D-70, D-80): strict 2D two-pane gate (`>= 840 dp × >= 480 dp`).
 * Landscape phones stay single-pane push navigation; single-column lists clamp to
 * `contentMaxReading` (`680 dp`), and two-pane views clamp to `contentMaxGrid` (`1440 dp`).
 */
@Composable
fun ControllersScreen(
    controllers: DishList<DishControllerCardUi>,
    selectedSlotId: String?,
    showNoControllersEmpty: Boolean,
    onSelectSlot: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    onFixAction: (String) -> Unit,
    onAddController: () -> Unit,
    detailPane: @Composable (showBackButton: Boolean, slotId: String?) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    headerAccessory: (@Composable () -> Unit)? = null,
    onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
    onCardMenuAction: (String, String) -> Unit = { _, _ -> },
    batteryBadge: (@Composable (String) -> Unit)? = null,
    telemetryFooter: (@Composable (String) -> Unit)? = null,
) {
    val twoPane = currentDishWindowMetrics().supportsTwoPane
    val callbacks =
        ControllersListCallbacks(
            onSelectSlot = onSelectSlot,
            onPrimaryAction = onPrimaryAction,
            onSecondaryAction = onSecondaryAction,
            onFixAction = onFixAction,
            onAddController = onAddController,
            onResolveMenuItems = onResolveMenuItems,
            onCardMenuAction = onCardMenuAction,
            batteryBadge = batteryBadge,
            telemetryFooter = telemetryFooter,
        )
    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        if (twoPane) {
            DishTwoPaneListDetailScaffold(
                hasSelection = selectedSlotId != null,
                listPane = {
                    ControllersListPane(
                        controllers = controllers,
                        selectedSlotId = selectedSlotId,
                        showNoControllersEmpty = showNoControllersEmpty,
                        listState = listState,
                        headerAccessory = headerAccessory,
                        callbacks = callbacks,
                        modifier = Modifier.fillMaxSize(),
                    )
                },
                detailPane = { detailPane(false, selectedSlotId) },
            )
        } else {
            ControllersSinglePaneBody(
                controllers = controllers,
                selectedSlotId = selectedSlotId,
                showNoControllersEmpty = showNoControllersEmpty,
                listState = listState,
                headerAccessory = headerAccessory,
                callbacks = callbacks,
                detailPane = detailPane,
            )
        }
    }
}

@Stable
private data class ControllersListCallbacks(
    val onSelectSlot: (String) -> Unit,
    val onPrimaryAction: (String) -> Unit,
    val onSecondaryAction: (String) -> Unit,
    val onFixAction: (String) -> Unit,
    val onAddController: () -> Unit,
    val onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    val onCardMenuAction: (String, String) -> Unit,
    val batteryBadge: (@Composable (String) -> Unit)?,
    val telemetryFooter: (@Composable (String) -> Unit)?,
)

@Composable
private fun ControllersSinglePaneBody(
    controllers: DishList<DishControllerCardUi>,
    selectedSlotId: String?,
    showNoControllersEmpty: Boolean,
    listState: LazyListState,
    headerAccessory: (@Composable () -> Unit)?,
    callbacks: ControllersListCallbacks,
    detailPane: @Composable (showBackButton: Boolean, slotId: String?) -> Unit,
) {
    val reduceMotion = LocalDishReduceMotion.current
    AnimatedContent(
        targetState = selectedSlotId,
        transitionSpec = {
            dishContentTransform(
                direction = classifyListDetailTransition(initialState, targetState),
                reduceMotion = reduceMotion,
            )
        },
        label = "controllers_list_detail",
        modifier = Modifier.fillMaxSize(),
    ) { animatedSlotId ->
        if (animatedSlotId != null) {
            detailPane(true, animatedSlotId)
        } else {
            Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
                ControllersListPane(
                    controllers = controllers,
                    selectedSlotId = null,
                    showNoControllersEmpty = showNoControllersEmpty,
                    listState = listState,
                    headerAccessory = headerAccessory,
                    callbacks = callbacks,
                    modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun ControllersListPane(
    controllers: DishList<DishControllerCardUi>,
    selectedSlotId: String?,
    showNoControllersEmpty: Boolean,
    listState: LazyListState,
    headerAccessory: (@Composable () -> Unit)?,
    callbacks: ControllersListCallbacks,
    modifier: Modifier = Modifier,
) {
    val metrics = currentDishWindowMetrics()
    val useMediumTopBar = dishUsesMediumTopAppBar(metrics = metrics)
    val title = stringResource(id = R.string.nav_controllers)
    if (useMediumTopBar) {
        DishMediumTopAppBarContainer(
            title = title,
            listState = listState,
            actions = {
                headerAccessory?.invoke()
                DishTonalButton(
                    text = stringResource(id = R.string.action_add),
                    onClick = callbacks.onAddController,
                    iconRes = R.drawable.ic_add,
                    modifier = Modifier.padding(end = DishSpace.s2),
                )
            },
            modifier = modifier,
        ) {
            ControllersListContent(
                controllers = controllers,
                title = title,
                selectedSlotId = selectedSlotId,
                showNoControllersEmpty = showNoControllersEmpty,
                listState = listState,
                useMediumTopBar = true,
                headerAccessory = headerAccessory,
                callbacks = callbacks,
            )
        }
    } else {
        Box(modifier = modifier.fillMaxSize()) {
            ControllersListContent(
                controllers = controllers,
                title = title,
                selectedSlotId = selectedSlotId,
                showNoControllersEmpty = showNoControllersEmpty,
                listState = listState,
                useMediumTopBar = false,
                headerAccessory = headerAccessory,
                callbacks = callbacks,
            )
        }
    }
}

@Composable
private fun ControllersListContent(
    controllers: DishList<DishControllerCardUi>,
    title: String,
    selectedSlotId: String?,
    showNoControllersEmpty: Boolean,
    listState: LazyListState,
    useMediumTopBar: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    callbacks: ControllersListCallbacks,
) {
    val metrics = currentDishWindowMetrics()
    val reduceMotion = LocalDishReduceMotion.current
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s6
    val bottomClearance = LocalDishBottomChromeClearance.current
    LazyColumn(
        state = listState,
        contentPadding =
            PaddingValues(
                start = metrics.listPanePageInset,
                top = if (useMediumTopBar) 0.dp else verticalPad,
                end = metrics.listPanePageInset,
                bottom = verticalPad + bottomClearance,
            ),
        verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (useMediumTopBar) {
            item(key = "expanded_title", contentType = "expanded_title") {
                DishCollapsingExpandedTitle(title = title, listState = listState)
            }
        } else {
            item(key = "hdr", contentType = "controllers_header") {
                ControllersHeaderRow(metrics.isCompactHeight, headerAccessory, callbacks.onAddController)
            }
        }
        if (showNoControllersEmpty || controllers.isEmpty()) {
            item(key = "empty", contentType = "empty_card") {
                DishEmptyCard(
                    iconRes = R.drawable.ic_gamepad,
                    title = stringResource(id = R.string.dish_no_controllers_yet),
                    body = stringResource(id = R.string.dish_wired_bluetooth_or_on_screen),
                    actionLabel = stringResource(id = R.string.dish_add_a_controller),
                    onAction = callbacks.onAddController,
                )
            }
        } else {
            items(items = controllers, key = { it.id }, contentType = { "controller_card" }) { card ->
                ControllerCardListItem(
                    card = card,
                    selected = card.id == selectedSlotId,
                    callbacks = callbacks,
                    modifier = Modifier.dishAnimateItem(this, reduceMotion),
                )
            }
        }
    }
}

@Composable
private fun ControllerCardListItem(
    card: DishControllerCardUi,
    selected: Boolean,
    callbacks: ControllersListCallbacks,
    modifier: Modifier = Modifier,
) {
    val displayCard = if (card.selected == selected) card else card.copy(selected = selected)
    val onResolve = callbacks.onResolveMenuItems
    val resolveMenu: (() -> DishList<DishCardMenuItem>)? =
        if (onResolve != null) remember(card.id, onResolve) { { onResolve(card.id) } } else null
    DishControllerCard(
        ui = displayCard,
        onOpenDetail = { callbacks.onSelectSlot(card.id) },
        onPrimaryAction = { callbacks.onPrimaryAction(card.id) },
        onSecondaryAction = { callbacks.onSecondaryAction(card.id) },
        onFixAction = { callbacks.onFixAction(card.id) },
        hasContextMenu = resolveMenu != null,
        onResolveMenuItems = resolveMenu,
        menuActionLabel = stringResource(id = R.string.card_menu_more_actions),
        onMenuItemClick = { callbacks.onCardMenuAction(card.id, it) },
        batteryBadge = callbacks.batteryBadge?.let { leaf -> { leaf(card.id) } },
        telemetryFooter = callbacks.telemetryFooter?.let { leaf -> { leaf(card.id) } },
        modifier = modifier,
    )
}

@Composable
private fun ControllersHeaderRow(
    compactHeight: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onAddController: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth().padding(bottom = DishSpace.s2),
    ) {
        DishText(
            text = stringResource(id = R.string.nav_controllers),
            style = if (compactHeight) DishType.title else DishType.display,
            color = DishTheme.colors.onSurface,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        headerAccessory?.invoke()
        DishTonalButton(
            text = stringResource(id = R.string.action_add),
            onClick = onAddController,
            iconRes = R.drawable.ic_add,
        )
    }
}
