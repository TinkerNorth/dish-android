// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.COMPACT_BOTTOM_BAR_HEIGHT
import com.tinkernorth.dish.ui.kit.DishNavChromeKind
import com.tinkernorth.dish.ui.kit.DishToastHost
import com.tinkernorth.dish.ui.kit.DishUpdateChip
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.kit.DishWindowMetrics
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Top-level 4-place 2D adaptive shell (D-62, D-63, D-75, D-80):
 * - `width >= 600 dp` (including phone landscape `640–915 × 360–412 dp`): leading scrollable
 *   `NavigationRail` on the side (`0 dp` vertical nav chrome).
 * - `CompactWidth × CompactHeight` (`< 600 × < 480 dp`, e.g., mobile split-screen `360 × 400`):
 *   compact `56 dp` bottom bar.
 * - `CompactWidth × Medium/ExpandedHeight`: standard bottom `NavigationBar`.
 *
 * Single-canvas overdraw strategy: `Theme.Dish` (`android:windowBackground = @color/colorBackground`)
 * owns the page background canvas, so [DishAppChrome] does NOT repaint a full-screen background
 * layer underneath scrolling lists. Applies `systemBars`, `displayCutout`, and `ime` insets ONCE
 * at the owning container boundary. In `CompactHeight`, folds `DishUpdateChip` out of the
 * bottom dock (into the active screen's scrolling top header) and compacts `DishSessionBar` to
 * a slim single-row `44–48 dp` strip.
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
            if (metrics.navChromeKind == DishNavChromeKind.NAVIGATION_RAIL) {
                DishRailShell(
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
            } else {
                DishBottomNavShell(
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
        VerticalDivider(color = DishTheme.colors.outlineSubtle)
        DishChromeScaffoldBody(
            compactHeight = metrics.isCompactHeight,
            constrainDockWidth = true,
            updateChip = if (metrics.isCompactHeight) null else updateChip,
            snackbarHostState = snackbarHostState,
            contentWindowInsets = safeBars.union(WindowInsets.ime).only(WindowInsetsSides.Vertical + WindowInsetsSides.End),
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
    NavigationRail(
        containerColor = DishTheme.colors.surface,
        contentColor = DishTheme.colors.onSurface,
        windowInsets = windowInsets,
    ) {
        Column(
            verticalArrangement =
                Arrangement.spacedBy(
                    space = if (compactHeight) DishSpace.s1 else DishSpace.s3,
                    alignment = Alignment.CenterVertically,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = DishSpace.s2),
        ) {
            for (place in DishPlace.entries) {
                NavigationRailItem(
                    selected = selectedPlace == place,
                    onClick = { onSelectPlace(place) },
                    icon = { PlaceNavIcon(place = place) },
                    label = {
                        Text(
                            text = stringResource(id = place.labelRes),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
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
            if (metrics.navChromeKind == DishNavChromeKind.COMPACT_BOTTOM_BAR) {
                DishCompactBottomBar(
                    selectedPlace = selectedPlace,
                    windowInsets = navBarInsets,
                    onSelectPlace = onSelectPlace,
                )
            } else {
                DishStandardBottomBar(
                    selectedPlace = selectedPlace,
                    windowInsets = navBarInsets,
                    onSelectPlace = onSelectPlace,
                )
            }
        },
        onOpenUpdate = onOpenUpdate,
        onDismissUpdate = onDismissUpdate,
        sessionBarContent = sessionBarContent,
        content = content,
    )
}

@Composable
private fun DishStandardBottomBar(
    selectedPlace: DishPlace,
    windowInsets: WindowInsets,
    onSelectPlace: (DishPlace) -> Unit,
) {
    NavigationBar(
        containerColor = DishTheme.colors.surface,
        contentColor = DishTheme.colors.onSurface,
        windowInsets = windowInsets,
    ) {
        for (place in DishPlace.entries) {
            NavigationBarItem(
                selected = selectedPlace == place,
                onClick = { onSelectPlace(place) },
                icon = { PlaceNavIcon(place = place) },
                label = {
                    Text(
                        text = stringResource(id = place.labelRes),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

@Composable
private fun DishCompactBottomBar(
    selectedPlace: DishPlace,
    windowInsets: WindowInsets,
    onSelectPlace: (DishPlace) -> Unit,
) {
    Surface(
        color = DishTheme.colors.surface,
        contentColor = DishTheme.colors.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = DishTheme.colors.outlineSubtle)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().windowInsetsPadding(windowInsets).height(COMPACT_BOTTOM_BAR_HEIGHT),
            ) {
                for (place in DishPlace.entries) {
                    DishCompactBottomBarItem(
                        place = place,
                        selected = selectedPlace == place,
                        onClick = { onSelectPlace(place) },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun DishCompactBottomBarItem(
    place: DishPlace,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentTint = if (selected) DishTheme.colors.primary else DishTheme.colors.muted
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier =
            modifier
                .selectable(selected = selected, role = Role.Tab, onClick = onClick)
                .padding(horizontal = DishSpace.s1, vertical = DishSpace.s2),
    ) {
        val pillModifier =
            if (selected) {
                Modifier
                    .clip(DishShape.pill)
                    .background(DishTheme.colors.primaryFill)
                    .padding(horizontal = DishSpace.s5, vertical = DishSpace.s1)
            } else {
                Modifier.padding(horizontal = DishSpace.s5, vertical = DishSpace.s1)
            }
        Box(
            contentAlignment = Alignment.Center,
            modifier = pillModifier,
        ) {
            Icon(
                painter = painterResource(id = place.iconRes),
                contentDescription = stringResource(id = place.labelRes),
                tint = contentTint,
                modifier = Modifier.size(DishSize.glyphMd),
            )
        }
        Text(
            text = stringResource(id = place.labelRes),
            style = DishType.caption,
            color = contentTint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PlaceNavIcon(place: DishPlace) {
    Icon(
        painter = painterResource(id = place.iconRes),
        contentDescription = stringResource(id = place.labelRes),
        modifier = Modifier.size(DishSize.glyphMd),
    )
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
    var dockHeightPx by remember { mutableIntStateOf(0) }
    var bottomNavHeightPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val dockVisible = dockHeightPx > 0
    val bottomClearance = if (dockVisible) with(density) { dockHeightPx.toDp() } else DishSpace.s0
    val effectiveInsets =
        if (bottomNav != null) {
            contentWindowInsets.union(WindowInsets(bottom = bottomNavHeightPx).union(WindowInsets.ime))
        } else {
            contentWindowInsets
        }
    Box(modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize().windowInsetsPadding(effectiveInsets).consumeWindowInsets(effectiveInsets)) {
            CompositionLocalProvider(
                LocalContentColor provides DishTheme.colors.onSurface,
                LocalDishBottomChromeClearance provides bottomClearance,
                content = content,
            )
            FloatingDockOverlay(
                dockVisible = dockVisible,
                compactHeight = compactHeight,
                constrainDockWidth = constrainDockWidth,
                updateChip = updateChip,
                onOpenUpdate = onOpenUpdate,
                onDismissUpdate = onDismissUpdate,
                onMeasuredHeight = { dockHeightPx = it },
                sessionBarContent = sessionBarContent,
            )
            DishToastHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter).zIndex(TOAST_Z_INDEX).padding(bottom = bottomClearance),
            )
        }
        if (bottomNav != null) {
            Box(modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { bottomNavHeightPx = it.height }) {
                bottomNav()
            }
        }
    }
}

private const val TOAST_Z_INDEX = 3f
