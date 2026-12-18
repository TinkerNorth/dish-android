// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishControllerCard
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishEmptyCard
import com.tinkernorth.dish.ui.kit.DishMediumTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishSharedBoundsScope
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTwoPaneListDetailScaffold
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalDishSharedBoundsScope
import com.tinkernorth.dish.ui.kit.classifyListDetailTransition
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.kit.dishContentTransform
import com.tinkernorth.dish.ui.kit.dishSharedContainerBounds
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
    controllers: List<DishControllerCardUi>,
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
    menuItemsFor: (String) -> List<DishCardMenuItem> = { emptyList() },
    onCardMenuAction: (String, String) -> Unit = { _, _ -> },
) {
    val twoPane = currentDishWindowMetrics().supportsTwoPane
    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        if (twoPane) {
            ControllersTwoPaneBody(
                controllers = controllers,
                selectedSlotId = selectedSlotId,
                showNoControllersEmpty = showNoControllersEmpty,
                listState = listState,
                headerAccessory = headerAccessory,
                onSelectSlot = onSelectSlot,
                onPrimaryAction = onPrimaryAction,
                onSecondaryAction = onSecondaryAction,
                onFixAction = onFixAction,
                onAddController = onAddController,
                menuItemsFor = menuItemsFor,
                onCardMenuAction = onCardMenuAction,
                detailPane = detailPane,
            )
        } else {
            ControllersSinglePaneBody(
                controllers = controllers,
                selectedSlotId = selectedSlotId,
                showNoControllersEmpty = showNoControllersEmpty,
                listState = listState,
                headerAccessory = headerAccessory,
                onSelectSlot = onSelectSlot,
                onPrimaryAction = onPrimaryAction,
                onSecondaryAction = onSecondaryAction,
                onFixAction = onFixAction,
                onAddController = onAddController,
                menuItemsFor = menuItemsFor,
                onCardMenuAction = onCardMenuAction,
                detailPane = detailPane,
            )
        }
    }
}

@Composable
private fun ControllersTwoPaneBody(
    controllers: List<DishControllerCardUi>,
    selectedSlotId: String?,
    showNoControllersEmpty: Boolean,
    listState: LazyListState,
    headerAccessory: (@Composable () -> Unit)?,
    onSelectSlot: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    onFixAction: (String) -> Unit,
    onAddController: () -> Unit,
    menuItemsFor: (String) -> List<DishCardMenuItem>,
    onCardMenuAction: (String, String) -> Unit,
    detailPane: @Composable (showBackButton: Boolean, slotId: String?) -> Unit,
) {
    DishTwoPaneListDetailScaffold(
        hasSelection = selectedSlotId != null,
        listPane = {
            ControllersListPane(
                controllers = controllers,
                selectedSlotId = selectedSlotId,
                showNoControllersEmpty = showNoControllersEmpty,
                listState = listState,
                headerAccessory = headerAccessory,
                onSelectSlot = onSelectSlot,
                onPrimaryAction = onPrimaryAction,
                onSecondaryAction = onSecondaryAction,
                onFixAction = onFixAction,
                onAddController = onAddController,
                menuItemsFor = menuItemsFor,
                onCardMenuAction = onCardMenuAction,
                modifier = Modifier.fillMaxSize(),
            )
        },
        detailPane = {
            detailPane(false, selectedSlotId)
        },
    )
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun ControllersSinglePaneBody(
    controllers: List<DishControllerCardUi>,
    selectedSlotId: String?,
    showNoControllersEmpty: Boolean,
    listState: LazyListState,
    headerAccessory: (@Composable () -> Unit)?,
    onSelectSlot: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    onFixAction: (String) -> Unit,
    onAddController: () -> Unit,
    menuItemsFor: (String) -> List<DishCardMenuItem>,
    onCardMenuAction: (String, String) -> Unit,
    detailPane: @Composable (showBackButton: Boolean, slotId: String?) -> Unit,
) {
    val reduceMotion = LocalDishReduceMotion.current
    SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
        val sharedScope = this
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
            val boundsScope =
                remember(sharedScope, this, reduceMotion) {
                    if (reduceMotion) null else DishSharedBoundsScope(sharedScope, this)
                }
            CompositionLocalProvider(LocalDishSharedBoundsScope provides boundsScope) {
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
                            onSelectSlot = onSelectSlot,
                            onPrimaryAction = onPrimaryAction,
                            onSecondaryAction = onSecondaryAction,
                            onFixAction = onFixAction,
                            onAddController = onAddController,
                            menuItemsFor = menuItemsFor,
                            onCardMenuAction = onCardMenuAction,
                            modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ControllersListPane(
    controllers: List<DishControllerCardUi>,
    selectedSlotId: String?,
    showNoControllersEmpty: Boolean,
    listState: LazyListState,
    headerAccessory: (@Composable () -> Unit)?,
    onSelectSlot: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    onFixAction: (String) -> Unit,
    onAddController: () -> Unit,
    menuItemsFor: (String) -> List<DishCardMenuItem>,
    onCardMenuAction: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val metrics = currentDishWindowMetrics()
    val useMediumTopBar = dishUsesMediumTopAppBar(metrics = metrics)
    val listBody: @Composable () -> Unit = {
        ControllersListContent(
            controllers = controllers,
            selectedSlotId = selectedSlotId,
            showNoControllersEmpty = showNoControllersEmpty,
            listState = listState,
            showInlineHeader = !useMediumTopBar,
            headerAccessory = headerAccessory,
            onSelectSlot = onSelectSlot,
            onPrimaryAction = onPrimaryAction,
            onSecondaryAction = onSecondaryAction,
            onFixAction = onFixAction,
            onAddController = onAddController,
            menuItemsFor = menuItemsFor,
            onCardMenuAction = onCardMenuAction,
        )
    }
    if (useMediumTopBar) {
        DishMediumTopAppBarContainer(
            title = stringResource(id = R.string.nav_controllers),
            actions = {
                headerAccessory?.invoke()
                DishTonalButton(
                    text = stringResource(id = R.string.action_add),
                    onClick = onAddController,
                    iconRes = R.drawable.ic_add,
                    modifier = Modifier.padding(end = DishSpace.s6),
                )
            },
            modifier = modifier,
        ) {
            listBody()
        }
    } else {
        Box(modifier = modifier.fillMaxSize()) {
            listBody()
        }
    }
}

@Composable
private fun ControllersListContent(
    controllers: List<DishControllerCardUi>,
    selectedSlotId: String?,
    showNoControllersEmpty: Boolean,
    listState: LazyListState,
    showInlineHeader: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onSelectSlot: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    onFixAction: (String) -> Unit,
    onAddController: () -> Unit,
    menuItemsFor: (String) -> List<DishCardMenuItem>,
    onCardMenuAction: (String, String) -> Unit,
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
                top = verticalPad,
                end = metrics.listPanePageInset,
                bottom = verticalPad + bottomClearance,
            ),
        verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (showInlineHeader) {
            item(key = "hdr", contentType = "controllers_header") {
                ControllersHeaderRow(
                    compactHeight = metrics.isCompactHeight,
                    headerAccessory = headerAccessory,
                    onAddController = onAddController,
                )
            }
        }
        if (showNoControllersEmpty || controllers.isEmpty()) {
            item(key = "empty", contentType = "empty_card") {
                DishEmptyCard(
                    iconRes = R.drawable.ic_gamepad,
                    title = stringResource(id = R.string.dish_no_controllers_yet),
                    body = stringResource(id = R.string.dish_wired_bluetooth_or_on_screen),
                    actionLabel = stringResource(id = R.string.dish_add_a_controller),
                    onAction = onAddController,
                )
            }
        } else {
            items(
                items = controllers,
                key = { it.id },
                contentType = { "controller_card" },
            ) { card ->
                val selected = card.id == selectedSlotId
                val displayCard = if (card.selected == selected) card else card.copy(selected = selected)
                DishControllerCard(
                    ui = displayCard,
                    onOpenDetail = { onSelectSlot(card.id) },
                    onPrimaryAction = { onPrimaryAction(card.id) },
                    onSecondaryAction = { onSecondaryAction(card.id) },
                    onFixAction = { onFixAction(card.id) },
                    menuItems = menuItemsFor(card.id),
                    menuActionLabel = stringResource(id = R.string.card_menu_more_actions),
                    onMenuItemClick = { onCardMenuAction(card.id, it) },
                    modifier = Modifier.dishAnimateItem(this, reduceMotion).dishSharedContainerBounds("ctrl_card_${card.id}"),
                )
            }
        }
    }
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
        Text(
            text = stringResource(id = R.string.nav_controllers),
            style = if (compactHeight) DishType.title else DishType.display,
            color = DishTheme.colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        headerAccessory?.invoke()
        DishTonalButton(
            text = stringResource(id = R.string.action_add),
            onClick = onAddController,
            iconRes = R.drawable.ic_add,
        )
    }
}
