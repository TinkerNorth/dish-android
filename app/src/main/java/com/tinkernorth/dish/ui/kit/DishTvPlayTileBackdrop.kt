// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishTheme

internal fun hasTvLaneArt(tile: DishPlayTileUi): Boolean {
    val hasAnyArt = tile.hasHeroArt || tile.hasArt
    return !tile.isAllApps && hasAnyArt && !tile.hostId.isNullOrBlank()
}

@Composable
internal fun resolveTvLaneTileBitmap(tile: DishPlayTileUi): ImageBitmap? {
    if (!hasTvLaneArt(tile)) return null
    val hostId = tile.hostId ?: return null
    val artVariant = if (tile.hasHeroArt) "hero" else "cover"
    val artEtag = if (tile.hasHeroArt) tile.heroEtag else tile.artEtag
    return LocalDishTileArtProvider.current?.invoke(hostId, tile.id, artVariant, artEtag)
}

@Composable
internal fun BoxScope.TvLaneAppTileBackdrop(
    tile: DishPlayTileUi,
    art: DishArtBitmap?,
    useFallbackArt: Boolean,
) {
    val colors = DishTheme.colors
    if (art != null) {
        DishAspectFramedArt(
            art = art,
            containerIsWide = true,
            scrimColor = colors.artScrim,
            topScrimColor = colors.artTopScrim,
        )
    } else if (useFallbackArt) {
        DishArtFallbackCard(
            appId = tile.id,
            title = tile.label,
            iconRes = tile.iconRes,
            isLauncher = !tile.isOpenName,
            isRunning = tile.running,
            modifier = Modifier.matchParentSize(),
        )
    }
}

@Composable
internal fun TvLaneRunningDot(modifier: Modifier = Modifier) {
    val dotColor = DishTheme.colors.success
    Spacer(
        modifier =
            modifier
                .padding(top = TV_LANE_DOT_INSET, end = TV_LANE_DOT_INSET)
                .size(TV_LANE_DOT_SIZE)
                .drawBehind { drawCircle(color = dotColor) },
    )
}

private val TV_LANE_DOT_SIZE = 10.dp
private val TV_LANE_DOT_INSET = 12.dp
