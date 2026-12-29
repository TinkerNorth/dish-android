// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishColors
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

private data class PlayTilePalette(
    val ground: Color,
    val text: Color,
    val glyph: Color,
    val bar: Color,
)

@Composable
internal fun DishPlayAppRow(
    tiles: DishList<DishPlayTileUi>,
    knownTileNames: DishList<String>,
    onTileClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val measurePolicy =
        remember(textMeasurer, knownTileNames) {
            PlayAppRowSwitchPolicy(
                textMeasurer = textMeasurer,
                knownTileNames = knownTileNames,
                captionStyle = DishType.caption,
            )
        }
    Layout(
        content = {
            DishPlayHorizontalTileRow(tiles = tiles, onTileClick = onTileClick)
            DishPlayStackedTileColumn(tiles = tiles, onTileClick = onTileClick)
        },
        modifier = modifier,
        measurePolicy = measurePolicy,
    )
}

@Composable
private fun DishPlayHorizontalTileRow(
    tiles: DishList<DishPlayTileUi>,
    onTileClick: (String) -> Unit,
) {
    val policy = remember { HorizontalThirdsRowPolicy }
    Layout(
        content = {
            tiles.forEach { tile ->
                DishPlayTileHorizontal(tile = tile, onClick = { onTileClick(tile.id) })
            }
        },
        measurePolicy = policy,
    )
}

@Composable
private fun DishPlayStackedTileColumn(
    tiles: DishList<DishPlayTileUi>,
    onTileClick: (String) -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(TILE_GAP),
        modifier = Modifier.fillMaxWidth(),
    ) {
        tiles.forEach { tile ->
            DishPlayTileStacked(tile = tile, onClick = { onTileClick(tile.id) })
        }
    }
}

@Composable
private fun DishPlayTileHorizontal(
    tile: DishPlayTileUi,
    onClick: () -> Unit,
) {
    val colors = DishTheme.colors
    val palette = playTilePalette(colors, tile)
    val artBitmap = resolveCoverTileBitmap(tile)
    val useFallbackArt = artBitmap == null && !tile.isAllApps && tile.isOpenName && tile.enabled
    val hasVisualBackdrop = artBitmap != null || useFallbackArt
    val labelColor = if (hasVisualBackdrop && tile.enabled) colors.artOnScrim else palette.text
    val ripple = remember(labelColor) { DishColorRipple(color = labelColor) }
    val selectedBar = if (tile.selected) Modifier.drawSelectedFootBar(palette.bar) else Modifier
    Box(
        modifier =
            Modifier
                .defaultMinSize(minHeight = TILE_MIN_HEIGHT)
                .dishFocusRing(shape = DishShape.tile, color = colors.primary)
                .clip(DishShape.tile)
                .drawDishSurface(shape = DishShape.tile, fillColor = palette.ground)
                .then(selectedBar)
                .clickable(interactionSource = null, indication = ripple, enabled = tile.enabled, role = Role.Button, onClick = onClick)
                .playTileSemantics(tile),
    ) {
        PlayTileHorizontalBackdrop(tile = tile, art = artBitmap?.let(::DishArtBitmap), useFallbackArt = useFallbackArt)
        PlayTileHorizontalContent(
            tile = tile,
            glyphColor = palette.glyph,
            labelColor = labelColor,
            hasVisualBackdrop = hasVisualBackdrop,
        )
        if (tile.running) {
            DishStatusDot(
                tone = DishTone.SUCCESS,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = DishSpace.s4, end = DishSpace.s4),
            )
        }
    }
}

@Composable
private fun DishPlayTileStacked(
    tile: DishPlayTileUi,
    onClick: () -> Unit,
) {
    val colors = DishTheme.colors
    val palette = playTilePalette(colors, tile)
    val artBitmap =
        if (!tile.isAllApps && tile.hasArt && !tile.hostId.isNullOrBlank()) {
            LocalDishTileArtProvider.current?.invoke(tile.hostId, tile.id, "cover", tile.artEtag)
        } else {
            null
        }
    val ripple = remember(palette.text) { DishColorRipple(color = palette.text) }
    val selectedBar = if (tile.selected) Modifier.drawSelectedLeadingBar(palette.bar) else Modifier
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DishSize.target)
                .dishFocusRing(shape = DishShape.tile, color = colors.primary)
                .clip(DishShape.tile)
                .drawDishSurface(shape = DishShape.tile, fillColor = palette.ground)
                .then(selectedBar)
                .clickable(interactionSource = null, indication = ripple, enabled = tile.enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = DishSpace.s6, vertical = DishSpace.s4)
                .playTileSemantics(tile),
    ) {
        if (artBitmap != null) {
            Image(
                bitmap = artBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(STACKED_THUMB_SIZE).clip(DishShape.chip),
            )
        } else if (!tile.isAllApps) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(STACKED_THUMB_SIZE).clip(DishShape.chip).background(colors.surface),
            ) {
                DishIcon(iconRes = tile.iconRes, tint = palette.glyph, size = TILE_GLYPH_SIZE)
            }
        } else {
            DishIcon(iconRes = tile.iconRes, tint = palette.glyph, size = TILE_GLYPH_SIZE)
        }
        DishText(
            text = tile.label,
            style = DishType.caption,
            color = palette.text,
            maxLines = MAX_TILE_NAME_LINES,
            overflow = if (tile.isOpenName) TextOverflow.Ellipsis else TextOverflow.Clip,
            modifier = Modifier.weight(1f),
        )
        if (tile.running) {
            DishStatusDot(tone = DishTone.SUCCESS)
        }
    }
}

private val STACKED_THUMB_SIZE = 40.dp

private fun playTilePalette(
    colors: DishColors,
    tile: DishPlayTileUi,
): PlayTilePalette {
    val chosen = tile.selected && tile.enabled
    return PlayTilePalette(
        ground =
            when {
                !tile.enabled -> colors.disabledFill
                chosen -> colors.primaryFill.compositeOver(colors.surfaceDim)
                else -> colors.surfaceDim
            },
        text =
            when {
                chosen -> colors.onPrimaryFill
                tile.enabled -> colors.onSurface
                else -> colors.disabled
            },
        glyph =
            when {
                chosen -> colors.onPrimaryFill
                tile.enabled -> colors.brandGlyph
                else -> colors.disabled
            },
        bar = if (chosen) colors.primary else colors.disabled,
    )
}

private fun Modifier.playTileSemantics(tile: DishPlayTileUi): Modifier =
    clearAndSetSemantics {
        contentDescription = tile.spokenLabel
        tile.spokenState?.let { stateDescription = it }
        selected = tile.selected
        if (!tile.enabled) disabled()
        traversalIndex = CARD_TRAVERSAL_PLAY_TILES
    }

private fun Modifier.drawSelectedFootBar(color: Color): Modifier =
    drawBehind {
        val barW = SELECTED_BAR_LENGTH.toPx()
        val barH = SELECTED_BAR_THICKNESS.toPx()
        val inset = SELECTED_BAR_INSET.toPx()
        val radius = barH / 2f
        drawRoundRect(
            color = color,
            topLeft = Offset(x = (size.width - barW) / 2f, y = size.height - inset - barH),
            size = Size(width = barW, height = barH),
            cornerRadius = CornerRadius(radius, radius),
        )
    }

/** Shared leading vertical selection bar (`3 × 24 dp` on phone). */
fun Modifier.drawSelectedLeadingBar(color: Color): Modifier =
    drawSelectedLeadingBar(color = color, thickness = SELECTED_BAR_THICKNESS, length = SELECTED_BAR_LENGTH)

private data class PlayAppRowSwitchPolicy(
    val textMeasurer: TextMeasurer,
    val knownTileNames: DishList<String>,
    val captionStyle: TextStyle,
) : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val gapPx = TILE_GAP.roundToPx()
        val padPx = TILE_HORIZONTAL_PAD.roundToPx()
        val thirdContentPx = ((constraints.maxWidth - 2 * gapPx) / PLAY_ROW_SLOTS - 2 * padPx).coerceAtLeast(1)
        val shouldStack = shouldStackPlayTileNames(textMeasurer, knownTileNames, captionStyle, thirdContentPx)
        val chosen = if (shouldStack) measurables[1].measure(constraints) else measurables[0].measure(constraints)
        return layout(chosen.width, chosen.height) { chosen.placeRelative(0, 0) }
    }
}

private fun shouldStackPlayTileNames(
    textMeasurer: TextMeasurer,
    knownTileNames: DishList<String>,
    style: TextStyle,
    tileTextRoomPx: Int,
): Boolean {
    for (name in knownTileNames) {
        val words = name.split(' ')
        for (word in words) {
            if (word.isEmpty()) continue
            val wordWidth = textMeasurer.measure(word, style = style, maxLines = 1).size.width
            if (wordWidth > tileTextRoomPx) return true
        }
        val measured =
            textMeasurer.measure(
                text = name,
                style = style,
                constraints = Constraints(maxWidth = tileTextRoomPx),
            )
        if (measured.lineCount > MAX_TILE_NAME_LINES) return true
    }
    return false
}

private object HorizontalThirdsRowPolicy : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        if (measurables.isEmpty()) return layout(constraints.minWidth, 0) {}
        val gapPx = TILE_GAP.roundToPx()
        val thirdPx = ((constraints.maxWidth - 2 * gapPx) / PLAY_ROW_SLOTS).coerceAtLeast(1)
        val minHeightPx = TILE_MIN_HEIGHT.roundToPx()
        val intrinsicHeight = measurables.maxOf { it.maxIntrinsicHeight(thirdPx) }
        val rowHeight = maxOf(minHeightPx, intrinsicHeight)
        val childConstraints = Constraints.fixed(width = thirdPx, height = rowHeight)
        val placeables = measurables.map { it.measure(childConstraints) }
        return layout(constraints.maxWidth, rowHeight) {
            var x = 0
            placeables.forEach { placeable ->
                placeable.placeRelative(x = x, y = 0)
                x += thirdPx + gapPx
            }
        }
    }
}

private val TILE_GAP = 8.dp
private val TILE_HORIZONTAL_PAD = 3.dp
private val TILE_MIN_HEIGHT = 64.dp
private val TILE_GLYPH_SIZE = 24.dp
private val SELECTED_BAR_LENGTH = 24.dp
private val SELECTED_BAR_THICKNESS = 3.dp
private val SELECTED_BAR_INSET = 3.dp
private const val PLAY_ROW_SLOTS = 3
internal const val MAX_TILE_NAME_LINES = 2
private const val CARD_TRAVERSAL_PLAY_TILES = 1f
