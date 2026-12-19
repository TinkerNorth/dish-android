// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import com.tinkernorth.dish.ui.theme.dishFloatingShadow

/**
 * Docked live session bar (S0-S9, D-62, D-75, D-80): surfaces active streaming status,
 * live microphone chip, quick Open mouse, OLED Dim, Float tile, and Background actions.
 * Compacts to a single-row 44–48 dp strip in `CompactHeight` and bounds any expanded multi-PC
 * list inside a scrollable container.
 */
@Composable
fun DishSessionBar(
    ui: DishSessionBarUi,
    micLiveLabel: String,
    openMouseLabel: String,
    dimLabel: String,
    onOpenMouse: (connectionId: String?) -> Unit,
    onDimNow: () -> Unit,
    onToggleMicMute: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    floatLabel: String = "",
    backgroundLabel: String = "",
    onFloatTile: () -> Unit = {},
    onKeepInBackground: () -> Unit = {},
) {
    if (!ui.visible) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    val multiPc = ui.entries.size > 1
    val outerPadding = if (compact) CompactBarPadding else RegularBarPadding
    val colors = DishTheme.colors
    val floatingShadow = dishFloatingShadow(colors)
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .shadow(
                    elevation = floatingShadow.offsetY,
                    shape = DishShape.floating,
                    clip = false,
                    ambientColor = floatingShadow.color,
                    spotColor = floatingShadow.color,
                ).drawDishSurface(
                    shape = DishShape.floating,
                    fillColor = colors.surfaceFloating,
                    borderColor = colors.outlineStrong,
                ).padding(outerPadding),
    ) {
        SessionBarHeaderRow(
            ui = ui,
            compact = compact,
            micLiveLabel = micLiveLabel,
            openMouseLabel = openMouseLabel,
            dimLabel = dimLabel,
            floatLabel = floatLabel,
            backgroundLabel = backgroundLabel,
            multiPc = multiPc,
            expanded = expanded,
            onExpandToggle = { expanded = !expanded },
            onOpenMouse = { onOpenMouse(ui.entries.firstOrNull()?.connectionId) },
            onDimNow = onDimNow,
            onFloatTile = onFloatTile,
            onKeepInBackground = onKeepInBackground,
            onToggleMicMute = onToggleMicMute,
        )
        if (multiPc && expanded) {
            DishDivider(
                color = colors.outlineSubtle,
                modifier = Modifier.padding(top = if (compact) DishSpace.s2 else DishSpace.s4, bottom = DishSpace.s2),
            )
            SessionEntriesList(
                entries = ui.entries,
                openMouseLabel = openMouseLabel,
                compact = compact,
                onOpenMouse = onOpenMouse,
            )
        }
    }
}

@Composable
private fun SessionBarHeaderRow(
    ui: DishSessionBarUi,
    compact: Boolean,
    micLiveLabel: String,
    openMouseLabel: String,
    dimLabel: String,
    floatLabel: String,
    backgroundLabel: String,
    multiPc: Boolean,
    expanded: Boolean,
    onExpandToggle: () -> Unit,
    onOpenMouse: () -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onKeepInBackground: () -> Unit,
    onToggleMicMute: () -> Unit,
) {
    if (compact) {
        CompactSessionBarRow(
            ui = ui,
            micLiveLabel = micLiveLabel,
            openMouseLabel = openMouseLabel,
            dimLabel = dimLabel,
            floatLabel = floatLabel,
            multiPc = multiPc,
            expanded = expanded,
            onExpandToggle = onExpandToggle,
            onOpenMouse = onOpenMouse,
            onDimNow = onDimNow,
            onFloatTile = onFloatTile,
            onToggleMicMute = onToggleMicMute,
        )
    } else {
        SessionBarPrimaryRow(
            ui = ui,
            micLiveLabel = micLiveLabel,
            openMouseLabel = openMouseLabel,
            dimLabel = dimLabel,
            floatLabel = floatLabel,
            backgroundLabel = backgroundLabel,
            multiPc = multiPc,
            expanded = expanded,
            onExpandToggle = onExpandToggle,
            onOpenMouse = onOpenMouse,
            onDimNow = onDimNow,
            onFloatTile = onFloatTile,
            onKeepInBackground = onKeepInBackground,
            onToggleMicMute = onToggleMicMute,
        )
    }
}

@Composable
private fun CompactSessionBarRow(
    ui: DishSessionBarUi,
    micLiveLabel: String,
    openMouseLabel: String,
    dimLabel: String,
    floatLabel: String,
    multiPc: Boolean,
    expanded: Boolean,
    onExpandToggle: () -> Unit,
    onOpenMouse: () -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onToggleMicMute: () -> Unit,
) {
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth().heightIn(min = COMPACT_ROW_MIN_HEIGHT),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.weight(1f).sessionBarExpandToggle(multiPc, expanded, onExpandToggle),
        ) {
            DishStatusDot(tone = DishTone.SUCCESS)
            DishText(
                text = ui.summaryText,
                style = DishType.caption,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (ui.micLive) MicLivePill(label = micLiveLabel, muted = ui.micMuted, onClick = onToggleMicMute)
        if (ui.canOpenMouse) {
            CompactSessionPillAction(label = openMouseLabel, iconRes = R.drawable.ic_mouse, filled = true, onClick = onOpenMouse)
        }
        if (ui.canFloatTile && floatLabel.isNotBlank()) {
            CompactSessionPillAction(label = floatLabel, iconRes = R.drawable.ic_float_tile, filled = false, onClick = onFloatTile)
        }
        if (ui.canDim) CompactSessionPillAction(label = dimLabel, iconRes = null, filled = false, onClick = onDimNow)
    }
}

@Composable
private fun CompactSessionPillAction(
    label: String,
    iconRes: Int?,
    filled: Boolean,
    onClick: () -> Unit,
) {
    val colors = DishTheme.colors
    val fill = if (filled) colors.primaryFill else colors.surfaceDim
    val tint = if (filled) colors.onPrimaryFill else colors.primary
    val ripple = remember(tint) { DishColorRipple(color = tint) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier =
            Modifier
                .dishMinTouchTarget()
                .dishFocusRing(shape = DishShape.pill, color = colors.primary)
                .clip(DishShape.pill)
                .drawDishSurface(shape = DishShape.pill, fillColor = fill)
                .clickable(
                    interactionSource = null,
                    indication = ripple,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = DishSpace.s4, vertical = DishSpace.s2),
    ) {
        if (iconRes != null) {
            DishIcon(
                iconRes = iconRes,
                tint = tint,
                size = DishSize.glyphSm,
            )
        }
        DishText(
            text = label,
            style = DishType.caption,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SessionBarPrimaryRow(
    ui: DishSessionBarUi,
    micLiveLabel: String,
    openMouseLabel: String,
    dimLabel: String,
    floatLabel: String,
    backgroundLabel: String,
    multiPc: Boolean,
    expanded: Boolean,
    onExpandToggle: () -> Unit,
    onOpenMouse: () -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onKeepInBackground: () -> Unit,
    onToggleMicMute: () -> Unit,
) {
    DishWrapRow(
        horizontalSpacing = DishSpace.s4,
        verticalSpacing = DishSpace.s3,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        SessionBarSummaryLabel(
            summaryText = ui.summaryText,
            detailText = ui.detailText,
            multiPc = multiPc,
            expanded = expanded,
            onExpandToggle = onExpandToggle,
        )
        if (ui.micLive) {
            MicLivePill(
                label = micLiveLabel,
                muted = ui.micMuted,
                onClick = onToggleMicMute,
            )
        }
        SessionBarActionButtons(
            ui = ui,
            openMouseLabel = openMouseLabel,
            dimLabel = dimLabel,
            floatLabel = floatLabel,
            backgroundLabel = backgroundLabel,
            onOpenMouse = onOpenMouse,
            onDimNow = onDimNow,
            onFloatTile = onFloatTile,
            onKeepInBackground = onKeepInBackground,
        )
    }
}

@Composable
private fun SessionBarSummaryLabel(
    summaryText: String,
    detailText: String,
    multiPc: Boolean,
    expanded: Boolean,
    onExpandToggle: () -> Unit,
) {
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.sessionBarExpandToggle(multiPc, expanded, onExpandToggle),
    ) {
        DishStatusDot(tone = DishTone.SUCCESS)
        Column {
            DishText(
                text = summaryText,
                style = DishType.detail,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detailText.isNotBlank()) {
                DishText(
                    text = detailText,
                    style = DishType.caption,
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SessionBarActionButtons(
    ui: DishSessionBarUi,
    openMouseLabel: String,
    dimLabel: String,
    floatLabel: String,
    backgroundLabel: String,
    onOpenMouse: () -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onKeepInBackground: () -> Unit,
) {
    if (ui.canOpenMouse) {
        DishTonalButton(
            text = openMouseLabel,
            onClick = onOpenMouse,
            iconRes = R.drawable.ic_mouse,
        )
    }
    if (ui.canFloatTile && floatLabel.isNotBlank()) {
        DishTextButton(
            text = floatLabel,
            onClick = onFloatTile,
            iconRes = R.drawable.ic_float_tile,
        )
    }
    if (ui.canKeepInBackground && backgroundLabel.isNotBlank()) {
        DishTextButton(
            text = backgroundLabel,
            onClick = onKeepInBackground,
            iconRes = R.drawable.ic_background,
        )
    }
    if (ui.canDim) {
        DishTextButton(
            text = dimLabel,
            onClick = onDimNow,
        )
    }
}

@Composable
private fun MicLivePill(
    label: String,
    muted: Boolean,
    onClick: () -> Unit,
) {
    val colors = DishTheme.colors
    val tint = if (muted) colors.muted else colors.micChipLive
    val fill = if (muted) colors.surfaceDim else colors.errorFill
    val ripple = remember(tint) { DishColorRipple(color = tint) }
    val haptics = LocalHapticFeedback.current
    val tooltipText = stringResource(id = if (muted) R.string.mic_action_unmute else R.string.mic_action_mute)
    DishTooltip(text = tooltipText) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
            modifier =
                Modifier
                    .dishMinTouchTarget()
                    .dishFocusRing(shape = DishShape.pill, color = colors.primary)
                    .clip(DishShape.pill)
                    .drawDishSurface(shape = DishShape.pill, fillColor = fill)
                    .clickable(
                        interactionSource = null,
                        indication = ripple,
                        role = Role.Button,
                        onClick = { haptics.dishInvokeWithHaptic(HapticFeedbackType.ContextClick, action = onClick) },
                    ).padding(horizontal = DishSpace.s4, vertical = DishSpace.s2),
        ) {
            DishIcon(
                iconRes = if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic,
                tint = tint,
                size = DishSize.glyphSm,
            )
            DishText(text = label, style = DishType.caption, color = tint)
        }
    }
}

@Composable
private fun SessionEntriesList(
    entries: DishList<DishSessionEntryUi>,
    openMouseLabel: String,
    compact: Boolean,
    onOpenMouse: (String) -> Unit,
) {
    val colors = DishTheme.colors
    val maxHeight = if (compact) COMPACT_EXPANDED_LIST_MAX_HEIGHT else REGULAR_EXPANDED_LIST_MAX_HEIGHT
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .verticalScroll(rememberScrollState()),
    ) {
        for (entry in entries) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    DishText(
                        text = entry.pcName,
                        style = DishType.detail,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    DishText(
                        text = entry.detail,
                        style = DishType.caption,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (entry.canOpenMouse) {
                    DishTextButton(
                        text = openMouseLabel,
                        onClick = { onOpenMouse(entry.connectionId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun Modifier.sessionBarExpandToggle(
    multiPc: Boolean,
    expanded: Boolean,
    onExpandToggle: () -> Unit,
): Modifier {
    if (!multiPc) return this
    val stateDesc =
        stringResource(
            id = if (expanded) R.string.session_bar_state_expanded else R.string.session_bar_state_collapsed,
        )
    return this
        .defaultMinSize(minHeight = DishSize.target)
        .dishFocusRing(shape = DishShape.control, color = DishTheme.colors.primary)
        .clip(DishShape.control)
        .semantics { stateDescription = stateDesc }
        .clickable(
            interactionSource = null,
            indication = LocalIndication.current,
            role = Role.Button,
            onClick = onExpandToggle,
        )
}

private val CompactBarPadding = PaddingValues(horizontal = DishSpace.s5, vertical = DishSpace.s2)
private val RegularBarPadding = PaddingValues(DishSpace.cardInsetDense)
private val COMPACT_ROW_MIN_HEIGHT = 36.dp
private val COMPACT_EXPANDED_LIST_MAX_HEIGHT = 120.dp
private val REGULAR_EXPANDED_LIST_MAX_HEIGHT = 220.dp
