// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.kit.toDishSegmentOptions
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
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.weight(1f),
        ) {
            DishTextButton(text = stringResource(id = R.string.dish_back), onClick = onBack)
            Column(modifier = Modifier.weight(1f)) {
                DishText(
                    text = stringResource(id = R.string.dish_all_apps_for_pc, pcName),
                    style = DishType.heading,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                DishText(
                    text =
                        if (isRefreshing) {
                            stringResource(id = R.string.dish_scanning_library)
                        } else {
                            pluralStringResource(id = R.plurals.dish_n_apps, count = totalCount, totalCount)
                        },
                    style = DishType.caption,
                    color = colors.muted,
                )
            }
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
    val allLabel = stringResource(id = R.string.dish_all)
    val installedLabel = stringResource(id = R.string.dish_installed)
    val runningLabel = stringResource(id = R.string.dish_running)
    val customLabel = stringResource(id = R.string.dish_custom_settings)
    val filterOptions =
        remember(allLabel, installedLabel, runningLabel, customLabel) {
            dishSegmentOptionsOf(
                DishSegmentOption(AppLibraryQuickFilter.ALL, allLabel),
                DishSegmentOption(AppLibraryQuickFilter.INSTALLED, installedLabel),
                DishSegmentOption(AppLibraryQuickFilter.RUNNING, runningLabel),
                DishSegmentOption(AppLibraryQuickFilter.CUSTOM_SETTINGS, customLabel),
            )
        }
    val smartLabel = stringResource(id = R.string.dish_library_recent)
    val recentLabel = stringResource(id = R.string.dish_recently_played)
    val mostLabel = stringResource(id = R.string.dish_most_played)
    val azLabel = stringResource(id = R.string.dish_name_a_to_z)
    val sortOptions =
        remember(smartLabel, recentLabel, mostLabel, azLabel) {
            dishSegmentOptionsOf(
                DishSegmentOption(AppLibrarySortOrder.SMART, smartLabel),
                DishSegmentOption(AppLibrarySortOrder.RECENTLY_PLAYED, recentLabel),
                DishSegmentOption(AppLibrarySortOrder.MOST_PLAYED, mostLabel),
                DishSegmentOption(AppLibrarySortOrder.ALPHABETICAL, azLabel),
            )
        }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        DishSegmentedChoice(options = filterOptions, selected = quickFilter, onSelect = onQuickFilterChange)
        if (availableSources.size > 1) {
            val sourceOptions =
                remember(allLabel, availableSources) {
                    buildList<DishSegmentOption<String?>> {
                        add(DishSegmentOption<String?>(null, allLabel))
                        for (src in availableSources) {
                            add(DishSegmentOption(src, formatAppSourceLabel(src) ?: src))
                        }
                    }.toDishSegmentOptions()
                }
            DishSegmentedChoice(options = sourceOptions, selected = sourceFilter, onSelect = onSourceFilterChange)
        }
        DishSegmentedChoice(options = sortOptions, selected = sortOrder, onSelect = onSortOrderChange)
    }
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
) {
    if (inspectedItem == null) return
    GameDetailAndSettingsOverlay(
        hostId = hostId,
        item = inspectedItem,
        editorUi = resolveGameEditorUi(inspectedItem),
        isHandheld = LocalIsHandheld.current,
        onPlay = { launchLibraryItemAndDismiss(inspectedItem.id, onLaunchApp, onDismiss) },
        onCloseApp = { force -> onCloseApp(inspectedItem.id, force) },
        onOverrideChange = { onGameOverrideChange(inspectedItem.id, it) },
        onEffectiveChange = { onGameEffectiveChange(inspectedItem.id, it) },
        onResetOverride = { onResetGameOverride(inspectedItem.id) },
        onDismiss = onDismiss,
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
