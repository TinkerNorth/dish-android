// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.COMPACT_BOTTOM_BAR_HEIGHT
import com.tinkernorth.dish.ui.kit.DishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.DishCanvasWidth
import com.tinkernorth.dish.ui.kit.DishDivider
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishNavChromeKind
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishToastHost
import com.tinkernorth.dish.ui.kit.DishUpdateChip
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.kit.DishVerticalDivider
import com.tinkernorth.dish.ui.kit.DishWindowMetrics
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.LocalDishCanvasWidth
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.STANDARD_BOTTOM_BAR_HEIGHT
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.rememberInitialCanvasWidthPxState
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Top-level 4-place 2D adaptive shell (D-62, D-63, D-75, D-80):
 * - `width >= 600 dp` (including phone landscape `640–915 × 360–412 dp`): Foundation `80 dp`
 *   leading scrollable rail (`0 dp` vertical nav chrome).
 * - `CompactWidth × CompactHeight` (`< 600 × < 480 dp`, e.g., mobile split-screen `360 × 400`):
 *   compact `56 dp` bottom bar.
 * - `CompactWidth × Medium/ExpandedHeight`: standard `80 dp` Foundation bottom bar.
 *
 * Single-pass chrome layout: [DishChromeLayout] measures `bottomNav`, `content`, `floatingDock`,
 * `toastHost`, and `WindowInsets.ime` inside one `MeasureScope` pass (zero `onSizeChanged`
 * feedback loop, zero `BoxWithConstraints`, zero `Scaffold`, and zero full-screen background
 * repaint over `Theme.Dish`'s `windowBackground`).
 */
@Composable
fun DishAppChrome(
    selectedPlace: DishPlace,
    updateChip: DishUpdateChipUi?,
    snackbarHostState: SnackbarHostState,
    onSelectPlace: (DishPlace) -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    sessionBarContent: @Composable (compactHeight: Boolean) -> Unit,
    content: @Composable (compactUpdateSlot: (@Composable () -> Unit)?) -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        val metrics = currentDishWindowMetrics()
        val compactUpdateSlot =
            remember(updateChip, metrics.isCompactHeight, onOpenUpdate, onDismissUpdate) {
                buildCompactUpdateSlot(
                    updateChip = updateChip,
                    compactHeight = metrics.isCompactHeight,
                    onOpenUpdate = onOpenUpdate,
                    onDismissUpdate = onDismissUpdate,
                )
            }
        CompositionLocalProvider(LocalDishWindowMetrics provides metrics) {
            DishChromeBody(
                metrics = metrics,
                selectedPlace = selectedPlace,
                updateChip = updateChip,
                snackbarHostState = snackbarHostState,
                onSelectPlace = onSelectPlace,
                onOpenUpdate = onOpenUpdate,
                onDismissUpdate = onDismissUpdate,
                sessionBarContent = sessionBarContent,
                content = { content(compactUpdateSlot) },
            )
        }
    }
}

@Composable
private fun DishChromeBody(
    metrics: DishWindowMetrics,
    selectedPlace: DishPlace,
    updateChip: DishUpdateChipUi?,
    snackbarHostState: SnackbarHostState,
    onSelectPlace: (DishPlace) -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    sessionBarContent: @Composable (compactHeight: Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    val isTv = LocalIsTelevision.current
    when {
        isTv ->
            DishTvDrawerShell(
                selectedPlace = selectedPlace,
                snackbarHostState = snackbarHostState,
                hasOpenModal = LocalTvShellHasOpenModal.current,
                hasOpenDetail = LocalTvShellDetailOpen.current,
                onSelectPlace = onSelectPlace,
                content = content,
            )
        metrics.navChromeKind == DishNavChromeKind.NAVIGATION_RAIL ->
            DishRailShell(
                metrics = metrics,
                selectedPlace = selectedPlace,
                updateChip = updateChip,
                snackbarHostState = snackbarHostState,
                onSelectPlace = onSelectPlace,
                onOpenUpdate = onOpenUpdate,
                onDismissUpdate = onDismissUpdate,
                sessionBarContent = sessionBarContent,
                content = content,
            )
        else ->
            DishBottomNavShell(
                metrics = metrics,
                selectedPlace = selectedPlace,
                updateChip = updateChip,
                snackbarHostState = snackbarHostState,
                onSelectPlace = onSelectPlace,
                onOpenUpdate = onOpenUpdate,
                onDismissUpdate = onDismissUpdate,
                sessionBarContent = sessionBarContent,
                content = content,
            )
    }
}

private fun buildCompactUpdateSlot(
    updateChip: DishUpdateChipUi?,
    compactHeight: Boolean,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
): (@Composable () -> Unit)? {
    val chip = updateChip?.takeIf { compactHeight && it.visible } ?: return null
    val slot: @Composable () -> Unit = {
        DishUpdateChip(
            ui = chip,
            dismissDescription = stringResource(id = R.string.update_pill_dismiss),
            onOpenUpdate = onOpenUpdate,
            onDismiss = onDismissUpdate,
            compact = true,
        )
    }
    return slot
}

@Composable
private fun DishRailShell(
    metrics: DishWindowMetrics,
    selectedPlace: DishPlace,
    updateChip: DishUpdateChipUi?,
    snackbarHostState: SnackbarHostState,
    onSelectPlace: (DishPlace) -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    sessionBarContent: @Composable (compactHeight: Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    val safeBars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    Row(modifier = Modifier.fillMaxSize()) {
        DishNavigationRail(
            selectedPlace = selectedPlace,
            compactHeight = metrics.isCompactHeight,
            windowInsets = safeBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
            onSelectPlace = onSelectPlace,
        )
        DishVerticalDivider()
        DishChromeScaffoldBody(
            compactHeight = metrics.isCompactHeight,
            constrainDockWidth = true,
            updateChip = if (metrics.isCompactHeight) null else updateChip,
            snackbarHostState = snackbarHostState,
            contentWindowInsets = safeBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.End),
            bottomNav = null,
            onOpenUpdate = onOpenUpdate,
            onDismissUpdate = onDismissUpdate,
            sessionBarContent = sessionBarContent,
            content = content,
            modifier = Modifier.weight(1f).fillMaxHeight(),
        )
    }
}

@Composable
private fun DishNavigationRail(
    selectedPlace: DishPlace,
    compactHeight: Boolean,
    windowInsets: WindowInsets,
    onSelectPlace: (DishPlace) -> Unit,
) {
    Column(
        verticalArrangement =
            Arrangement.spacedBy(
                space = if (compactHeight) DishSpace.s1 else DishSpace.s3,
                alignment = Alignment.CenterVertically,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier
                .fillMaxHeight()
                .background(DishTheme.colors.surface)
                .windowInsetsPadding(windowInsets)
                .width(NAV_RAIL_WIDTH)
                .selectableGroup()
                .focusRestorer()
                .focusGroup()
                .verticalScroll(rememberScrollState())
                .padding(vertical = DishSpace.s2, horizontal = DishSpace.s1),
    ) {
        for (place in DishPlace.entries) {
            DishPlaceNavItem(
                place = place,
                selected = selectedPlace == place,
                compact = compactHeight,
                onClick = { onSelectPlace(place) },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = DishSize.target),
            )
        }
    }
}

@Composable
private fun DishBottomNavShell(
    metrics: DishWindowMetrics,
    selectedPlace: DishPlace,
    updateChip: DishUpdateChipUi?,
    snackbarHostState: SnackbarHostState,
    onSelectPlace: (DishPlace) -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    sessionBarContent: @Composable (compactHeight: Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    val safeBars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    DishChromeScaffoldBody(
        compactHeight = metrics.isCompactHeight,
        constrainDockWidth = false,
        updateChip = if (metrics.isCompactHeight) null else updateChip,
        snackbarHostState = snackbarHostState,
        contentWindowInsets = safeBars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        bottomNav = {
            val navBarInsets = safeBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
            DishBottomNavigationBar(
                selectedPlace = selectedPlace,
                compact = metrics.navChromeKind == DishNavChromeKind.COMPACT_BOTTOM_BAR,
                windowInsets = navBarInsets,
                onSelectPlace = onSelectPlace,
            )
        },
        onOpenUpdate = onOpenUpdate,
        onDismissUpdate = onDismissUpdate,
        sessionBarContent = sessionBarContent,
        content = content,
    )
}

@Composable
private fun DishBottomNavigationBar(
    selectedPlace: DishPlace,
    compact: Boolean,
    windowInsets: WindowInsets,
    onSelectPlace: (DishPlace) -> Unit,
) {
    val barHeight = if (compact) COMPACT_BOTTOM_BAR_HEIGHT else STANDARD_BOTTOM_BAR_HEIGHT
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(DishTheme.colors.surface),
    ) {
        DishDivider()
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(windowInsets)
                    .height(barHeight)
                    .selectableGroup(),
        ) {
            for (place in DishPlace.entries) {
                DishPlaceNavItem(
                    place = place,
                    selected = selectedPlace == place,
                    compact = compact,
                    onClick = { onSelectPlace(place) },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun DishPlaceNavItem(
    place: DishPlace,
    selected: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val contentTint = if (selected) colors.primary else colors.muted
    val ripple = remember(colors.primary) { DishColorRipple(color = colors.primary) }
    val pillVerticalPad = if (compact) DishSpace.s1 else DishSpace.s2
    val pillModifier =
        if (selected) {
            Modifier
                .clip(DishShape.pill)
                .background(colors.primaryFill)
                .padding(horizontal = DishSpace.s5, vertical = pillVerticalPad)
        } else {
            Modifier.padding(horizontal = DishSpace.s5, vertical = pillVerticalPad)
        }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) DishSpace.s1 else DishSpace.s2, Alignment.CenterVertically),
        modifier =
            modifier
                .dishFocusRing(shape = DishShape.control, color = colors.primary)
                .clip(DishShape.control)
                .selectable(
                    selected = selected,
                    interactionSource = null,
                    indication = ripple,
                    role = Role.Tab,
                    onClick = onClick,
                ).padding(horizontal = DishSpace.s1, vertical = DishSpace.s1),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = pillModifier,
        ) {
            DishIcon(
                iconRes = place.iconRes,
                tint = contentTint,
                size = DishSize.glyphMd,
            )
        }
        DishText(
            text = stringResource(id = place.labelRes),
            style = DishType.caption,
            color = contentTint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DishChromeScaffoldBody(
    compactHeight: Boolean,
    constrainDockWidth: Boolean,
    updateChip: DishUpdateChipUi?,
    snackbarHostState: SnackbarHostState,
    contentWindowInsets: WindowInsets,
    bottomNav: (@Composable () -> Unit)?,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    sessionBarContent: @Composable (compactHeight: Boolean) -> Unit,
    content: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dockHeightPxState = remember { mutableIntStateOf(0) }
    val imeInsets = WindowInsets.ime
    val consumedInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(imeInsets)
    val contentWidthPxState = rememberInitialCanvasWidthPxState(contentWindowInsets, NAV_RAIL_WIDTH)
    val measurePolicy =
        remember(contentWindowInsets, imeInsets, dockHeightPxState, contentWidthPxState) {
            DishChromeMeasurePolicy(
                contentWindowInsets = contentWindowInsets,
                imeInsets = imeInsets,
                dockHeightPxState = dockHeightPxState,
                contentWidthPxState = contentWidthPxState,
            )
        }
    Layout(
        content = {
            Box(
                modifier =
                    Modifier
                        .layoutId(SLOT_CONTENT)
                        .consumeWindowInsets(consumedInsets)
                        .focusGroup(),
            ) {
                BottomChromeClearanceProvider(
                    dockHeightPxState = dockHeightPxState,
                    contentWidthPxState = contentWidthPxState,
                    content = content,
                )
            }
            FloatingDockOverlay(
                compactHeight = compactHeight,
                constrainDockWidth = constrainDockWidth,
                updateChip = updateChip,
                onOpenUpdate = onOpenUpdate,
                onDismissUpdate = onDismissUpdate,
                sessionBarContent = sessionBarContent,
                modifier = Modifier.layoutId(SLOT_DOCK),
            )
            DishToastHost(
                hostState = snackbarHostState,
                modifier = Modifier.layoutId(SLOT_TOAST),
            )
            if (bottomNav != null) {
                Box(modifier = Modifier.layoutId(SLOT_BOTTOM_NAV)) {
                    bottomNav()
                }
            }
        },
        measurePolicy = measurePolicy,
        modifier = modifier.fillMaxSize(),
    )
}

@Composable
private fun BottomChromeClearanceProvider(
    dockHeightPxState: MutableIntState,
    contentWidthPxState: MutableIntState,
    content: @Composable () -> Unit,
) {
    val clearance = remember(dockHeightPxState) { DishBottomChromeClearance(dockHeightPxState) }
    val canvasWidth = remember(contentWidthPxState) { DishCanvasWidth(contentWidthPxState) }
    CompositionLocalProvider(
        LocalContentColor provides DishTheme.colors.onSurface,
        LocalDishBottomChromeClearance provides clearance,
        LocalDishCanvasWidth provides canvasWidth,
        content = content,
    )
}

private class DishChromeMeasurePolicy(
    private val contentWindowInsets: WindowInsets,
    private val imeInsets: WindowInsets,
    private val dockHeightPxState: MutableIntState,
    private val contentWidthPxState: MutableIntState,
) : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val loose = Constraints(minWidth = 0, maxWidth = width, minHeight = 0, maxHeight = height)
        val bottomNavMeasurable = measurables.firstOrNull { it.layoutId == SLOT_BOTTOM_NAV }
        val bottomNavPlaceable = bottomNavMeasurable?.measure(loose.copy(minWidth = width))
        val bottomNavHeight = bottomNavPlaceable?.height ?: 0

        val leftPx = contentWindowInsets.getLeft(this, layoutDirection)
        val rightPx = contentWindowInsets.getRight(this, layoutDirection)
        val topPx = contentWindowInsets.getTop(this)
        val bottomInsetPx = maxOf(contentWindowInsets.getBottom(this), bottomNavHeight, imeInsets.getBottom(this))

        val contentWidth = (width - leftPx - rightPx).coerceAtLeast(0)
        val contentHeight = (height - topPx - bottomInsetPx).coerceAtLeast(0)
        val currentWidthPx = Snapshot.withoutReadObservation { contentWidthPxState.intValue }
        if (currentWidthPx != contentWidth) {
            contentWidthPxState.intValue = contentWidth
        }
        val contentConstraints = Constraints.fixed(contentWidth, contentHeight)
        val overlayConstraints = Constraints(minWidth = 0, maxWidth = contentWidth, minHeight = 0, maxHeight = contentHeight)

        // Measure the floating dock first and publish its height before measuring content so
        // LazyColumns and footers reading DishBottomChromeClearance in layout phase see the exact
        // clearance on Frame 1 with zero extra recompositions.
        val dockPlaceable = measurables.first { it.layoutId == SLOT_DOCK }.measure(overlayConstraints)
        val currentDockHeightPx = Snapshot.withoutReadObservation { dockHeightPxState.intValue }
        if (currentDockHeightPx != dockPlaceable.height) {
            dockHeightPxState.intValue = dockPlaceable.height
        }
        val contentPlaceable = measurables.first { it.layoutId == SLOT_CONTENT }.measure(contentConstraints)
        val toastMaxHeight = (contentHeight - dockPlaceable.height).coerceAtLeast(0)
        val toastPlaceable =
            measurables
                .first { it.layoutId == SLOT_TOAST }
                .measure(Constraints(minWidth = 0, maxWidth = contentWidth, minHeight = 0, maxHeight = toastMaxHeight))

        return layout(width, height) {
            contentPlaceable.place(leftPx, topPx)
            dockPlaceable.place(leftPx, topPx + contentHeight - dockPlaceable.height)
            val toastX = leftPx + (contentWidth - toastPlaceable.width) / 2
            val toastY = topPx + contentHeight - dockPlaceable.height - toastPlaceable.height
            toastPlaceable.place(toastX, toastY)
            bottomNavPlaceable?.place(0, height - bottomNavHeight)
        }
    }
}

private val NAV_RAIL_WIDTH = 80.dp
private const val SLOT_CONTENT = "dish_chrome_content"
private const val SLOT_DOCK = "dish_chrome_dock"
private const val SLOT_TOAST = "dish_chrome_toast"
private const val SLOT_BOTTOM_NAV = "dish_chrome_bottom_nav"
