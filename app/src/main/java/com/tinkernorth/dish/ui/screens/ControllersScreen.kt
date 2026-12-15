// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishControllerCard
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishEmptyCard
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.classifyListDetailTransition
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishContentTransform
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
    detailPane: @Composable (showBackButton: Boolean, slotId: String?) -> Unit,
) {
    Row(modifier = Modifier.widthIn(max = DishLayout.contentMaxGrid).fillMaxSize()) {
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
            modifier = Modifier.weight(LIST_PANE_WEIGHT),
        )
        VerticalDivider(color = DishTheme.colors.outlineSubtle)
        Column(modifier = Modifier.weight(DETAIL_PANE_WEIGHT).fillMaxHeight()) {
            detailPane(false, selectedSlotId)
        }
    }
}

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
                    onSelectSlot = onSelectSlot,
                    onPrimaryAction = onPrimaryAction,
                    onSecondaryAction = onSecondaryAction,
                    onFixAction = onFixAction,
                    onAddController = onAddController,
                    modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize(),
                )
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
    modifier: Modifier = Modifier,
) {
    val metrics = currentDishWindowMetrics()
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s8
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
        modifier = modifier.fillMaxSize(),
    ) {
        item(key = "hdr", contentType = "controllers_header") {
            ControllersHeaderRow(
                compactHeight = metrics.isCompactHeight,
                headerAccessory = headerAccessory,
                onAddController = onAddController,
            )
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

private const val LIST_PANE_WEIGHT = 0.44f
private const val DETAIL_PANE_WEIGHT = 0.56f
