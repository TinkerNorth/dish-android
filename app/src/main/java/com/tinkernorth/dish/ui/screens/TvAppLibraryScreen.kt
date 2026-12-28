// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.net.ScreenRoute
import com.tinkernorth.dish.repository.DEFAULT_HERO_HEIGHT_PX
import com.tinkernorth.dish.repository.DEFAULT_HERO_WIDTH_PX
import com.tinkernorth.dish.ui.common.rememberAppArtImage
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/** Android TV Leanback library with crossfading ambient hero backdrop and 2:3 poster rails (D-104). */
@Composable
internal fun TvRichAppLibraryContent(
    hostId: String,
    pcName: String,
    focusedItem: AppLibraryItemUi?,
    pinnedLaunchers: DishList<AppLibraryItemUi>,
    gameItems: DishList<AppLibraryItemUi>,
    quickFilter: AppLibraryQuickFilter,
    isRefreshing: Boolean,
    onSelectQuickFilter: (AppLibraryQuickFilter) -> Unit,
    onRefresh: () -> Unit,
    onLaunchApp: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
    onFocusItem: (String) -> Unit,
) {
    val colors = DishTheme.colors
    val recentGames =
        remember(gameItems) {
            gameItems.filter { it.running || it.lastPlayed != null }.take(12).toDishList()
        }
    Box(modifier = Modifier.fillMaxSize().background(colors.background)) {
        TvLibraryAmbientHeroBackdrop(hostId = hostId, focusedItem = focusedItem)
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = TV_SAFE_HORIZONTAL, vertical = TV_SAFE_VERTICAL),
        ) {
            TvHeroHeader(
                pcName = pcName,
                focusedItem = focusedItem,
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
            )
            Spacer(modifier = Modifier.height(DishSpace.s4))
            TvQuickFilterStrip(quickFilter = quickFilter, onSelect = onSelectQuickFilter)
            Spacer(modifier = Modifier.height(DishSpace.s4))
            TvLibraryRailsColumn(
                hostId = hostId,
                pinnedLaunchers = pinnedLaunchers,
                recentGames = recentGames,
                gameItems = gameItems,
                onLaunchApp = onLaunchApp,
                onOpenSettings = onOpenSettings,
                onFocusItem = onFocusItem,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            DishText(
                text = stringResource(id = R.string.dish_tv_library_focus_hint),
                style = DishType.caption,
                color = colors.muted,
                modifier = Modifier.padding(top = DishSpace.s2),
            )
        }
    }
}

@Composable
private fun TvLibraryAmbientHeroBackdrop(
    hostId: String,
    focusedItem: AppLibraryItemUi?,
) {
    val colors = DishTheme.colors
    Crossfade(targetState = focusedItem, label = "tv_library_hero") { active ->
        if (active != null && (active.hasHeroArt || active.hasCoverArt)) {
            val variant = if (active.hasHeroArt) ScreenRoute.ART_VARIANT_HERO else ScreenRoute.ART_VARIANT_COVER
            val etag = if (active.hasHeroArt) active.heroEtag else active.coverEtag
            val hero by rememberAppArtImage(
                hostId = hostId,
                appId = active.id,
                variant = variant,
                expectedEtag = etag,
                maxWidthPx = DEFAULT_HERO_WIDTH_PX,
                maxHeightPx = DEFAULT_HERO_HEIGHT_PX,
            )
            val heroBitmap = hero
            if (heroBitmap != null) {
                Image(
                    bitmap = heroBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to colors.artScrim.copy(alpha = 0.55f),
                        0.45f to colors.artScrim.copy(alpha = 0.80f),
                        1.0f to colors.background,
                    ),
                ),
    )
}

@Composable
private fun TvLibraryRailsColumn(
    hostId: String,
    pinnedLaunchers: DishList<AppLibraryItemUi>,
    recentGames: DishList<AppLibraryItemUi>,
    gameItems: DishList<AppLibraryItemUi>,
    onLaunchApp: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
    onFocusItem: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        contentPadding = PaddingValues(bottom = DishSpace.s8),
        modifier = modifier,
    ) {
        if (pinnedLaunchers.isNotEmpty()) {
            item(key = "tv_launchers_rail") {
                TvRailSection(title = stringResource(id = R.string.dish_library_launchers)) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s5)) {
                        items(items = pinnedLaunchers, key = AppLibraryItemUi::id) { item ->
                            PinnedLauncherCard(
                                hostId = hostId,
                                item = item,
                                onLaunch = { onLaunchApp(item.id) },
                                onOpenSettings = { onOpenSettings(item.id) },
                                onFocused = { onFocusItem(item.id) },
                                modifier = Modifier.width(TV_LAUNCHER_CARD_WIDTH),
                            )
                        }
                    }
                }
            }
        }
        if (recentGames.isNotEmpty()) {
            item(key = "tv_recent_rail") {
                TvPosterRailSection(
                    title = stringResource(id = R.string.dish_recently_played),
                    hostId = hostId,
                    items = recentGames,
                    keyPrefix = "recent_",
                    onLaunchApp = onLaunchApp,
                    onOpenSettings = onOpenSettings,
                    onFocusItem = onFocusItem,
                )
            }
        }
        if (gameItems.isNotEmpty()) {
            item(key = "tv_all_games_rail") {
                TvPosterRailSection(
                    title = stringResource(id = R.string.dish_library_games),
                    hostId = hostId,
                    items = gameItems,
                    keyPrefix = "",
                    onLaunchApp = onLaunchApp,
                    onOpenSettings = onOpenSettings,
                    onFocusItem = onFocusItem,
                )
            }
        }
    }
}

@Composable
private fun TvPosterRailSection(
    title: String,
    hostId: String,
    items: DishList<AppLibraryItemUi>,
    keyPrefix: String,
    onLaunchApp: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
    onFocusItem: (String) -> Unit,
) {
    TvRailSection(title = title) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s5)) {
            items(items = items, key = { "$keyPrefix${it.id}" }) { item ->
                GamePosterCard(
                    hostId = hostId,
                    item = item,
                    onLaunch = { onLaunchApp(item.id) },
                    onOpenSettings = { onOpenSettings(item.id) },
                    onFocused = { onFocusItem(item.id) },
                    modifier = Modifier.width(TV_POSTER_CARD_WIDTH),
                )
            }
        }
    }
}

@Composable
private fun TvHeroHeader(
    pcName: String,
    focusedItem: AppLibraryItemUi?,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
) {
    val colors = DishTheme.colors
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            DishEyebrow(text = stringResource(id = R.string.dish_all_apps_for_pc, pcName))
            Spacer(modifier = Modifier.height(DishSpace.s2))
            DishText(
                text = focusedItem?.name ?: stringResource(id = R.string.dish_library),
                style = DishType.display,
                color = colors.artOnScrim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val metaLine =
                remember(focusedItem) {
                    listOfNotNull(
                        focusedItem?.sourceLabel,
                        focusedItem?.releaseYear?.toString(),
                        focusedItem?.playtimeMinutes?.let(::formatPlaytimeCompact)?.takeIf(String::isNotEmpty),
                        focusedItem?.sizeOnDiskBytes?.let(::formatInstallSizeBytes)?.takeIf(String::isNotEmpty),
                    ).joinToString(" · ")
                }
            if (metaLine.isNotEmpty()) {
                DishText(
                    text = metaLine,
                    style = DishType.detail,
                    color = colors.artOnScrim.copy(alpha = 0.85f),
                    maxLines = 1,
                )
            }
        }
        DishTextButton(
            text = stringResource(id = if (isRefreshing) R.string.dish_scanning_library else R.string.dish_refresh_library),
            onClick = onRefresh,
            enabled = !isRefreshing,
        )
    }
}

@Composable
private fun TvQuickFilterStrip(
    quickFilter: AppLibraryQuickFilter,
    onSelect: (AppLibraryQuickFilter) -> Unit,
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
    DishSegmentedChoice(options = options, selected = quickFilter, onSelect = onSelect)
}

@Composable
private fun TvRailSection(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3), modifier = Modifier.fillMaxWidth()) {
        DishEyebrow(text = title)
        content()
    }
}

private val TV_LAUNCHER_CARD_WIDTH = 240.dp
private val TV_POSTER_CARD_WIDTH = 160.dp
