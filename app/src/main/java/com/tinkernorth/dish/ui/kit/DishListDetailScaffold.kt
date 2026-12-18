// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.VerticalDragHandle
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffold
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.layout.PaneExpansionAnchor
import androidx.compose.material3.adaptive.layout.PaneExpansionState
import androidx.compose.material3.adaptive.layout.PaneScaffoldDirective
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldScope
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldValue
import androidx.compose.material3.adaptive.layout.rememberPaneExpansionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace

/**
 * Deterministic [PaneScaffoldDirective] derived from [DishWindowMetrics] and any active
 * book-foldable vertical hinge bounds (D-80 Law 2 + A4).
 *
 * Keeps `maxHorizontalPartitions = 1` on compact/landscape phones (`< 840 dp` or `< 480 dp`),
 * opens `2` side-by-side partitions on tablets/unfolded foldables (`>= 840 × >= 480 dp`), sets
 * `defaultPanePreferredWidth = 380 dp`, and passes book hinge bounds as `excludedBounds`.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
fun dishPaneScaffoldDirective(
    metrics: DishWindowMetrics,
    bookHingeBounds: List<Rect> = emptyList(),
): PaneScaffoldDirective =
    PaneScaffoldDirective(
        maxHorizontalPartitions = if (metrics.supportsTwoPane) 2 else 1,
        horizontalPartitionSpacerSize = if (metrics.supportsTwoPane) DishSpace.s4 else DishSpace.s0,
        maxVerticalPartitions = 1,
        verticalPartitionSpacerSize = DishSpace.s0,
        defaultPanePreferredWidth = DISH_LIST_PANE_PREFERRED_WIDTH,
        excludedBounds = if (metrics.supportsTwoPane) bookHingeBounds else emptyList(),
    )

/**
 * Deterministic [ThreePaneScaffoldValue] driven by the shell's active selection state
 * (`selectedSlotId` / `selectedConnectionId`) and [directive].
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
fun dishListDetailScaffoldValue(
    directive: PaneScaffoldDirective,
    hasSelection: Boolean,
): ThreePaneScaffoldValue =
    when {
        directive.maxHorizontalPartitions >= 2 ->
            ThreePaneScaffoldValue(
                primary = PaneAdaptedValue.Expanded,
                secondary = PaneAdaptedValue.Expanded,
                tertiary = PaneAdaptedValue.Hidden,
            )
        hasSelection ->
            ThreePaneScaffoldValue(
                primary = PaneAdaptedValue.Expanded,
                secondary = PaneAdaptedValue.Hidden,
                tertiary = PaneAdaptedValue.Hidden,
            )
        else ->
            ThreePaneScaffoldValue(
                primary = PaneAdaptedValue.Hidden,
                secondary = PaneAdaptedValue.Expanded,
                tertiary = PaneAdaptedValue.Hidden,
            )
    }

/**
 * Two-pane Material 3 Adaptive [ListDetailPaneScaffold] with book-foldable hinge avoidance and a
 * draggable [VerticalDragHandle] whose minimum anchor honors Dish's `328 dp` card width floor
 * (`360 dp` pane = `328 dp` card + `2 × 16 dp` pane inset).
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun DishTwoPaneListDetailScaffold(
    hasSelection: Boolean,
    listPane: @Composable () -> Unit,
    detailPane: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val metrics = currentDishWindowMetrics()
    val bookHingeBounds = LocalDishHingeBounds.current
    val directive =
        remember(metrics, bookHingeBounds) {
            dishPaneScaffoldDirective(metrics = metrics, bookHingeBounds = bookHingeBounds)
        }
    val scaffoldValue =
        remember(directive, hasSelection) {
            dishListDetailScaffoldValue(directive = directive, hasSelection = hasSelection)
        }
    val expansionState =
        rememberPaneExpansionState(
            keyProvider = scaffoldValue,
            anchors = DISH_PANE_EXPANSION_ANCHORS,
            initialAnchoredIndex = INITIAL_PANE_ANCHOR_INDEX,
        )

    ListDetailPaneScaffold(
        directive = directive,
        value = scaffoldValue,
        listPane = {
            AnimatedPane(modifier = Modifier.fillMaxHeight()) {
                listPane()
            }
        },
        detailPane = {
            AnimatedPane(modifier = Modifier.fillMaxHeight()) {
                detailPane()
            }
        },
        paneExpansionState = expansionState,
        paneExpansionDragHandle = { state ->
            DishPaneDragHandle(state = state)
        },
        modifier = modifier.widthIn(max = DishLayout.contentMaxGrid).fillMaxSize(),
    )
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ThreePaneScaffoldScope.DishPaneDragHandle(state: PaneExpansionState) {
    val interactionSource = remember { MutableInteractionSource() }
    val resizeLabel = stringResource(id = R.string.tooltip_resize_panes)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.fillMaxHeight(),
    ) {
        DishTooltip(text = resizeLabel) {
            VerticalDragHandle(
                interactionSource = interactionSource,
                modifier =
                    Modifier
                        .paneExpansionDraggable(
                            state = state,
                            minTouchTargetSize = DishSize.target,
                            interactionSource = interactionSource,
                        ).semantics { contentDescription = resizeLabel },
            )
        }
    }
}

val DISH_LIST_PANE_PREFERRED_WIDTH: Dp = 380.dp
val DISH_LIST_PANE_MIN_WIDTH: Dp = DishLayout.cardMinWidth + DishSpace.pageInset * 2

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
val DISH_PANE_EXPANSION_ANCHORS: List<PaneExpansionAnchor> =
    listOf(
        PaneExpansionAnchor.Offset.fromStart(DISH_LIST_PANE_MIN_WIDTH),
        PaneExpansionAnchor.Offset.fromStart(DISH_LIST_PANE_PREFERRED_WIDTH),
        PaneExpansionAnchor.Proportion(0.50f),
    )

internal const val INITIAL_PANE_ANCHOR_INDEX = 1

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
internal fun dishListPaneWidthForAnchor(
    anchor: PaneExpansionAnchor,
    viewportWidth: Dp,
): Dp =
    when (anchor) {
        PaneExpansionAnchor.Offset.fromStart(DISH_LIST_PANE_MIN_WIDTH) -> DISH_LIST_PANE_MIN_WIDTH
        PaneExpansionAnchor.Offset.fromStart(DISH_LIST_PANE_PREFERRED_WIDTH) -> DISH_LIST_PANE_PREFERRED_WIDTH
        is PaneExpansionAnchor.Proportion -> viewportWidth * anchor.proportion
        else -> DISH_LIST_PANE_PREFERRED_WIDTH
    }

internal fun dishListCardInnerWidth(
    paneWidth: Dp,
    pageInset: Dp = DishSpace.pageInset,
): Dp = (paneWidth - pageInset * 2).coerceAtLeast(0.dp)
