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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishColorRipple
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
    onLiveActionClick: (String) -> Unit = {},
    headerFocusRequester: FocusRequester? = null,
    tileFocusRequesterFor: ((index: Int, tileId: String) -> FocusRequester?)? = null,
    actionFocusRequester: FocusRequester? = null,
    onHeaderFocused: (() -> Unit)? = null,
    onTileFocused: ((index: Int, tileId: String) -> Unit)? = null,
    onActionFocused: (() -> Unit)? = null,
) {
    val colors = DishTheme.colors
    val hasBar = ui.fixAction != null || ui.stopAction != null || ui.liveActions.isNotEmpty()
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
            onLiveActionClick = onLiveActionClick,
            focusRequester = actionFocusRequester,
            onFocused = onActionFocused,
        )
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
            val labelModifier = if (tailMuted != null) Modifier.weight(1f, fill = false) else Modifier
            DishText(
                text = label,
                style = DishType.buttonLabel,
                color = wordsColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = labelModifier,
            )
        }
        if (tailMuted != null) {
            DishText(text = " · $tailMuted", style = DishType.buttonLabel, color = mutedColor, maxLines = 1)
        }
    }
}

@Composable
private fun TvLaneActionBar(
    ui: DishPlayCardUi,
    onStopClick: () -> Unit,
    onFixClick: () -> Unit,
    onLiveActionClick: (String) -> Unit,
    focusRequester: FocusRequester?,
    onFocused: (() -> Unit)?,
) {
    if (ui.fixAction == null && ui.liveActions.isNotEmpty()) {
        Spacer(modifier = Modifier.height(TV_BAR_TOP_GAP))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = TV_BAR_TARGET_HEIGHT),
        ) {
            ui.liveActions.forEachIndexed { index, liveAction ->
                val focusMod =
                    if (index == 0) {
                        Modifier
                            .maybeFocusRequester(focusRequester)
                            .onFocusChanged { notifyFocused(it, onFocused) }
                    } else {
                        Modifier
                    }
                DishActionButton(
                    action = DishActionUi(liveAction.label, filled = liveAction.filled, enabled = liveAction.enabled),
                    onClick = { onLiveActionClick(liveAction.id) },
                    modifier = focusMod,
                )
            }
        }
        return
    }
    val action = ui.fixAction ?: ui.stopAction ?: return
    val isFix = ui.fixAction != null
    val spokenDesc = if (isFix) ui.fixSpokenDescription else ui.stopSpokenDescription
    val onClick = if (isFix) onFixClick else onStopClick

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
                    .onFocusChanged { notifyFocused(it, onFocused) }
                    .semantics {
                        spokenDesc?.let { stateDescription = it }
                    },
        )
    }
}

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
private val TV_BAR_TOP_GAP = 16.dp
private val TV_BAR_TARGET_HEIGHT = 48.dp
