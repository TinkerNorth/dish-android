// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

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
            AppLibraryFilter.LAUNCHERS ->
                apps.filter {
                    it.kind == ScreenAppKind.DESKTOP ||
                        it.kind == ScreenAppKind.STEAM_BIG_PICTURE ||
                        it.kind == ScreenAppKind.PLAYNITE ||
                        it.category.equals("launcher", ignoreCase = true)
                }
            AppLibraryFilter.GAMES ->
                apps.filter {
                    it.kind == ScreenAppKind.OTHER && !it.category.equals("launcher", ignoreCase = true)
                }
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

/**
 * Offline-first App Library grid (`D-99`): `Recent`, `Launchers`, `Games` filters with local host
 * artwork support and deterministic Dish glyph + title fallback tiles.
 */
@Composable
fun AppLibraryScreen(
    pcName: String,
    apps: DishList<ScreenApp>,
    columns: Int,
    onLaunchApp: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedFilter by remember { mutableStateOf(AppLibraryFilter.RECENT) }
    val recentLabel = stringResource(id = R.string.dish_library_recent)
    val launchersLabel = stringResource(id = R.string.dish_library_launchers)
    val gamesLabel = stringResource(id = R.string.dish_library_games)
    val options =
        remember(recentLabel, launchersLabel, gamesLabel) {
            dishSegmentOptionsOf(
                DishSegmentOption(AppLibraryFilter.RECENT, recentLabel),
                DishSegmentOption(AppLibraryFilter.LAUNCHERS, launchersLabel),
                DishSegmentOption(AppLibraryFilter.GAMES, gamesLabel),
            )
        }
    val visibleTiles = remember(apps, selectedFilter) { filterAppLibraryTiles(apps, selectedFilter) }

    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
        modifier = modifier.fillMaxSize().padding(DishSpace.s6),
    ) {
        DishText(
            text = stringResource(id = R.string.dish_all_apps_for_pc, pcName),
            style = DishType.heading,
            color = DishTheme.colors.onSurface,
        )
        DishSegmentedChoice(
            options = options,
            selected = selectedFilter,
            onSelect = { selectedFilter = it },
        )
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns.coerceIn(2, 5)),
            contentPadding = PaddingValues(bottom = DishSpace.s8),
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            items(items = visibleTiles, key = AppLibraryTileUi::id) { tile ->
                AppLibraryPosterCard(tile = tile, onClick = { onLaunchApp(tile.id) })
            }
        }
    }
}

@Composable
private fun AppLibraryPosterCard(
    tile: AppLibraryTileUi,
    onClick: () -> Unit,
) {
    val colors = DishTheme.colors
    val iconRes =
        when (tile.kind) {
            ScreenAppKind.DESKTOP -> R.drawable.ic_app_desktop
            ScreenAppKind.STEAM_BIG_PICTURE, ScreenAppKind.PLAYNITE, ScreenAppKind.OTHER -> R.drawable.ic_gamepad
        }
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            Modifier
                .fillMaxWidth()
                .aspectRatio(POSTER_ASPECT_RATIO)
                .clip(DishShape.card)
                .drawDishSurface(
                    shape = DishShape.card,
                    fillColor = colors.surface,
                    borderColor = if (tile.running) colors.primary else colors.outlineSubtle,
                    borderWidth = if (tile.running) 2.dp else 1.dp,
                ).clickable(onClick = onClick)
                .padding(DishSpace.s4),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(DishShape.control)
                    .background(colors.surfaceDim),
        ) {
            DishIcon(
                iconRes = iconRes,
                tint = if (tile.running) colors.primary else colors.mutedStrong,
                size = DishSize.glyphLg,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishText(
                text = tile.name,
                style = DishType.buttonLabel,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private const val POSTER_ASPECT_RATIO = 0.72f
