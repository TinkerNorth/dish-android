// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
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
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.classifyListDetailTransition
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.kit.dishContentTransform
import com.tinkernorth.dish.ui.kit.dishUsesMediumTopAppBar
import com.tinkernorth.dish.ui.kit.rememberDishClearedContentPadding
import com.tinkernorth.dish.ui.kit.rememberTvBringIntoViewSpec
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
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
    onFixAction: (String) -> Unit,
    onAddController: () -> Unit,
    detailPane: @Composable (showBackButton: Boolean, slotId: String?) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    headerAccessory: (@Composable () -> Unit)? = null,
    onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
    onCardMenuAction: (String, String) -> Unit = { _, _ -> },
    batteryBadge: (@Composable (String) -> Unit)? = null,
) {
    val isTv = LocalIsTelevision.current
    val twoPane = !isTv && currentDishWindowMetrics().supportsTwoPane
    val callbacks =
        ControllersListCallbacks(
            onAddController = onAddController,
            card =
                ControllerCardCallbacks(
                    onSelectSlot = onSelectSlot,
                    onPrimaryAction = onPrimaryAction,
                    onFixAction = onFixAction,
                    onResolveMenuItems = onResolveMenuItems,
                    onCardMenuAction = onCardMenuAction,
                    batteryBadge = batteryBadge,
                ),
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
    val onAddController: () -> Unit,
    val card: ControllerCardCallbacks,
)

@Stable
internal data class ControllerCardCallbacks(
    val onSelectSlot: (String) -> Unit,
    val onPrimaryAction: (String) -> Unit,
    val onFixAction: (String) -> Unit,
    val onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    val onCardMenuAction: (String, String) -> Unit,
    val batteryBadge: (@Composable (String) -> Unit)?,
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
    val isTv = LocalIsTelevision.current
    val metrics = currentDishWindowMetrics()
    val useMediumTopBar = !isTv && dishUsesMediumTopAppBar(metrics = metrics)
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
    val isTv = LocalIsTelevision.current
    val metrics = currentDishWindowMetrics()
    val reduceMotion = LocalDishReduceMotion.current
    val contentPadding = rememberControllersContentPadding(isTv, metrics, useMediumTopBar)
    val tvRows = remember(controllers, isTv) { if (isTv) controllers.chunked(2) else emptyList() }
    val pivotSpec = rememberTvBringIntoViewSpec(parentFraction = 0.24f, haloMargin = TV_SAFE_VERTICAL)
    val listBody: @Composable () -> Unit = {
        LazyColumn(
            state = listState,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            modifier = if (isTv) Modifier.fillMaxSize().focusRestorer().focusGroup() else Modifier.fillMaxSize(),
        ) {
            controllersHeaderItem(
                useMediumTopBar = useMediumTopBar,
                title = title,
                listState = listState,
                compactHeight = metrics.isCompactHeight,
                headerAccessory = headerAccessory,
                onAddController = callbacks.onAddController,
            )
            controllersListBodyItems(
                controllers = controllers,
                tvRows = tvRows,
                selectedSlotId = selectedSlotId,
                showEmpty = showNoControllersEmpty || controllers.isEmpty(),
                isTv = isTv,
                reduceMotion = reduceMotion,
                callbacks = callbacks,
            )
        }
    }
    if (isTv) {
        CompositionLocalProvider(LocalBringIntoViewSpec provides pivotSpec, content = listBody)
    } else {
        listBody()
    }
}

@Composable
private fun rememberControllersContentPadding(
    isTv: Boolean,
    metrics: com.tinkernorth.dish.ui.kit.DishWindowMetrics,
    useMediumTopBar: Boolean,
): PaddingValues {
    if (isTv) {
        return PaddingValues(start = TV_HALO_GUTTER, top = TV_SAFE_VERTICAL, end = TV_SAFE_HORIZONTAL, bottom = TV_SAFE_VERTICAL)
    }
    val verticalPad = if (metrics.isCompactHeight) DishSpace.s4 else DishSpace.s6
    return rememberDishClearedContentPadding(
        start = metrics.listPanePageInset,
        top = if (useMediumTopBar) 0.dp else verticalPad,
        end = metrics.listPanePageInset,
        baseBottom = verticalPad,
    )
}

private fun androidx.compose.foundation.lazy.LazyListScope.controllersHeaderItem(
    useMediumTopBar: Boolean,
    title: String,
    listState: LazyListState,
    compactHeight: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onAddController: () -> Unit,
) {
    if (useMediumTopBar) {
        item(key = "expanded_title", contentType = "expanded_title") {
            DishCollapsingExpandedTitle(title = title, listState = listState)
        }
    } else {
        item(key = "hdr", contentType = "controllers_header") {
            ControllersHeaderRow(compactHeight, headerAccessory, onAddController)
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.controllersListBodyItems(
    controllers: DishList<DishControllerCardUi>,
    tvRows: List<List<DishControllerCardUi>>,
    selectedSlotId: String?,
    showEmpty: Boolean,
    isTv: Boolean,
    reduceMotion: Boolean,
    callbacks: ControllersListCallbacks,
) {
    if (showEmpty) {
        item(key = "empty", contentType = "empty_card") {
            DishEmptyCard(
                iconRes = R.drawable.ic_gamepad,
                title = stringResource(id = R.string.dish_no_controllers_yet),
                body = stringResource(id = R.string.dish_wired_bluetooth_or_on_screen),
                actionLabel = stringResource(id = R.string.dish_add_a_controller),
                onAction = callbacks.onAddController,
                modifier = if (isTv) Modifier.tvLeftEdgeOpensDrawer() else Modifier,
            )
        }
    } else if (isTv) {
        items(items = tvRows, key = { row -> "tv_ctrl_${row.first().id}" }, contentType = { "tv_ctrl_row" }) { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s6), modifier = Modifier.fillMaxWidth()) {
                pair.forEachIndexed { index, card ->
                    val edgeMod = if (index == 0) Modifier.tvLeftEdgeOpensDrawer() else Modifier
                    ControllerCardListItem(
                        card = card,
                        selected = card.id == selectedSlotId,
                        callbacks = callbacks.card,
                        modifier = Modifier.weight(1f).then(edgeMod),
                    )
                }
                if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    } else {
        items(items = controllers, key = { it.id }, contentType = { "controller_card" }) { card ->
            ControllerCardListItem(
                card = card,
                selected = card.id == selectedSlotId,
                callbacks = callbacks.card,
                modifier = Modifier.dishAnimateItem(this, reduceMotion),
            )
        }
    }
}

@Composable
internal fun ControllerCardListItem(
    card: DishControllerCardUi,
    selected: Boolean,
    callbacks: ControllerCardCallbacks,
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
        onFixAction = { callbacks.onFixAction(card.id) },
        hasContextMenu = resolveMenu != null,
        onResolveMenuItems = resolveMenu,
        menuActionLabel = stringResource(id = R.string.card_menu_more_actions),
        onMenuItemClick = { callbacks.onCardMenuAction(card.id, it) },
        batteryBadge = callbacks.batteryBadge?.let { leaf -> { leaf(card.id) } },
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
