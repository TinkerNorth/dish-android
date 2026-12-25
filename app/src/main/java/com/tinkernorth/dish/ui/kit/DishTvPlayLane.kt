// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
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
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
 * TV Play lane (`D-92`, `dish-design/renderers/androidtv.py`):
 * - `surface` card, `1 dp` `outline`, `12 dp` radius, `24 dp` inset (`16 dp` bottom with action bar).
 * - Focusable PC header (exterior ring `8 dp` H / `4 dp` V, never scales, no chevron).
 * - Status row (`56 dp` min; warning/error band bleeds `8 dp` horizontally inside the lane).
 * - Up to 4 `160 × 90 dp` (16:9) app tiles with `28 dp` gap, `40 dp` glyph, `titleMedium` name,
 *   `10 dp` running dot, `40 × 4 dp` selected foot bar, and `1.1x` focus scale + exterior ring.
 *   Disabled tiles stay focusable so D-pad and TalkBack explain why.
 * - Or a muted single-line explanation (`noAppsLine`) when the PC never told this TV its apps.
 * - Action bar at start edge (`Stop` or fix at natural width, `1.1x` focus scale + exterior ring).
 */
@Composable
fun DishTvPlayLane(
    ui: DishPlayCardUi,
    onOpenDetail: () -> Unit,
    onTileClick: (String) -> Unit,
    onStopClick: () -> Unit,
    onFixClick: () -> Unit,
    modifier: Modifier = Modifier,
    headerFocusRequester: FocusRequester? = null,
    tileFocusRequesterFor: ((index: Int, tileId: String) -> FocusRequester?)? = null,
    actionFocusRequester: FocusRequester? = null,
    onHeaderFocused: (() -> Unit)? = null,
    onTileFocused: ((index: Int, tileId: String) -> Unit)? = null,
    onActionFocused: ((label: String) -> Unit)? = null,
) {
    val colors = DishTheme.colors
    val hasBar = ui.fixAction != null || ui.stopAction != null
    val bottomPadding = if (hasBar) TV_LANE_BOTTOM_WITH_BAR else TV_LANE_INSET

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .drawDishSurface(
                    shape = DishShape.card,
                    fillColor = colors.surface,
                    borderColor = colors.outline,
                    borderWidth = 1.dp,
                ).padding(
                    start = TV_LANE_INSET,
                    top = TV_LANE_INSET,
                    end = TV_LANE_INSET,
                    bottom = bottomPadding,
                ).semantics { isTraversalGroup = true },
    ) {
        TvLaneHeaderRow(
            ui = ui,
            onClick = onOpenDetail,
            focusRequester = headerFocusRequester,
            onFocused = onHeaderFocused,
        )
        TvLaneStatusRow(
            status = ui.status,
            prefix = ui.statusPrefix,
            deviceName = ui.statusDeviceName,
            tailMuted = ui.statusTailMuted,
        )
        if (ui.tiles.isNotEmpty()) {
            TvLaneAppRow(
                tiles = ui.tiles,
                onTileClick = onTileClick,
                tileFocusRequesterFor = tileFocusRequesterFor,
                onTileFocused = onTileFocused,
            )
        } else if (!ui.noAppsLine.isNullOrBlank()) {
            DishText(
                text = ui.noAppsLine,
                style = DishType.detail,
                color = colors.muted,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        TvLaneActionBar(
            ui = ui,
            onStopClick = onStopClick,
            onFixClick = onFixClick,
            focusRequester = actionFocusRequester,
            onFocused = onActionFocused,
        )
    }
}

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
                ).padding(TV_LANE_INSET),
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
            modifier = Modifier.defaultMinSize(minHeight = TV_BAR_TARGET_HEIGHT),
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
private fun TvLaneHeaderRow(
    ui: DishPlayCardUi,
    onClick: () -> Unit,
    focusRequester: FocusRequester?,
    onFocused: (() -> Unit)?,
) {
    val colors = DishTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val ripple = remember(colors.onSurface) { DishColorRipple(color = colors.onSurface) }
    val iconTint = if (ui.glyphRes == R.drawable.ic_satellite_off) colors.muted else colors.brandGlyph

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TV_HEADER_GAP),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = TV_HEADER_MIN_HEIGHT)
                .maybeFocusRequester(focusRequester)
                .onFocusChanged { notifyFocused(it, onFocused) }
                .dishTvFocusVisual(
                    interactionSource = interactionSource,
                    cornerRadius = TV_HEADER_RING_INNER_RADIUS,
                    scaleOnFocus = false,
                    outsetX = TV_HEADER_RING_OUTSET_X,
                    outsetY = TV_HEADER_RING_OUTSET_Y,
                    ringCornerRadius = TV_HEADER_RING_CORNER_RADIUS,
                ).clip(TvHeaderShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple,
                    role = Role.Button,
                    onClick = onClick,
                ).clearAndSetSemantics {
                    contentDescription = ui.spokenCardLabel
                },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .size(TV_HEADER_TILE_SIZE)
                    .drawDishSurface(shape = DishShape.tile, fillColor = colors.surfaceDim),
        ) {
            DishIcon(
                iconRes = ui.glyphRes,
                tint = iconTint,
                size = TV_HEADER_GLYPH_SIZE,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            DishText(
                text = ui.name,
                style = DishType.heading,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TvLaneDetailRow(kindLabel = ui.kindLabel, address = ui.address)
        }
    }
}

@Composable
private fun TvLaneDetailRow(
    kindLabel: String,
    address: String?,
) {
    val muted = DishTheme.colors.muted
    if (address.isNullOrBlank()) {
        DishText(text = kindLabel, style = DishType.detail, color = muted, maxLines = 1)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        DishText(text = "$kindLabel · ", style = DishType.detail, color = muted, maxLines = 1)
        DishText(
            text = address,
            style = DishType.mono,
            color = muted,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun TvLaneStatusRow(
    status: DishStatusUi,
    prefix: String?,
    deviceName: String?,
    tailMuted: String?,
) {
    val colors = DishTheme.colors
    val bandFill = if (status.banded) status.tone.fill(colors) else Color.Transparent
    val wordsColor = if (status.banded) colors.onSurface else status.tone.foreground(colors)
    val bandModifier =
        if (status.banded) {
            Modifier.drawBehind {
                val bleedPx = TV_STATUS_BAND_BLEED.toPx()
                val vPadPx = TV_STATUS_BAND_VPAD.toPx()
                val radPx = TV_STATUS_BAND_RADIUS.toPx()
                drawRoundRect(
                    color = bandFill,
                    topLeft = Offset(x = -bleedPx, y = vPadPx),
                    size = Size(width = size.width + bleedPx * 2f, height = (size.height - vPadPx * 2f).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius(radPx, radPx),
                )
            }
        } else {
            Modifier
        }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TV_STATUS_MARK_GAP),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = TV_STATUS_MIN_HEIGHT)
                .then(bandModifier),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.width(TV_STATUS_MARK_WIDTH)) {
            DishStatusMark(mark = status.mark, tone = status.tone)
        }
        TvLaneStatusWords(
            label = status.label,
            prefix = prefix,
            deviceName = deviceName,
            tailMuted = tailMuted,
            wordsColor = wordsColor,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TvLaneStatusWords(
    label: String,
    prefix: String?,
    deviceName: String?,
    tailMuted: String?,
    wordsColor: Color,
    modifier: Modifier = Modifier,
) {
    val mutedColor = DishTheme.colors.muted
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        if (prefix != null && deviceName != null) {
            DishText(text = "$prefix ", style = DishType.buttonLabel, color = wordsColor, maxLines = 1)
            DishText(
                text = deviceName,
                style = DishType.buttonLabel,
                color = wordsColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        } else {
            DishText(text = label, style = DishType.buttonLabel, color = wordsColor, maxLines = 2)
        }
        if (tailMuted != null) {
            DishText(text = " · $tailMuted", style = DishType.buttonLabel, color = mutedColor, maxLines = 1)
        }
    }
}

@Composable
private fun TvLaneAppRow(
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
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = TV_TILE_PAD_H, vertical = TV_TILE_PAD_TOP),
        ) {
            DishIcon(iconRes = tile.iconRes, tint = palette.glyph, size = TV_TILE_GLYPH_SIZE)
            Spacer(modifier = Modifier.height(TV_TILE_GLYPH_GAP))
            DishText(
                text = tile.label,
                style = CenteredHeadingStyle,
                color = palette.text,
                maxLines = if (tile.isOpenName) MAX_TILE_NAME_LINES else Int.MAX_VALUE,
                overflow = if (tile.isOpenName) TextOverflow.Ellipsis else TextOverflow.Clip,
            )
        }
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
private fun TvLaneActionBar(
    ui: DishPlayCardUi,
    onStopClick: () -> Unit,
    onFixClick: () -> Unit,
    focusRequester: FocusRequester?,
    onFocused: ((String) -> Unit)?,
) {
    val action = ui.fixAction ?: ui.stopAction ?: return
    val isFix = ui.fixAction != null
    val spokenDesc = if (isFix) ui.fixSpokenDescription else ui.stopSpokenDescription
    val onClick = if (isFix) onFixClick else onStopClick
    val label = action.label

    Spacer(modifier = Modifier.height(TV_BAR_TOP_GAP))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = TV_BAR_TARGET_HEIGHT),
    ) {
        DishActionButton(
            action = action,
            onClick = onClick,
            modifier =
                Modifier
                    .maybeFocusRequester(focusRequester)
                    .onFocusChanged { notifyFocusedWithLabel(it, label, onFocused) }
                    .semantics {
                        spokenDesc?.let { stateDescription = it }
                    },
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

private fun Modifier.maybeFocusRequester(requester: FocusRequester?): Modifier =
    if (requester != null) this.focusRequester(requester) else this

private fun notifyFocused(
    state: FocusState,
    onFocused: (() -> Unit)?,
) {
    if (state.isFocused) onFocused?.invoke()
}

private fun notifyFocusedWithLabel(
    state: FocusState,
    label: String,
    onFocused: ((String) -> Unit)?,
) {
    if (state.isFocused) onFocused?.invoke(label)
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
private val TvHeaderShape = RoundedCornerShape(8.dp)

private val TV_LANE_INSET = 24.dp
private val TV_LANE_BOTTOM_WITH_BAR = 16.dp
private val TV_HEADER_MIN_HEIGHT = 48.dp
private val TV_HEADER_TILE_SIZE = 40.dp
private val TV_HEADER_GLYPH_SIZE = 24.dp
private val TV_HEADER_GAP = 16.dp
private val TV_HEADER_RING_OUTSET_X = 8.dp
private val TV_HEADER_RING_OUTSET_Y = 4.dp
private val TV_HEADER_RING_INNER_RADIUS = 8.dp
private val TV_HEADER_RING_CORNER_RADIUS = 12.dp
private val TV_STATUS_MIN_HEIGHT = 56.dp
private val TV_STATUS_MARK_WIDTH = 20.dp
private val TV_STATUS_MARK_GAP = 8.dp
private val TV_STATUS_BAND_BLEED = 8.dp
private val TV_STATUS_BAND_VPAD = 8.dp
private val TV_STATUS_BAND_RADIUS = 10.dp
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
private val TV_BAR_TOP_GAP = 16.dp
private val TV_BAR_TARGET_HEIGHT = 48.dp
private val TV_EMPTY_CARD_MIN_HEIGHT = 232.dp
private val TV_EMPTY_TILE_SIZE = 56.dp
private val TV_EMPTY_GLYPH_SIZE = 32.dp
private val TV_EMPTY_GAP_LG = 16.dp
private val TV_EMPTY_GAP_SM = 4.dp
private const val TV_ROW_SLOTS = 4
