// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Pure D-80 Law 2 top-bar gate: enables the collapsing medium top bar only when the screen owns
 * its title and is NOT in `CompactHeight` (`< 480 dp`), preserving the `<= 28%` vertical chrome
 * budget on landscape phones and split-screen viewports.
 */
fun dishUsesMediumTopAppBar(
    metrics: DishWindowMetrics,
    showTitle: Boolean = true,
): Boolean = showTitle && !metrics.isCompactHeight

/**
 * Pure scroll-to-collapse fraction (`0f..1f`) derived from `LazyListState` scroll position and
 * the pixel collapse threshold.
 */
fun dishTopBarCollapseFraction(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    thresholdPx: Float,
): Float {
    if (firstVisibleItemIndex > 0) return 1f
    if (thresholdPx <= 0f) return if (firstVisibleItemScrollOffset > 0) 1f else 0f
    return (firstVisibleItemScrollOffset / thresholdPx).coerceIn(0f, 1f)
}

/**
 * Pure collapsed-title alpha (`0f..1f`) for [DishPinnedMediumTopBar].
 */
fun dishCollapsedTitleAlpha(collapseFraction: Float): Float =
    ((collapseFraction - COLLAPSED_TITLE_FADE_START) / (1f - COLLAPSED_TITLE_FADE_START)).coerceIn(0f, 1f)

/**
 * Pure expanded-title alpha (`1f..0f`) for [DishCollapsingExpandedTitle].
 */
fun dishExpandedTitleAlpha(collapseFraction: Float): Float = (1f - collapseFraction / EXPANDED_TITLE_FADE_END).coerceIn(0f, 1f)

@Composable
internal fun DishPinnedPageTitle(
    title: String,
    compactHeight: Boolean,
    modifier: Modifier = Modifier,
    compactStyle: TextStyle = DishType.title,
    wrapTrailingLabel: Boolean = false,
    trailing: @Composable () -> Unit,
) {
    Layout(
        modifier =
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = if (compactHeight) DishSize.target else DISH_TOP_BAR_HEIGHT),
        content = {
            DishText(
                text = title,
                style = if (compactHeight) compactStyle else DishType.display,
                color = DishTheme.colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Box { trailing() }
        },
    ) { (heading, end), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val text = heading.measure(loose)
        val remaining = constraints.maxWidth - text.width - DishSpace.s4.roundToPx()
        val needed = if (wrapTrailingLabel) end.maxIntrinsicWidth(Constraints.Infinity) else DishSize.target.roundToPx()
        val stacked = remaining < needed
        val action = end.measure(if (stacked) loose else loose.copy(maxWidth = remaining))
        val gap = DishSpace.s2.roundToPx()
        val height = if (stacked) text.height + gap + action.height else maxOf(text.height, action.height)
        val rowHeight = constraints.constrainHeight(height)
        layout(constraints.maxWidth, rowHeight) {
            val titleY = if (stacked) 0 else (rowHeight - text.height) / 2
            val actionY = if (stacked) text.height + gap else (rowHeight - action.height) / 2
            text.placeRelative(0, titleY)
            action.placeRelative(constraints.maxWidth - action.width, actionY)
        }
    }
}

/**
 * Zero-resize collapsing medium top bar container:
 * renders a constant `64 dp` [DishPinnedMediumTopBar] above `Box(Modifier.weight(1f))` so the
 * child `LazyColumn` constraints NEVER resize on any scroll frame. Background fade, hairline, and
 * title cross-fade read [listState] strictly inside `drawBehind` and `graphicsLayer` (0
 * recompositions, 0 layouts per scroll frame).
 *
 * Pair with [DishCollapsingExpandedTitle] as Item 0 of the screen's `LazyColumn`.
 */
@Composable
fun DishMediumTopAppBarContainer(
    title: String,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxSize()) {
        DishPinnedMediumTopBar(
            title = title,
            listState = listState,
            actions = actions,
        )
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            content = content,
        )
    }
}

/**
 * Constant-height (`64 dp`) pinned top bar whose surface tint, bottom hairline, and collapsed
 * title alpha animate strictly in the draw / layer phase from [listState].
 */
@Composable
fun DishPinnedMediumTopBar(
    title: String,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = DishTheme.colors
    val surfaceColor = colors.surface
    val hairlineColor = colors.outlineSubtle
    val thresholdPx = with(LocalDensity.current) { DISH_EXPANDED_TITLE_HEIGHT.toPx() }
    val painter = remember { DishTopBarPainter() }
    val isPinnedTitleVisible by remember(listState, thresholdPx, painter) {
        derivedStateOf { painter.isPinnedTitleVisible(listState, thresholdPx) }
    }
    val titleSemantics =
        if (isPinnedTitleVisible) {
            Modifier.semantics { heading() }
        } else {
            Modifier.semantics { hideFromAccessibility() }
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            with(painter) {
                modifier
                    .fillMaxWidth()
                    .height(DISH_TOP_BAR_HEIGHT)
                    .pinnedBarSurface(listState, surfaceColor, hairlineColor)
                    .padding(horizontal = DishSpace.pageInset)
            },
    ) {
        DishText(
            text = title,
            style = DishType.title,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier =
                Modifier
                    .weight(1f)
                    .then(titleSemantics)
                    .graphicsLayer {
                        val fraction =
                            dishTopBarCollapseFraction(
                                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                                thresholdPx = DISH_EXPANDED_TITLE_HEIGHT.toPx(),
                            )
                        alpha = dishCollapsedTitleAlpha(fraction)
                    },
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

/**
 * Expanded `48 dp` `DishType.display` headline intended for Item 0 of each `LazyColumn` inside
 * [DishMediumTopAppBarContainer]. Fades smoothly inside [Modifier.graphicsLayer] as it scrolls
 * beneath the pinned `64 dp` bar with 0 recompositions and 0 relayouts.
 */
@Composable
fun DishCollapsingExpandedTitle(
    title: String,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier =
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DISH_EXPANDED_TITLE_HEIGHT)
                .graphicsLayer {
                    val thresholdPx = size.height.coerceAtLeast(DISH_EXPANDED_TITLE_HEIGHT.toPx())
                    val fraction =
                        dishTopBarCollapseFraction(
                            firstVisibleItemIndex = listState.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                            thresholdPx = thresholdPx,
                        )
                    alpha = dishExpandedTitleAlpha(fraction)
                },
    ) {
        DishText(
            text = title,
            style = DishType.display,
            color = DishTheme.colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
    }
}

/**
 * Draw/layer-only scroll offset state backing [DishOverlayDetailTopAppBarContainer].
 * In `CompactHeight` (`collapsible = true`), slides the overlaid `64 dp` detail bar via
 * `translationY = barOffsetPx.floatValue` (`enterAlways`) over a fixed-height scrollable body so
 * `LazyColumn` constraints NEVER resize during scroll.
 */
@Stable
class DishOverlayTopBarState(
    val collapsible: Boolean,
) {
    val barOffsetPx: MutableFloatState = mutableFloatStateOf(0f)
    val contentScrollPx: MutableFloatState = mutableFloatStateOf(0f)
    var barHeightPx: Float = 0f

    val nestedScrollConnection: NestedScrollConnection = DishOverlayTopBarNestedScrollConnection(this)

    fun onPreScrollDelta(deltaY: Float) {
        if (!collapsible || barHeightPx <= 0f) return
        barOffsetPx.floatValue = (barOffsetPx.floatValue + deltaY).coerceIn(-barHeightPx, 0f)
    }

    fun onPostScroll(
        consumedY: Float,
        availableY: Float,
    ) {
        if (consumedY == 0f && availableY > 0f) {
            contentScrollPx.floatValue = 0f
            barOffsetPx.floatValue = 0f
        } else {
            contentScrollPx.floatValue = (contentScrollPx.floatValue + consumedY).coerceAtMost(0f)
        }
    }

    fun reset() {
        barOffsetPx.floatValue = 0f
        contentScrollPx.floatValue = 0f
    }
}

/**
 * Zero-resize overlaid detail top bar container for `ControllerDetailScreen`, `PcDetailScreen`,
 * and `ButtonRemapScreen`.
 *
 * Supplies `topBarPadding = DISH_TOP_BAR_HEIGHT` (`64 dp`) to [content] so the scrollable list
 * keeps constant viewport constraints while the top bar overlays it and slides strictly inside
 * `Modifier.graphicsLayer { translationY = ... }` in `CompactHeight`.
 */
@Composable
fun DishOverlayDetailTopAppBarContainer(
    title: String,
    subtitle: String?,
    showBackButton: Boolean,
    backDescription: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    resetKey: String? = null,
    subtitleOverflow: TextOverflow = TextOverflow.Ellipsis,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable BoxScope.(topBarPadding: Dp) -> Unit,
) {
    val compactHeight = currentDishWindowMetrics().isCompactHeight
    val state = remember(compactHeight, resetKey) { DishOverlayTopBarState(collapsible = compactHeight) }
    val clipModifier = if (state.collapsible) Modifier.clipToBounds() else Modifier
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .then(clipModifier)
                .nestedScroll(state.nestedScrollConnection),
    ) {
        content(DISH_TOP_BAR_HEIGHT)
        DishOverlayDetailTopBar(
            state = state,
            title = title,
            subtitle = subtitle,
            showBackButton = showBackButton,
            backDescription = backDescription,
            onBack = onBack,
            subtitleOverflow = subtitleOverflow,
            actions = actions,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

@Composable
private fun DishOverlayDetailTopBar(
    state: DishOverlayTopBarState,
    title: String,
    subtitle: String?,
    showBackButton: Boolean,
    backDescription: String,
    onBack: () -> Unit,
    subtitleOverflow: TextOverflow,
    actions: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val surfaceColor = colors.surface
    val hairlineColor = colors.outlineSubtle
    val painter = remember { DishTopBarPainter() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            with(painter) {
                modifier
                    .fillMaxWidth()
                    .height(DISH_TOP_BAR_HEIGHT)
                    .graphicsLayer {
                        state.barHeightPx = size.height
                        translationY = if (state.collapsible) state.barOffsetPx.floatValue else 0f
                    }.overlayBarSurface(
                        state = state,
                        surfaceColor = surfaceColor,
                        hairlineColor = hairlineColor,
                    ).padding(
                        start = if (showBackButton) DishSpace.s2 else DishSpace.pageInset,
                        end = DishSpace.s4,
                    )
            },
    ) {
        if (showBackButton) {
            DishTooltip(text = backDescription) {
                DishIconButton(
                    iconRes = R.drawable.ic_chevron_left,
                    contentDescription = backDescription,
                    tint = colors.onSurface,
                    onClick = onBack,
                )
            }
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = DishSpace.s2)) {
            DishText(
                text = title,
                style = DishType.heading,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (!subtitle.isNullOrBlank()) {
                DishText(
                    text = subtitle,
                    style = DishType.caption,
                    color = colors.muted,
                    maxLines = 1,
                    overflow = subtitleOverflow,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

private class DishTopBarPainter {
    fun isPinnedTitleVisible(
        listState: LazyListState,
        thresholdPx: Float,
    ): Boolean =
        dishCollapsedTitleAlpha(
            dishTopBarCollapseFraction(
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                thresholdPx = thresholdPx,
            ),
        ) > 0f

    fun Modifier.pinnedBarSurface(
        listState: LazyListState,
        surfaceColor: Color,
        hairlineColor: Color,
    ): Modifier =
        drawBehind {
            val fraction =
                dishTopBarCollapseFraction(
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                    thresholdPx = DISH_EXPANDED_TITLE_HEIGHT.toPx(),
                )
            if (fraction > 0f) {
                drawRect(color = surfaceColor.copy(alpha = fraction))
                val hairlinePx = TOP_BAR_HAIRLINE_HEIGHT.toPx()
                drawRect(
                    color = hairlineColor.copy(alpha = fraction),
                    topLeft = Offset(0f, size.height - hairlinePx),
                    size = Size(size.width, hairlinePx),
                )
            }
        }

    fun Modifier.overlayBarSurface(
        state: DishOverlayTopBarState,
        surfaceColor: Color,
        hairlineColor: Color,
    ): Modifier =
        drawBehind {
            val thresholdPx = DISH_EXPANDED_TITLE_HEIGHT.toPx().coerceAtLeast(1f)
            val fraction = ((-state.contentScrollPx.floatValue) / thresholdPx).coerceIn(0f, 1f)
            if (fraction > 0f) {
                drawRect(color = surfaceColor.copy(alpha = fraction))
                val hairlinePx = TOP_BAR_HAIRLINE_HEIGHT.toPx()
                drawRect(
                    color = hairlineColor.copy(alpha = fraction),
                    topLeft = Offset(0f, size.height - hairlinePx),
                    size = Size(size.width, hairlinePx),
                )
            }
        }
}

private class DishOverlayTopBarNestedScrollConnection(
    private val state: DishOverlayTopBarState,
) : NestedScrollConnection {
    override fun onPreScroll(
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        state.onPreScrollDelta(available.y)
        return Offset.Zero
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        state.onPostScroll(consumedY = consumed.y, availableY = available.y)
        return Offset.Zero
    }
}

val DISH_TOP_BAR_HEIGHT: Dp = 64.dp
val DISH_EXPANDED_TITLE_HEIGHT: Dp = 48.dp

private val TOP_BAR_HAIRLINE_HEIGHT: Dp = 1.dp
private const val COLLAPSED_TITLE_FADE_START = 0.40f
private const val EXPANDED_TITLE_FADE_END = 0.75f
