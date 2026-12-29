// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSlotText
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun PhoneLibraryTopHeader(
    pcName: String,
    totalCount: Int,
    isRefreshing: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
) {
    val colors = DishTheme.colors
    val countLabel =
        if (isRefreshing) {
            stringResource(id = R.string.dish_scanning_library)
        } else {
            pluralStringResource(id = R.plurals.dish_n_apps, count = totalCount, totalCount)
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
            modifier = Modifier.weight(1f),
        ) {
            DishTextButton(text = stringResource(id = R.string.dish_back), onClick = onBack)
            DishText(
                text = "$pcName · $countLabel",
                style = DishType.heading,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        DishTextButton(
            text = stringResource(id = R.string.dish_refresh_library),
            onClick = onRefresh,
            enabled = !isRefreshing,
        )
    }
}

@Composable
internal fun LibraryFilterAndSortBar(
    quickFilter: AppLibraryQuickFilter,
    sourceFilter: String?,
    availableSources: DishList<String>,
    sortOrder: AppLibrarySortOrder,
    onQuickFilterChange: (AppLibraryQuickFilter) -> Unit,
    onSourceFilterChange: (String?) -> Unit,
    onSortOrderChange: (AppLibrarySortOrder) -> Unit,
) {
    val sortLabel = stringResource(id = librarySortLabelRes(sortOrder))
    val nextSort = nextLibrarySortOrder(sortOrder)
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(items = QUICK_FILTER_CHIPS, key = { it.first.name }) { (filter, labelRes) ->
            FilterChip(
                selected = quickFilter == filter,
                onClick = { onQuickFilterChange(filter) },
                label = { DishText(text = stringResource(id = labelRes), style = DishType.caption) },
            )
        }
        if (availableSources.size > 1) {
            items(items = availableSources, key = { "src_$it" }) { src ->
                val selected = sourceFilter == src
                FilterChip(
                    selected = selected,
                    onClick = { onSourceFilterChange(if (selected) null else src) },
                    label = { DishText(text = formatAppSourceLabel(src) ?: src, style = DishType.caption) },
                )
            }
        }
        item(key = "sort_cycle") {
            FilterChip(
                selected = sortOrder != AppLibrarySortOrder.SMART,
                onClick = { onSortOrderChange(nextSort) },
                label = { DishText(text = sortLabel, style = DishType.caption) },
            )
        }
    }
}

private val QUICK_FILTER_CHIPS =
    listOf(
        AppLibraryQuickFilter.ALL to R.string.dish_all,
        AppLibraryQuickFilter.INSTALLED to R.string.dish_installed,
        AppLibraryQuickFilter.RUNNING to R.string.dish_running,
        AppLibraryQuickFilter.CUSTOM_SETTINGS to R.string.dish_custom_settings,
    )

private fun librarySortLabelRes(sortOrder: AppLibrarySortOrder): Int =
    when (sortOrder) {
        AppLibrarySortOrder.SMART -> R.string.dish_library_recent
        AppLibrarySortOrder.RECENTLY_PLAYED -> R.string.dish_recently_played
        AppLibrarySortOrder.MOST_PLAYED -> R.string.dish_most_played
        AppLibrarySortOrder.ALPHABETICAL -> R.string.dish_name_a_to_z
    }

private fun nextLibrarySortOrder(sortOrder: AppLibrarySortOrder): AppLibrarySortOrder =
    when (sortOrder) {
        AppLibrarySortOrder.SMART -> AppLibrarySortOrder.RECENTLY_PLAYED
        AppLibrarySortOrder.RECENTLY_PLAYED -> AppLibrarySortOrder.MOST_PLAYED
        AppLibrarySortOrder.MOST_PLAYED -> AppLibrarySortOrder.ALPHABETICAL
        AppLibrarySortOrder.ALPHABETICAL -> AppLibrarySortOrder.SMART
    }

@Composable
internal fun LibraryEmptyFilterState(
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier.fillMaxWidth().padding(DishSpace.s12),
    ) {
        DishText(
            text = stringResource(id = R.string.dish_no_matching_apps),
            style = DishType.heading,
            color = DishTheme.colors.onSurface,
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        DishSecondaryButton(text = stringResource(id = R.string.dish_clear_filters), onClick = onClearFilters)
    }
}

@androidx.compose.runtime.Immutable
internal data class RichLibraryFilterState(
    val searchQuery: String,
    val quickFilter: AppLibraryQuickFilter,
    val sourceFilter: String?,
    val availableSources: DishList<String>,
    val sortOrder: AppLibrarySortOrder,
)

@androidx.compose.runtime.Immutable
internal data class RichLibraryCallbacks(
    val onSearchChange: (String) -> Unit,
    val onQuickFilterChange: (AppLibraryQuickFilter) -> Unit,
    val onSourceFilterChange: (String?) -> Unit,
    val onSortOrderChange: (AppLibrarySortOrder) -> Unit,
    val onClearFilters: () -> Unit,
    val onRefresh: () -> Unit,
    val onBack: () -> Unit,
    val onLaunchApp: (String) -> Unit,
    val onOpenSettings: (String) -> Unit,
    val onFocusItem: (String) -> Unit,
)

@Composable
internal fun RichLibraryDetailOverlay(
    hostId: String,
    inspectedItem: AppLibraryItemUi?,
    resolveGameEditorUi: (AppLibraryItemUi) -> StreamSettingsEditorUi,
    onLaunchApp: (String) -> Unit,
    onCloseApp: (appId: String, force: Boolean) -> Unit,
    onGameOverrideChange: (appId: String, com.tinkernorth.dish.core.model.StreamSettingsOverride) -> Unit,
    onGameEffectiveChange: (appId: String, com.tinkernorth.dish.core.model.StreamQuickSettings) -> Unit,
    onResetGameOverride: (appId: String) -> Unit,
    onDismiss: () -> Unit,
    viewerCount: Int = 1,
) {
    if (inspectedItem == null) return
    GameDetailAndSettingsOverlay(
        hostId = hostId,
        item = inspectedItem,
        editorUi = resolveGameEditorUi(inspectedItem),
        onPlay = { launchLibraryItemAndDismiss(inspectedItem.id, onLaunchApp, onDismiss) },
        onCloseApp = { force -> onCloseApp(inspectedItem.id, force) },
        onOverrideChange = { onGameOverrideChange(inspectedItem.id, it) },
        onEffectiveChange = { onGameEffectiveChange(inspectedItem.id, it) },
        onResetOverride = { onResetGameOverride(inspectedItem.id) },
        onDismiss = onDismiss,
        viewerCount = viewerCount,
    )
}

private fun launchLibraryItemAndDismiss(
    appId: String,
    onLaunchApp: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    onDismiss()
    onLaunchApp(appId)
}

@androidx.compose.runtime.Immutable
internal data class RichLibraryDerivedLists(
    val visibleItems: DishList<AppLibraryItemUi>,
    val pinnedLaunchers: DishList<AppLibraryItemUi>,
    val gameItems: DishList<AppLibraryItemUi>,
    val focusedItem: AppLibraryItemUi?,
    val inspectedItem: AppLibraryItemUi?,
    val filterState: RichLibraryFilterState,
)

@Composable
internal fun rememberRichLibraryDerived(
    items: DishList<AppLibraryItemUi>,
    searchQuery: String,
    quickFilter: AppLibraryQuickFilter,
    sourceFilter: String?,
    sortOrder: AppLibrarySortOrder,
    focusedItemId: String?,
    inspectedAppId: String?,
): RichLibraryDerivedLists {
    val sourcesDish = remember(items) { availableLibrarySources(items).toDishList() }
    val visibleItems =
        remember(items, searchQuery, quickFilter, sourceFilter, sortOrder) {
            filterAndSortAppLibrary(items, searchQuery, quickFilter, sourceFilter, sortOrder)
        }
    val (pinnedLaunchers, gameItems) =
        remember(visibleItems) {
            partitionPinnedLaunchersAndGames(visibleItems).let { (l, g) -> l.toDishList() to g.toDishList() }
        }
    val focusedItem =
        remember(visibleItems, focusedItemId) {
            visibleItems.firstOrNull { it.id == focusedItemId } ?: visibleItems.firstOrNull()
        }
    val inspectedItem = remember(items, inspectedAppId) { items.firstOrNull { it.id == inspectedAppId } }
    return RichLibraryDerivedLists(
        visibleItems = visibleItems.toDishList(),
        pinnedLaunchers = pinnedLaunchers,
        gameItems = gameItems,
        focusedItem = focusedItem,
        inspectedItem = inspectedItem,
        filterState = RichLibraryFilterState(searchQuery, quickFilter, sourceFilter, sourcesDish, sortOrder),
    )
}

internal fun LazyGridScope.phoneLibraryFilterItems(
    filterState: RichLibraryFilterState,
    callbacks: RichLibraryCallbacks,
) {
    item(key = "library_search", span = { GridItemSpan(maxLineSpan) }) {
        OutlinedTextField(
            value = filterState.searchQuery,
            onValueChange = callbacks.onSearchChange,
            singleLine = true,
            label = { DishSlotText(text = stringResource(id = R.string.dish_search_library)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    item(key = "library_filters", span = { GridItemSpan(maxLineSpan) }) {
        LibraryFilterAndSortBar(
            quickFilter = filterState.quickFilter,
            sourceFilter = filterState.sourceFilter,
            availableSources = filterState.availableSources,
            sortOrder = filterState.sortOrder,
            onQuickFilterChange = callbacks.onQuickFilterChange,
            onSourceFilterChange = callbacks.onSourceFilterChange,
            onSortOrderChange = callbacks.onSortOrderChange,
        )
    }
}

@Composable
internal fun PinnedLaunchersRow(
    hostId: String,
    pinnedLaunchers: DishList<AppLibraryItemUi>,
    callbacks: RichLibraryCallbacks,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s4)) {
        items(items = pinnedLaunchers, key = AppLibraryItemUi::id) { item ->
            PinnedLauncherCard(
                hostId = hostId,
                item = item,
                onLaunch = { callbacks.onLaunchApp(item.id) },
                onOpenSettings = { callbacks.onOpenSettings(item.id) },
                onFocused = { callbacks.onFocusItem(item.id) },
                modifier = Modifier.width(PHONE_PINNED_LAUNCHER_WIDTH),
            )
        }
    }
}

private val PHONE_PINNED_LAUNCHER_WIDTH = 224.dp
