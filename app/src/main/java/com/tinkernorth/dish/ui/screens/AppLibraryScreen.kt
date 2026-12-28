// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSlotText
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace

enum class AppLibraryFilter {
    RECENT,
    LAUNCHERS,
    GAMES,
}

@Immutable
data class AppLibraryTileUi(
    val id: String,
    val name: String,
    val kind: ScreenAppKind,
    val running: Boolean,
    val category: String?,
    val hasArt: Boolean,
)

fun filterAppLibraryTiles(
    apps: List<ScreenApp>,
    filter: AppLibraryFilter,
): List<AppLibraryTileUi> {
    val filtered =
        when (filter) {
            AppLibraryFilter.RECENT -> apps
            AppLibraryFilter.LAUNCHERS -> apps.filter(::isPinnedLauncherApp)
            AppLibraryFilter.GAMES -> apps.filterNot(::isPinnedLauncherApp)
        }
    return filtered.map { app ->
        AppLibraryTileUi(
            id = app.id,
            name = app.name,
            kind = app.kind,
            running = app.running,
            category = app.category,
            hasArt = app.hasArt,
        )
    }
}

fun appLibraryColumnsFor(
    isTelevision: Boolean,
    isHandheld: Boolean,
    isTablet: Boolean,
): Int =
    when {
        isTelevision -> 5
        isHandheld || isTablet -> 4
        else -> 2
    }

/** Legacy entry point delegating to [RichAppLibraryScreen] with sensible defaults. */
@Composable
fun AppLibraryScreen(
    pcName: String,
    apps: DishList<ScreenApp>,
    columns: Int,
    onLaunchApp: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = remember(apps) { DishList(buildAppLibraryItems(apps, emptyMap(), hostId = "")) }
    RichAppLibraryScreen(
        hostId = "",
        pcName = pcName,
        items = items,
        isRefreshing = false,
        onRefresh = {},
        onBack = {},
        onLaunchApp = onLaunchApp,
        onCloseApp = { _, _ -> },
        resolveGameEditorUi = { StreamSettingsEditorUi(effective = StreamQuickSettings()) },
        onGameOverrideChange = { _, _ -> },
        onGameEffectiveChange = { _, _ -> },
        onResetGameOverride = {},
        fixedColumns = columns.takeIf { it > 0 },
        modifier = modifier,
    )
}

/**
 * Rich Offline Game Library (`D-104`) + Pre-Launch Per-Game Settings (`D-103`):
 * - Phone / Tablet & Handheld: Instant search, filter chips (`All`, `Installed`, `Running`, active
 *   sources, `Custom settings`), sort selector, pinned `16:9` launcher strip, `2:3` poster grid
 *   (`GridCells.Adaptive(DishLayout.posterCardMinWidth)`), and pre-launch `ModalBottomSheet` /
 *   `340 dp` handheld drawer.
 * - Android TV: Crossfading `16:9` ambient hero backdrop under `artScrim` + Leanback horizontal
 *   poster rails (`Launchers`, `Recently played`, `All games`) + `380 dp` trailing D-pad focus
 *   drawer triggered by `Menu`, `X`, or long-press `OK` + bottom focus hint bar.
 */
@Composable
internal fun RichAppLibraryScreen(
    hostId: String,
    pcName: String,
    items: DishList<AppLibraryItemUi>,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    onLaunchApp: (String) -> Unit,
    onCloseApp: (appId: String, force: Boolean) -> Unit,
    resolveGameEditorUi: (AppLibraryItemUi) -> StreamSettingsEditorUi,
    onGameOverrideChange: (appId: String, StreamSettingsOverride) -> Unit,
    onGameEffectiveChange: (appId: String, StreamQuickSettings) -> Unit,
    onResetGameOverride: (appId: String) -> Unit,
    modifier: Modifier = Modifier,
    fixedColumns: Int? = null,
) {
    var searchQuery by rememberSaveable(hostId) { mutableStateOf("") }
    var quickFilter by rememberSaveable(hostId) { mutableStateOf(AppLibraryQuickFilter.ALL) }
    var sourceFilter by rememberSaveable(hostId) { mutableStateOf<String?>(null) }
    var sortOrder by rememberSaveable(hostId) { mutableStateOf(AppLibrarySortOrder.SMART) }
    var focusedItemId by rememberSaveable(hostId) { mutableStateOf<String?>(null) }
    var inspectedAppId by rememberSaveable(hostId) { mutableStateOf<String?>(null) }

    val derived =
        rememberRichLibraryDerived(items, searchQuery, quickFilter, sourceFilter, sortOrder, focusedItemId, inspectedAppId)
    LaunchedEffect(derived.visibleItems) {
        if (focusedItemId == null && derived.visibleItems.isNotEmpty()) focusedItemId = derived.visibleItems.first().id
    }
    val clearFilters: () -> Unit = {
        searchQuery = ""
        quickFilter = AppLibraryQuickFilter.ALL
        sourceFilter = null
    }
    val callbacks =
        RichLibraryCallbacks(
            onSearchChange = { searchQuery = it },
            onQuickFilterChange = { quickFilter = it },
            onSourceFilterChange = { sourceFilter = it },
            onSortOrderChange = { sortOrder = it },
            onClearFilters = clearFilters,
            onRefresh = onRefresh,
            onBack = onBack,
            onLaunchApp = onLaunchApp,
            onOpenSettings = { inspectedAppId = it },
            onFocusItem = { focusedItemId = it },
        )
    Box(
        modifier =
            modifier.fillMaxSize().onPreviewKeyEvent { event ->
                handleLibraryHandheldKeys(
                    event = event,
                    drawerOpen = derived.inspectedItem != null,
                    onOpenFocusedSettings = { (derived.focusedItem ?: derived.visibleItems.firstOrNull())?.let { inspectedAppId = it.id } },
                    onCycleFilter = { quickFilter = nextQuickFilter(quickFilter) },
                )
            },
    ) {
        RichAppLibraryBody(hostId, pcName, items.size, derived, isRefreshing, fixedColumns, callbacks)
        RichLibraryDetailOverlay(
            hostId = hostId,
            inspectedItem = derived.inspectedItem,
            resolveGameEditorUi = resolveGameEditorUi,
            onLaunchApp = onLaunchApp,
            onCloseApp = onCloseApp,
            onGameOverrideChange = onGameOverrideChange,
            onGameEffectiveChange = onGameEffectiveChange,
            onResetGameOverride = onResetGameOverride,
            onDismiss = { inspectedAppId = null },
        )
    }
}

@Composable
private fun RichAppLibraryBody(
    hostId: String,
    pcName: String,
    totalCount: Int,
    derived: RichLibraryDerivedLists,
    isRefreshing: Boolean,
    fixedColumns: Int?,
    callbacks: RichLibraryCallbacks,
) {
    if (LocalIsTelevision.current) {
        TvRichAppLibraryContent(
            hostId = hostId,
            pcName = pcName,
            focusedItem = derived.focusedItem,
            pinnedLaunchers = derived.pinnedLaunchers,
            gameItems = derived.gameItems,
            quickFilter = derived.filterState.quickFilter,
            isRefreshing = isRefreshing,
            onSelectQuickFilter = callbacks.onQuickFilterChange,
            onRefresh = callbacks.onRefresh,
            onLaunchApp = callbacks.onLaunchApp,
            onOpenSettings = callbacks.onOpenSettings,
            onFocusItem = callbacks.onFocusItem,
        )
    } else {
        PhoneAndHandheldLibraryContent(
            hostId = hostId,
            pcName = pcName,
            totalCount = totalCount,
            pinnedLaunchers = derived.pinnedLaunchers,
            gameItems = derived.gameItems,
            filterState = derived.filterState,
            isRefreshing = isRefreshing,
            fixedColumns = fixedColumns,
            callbacks = callbacks,
        )
    }
}

@Composable
private fun PhoneAndHandheldLibraryContent(
    hostId: String,
    pcName: String,
    totalCount: Int,
    pinnedLaunchers: DishList<AppLibraryItemUi>,
    gameItems: DishList<AppLibraryItemUi>,
    filterState: RichLibraryFilterState,
    isRefreshing: Boolean,
    fixedColumns: Int?,
    callbacks: RichLibraryCallbacks,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxSize().padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
    ) {
        PhoneLibraryTopHeader(
            pcName = pcName,
            totalCount = totalCount,
            isRefreshing = isRefreshing,
            onBack = callbacks.onBack,
            onRefresh = callbacks.onRefresh,
        )
        OutlinedTextField(
            value = filterState.searchQuery,
            onValueChange = callbacks.onSearchChange,
            singleLine = true,
            label = { DishSlotText(text = stringResource(id = R.string.dish_search_library)) },
            modifier = Modifier.fillMaxWidth(),
        )
        LibraryFilterAndSortBar(
            quickFilter = filterState.quickFilter,
            sourceFilter = filterState.sourceFilter,
            availableSources = filterState.availableSources,
            sortOrder = filterState.sortOrder,
            onQuickFilterChange = callbacks.onQuickFilterChange,
            onSourceFilterChange = callbacks.onSourceFilterChange,
            onSortOrderChange = callbacks.onSortOrderChange,
        )
        if (pinnedLaunchers.isEmpty() && gameItems.isEmpty()) {
            LibraryEmptyFilterState(onClearFilters = callbacks.onClearFilters, modifier = Modifier.weight(1f))
        } else {
            PhoneLibraryPosterGrid(
                hostId = hostId,
                pinnedLaunchers = pinnedLaunchers,
                gameItems = gameItems,
                fixedColumns = fixedColumns,
                onLaunchApp = callbacks.onLaunchApp,
                onOpenSettings = callbacks.onOpenSettings,
                onFocusItem = callbacks.onFocusItem,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun PhoneLibraryPosterGrid(
    hostId: String,
    pinnedLaunchers: DishList<AppLibraryItemUi>,
    gameItems: DishList<AppLibraryItemUi>,
    fixedColumns: Int?,
    onLaunchApp: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
    onFocusItem: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val columnsSpec =
        if (fixedColumns != null) {
            GridCells.Fixed(fixedColumns)
        } else {
            GridCells.Adaptive(minSize = DishLayout.posterCardMinWidth)
        }
    LazyVerticalGrid(
        columns = columnsSpec,
        contentPadding = PaddingValues(bottom = DishSpace.s12),
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = modifier,
    ) {
        if (pinnedLaunchers.isNotEmpty()) {
            item(key = "pinned_launchers_header", span = { GridItemSpan(maxLineSpan) }) {
                DishEyebrow(text = stringResource(id = R.string.dish_library_launchers))
            }
            item(key = "pinned_launchers_row", span = { GridItemSpan(maxLineSpan) }) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s4)) {
                    items(items = pinnedLaunchers, key = AppLibraryItemUi::id) { item ->
                        PinnedLauncherCard(
                            hostId = hostId,
                            item = item,
                            onLaunch = { onLaunchApp(item.id) },
                            onOpenSettings = { onOpenSettings(item.id) },
                            onFocused = { onFocusItem(item.id) },
                            modifier = Modifier.width(PINNED_LAUNCHER_WIDTH),
                        )
                    }
                }
            }
        }
        if (gameItems.isNotEmpty()) {
            item(key = "games_header", span = { GridItemSpan(maxLineSpan) }) {
                DishEyebrow(text = stringResource(id = R.string.dish_library_games))
            }
            items(items = gameItems, key = AppLibraryItemUi::id) { item ->
                GamePosterCard(
                    hostId = hostId,
                    item = item,
                    onLaunch = { onLaunchApp(item.id) },
                    onOpenSettings = { onOpenSettings(item.id) },
                    onFocused = { onFocusItem(item.id) },
                )
            }
        }
    }
}

private fun handleLibraryHandheldKeys(
    event: KeyEvent,
    drawerOpen: Boolean,
    onOpenFocusedSettings: () -> Unit,
    onCycleFilter: () -> Unit,
): Boolean {
    if (drawerOpen || event.type != KeyEventType.KeyDown) return false
    return when (event.key) {
        Key.ButtonX, Key.Menu -> {
            onOpenFocusedSettings()
            true
        }
        Key.ButtonY -> {
            onCycleFilter()
            true
        }
        else -> false
    }
}

private fun nextQuickFilter(current: AppLibraryQuickFilter): AppLibraryQuickFilter {
    val all = AppLibraryQuickFilter.entries
    return all[(all.indexOf(current) + 1) % all.size]
}

private val PINNED_LAUNCHER_WIDTH = 220.dp
