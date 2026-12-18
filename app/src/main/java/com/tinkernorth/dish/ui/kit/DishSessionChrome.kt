// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishShadows
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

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
    val floatingElevation = DishShadows.floatingDark.offsetY
    val borderColor = DishTheme.colors.outlineStrong
    val border = remember(borderColor) { BorderStroke(1.dp, borderColor) }
    Surface(
        shape = DishShape.floating,
        color = DishTheme.colors.surfaceFloating,
        border = border,
        shadowElevation = floatingElevation,
        tonalElevation = 0.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(outerPadding)) {
            SessionBarHeaderRow(
                ui = ui,
                compact = compact,
                micLiveLabel = micLiveLabel,
                openMouseLabel = openMouseLabel,
                dimLabel = dimLabel,
                floatLabel = floatLabel,
                backgroundLabel = backgroundLabel,
                multiPc = multiPc,
                onExpandToggle = { expanded = !expanded },
                onOpenMouse = { onOpenMouse(ui.entries.firstOrNull()?.connectionId) },
                onDimNow = onDimNow,
                onFloatTile = onFloatTile,
                onKeepInBackground = onKeepInBackground,
                onToggleMicMute = onToggleMicMute,
            )
            if (multiPc && expanded) {
                Spacer(modifier = Modifier.height(if (compact) DishSpace.s2 else DishSpace.s4))
                HorizontalDivider(color = DishTheme.colors.outlineSubtle)
                Spacer(modifier = Modifier.height(DishSpace.s2))
                SessionEntriesList(
                    entries = ui.entries,
                    openMouseLabel = openMouseLabel,
                    compact = compact,
                    onOpenMouse = onOpenMouse,
                )
            }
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
    onExpandToggle: () -> Unit,
    onOpenMouse: () -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onToggleMicMute: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth().heightIn(min = COMPACT_ROW_MIN_HEIGHT),
    ) {
        val summaryModifier =
            if (multiPc) {
                Modifier.weight(1f).defaultMinSize(minHeight = DishSize.target).clickable(role = Role.Button, onClick = onExpandToggle)
            } else {
                Modifier.weight(1f)
            }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = summaryModifier,
        ) {
            DishStatusDot(tone = DishTone.SUCCESS)
            Text(
                text = ui.summaryText,
                style = DishType.caption,
                color = DishTheme.colors.onSurface,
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
    val fill = if (filled) DishTheme.colors.primaryFill else DishTheme.colors.surfaceDim
    val tint = if (filled) DishTheme.colors.onPrimaryFill else DishTheme.colors.primary
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .defaultMinSize(minWidth = DishSize.target, minHeight = DishSize.target)
                .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
            modifier =
                Modifier
                    .clip(DishShape.pill)
                    .background(fill)
                    .padding(horizontal = DishSpace.s4, vertical = DishSpace.s2),
        ) {
            if (iconRes != null) {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(DishSize.glyphSm),
                )
            }
            Text(
                text = label,
                style = DishType.caption,
                color = tint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
    onExpandToggle: () -> Unit,
    onOpenMouse: () -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onKeepInBackground: () -> Unit,
    onToggleMicMute: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier =
                if (multiPc) {
                    Modifier
                        .defaultMinSize(minHeight = DishSize.target)
                        .clickable(role = Role.Button, onClick = onExpandToggle)
                } else {
                    Modifier
                },
        ) {
            DishStatusDot(tone = DishTone.SUCCESS)
            Column {
                Text(
                    text = ui.summaryText,
                    style = DishType.detail,
                    color = DishTheme.colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (ui.detailText.isNotBlank()) {
                    Text(
                        text = ui.detailText,
                        style = DishType.caption,
                        color = DishTheme.colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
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
        TextButton(onClick = onFloatTile) {
            Icon(
                painter = painterResource(id = R.drawable.ic_float_tile),
                contentDescription = null,
                tint = DishTheme.colors.primary,
                modifier = Modifier.size(DishSize.glyphSm),
            )
            Text(text = floatLabel, color = DishTheme.colors.primary, modifier = Modifier.padding(start = DishSpace.s2))
        }
    }
    if (ui.canKeepInBackground && backgroundLabel.isNotBlank()) {
        TextButton(onClick = onKeepInBackground) {
            Icon(
                painter = painterResource(id = R.drawable.ic_background),
                contentDescription = null,
                tint = DishTheme.colors.primary,
                modifier = Modifier.size(DishSize.glyphSm),
            )
            Text(text = backgroundLabel, color = DishTheme.colors.primary, modifier = Modifier.padding(start = DishSpace.s2))
        }
    }
    if (ui.canDim) {
        TextButton(onClick = onDimNow) {
            Text(text = dimLabel, color = DishTheme.colors.primary)
        }
    }
}

@Composable
private fun MicLivePill(
    label: String,
    muted: Boolean,
    onClick: () -> Unit,
) {
    val tint = if (muted) DishTheme.colors.muted else DishTheme.colors.micChipLive
    val fill = if (muted) DishTheme.colors.surfaceDim else DishTheme.colors.errorFill
    val haptics = LocalHapticFeedback.current
    val tooltipText = stringResource(id = if (muted) R.string.mic_action_unmute else R.string.mic_action_mute)
    DishTooltip(text = tooltipText) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .defaultMinSize(minWidth = DishSize.target, minHeight = DishSize.target)
                    .clickable(
                        role = Role.Button,
                        onClick = { haptics.dishInvokeWithHaptic(HapticFeedbackType.ContextClick, action = onClick) },
                    ),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
                modifier =
                    Modifier
                        .clip(DishShape.pill)
                        .background(fill)
                        .padding(horizontal = DishSpace.s4, vertical = DishSpace.s2),
            ) {
                Icon(
                    painter = painterResource(id = if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic),
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(DishSize.glyphSm),
                )
                Text(text = label, style = DishType.caption, color = tint)
            }
        }
    }
}

@Composable
private fun SessionEntriesList(
    entries: List<DishSessionEntryUi>,
    openMouseLabel: String,
    compact: Boolean,
    onOpenMouse: (String) -> Unit,
) {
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
                    Text(
                        text = entry.pcName,
                        style = DishType.detail,
                        color = DishTheme.colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = entry.detail,
                        style = DishType.caption,
                        color = DishTheme.colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (entry.canOpenMouse) {
                    TextButton(onClick = { onOpenMouse(entry.connectionId) }) {
                        Text(text = openMouseLabel, color = DishTheme.colors.primary)
                    }
                }
            }
        }
    }
}

/**
 * Update notice chip (GitHub flavor only; store flavors never supply a visible [DishUpdateChipUi]).
 * In `CompactHeight`, folds into a slim single-row header pill (`compact = true`) so it consumes
 * zero non-scrolling docked vertical chrome (D-080 Law 2).
 */
@Composable
fun DishUpdateChip(
    ui: DishUpdateChipUi?,
    dismissDescription: String,
    onOpenUpdate: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (ui == null || !ui.visible) return
    if (compact) {
        CompactUpdatePill(
            ui = ui,
            dismissDescription = dismissDescription,
            onOpenUpdate = onOpenUpdate,
            onDismiss = onDismiss,
            modifier = modifier,
        )
        return
    }
    val floatingElevation = DishShadows.floatingDark.offsetY
    val borderColor = DishTheme.colors.outlineStrong
    val border = remember(borderColor) { BorderStroke(1.dp, borderColor) }
    Surface(
        onClick = onOpenUpdate,
        shape = DishShape.floating,
        color = DishTheme.colors.surfaceFloating,
        border = border,
        shadowElevation = floatingElevation,
        tonalElevation = 0.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier = Modifier.padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = ui.headline, style = DishType.detail, color = DishTheme.colors.onSurface)
                if (ui.detail.isNotBlank()) {
                    Text(text = ui.detail, style = DishType.caption, color = DishTheme.colors.muted)
                }
            }
            if (ui.dismissible) {
                DishTooltip(text = dismissDescription) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_close),
                            contentDescription = dismissDescription,
                            tint = DishTheme.colors.muted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactUpdatePill(
    ui: DishUpdateChipUi,
    dismissDescription: String,
    onOpenUpdate: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = DishTheme.colors.outline
    val border = remember(borderColor) { BorderStroke(1.dp, borderColor) }
    Surface(
        onClick = onOpenUpdate,
        shape = DishShape.pill,
        color = DishTheme.colors.primaryFill,
        border = border,
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.padding(horizontal = DishSpace.s5, vertical = DishSpace.s2),
        ) {
            Text(
                text = ui.headline,
                style = DishType.caption,
                color = DishTheme.colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (ui.dismissible) {
                DishTooltip(text = dismissDescription) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_close),
                            contentDescription = dismissDescription,
                            tint = DishTheme.colors.muted,
                            modifier = Modifier.size(DishSize.glyphSm),
                        )
                    }
                }
            }
        }
    }
}

private val CompactBarPadding = PaddingValues(horizontal = DishSpace.s5, vertical = DishSpace.s2)
private val RegularBarPadding = PaddingValues(DishSpace.cardInsetDense)
private val COMPACT_ROW_MIN_HEIGHT = 36.dp
private val COMPACT_EXPANDED_LIST_MAX_HEIGHT = 120.dp
private val REGULAR_EXPANDED_LIST_MAX_HEIGHT = 220.dp
