// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.rememberTvBringIntoViewSpec
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Android TV 10-foot library (`960 × 540 dp` zero-clip budget, D-104 / D-108):
 * - Full-bleed ambient hero backdrop hoisted into [DishTvDrawerShell] (`0..960 × 0..540 dp`).
 * - Single outer [LazyColumn] with single overscan + [TV_HALO_GUTTER] (`16 dp`) and
 *   [rememberTvBringIntoViewSpec] pivot scrolling.
 * - Inline search toggle, sort cycle, source filters, `224 dp` `16:9` launchers rail, `140 dp`
 *   `2:3` poster rails, and 5-column chunked grid for large libraries (`> 20` games).
 */
@Composable
internal fun TvRichAppLibraryContent(
    hostId: String,
    pcName: String,
    focusedItem: AppLibraryItemUi?,
    pinnedLaunchers: DishList<AppLibraryItemUi>,
    gameItems: DishList<AppLibraryItemUi>,
    filterState: RichLibraryFilterState,
    isRefreshing: Boolean,
    callbacks: RichLibraryCallbacks,
) {
    SyncTvLibraryAmbientBackdrop(hostId = hostId, focusedItem = focusedItem)
    var searchVisible by rememberSaveable(hostId) { mutableStateOf(false) }
    val searchButtonFocus = remember { FocusRequester() }
    val searchFieldFocus = remember { FocusRequester() }
    TvLibrarySearchFocusEffect(
        searchVisible = searchVisible,
        searchFieldFocus = searchFieldFocus,
        searchButtonFocus = searchButtonFocus,
        onHideSearch = { searchVisible = false },
        onClearSearch = { callbacks.onSearchChange("") },
    )
    val recentGames =
        remember(gameItems) {
            gameItems.filter { it.running || it.lastPlayed != null }.take(TV_RECENT_RAIL_LIMIT).toDishList()
        }
    val verticalPivot = rememberTvBringIntoViewSpec(parentFraction = 0.24f, haloMargin = TV_SAFE_VERTICAL)
    val gameGridRows =
        remember(gameItems) {
            if (gameItems.size > TV_GAME_RAIL_THRESHOLD) {
                gameItems.chunked(TV_POSTER_GRID_COLUMNS).map { it.toDishList() }
            } else {
                emptyList()
            }
        }
    CompositionLocalProvider(LocalBringIntoViewSpec provides verticalPivot) {
        LazyColumn(
            contentPadding = PaddingValues(top = TV_SAFE_VERTICAL, bottom = TV_SAFE_VERTICAL),
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier = Modifier.fillMaxSize().focusRestorer().focusGroup(),
        ) {
            tvLibraryHeaderItems(
                pcName = pcName,
                focusedItem = focusedItem,
                filterState = filterState,
                searchVisible = searchVisible,
                isRefreshing = isRefreshing,
                searchButtonFocus = searchButtonFocus,
                searchFieldFocus = searchFieldFocus,
                onToggleSearch = { searchVisible = !searchVisible },
                callbacks = callbacks,
            )
            tvLibraryContentSections(hostId, pinnedLaunchers, recentGames, gameItems, gameGridRows, callbacks)
            item(key = "tv_focus_hint", contentType = "tv_focus_hint") {
                DishText(
                    text = stringResource(id = R.string.dish_tv_library_focus_hint),
                    style = DishType.caption,
                    color = DishTheme.colors.muted,
                    modifier = Modifier.padding(start = TV_HALO_GUTTER, end = TV_SAFE_HORIZONTAL, top = DishSpace.s2),
                )
            }
        }
    }
}

@Composable
private fun TvLibrarySearchFocusEffect(
    searchVisible: Boolean,
    searchFieldFocus: FocusRequester,
    searchButtonFocus: FocusRequester,
    onHideSearch: () -> Unit,
    onClearSearch: () -> Unit,
) {
    var wasSearchVisible by remember { mutableStateOf(false) }
    BackHandler(enabled = searchVisible) {
        onHideSearch()
        onClearSearch()
    }
    LaunchedEffect(searchVisible) {
        if (searchVisible) {
            wasSearchVisible = true
            searchFieldFocus.requestFocusWithRetry()
        } else if (wasSearchVisible) {
            wasSearchVisible = false
            searchButtonFocus.requestFocusWithRetry()
        }
    }
}

private fun LazyListScope.tvLibraryHeaderItems(
    pcName: String,
    focusedItem: AppLibraryItemUi?,
    filterState: RichLibraryFilterState,
    searchVisible: Boolean,
    isRefreshing: Boolean,
    searchButtonFocus: FocusRequester,
    searchFieldFocus: FocusRequester,
    onToggleSearch: () -> Unit,
    callbacks: RichLibraryCallbacks,
) {
    item(key = "tv_hero_header", contentType = "tv_hero_header") {
        TvLibraryHeaderCard(
            pcName = pcName,
            focusedItem = focusedItem,
            sortOrder = filterState.sortOrder,
            searchVisible = searchVisible,
            isRefreshing = isRefreshing,
            searchButtonFocus = searchButtonFocus,
            onToggleSearch = onToggleSearch,
            callbacks = callbacks,
        )
    }
    if (searchVisible) {
        item(key = "tv_search_bar", contentType = "tv_search_bar") {
            TvLibrarySearchField(filterState.searchQuery, searchFieldFocus, callbacks.onSearchChange)
        }
    }
    item(key = "tv_filter_strip", contentType = "tv_filter_strip") {
        TvLibraryFilterStrip(
            quickFilter = filterState.quickFilter,
            sourceFilter = filterState.sourceFilter,
            availableSources = filterState.availableSources,
            onSelectQuickFilter = callbacks.onQuickFilterChange,
            onSelectSourceFilter = callbacks.onSourceFilterChange,
        )
    }
}

@Composable
private fun TvLibraryHeaderCard(
    pcName: String,
    focusedItem: AppLibraryItemUi?,
    sortOrder: AppLibrarySortOrder,
    searchVisible: Boolean,
    isRefreshing: Boolean,
    searchButtonFocus: FocusRequester,
    onToggleSearch: () -> Unit,
    callbacks: RichLibraryCallbacks,
) {
    TvCompactHeroHeader(
        pcName = pcName,
        focusedItem = focusedItem,
        sortOrder = sortOrder,
        searchVisible = searchVisible,
        isRefreshing = isRefreshing,
        searchButtonFocus = searchButtonFocus,
        onToggleSearch = onToggleSearch,
        onCycleSort = { callbacks.onSortOrderChange(nextTvSortOrder(sortOrder)) },
        onRefresh = callbacks.onRefresh,
    )
}

@Composable
internal fun TvLaunchersRailSection(
    hostId: String,
    items: DishList<AppLibraryItemUi>,
    onLaunchApp: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
    onFocusItem: (String) -> Unit,
) {
    val horizontalPivot = rememberTvBringIntoViewSpec(parentFraction = 0.0f, haloMargin = TV_HALO_GUTTER)
    Column(modifier = Modifier.fillMaxWidth()) {
        DishEyebrow(
            text = stringResource(id = R.string.dish_library_launchers),
            modifier = Modifier.padding(start = TV_HALO_GUTTER, end = TV_SAFE_HORIZONTAL),
        )
        CompositionLocalProvider(LocalBringIntoViewSpec provides horizontalPivot) {
            LazyRow(
                contentPadding =
                    PaddingValues(
                        start = TV_HALO_GUTTER,
                        top = TV_HALO_GUTTER,
                        end = TV_SAFE_HORIZONTAL,
                        bottom = TV_HALO_GUTTER,
                    ),
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s8),
                modifier = Modifier.fillMaxWidth().focusRestorer().focusGroup(),
            ) {
                itemsIndexed(items = items, key = { _, item -> item.id }) { index, item ->
                    val edgeMod = if (index == 0) Modifier.tvLeftEdgeOpensDrawer() else Modifier
                    PinnedLauncherCard(
                        hostId = hostId,
                        item = item,
                        onLaunch = { onLaunchApp(item.id) },
                        onOpenSettings = { onOpenSettings(item.id) },
                        onFocused = { onFocusItem(item.id) },
                        modifier = Modifier.width(DishLayout.tvLauncherCardWidthAndroid).then(edgeMod),
                    )
                }
            }
        }
    }
}

@Composable
internal fun TvPosterRailSection(
    title: String,
    hostId: String,
    items: DishList<AppLibraryItemUi>,
    keyPrefix: String,
    onLaunchApp: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
    onFocusItem: (String) -> Unit,
) {
    val horizontalPivot = rememberTvBringIntoViewSpec(parentFraction = 0.0f, haloMargin = TV_HALO_GUTTER)
    Column(modifier = Modifier.fillMaxWidth()) {
        DishEyebrow(
            text = title,
            modifier = Modifier.padding(start = TV_HALO_GUTTER, end = TV_SAFE_HORIZONTAL),
        )
        CompositionLocalProvider(LocalBringIntoViewSpec provides horizontalPivot) {
            LazyRow(
                contentPadding =
                    PaddingValues(
                        start = TV_HALO_GUTTER,
                        top = TV_HALO_GUTTER,
                        end = TV_SAFE_HORIZONTAL,
                        bottom = TV_HALO_GUTTER,
                    ),
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s8),
                modifier = Modifier.fillMaxWidth().focusRestorer().focusGroup(),
            ) {
                itemsIndexed(items = items, key = { _, item -> "$keyPrefix${item.id}" }) { index, item ->
                    val edgeMod = if (index == 0) Modifier.tvLeftEdgeOpensDrawer() else Modifier
                    GamePosterCard(
                        hostId = hostId,
                        item = item,
                        onLaunch = { onLaunchApp(item.id) },
                        onOpenSettings = { onOpenSettings(item.id) },
                        onFocused = { onFocusItem(item.id) },
                        modifier = Modifier.width(DishLayout.tvPosterCardWidthAndroid).then(edgeMod),
                    )
                }
            }
        }
    }
}

@Composable
internal fun TvPosterGridRow(
    hostId: String,
    rowItems: DishList<AppLibraryItemUi>,
    onLaunchApp: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
    onFocusItem: (String) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s8),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = TV_HALO_GUTTER, end = TV_SAFE_HORIZONTAL, top = DishSpace.s2, bottom = DishSpace.s2)
                .focusGroup(),
    ) {
        rowItems.forEachIndexed { index, item ->
            val edgeMod = if (index == 0) Modifier.tvLeftEdgeOpensDrawer() else Modifier
            GamePosterCard(
                hostId = hostId,
                item = item,
                onLaunch = { onLaunchApp(item.id) },
                onOpenSettings = { onOpenSettings(item.id) },
                onFocused = { onFocusItem(item.id) },
                modifier = Modifier.width(DishLayout.tvPosterCardWidthAndroid).then(edgeMod),
            )
        }
    }
}

@Composable
private fun TvCompactHeroHeader(
    pcName: String,
    focusedItem: AppLibraryItemUi?,
    sortOrder: AppLibrarySortOrder,
    searchVisible: Boolean,
    isRefreshing: Boolean,
    searchButtonFocus: FocusRequester,
    onToggleSearch: () -> Unit,
    onCycleSort: () -> Unit,
    onRefresh: () -> Unit,
) {
    val colors = DishTheme.colors
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth().padding(start = TV_HALO_GUTTER, end = TV_SAFE_HORIZONTAL),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            DishEyebrow(text = stringResource(id = R.string.dish_all_apps_for_pc, pcName))
            Spacer(modifier = Modifier.height(DishSpace.s1))
            DishText(
                text = focusedItem?.name ?: stringResource(id = R.string.dish_library),
                style = DishType.title,
                color = colors.artOnScrim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val context = LocalContext.current
            val metaLine =
                remember(context, focusedItem) {
                    listOfNotNull(
                        focusedItem?.sourceLabel,
                        focusedItem?.releaseYear?.toString(),
                        focusedItem?.playtimeMinutes?.let { formatPlaytimeCompact(context, it) }?.takeIf(String::isNotEmpty),
                        focusedItem?.sizeOnDiskBytes?.let { formatInstallSizeBytes(context, it) }?.takeIf(String::isNotEmpty),
                    ).joinToString(" · ")
                }
            if (metaLine.isNotEmpty()) {
                DishText(
                    text = metaLine,
                    style = DishType.caption,
                    color = colors.artOnScrim.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s2), verticalAlignment = Alignment.CenterVertically) {
            DishTextButton(
                text = stringResource(id = if (searchVisible) R.string.dish_close else R.string.dish_search_library),
                onClick = onToggleSearch,
                modifier = Modifier.focusRequester(searchButtonFocus).tvLeftEdgeOpensDrawer(),
            )
            DishTextButton(
                text = stringResource(id = tvSortLabelRes(sortOrder)),
                onClick = onCycleSort,
            )
            DishTextButton(
                text = stringResource(id = if (isRefreshing) R.string.dish_scanning_library else R.string.dish_refresh_library),
                onClick = onRefresh,
                enabled = !isRefreshing,
            )
        }
    }
}

@Composable
private fun TvLibraryFilterStrip(
    quickFilter: AppLibraryQuickFilter,
    sourceFilter: String?,
    availableSources: DishList<String>,
    onSelectQuickFilter: (AppLibraryQuickFilter) -> Unit,
    onSelectSourceFilter: (String?) -> Unit,
) {
    val allLabel = stringResource(id = R.string.dish_all)
    val installedLabel = stringResource(id = R.string.dish_installed)
    val runningLabel = stringResource(id = R.string.dish_running)
    val customLabel = stringResource(id = R.string.dish_custom_settings)
    val options =
        remember(allLabel, installedLabel, runningLabel, customLabel) {
            dishSegmentOptionsOf(
                DishSegmentOption(AppLibraryQuickFilter.ALL, allLabel),
                DishSegmentOption(AppLibraryQuickFilter.INSTALLED, installedLabel),
                DishSegmentOption(AppLibraryQuickFilter.RUNNING, runningLabel),
                DishSegmentOption(AppLibraryQuickFilter.CUSTOM_SETTINGS, customLabel),
            )
        }
    val horizontalPivot = rememberTvBringIntoViewSpec(parentFraction = 0.0f, haloMargin = TV_HALO_GUTTER)
    CompositionLocalProvider(LocalBringIntoViewSpec provides horizontalPivot) {
        LazyRow(
            contentPadding =
                PaddingValues(
                    start = TV_HALO_GUTTER,
                    top = DishSpace.s4,
                    end = TV_SAFE_HORIZONTAL,
                    bottom = DishSpace.s4,
                ),
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().focusRestorer().focusGroup(),
        ) {
            item(key = "tv_quick_filters") {
                DishSegmentedChoice(
                    options = options,
                    selected = quickFilter,
                    onSelect = onSelectQuickFilter,
                    modifier = Modifier.tvLeftEdgeOpensDrawer(),
                )
            }
            if (availableSources.size > 1) {
                item(key = "tv_source_all") {
                    DishTextButton(
                        text = allLabel,
                        onClick = { onSelectSourceFilter(null) },
                        contentColor = if (sourceFilter == null) DishTheme.colors.primary else DishTheme.colors.muted,
                    )
                }
                items(items = availableSources, key = { "tv_src_$it" }) { src ->
                    val label = formatAppSourceLabel(src) ?: src
                    DishTextButton(
                        text = label,
                        onClick = { onSelectSourceFilter(if (sourceFilter == src) null else src) },
                        contentColor = if (sourceFilter == src) DishTheme.colors.primary else DishTheme.colors.muted,
                    )
                }
            }
        }
    }
}

private fun tvSortLabelRes(order: AppLibrarySortOrder): Int =
    when (order) {
        AppLibrarySortOrder.SMART -> R.string.dish_library_recent
        AppLibrarySortOrder.RECENTLY_PLAYED -> R.string.dish_recently_played
        AppLibrarySortOrder.MOST_PLAYED -> R.string.dish_most_played
        AppLibrarySortOrder.ALPHABETICAL -> R.string.dish_name_a_to_z
    }

internal const val TV_POSTER_GRID_COLUMNS = 5
internal const val TV_GAME_RAIL_THRESHOLD = 20
private const val TV_RECENT_RAIL_LIMIT = 12
