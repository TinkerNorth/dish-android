// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishEmptyCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSlotText
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer

@Composable
internal fun SyncTvLibraryAmbientBackdrop(
    hostId: String,
    focusedItem: AppLibraryItemUi?,
) {
    val backdropState = LocalTvAmbientBackdropState.current
    DisposableEffect(backdropState, hostId, focusedItem) {
        backdropState?.target =
            focusedItem
                ?.takeIf(AppLibraryItemUi::hasAnyPosterArt)
                ?.let { item ->
                    TvAmbientBackdropTarget(
                        hostId = hostId,
                        appId = item.id,
                        variant = item.preferredHeroVariant,
                        etag = item.preferredHeroEtag,
                    )
                }
        onDispose {
            if (backdropState != null) backdropState.target = null
        }
    }
}

@Composable
internal fun TvLibrarySearchField(
    query: String,
    focusRequester: FocusRequester,
    onQueryChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        label = { DishSlotText(text = stringResource(id = R.string.dish_search_library)) },
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = TV_HALO_GUTTER, end = TV_SAFE_HORIZONTAL)
                .focusRequester(focusRequester)
                .tvLeftEdgeOpensDrawer(),
    )
}

internal fun LazyListScope.tvLibraryContentSections(
    hostId: String,
    pinnedLaunchers: DishList<AppLibraryItemUi>,
    recentGames: DishList<AppLibraryItemUi>,
    gameItems: DishList<AppLibraryItemUi>,
    gameGridRows: List<DishList<AppLibraryItemUi>>,
    callbacks: RichLibraryCallbacks,
) {
    if (pinnedLaunchers.isEmpty() && gameItems.isEmpty()) {
        item(key = "tv_empty_filter", contentType = "tv_empty_filter") {
            DishEmptyCard(
                iconRes = R.drawable.ic_apps,
                title = stringResource(id = R.string.dish_no_matching_apps),
                body = stringResource(id = R.string.dish_search_library),
                actionLabel = stringResource(id = R.string.dish_clear_filters),
                onAction = callbacks.onClearFilters,
                modifier = Modifier.padding(start = TV_HALO_GUTTER, end = TV_SAFE_HORIZONTAL).tvLeftEdgeOpensDrawer(),
            )
        }
        return
    }
    if (pinnedLaunchers.isNotEmpty()) {
        item(key = "tv_launchers_rail", contentType = "tv_launchers_rail") {
            TvLaunchersRailSection(hostId, pinnedLaunchers, callbacks.onLaunchApp, callbacks.onOpenSettings, callbacks.onFocusItem)
        }
    }
    if (recentGames.isNotEmpty()) {
        item(key = "tv_recent_rail", contentType = "tv_poster_rail") {
            TvPosterRailSection(
                title = stringResource(id = R.string.dish_recently_played),
                hostId = hostId,
                items = recentGames,
                keyPrefix = "recent_",
                onLaunchApp = callbacks.onLaunchApp,
                onOpenSettings = callbacks.onOpenSettings,
                onFocusItem = callbacks.onFocusItem,
            )
        }
    }
    tvLibraryGamesSection(hostId, gameItems, gameGridRows, callbacks)
}

private fun LazyListScope.tvLibraryGamesSection(
    hostId: String,
    gameItems: DishList<AppLibraryItemUi>,
    gameGridRows: List<DishList<AppLibraryItemUi>>,
    callbacks: RichLibraryCallbacks,
) {
    if (gameGridRows.isNotEmpty()) {
        item(key = "tv_all_games_eyebrow", contentType = "tv_section_eyebrow") {
            DishEyebrow(
                text = stringResource(id = R.string.dish_library_games),
                modifier = Modifier.padding(start = TV_HALO_GUTTER, end = TV_SAFE_HORIZONTAL),
            )
        }
        items(items = gameGridRows, key = { row -> "tv_grid_${row.first().id}" }, contentType = { "tv_poster_grid_row" }) { row ->
            TvPosterGridRow(hostId, row, callbacks.onLaunchApp, callbacks.onOpenSettings, callbacks.onFocusItem)
        }
    } else if (gameItems.isNotEmpty()) {
        item(key = "tv_all_games_rail", contentType = "tv_poster_rail") {
            TvPosterRailSection(
                title = stringResource(id = R.string.dish_library_games),
                hostId = hostId,
                items = gameItems,
                keyPrefix = "",
                onLaunchApp = callbacks.onLaunchApp,
                onOpenSettings = callbacks.onOpenSettings,
                onFocusItem = callbacks.onFocusItem,
            )
        }
    }
}

internal fun nextTvSortOrder(current: AppLibrarySortOrder): AppLibrarySortOrder {
    val all = AppLibrarySortOrder.entries
    return all[(all.indexOf(current) + 1) % all.size]
}

internal fun tvPosterGridRowCount(gameCount: Int): Int =
    if (gameCount <= TV_GAME_RAIL_THRESHOLD) 0 else (gameCount + TV_POSTER_GRID_COLUMNS - 1) / TV_POSTER_GRID_COLUMNS
