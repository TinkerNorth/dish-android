// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishColors
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Empty TV Home card (`A0`, `dish-design/renderers/androidtv.py#empty_card`):
 * `232 dp` min height, centered `56 × 56 dp` radius `14 dp` tile with `32 dp` `ic_tv`,
 * `Nothing to play yet`, `Pair a PC to play it on this TV.`, and filled `Add a connection`.
 */
@Composable
fun DishTvEmptyHomeCard(
    onAddConnection: () -> Unit,
    modifier: Modifier = Modifier,
    actionFocusRequester: FocusRequester? = null,
    onActionFocused: (() -> Unit)? = null,
) {
    val colors = DishTheme.colors
    val buttonModifier =
        Modifier
            .maybeFocusRequester(actionFocusRequester)
            .onFocusChanged { notifyFocused(it, onActionFocused) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = TV_EMPTY_CARD_MIN_HEIGHT)
                .drawDishSurface(
                    shape = DishShape.card,
                    fillColor = colors.surface,
                    borderColor = colors.outline,
                    borderWidth = 1.dp,
                ).padding(TV_EMPTY_CARD_INSET),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .size(TV_EMPTY_TILE_SIZE)
                    .drawDishSurface(shape = TvEmptyTileShape, fillColor = colors.surfaceDim),
        ) {
            DishIcon(
                iconRes = R.drawable.ic_tv,
                tint = colors.brandGlyph,
                size = TV_EMPTY_GLYPH_SIZE,
            )
        }
        Spacer(modifier = Modifier.height(TV_EMPTY_GAP_LG))
        DishText(
            text = stringResource(id = R.string.dish_nothing_to_play_yet),
            style = CenteredHeadingStyle,
            color = colors.onSurface,
        )
        Spacer(modifier = Modifier.height(TV_EMPTY_GAP_SM))
        DishText(
            text = stringResource(id = R.string.dish_pair_a_pc_to_play_it_on_this_tv),
            style = CenteredDetailStyle,
            color = colors.muted,
        )
        Spacer(modifier = Modifier.height(TV_EMPTY_GAP_LG))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.defaultMinSize(minHeight = TV_EMPTY_BAR_TARGET_HEIGHT),
        ) {
            DishPrimaryButton(
                text = stringResource(id = R.string.dish_add_a_connection),
                onClick = onAddConnection,
                modifier = buttonModifier,
            )
        }
    }
}

@Composable
internal fun TvLaneAppRow(
    tiles: DishList<DishPlayTileUi>,
    onTileClick: (String) -> Unit,
    tileFocusRequesterFor: ((index: Int, tileId: String) -> FocusRequester?)?,
    onTileFocused: ((index: Int, tileId: String) -> Unit)?,
) {
    val policy = remember { TvAppRowMeasurePolicy }
    Layout(
        content = {
            tiles.forEachIndexed { index, tile ->
                TvLaneAppTile(
                    tile = tile,
                    onClick = { onTileClick(tile.id) },
                    focusRequester = tileFocusRequesterFor?.invoke(index, tile.id),
                    onFocused = { onTileFocused?.invoke(index, tile.id) },
                )
            }
        },
        measurePolicy = policy,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun TvLaneAppTile(
    tile: DishPlayTileUi,
    onClick: () -> Unit,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
) {
    val colors = DishTheme.colors
    val palette = tvTilePalette(colors, tile)
    val artBitmap =
        if (!tile.isAllApps && tile.hasArt && !tile.hostId.isNullOrBlank()) {
            LocalDishTileArtProvider.current?.invoke(tile.hostId, tile.id, tile.artEtag)
        } else {
            null
        }
    val interactionSource = remember { MutableInteractionSource() }
    val ripple = remember(palette.text, tile.enabled) { if (tile.enabled) DishColorRipple(color = palette.text) else null }
    val selectedBar = if (tile.selected) Modifier.drawTvSelectedFootBar(palette.bar) else Modifier

    Box(
        modifier =
            Modifier
                .defaultMinSize(minHeight = TV_TILE_MIN_HEIGHT)
                .maybeFocusRequester(focusRequester)
                .onFocusChanged { notifyFocused(it, onFocused) }
                .dishTvFocusVisual(
                    interactionSource = interactionSource,
                    cornerRadius = TV_TILE_CORNER_RADIUS,
                    scaleOnFocus = true,
                ).clip(TvTileShape)
                .drawDishSurface(shape = TvTileShape, fillColor = palette.ground)
                .then(selectedBar)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple,
                    enabled = true,
                    role = Role.Button,
                    onClick = { invokeIfEnabled(tile.enabled, onClick) },
                ).clearAndSetSemantics {
                    contentDescription = tile.spokenLabel
                    tile.spokenState?.let { stateDescription = it }
                    selected = tile.selected
                    if (!tile.enabled) disabled()
                },
    ) {
        if (artBitmap != null) {
            DishPlayTileArtBackdrop(art = DishArtBitmap(artBitmap), scrimColor = colors.artScrim)
        }
        TvLaneAppTileContent(
            tile = tile,
            palette = palette,
            hasArtBackdrop = artBitmap != null,
        )
        if (tile.running) {
            val dotColor = colors.success
            Spacer(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = TV_TILE_DOT_INSET, end = TV_TILE_DOT_INSET)
                        .size(TV_TILE_DOT_SIZE)
                        .drawBehind { drawCircle(color = dotColor) },
            )
        }
    }
}

@Composable
internal fun androidx.compose.foundation.layout.BoxScope.DishPlayTileArtBackdrop(
    art: DishArtBitmap,
    scrimColor: Color,
) {
    Image(
        bitmap = art.bitmap,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.matchParentSize(),
    )
    Box(
        modifier =
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(scrimColor.copy(alpha = 0.25f), scrimColor),
                    ),
                ),
    )
}

@Composable
private fun TvLaneAppTileContent(
    tile: DishPlayTileUi,
    palette: TvTilePalette,
    hasArtBackdrop: Boolean = false,
) {
    val labelColor = if (hasArtBackdrop && tile.enabled) DishTheme.colors.artOnScrim else palette.text
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = TV_TILE_PAD_H, vertical = TV_TILE_PAD_TOP),
    ) {
        if (!hasArtBackdrop) {
            DishIcon(iconRes = tile.iconRes, tint = palette.glyph, size = TV_TILE_GLYPH_SIZE)
            Spacer(modifier = Modifier.height(TV_TILE_GLYPH_GAP))
        } else {
            Spacer(modifier = Modifier.height(TV_TILE_GLYPH_SIZE + TV_TILE_GLYPH_GAP))
        }
        DishText(
            text = tile.label,
            style = CenteredHeadingStyle,
            color = labelColor,
            maxLines = if (tile.isOpenName) MAX_TILE_NAME_LINES else Int.MAX_VALUE,
            overflow = if (tile.isOpenName) TextOverflow.Ellipsis else TextOverflow.Clip,
        )
    }
}

private data class TvTilePalette(
    val ground: Color,
    val text: Color,
    val glyph: Color,
    val bar: Color,
)

private fun tvTilePalette(
    colors: DishColors,
    tile: DishPlayTileUi,
): TvTilePalette {
    val chosen = tile.selected && tile.enabled
    return TvTilePalette(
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

private fun Modifier.drawTvSelectedFootBar(color: Color): Modifier =
    drawBehind {
        val barW = TV_SELECTED_BAR_W.toPx()
        val barH = TV_SELECTED_BAR_H.toPx()
        val inset = TV_SELECTED_BAR_INSET.toPx()
        val radius = barH / 2f
        drawRoundRect(
            color = color,
            topLeft = Offset(x = (size.width - barW) / 2f, y = size.height - inset - barH),
            size = Size(width = barW, height = barH),
            cornerRadius = CornerRadius(radius, radius),
        )
    }

internal fun Modifier.maybeFocusRequester(requester: FocusRequester?): Modifier =
    if (requester != null) this.focusRequester(requester) else this

internal fun notifyFocused(
    state: FocusState,
    onFocused: (() -> Unit)?,
) {
    if (state.isFocused) onFocused?.invoke()
}

private fun invokeIfEnabled(
    enabled: Boolean,
    action: () -> Unit,
) {
    if (enabled) action()
}

private object TvAppRowMeasurePolicy : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        if (measurables.isEmpty()) return layout(constraints.minWidth, 0) {}
        val gapPx = TV_TILE_GAP.roundToPx()
        val nominalWidthPx = TV_TILE_WIDTH.roundToPx()
        val maxFitWidthPx = ((constraints.maxWidth - (TV_ROW_SLOTS - 1) * gapPx) / TV_ROW_SLOTS).coerceAtLeast(1)
        val tileWidthPx = minOf(nominalWidthPx, maxFitWidthPx)
        val minHeightPx = TV_TILE_MIN_HEIGHT.roundToPx()
        val intrinsicHeight = measurables.maxOf { it.maxIntrinsicHeight(tileWidthPx) }
        val rowHeight = maxOf(minHeightPx, intrinsicHeight)
        val childConstraints = Constraints.fixed(width = tileWidthPx, height = rowHeight)
        val placeables = measurables.map { it.measure(childConstraints) }
        return layout(constraints.maxWidth, rowHeight) {
            var x = 0
            placeables.forEach { placeable ->
                placeable.placeRelative(x = x, y = 0)
                x += tileWidthPx + gapPx
            }
        }
    }
}

private val CenteredHeadingStyle = DishType.heading.copy(textAlign = TextAlign.Center)
private val CenteredDetailStyle = DishType.detail.copy(textAlign = TextAlign.Center)
private val TvTileShape = RoundedCornerShape(12.dp)
private val TvEmptyTileShape = RoundedCornerShape(14.dp)

private val TV_EMPTY_CARD_INSET = 24.dp
private val TV_EMPTY_BAR_TARGET_HEIGHT = 48.dp
private val TV_TILE_WIDTH = 160.dp
private val TV_TILE_MIN_HEIGHT = 90.dp
private val TV_TILE_GAP = 28.dp
private val TV_TILE_PAD_H = 8.dp
private val TV_TILE_PAD_TOP = 9.dp
private val TV_TILE_GLYPH_SIZE = 40.dp
private val TV_TILE_GLYPH_GAP = 8.dp
private val TV_TILE_DOT_SIZE = 10.dp
private val TV_TILE_DOT_INSET = 12.dp
private val TV_TILE_CORNER_RADIUS = 12.dp
private val TV_SELECTED_BAR_W = 40.dp
private val TV_SELECTED_BAR_H = 4.dp
private val TV_SELECTED_BAR_INSET = 3.dp
private val TV_EMPTY_CARD_MIN_HEIGHT = 232.dp
private val TV_EMPTY_TILE_SIZE = 56.dp
private val TV_EMPTY_GLYPH_SIZE = 32.dp
private val TV_EMPTY_GAP_LG = 16.dp
private val TV_EMPTY_GAP_SM = 4.dp
private const val TV_ROW_SLOTS = 4
