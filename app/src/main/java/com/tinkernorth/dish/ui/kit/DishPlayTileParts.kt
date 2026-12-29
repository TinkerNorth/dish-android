// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun resolveCoverTileBitmap(tile: DishPlayTileUi): ImageBitmap? =
    if (!tile.isAllApps && tile.hasArt && !tile.hostId.isNullOrBlank()) {
        LocalDishTileArtProvider.current?.invoke(tile.hostId, tile.id, "cover", tile.artEtag)
    } else {
        null
    }

@Composable
internal fun BoxScope.PlayTileHorizontalBackdrop(
    tile: DishPlayTileUi,
    art: DishArtBitmap?,
    useFallbackArt: Boolean,
) {
    val colors = DishTheme.colors
    if (art != null) {
        DishAspectFramedArt(
            art = art,
            containerIsWide = false,
            scrimColor = colors.artScrim,
            topScrimColor = colors.artTopScrim,
        )
    } else if (useFallbackArt) {
        DishArtFallbackCard(
            appId = tile.id,
            title = tile.label,
            iconRes = tile.iconRes,
            isLauncher = false,
            isRunning = tile.running,
            modifier = Modifier.matchParentSize(),
        )
    }
}

@Composable
internal fun PlayTileHorizontalContent(
    tile: DishPlayTileUi,
    glyphColor: Color,
    labelColor: Color,
    hasVisualBackdrop: Boolean,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = PART_TILE_HORIZONTAL_PAD, vertical = PART_TILE_TOP_PAD),
    ) {
        if (!hasVisualBackdrop) {
            DishIcon(iconRes = tile.iconRes, tint = glyphColor, size = PART_TILE_GLYPH_SIZE)
            Spacer(modifier = Modifier.height(DishSpace.s2))
        } else {
            Spacer(modifier = Modifier.height(PART_TILE_GLYPH_SIZE + DishSpace.s2))
        }
        DishText(
            text = tile.label,
            style = PartCenteredCaptionStyle,
            color = labelColor,
            maxLines = MAX_TILE_NAME_LINES,
            overflow = if (tile.isOpenName) TextOverflow.Ellipsis else TextOverflow.Clip,
        )
    }
}

private val PartCenteredCaptionStyle = DishType.caption.copy(textAlign = TextAlign.Center)
private val PART_TILE_HORIZONTAL_PAD = 3.dp
private val PART_TILE_TOP_PAD = 10.dp
private val PART_TILE_GLYPH_SIZE = 24.dp
