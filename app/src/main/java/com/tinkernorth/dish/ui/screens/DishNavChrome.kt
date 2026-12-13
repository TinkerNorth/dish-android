// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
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
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.COMPACT_BOTTOM_BAR_HEIGHT
import com.tinkernorth.dish.ui.kit.DishNavChromeKind
import com.tinkernorth.dish.ui.kit.DishSessionBar
import com.tinkernorth.dish.ui.kit.DishSessionBarUi
import com.tinkernorth.dish.ui.kit.DishToastHost
import com.tinkernorth.dish.ui.kit.DishUpdateChip
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.kit.DishWindowMetrics
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishWindowMetricsFor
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
 * Paints edge-to-edge grounds and applies `systemBars`, `displayCutout`, and `ime` insets ONCE
 * at the owning container boundary. In `CompactHeight`, folds `DishUpdateChip` out of the
 * bottom dock (into the active screen's scrolling top header) and compacts `DishSessionBar` to
 * a slim single-row `44–48 dp` strip.
 */
@Composable
fun DishAppChrome(
    selectedPlace: DishPlace,
    sessionBar: DishSessionBarUi,
    updateChip: DishUpdateChipUi?,
    snackbarHostState: SnackbarHostState,
    onSelectPlace: (DishPlace) -> Unit,
    onOpenMouse: (String?) -> Unit,
    onDimNow: () -> Unit,
    onToggleMicMute: () -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    onFloatTile: () -> Unit = {},
    onKeepInBackground: () -> Unit = {},
    content: @Composable (compactUpdateSlot: (@Composable () -> Unit)?) -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(DishTheme.colors.background)) {
        val metrics = dishWindowMetricsFor(maxWidth, maxHeight)
        val compactUpdateSlot: (@Composable () -> Unit)? =
            updateChip?.takeIf { metrics.isCompactHeight && it.visible }?.let { chip ->
                {
                    DishUpdateChip(
                        ui = chip,
                        dismissDescription = stringResource(id = R.string.update_pill_dismiss),
                        onOpenUpdate = onOpenUpdate,
                        onDismiss = onDismissUpdate,
                        compact = true,
                    )
                }
            }
        CompositionLocalProvider(LocalDishWindowMetrics provides metrics) {
            if (metrics.navChromeKind == DishNavChromeKind.NAVIGATION_RAIL) {
                DishRailShell(
                    metrics = metrics,
                    selectedPlace = selectedPlace,
                    sessionBar = sessionBar,
                    updateChip = updateChip,
                    snackbarHostState = snackbarHostState,
                    onSelectPlace = onSelectPlace,
                    onOpenMouse = onOpenMouse,
                    onDimNow = onDimNow,
                    onFloatTile = onFloatTile,
                    onKeepInBackground = onKeepInBackground,
                    onToggleMicMute = onToggleMicMute,
                    onOpenUpdate = onOpenUpdate,
                    onDismissUpdate = onDismissUpdate,
                    content = { content(compactUpdateSlot) },
                )
            } else {
                DishBottomNavShell(
                    metrics = metrics,
                    selectedPlace = selectedPlace,
                    sessionBar = sessionBar,
                    updateChip = updateChip,
                    snackbarHostState = snackbarHostState,
                    onSelectPlace = onSelectPlace,
                    onOpenMouse = onOpenMouse,
                    onDimNow = onDimNow,
                    onFloatTile = onFloatTile,
                    onKeepInBackground = onKeepInBackground,
                    onToggleMicMute = onToggleMicMute,
                    onOpenUpdate = onOpenUpdate,
                    onDismissUpdate = onDismissUpdate,
                    content = { content(compactUpdateSlot) },
                )
            }
        }
    }
}

@Composable
private fun DishRailShell(
    metrics: DishWindowMetrics,
    selectedPlace: DishPlace,
    sessionBar: DishSessionBarUi,
    updateChip: DishUpdateChipUi?,
    snackbarHostState: SnackbarHostState,
    onSelectPlace: (DishPlace) -> Unit,
    onOpenMouse: (String?) -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onKeepInBackground: () -> Unit,
    onToggleMicMute: () -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    content: @Composable () -> Unit,
) {
    val safeBars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    Row(modifier = Modifier.fillMaxSize().background(DishTheme.colors.background)) {
        DishNavigationRail(
            selectedPlace = selectedPlace,
            compactHeight = metrics.isCompactHeight,
            windowInsets = safeBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
            onSelectPlace = onSelectPlace,
        )
        VerticalDivider(color = DishTheme.colors.outlineSubtle)
        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
            DishChromeScaffoldBody(
                compactHeight = metrics.isCompactHeight,
                sessionBar = sessionBar,
                updateChip = if (metrics.isCompactHeight) null else updateChip,
                snackbarHostState = snackbarHostState,
                contentWindowInsets = safeBars.union(WindowInsets.ime).only(WindowInsetsSides.Vertical + WindowInsetsSides.End),
                dockInsets = safeBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.End),
                bottomNav = null,
                onOpenMouse = onOpenMouse,
                onDimNow = onDimNow,
                onFloatTile = onFloatTile,
                onKeepInBackground = onKeepInBackground,
                onToggleMicMute = onToggleMicMute,
                onOpenUpdate = onOpenUpdate,
                onDismissUpdate = onDismissUpdate,
                content = content,
            )
        }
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
    sessionBar: DishSessionBarUi,
    updateChip: DishUpdateChipUi?,
    snackbarHostState: SnackbarHostState,
    onSelectPlace: (DishPlace) -> Unit,
    onOpenMouse: (String?) -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onKeepInBackground: () -> Unit,
    onToggleMicMute: () -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    content: @Composable () -> Unit,
) {
    val safeBars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    DishChromeScaffoldBody(
        compactHeight = metrics.isCompactHeight,
        sessionBar = sessionBar,
        updateChip = if (metrics.isCompactHeight) null else updateChip,
        snackbarHostState = snackbarHostState,
        contentWindowInsets = safeBars.union(WindowInsets.ime),
        dockInsets = safeBars.only(WindowInsetsSides.Horizontal),
        bottomNav = {
            if (metrics.navChromeKind == DishNavChromeKind.COMPACT_BOTTOM_BAR) {
                DishCompactBottomBar(
                    selectedPlace = selectedPlace,
                    windowInsets = safeBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                    onSelectPlace = onSelectPlace,
                )
            } else {
                DishStandardBottomBar(
                    selectedPlace = selectedPlace,
                    windowInsets = safeBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                    onSelectPlace = onSelectPlace,
                )
            }
        },
        onOpenMouse = onOpenMouse,
        onDimNow = onDimNow,
        onFloatTile = onFloatTile,
        onKeepInBackground = onKeepInBackground,
        onToggleMicMute = onToggleMicMute,
        onOpenUpdate = onOpenUpdate,
        onDismissUpdate = onDismissUpdate,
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
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .clip(DishShape.pill)
                    .background(if (selected) DishTheme.colors.primaryFill else DishTheme.colors.surface)
                    .padding(horizontal = DishSpace.s5, vertical = DishSpace.s1),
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
    sessionBar: DishSessionBarUi,
    updateChip: DishUpdateChipUi?,
    snackbarHostState: SnackbarHostState,
    contentWindowInsets: WindowInsets,
    dockInsets: WindowInsets,
    bottomNav: (@Composable () -> Unit)?,
    onOpenMouse: (String?) -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onKeepInBackground: () -> Unit,
    onToggleMicMute: () -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    content: @Composable () -> Unit,
) {
    Scaffold(
        containerColor = DishTheme.colors.background,
        contentColor = DishTheme.colors.onSurface,
        contentWindowInsets = contentWindowInsets,
        snackbarHost = { DishToastHost(hostState = snackbarHostState) },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                ChromeBottomDock(
                    compactHeight = compactHeight,
                    sessionBar = sessionBar,
                    updateChip = updateChip,
                    dockInsets = dockInsets,
                    onOpenMouse = onOpenMouse,
                    onDimNow = onDimNow,
                    onFloatTile = onFloatTile,
                    onKeepInBackground = onKeepInBackground,
                    onToggleMicMute = onToggleMicMute,
                    onOpenUpdate = onOpenUpdate,
                    onDismissUpdate = onDismissUpdate,
                )
                bottomNav?.invoke()
            }
        },
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(DishTheme.colors.background)
                    .padding(innerPadding),
        ) {
            content()
        }
    }
}

@Composable
private fun ChromeBottomDock(
    compactHeight: Boolean,
    sessionBar: DishSessionBarUi,
    updateChip: DishUpdateChipUi?,
    dockInsets: WindowInsets,
    onOpenMouse: (String?) -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onKeepInBackground: () -> Unit,
    onToggleMicMute: () -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
) {
    val showUpdate = updateChip != null && updateChip.visible
    if (!sessionBar.visible && !showUpdate) return
    val horizontalPad = if (compactHeight) DishSpace.s6 else DishSpace.s8
    val verticalPad = if (compactHeight) DishSpace.s1 else DishSpace.s4
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(dockInsets)
                .padding(horizontal = horizontalPad, vertical = verticalPad),
    ) {
        if (showUpdate) {
            DishUpdateChip(
                ui = updateChip,
                dismissDescription = stringResource(id = R.string.update_pill_dismiss),
                onOpenUpdate = onOpenUpdate,
                onDismiss = onDismissUpdate,
                modifier = Modifier.padding(bottom = if (sessionBar.visible) DishSpace.s4 else DishSpace.s1),
            )
        }
        if (sessionBar.visible) {
            DishSessionBar(
                ui = sessionBar,
                micLiveLabel = stringResource(id = R.string.session_bar_mic_live),
                openMouseLabel = stringResource(id = R.string.dish_open_mouse),
                dimLabel = stringResource(id = R.string.session_bar_dim),
                floatLabel = stringResource(id = R.string.streaming_notification_float),
                backgroundLabel = stringResource(id = R.string.settings_leave_background),
                compact = compactHeight,
                onOpenMouse = onOpenMouse,
                onDimNow = onDimNow,
                onFloatTile = onFloatTile,
                onKeepInBackground = onKeepInBackground,
                onToggleMicMute = onToggleMicMute,
            )
        }
    }
}
