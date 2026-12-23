// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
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
    val singleMouse = ui.entries.singleOrNull()?.takeIf { it.canOpenMouse }
    val outerPadding = if (compact || !expanded) CompactBarPadding else RegularBarPadding
    Column(modifier = modifier.sessionSurface(outerPadding)) {
        val onMouse: () -> Unit = { singleMouse?.let { onOpenMouse(it.connectionId) } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (expanded) {
                SessionBarSummaryLabel(ui, modifier = Modifier.weight(1f))
            } else {
                CompactSessionActions(
                    ui = ui,
                    mouseLabel = singleMouse?.let { stringResource(R.string.session_bar_open_mouse_on, it.pcName) },
                    dimLabel = dimLabel,
                    floatLabel = floatLabel,
                    backgroundLabel = backgroundLabel,
                    onOpenMouse = onMouse,
                    onDimNow = onDimNow,
                    onFloatTile = onFloatTile,
                    onKeepInBackground = onKeepInBackground,
                    onToggleMicMute = onToggleMicMute,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            SessionDisclosure(ui, expanded, onToggle = { expanded = !expanded })
        }
        if (expanded) {
            ExpandedSessionActions(
                ui = ui,
                micLiveLabel = micLiveLabel,
                openMouseLabel = openMouseLabel,
                dimLabel = dimLabel,
                floatLabel = floatLabel,
                backgroundLabel = backgroundLabel,
                compact = compact,
                onOpenMouse = onOpenMouse,
                onSingleMouse = onMouse,
                onDimNow = onDimNow,
                onFloatTile = onFloatTile,
                onKeepInBackground = onKeepInBackground,
                onToggleMicMute = onToggleMicMute,
            )
        }
    }
}

@Composable
private fun Modifier.sessionSurface(padding: PaddingValues): Modifier {
    val colors = DishTheme.colors
    val floatingShadow = dishFloatingShadow(colors)
    return this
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
        ).padding(padding)
}

@Composable
private fun SessionDisclosure(
    ui: DishSessionBarUi,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val label = stringResource(if (expanded) R.string.session_bar_collapse else R.string.session_bar_expand)
    val state = stringResource(if (expanded) R.string.session_bar_state_expanded else R.string.session_bar_state_collapsed)
    DishIconButton(
        iconRes = R.drawable.ic_chevron_down,
        contentDescription = if (expanded) label else "${ui.summaryText} · $label",
        onClick = onToggle,
        modifier =
            Modifier
                .semantics { stateDescription = state }
                .rotate(if (expanded) 0f else 180f),
    )
}

@Composable
private fun CompactSessionActions(
    ui: DishSessionBarUi,
    mouseLabel: String?,
    dimLabel: String,
    floatLabel: String,
    backgroundLabel: String,
    onOpenMouse: () -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onKeepInBackground: () -> Unit,
    onToggleMicMute: () -> Unit,
    modifier: Modifier,
) {
    val colors = DishTheme.colors
    DishWrapRow(horizontalSpacing = DishSpace.s0, modifier = modifier) {
        if (ui.micLive) {
            DishIconButton(
                iconRes = if (ui.micMuted) R.drawable.ic_mic_off else R.drawable.ic_mic,
                contentDescription = stringResource(if (ui.micMuted) R.string.mic_action_unmute else R.string.mic_action_mute),
                tint = if (ui.micMuted) colors.muted else colors.micChipLive,
                onClick = onToggleMicMute,
                modifier = Modifier.semantics { toggleableState = ToggleableState(!ui.micMuted) },
            )
        }
        if (mouseLabel != null) DishIconButton(R.drawable.ic_mouse, mouseLabel, onOpenMouse, tint = colors.primary)
        if (ui.canFloatTile && floatLabel.isNotBlank()) DishIconButton(R.drawable.ic_float_tile, floatLabel, onFloatTile)
        if (ui.canKeepInBackground && backgroundLabel.isNotBlank()) {
            DishIconButton(R.drawable.ic_background, backgroundLabel, onKeepInBackground)
        }
        if (ui.canDim) DishIconButton(R.drawable.ic_dim, dimLabel, onDimNow)
    }
}

@Composable
private fun ExpandedSessionActions(
    ui: DishSessionBarUi,
    micLiveLabel: String,
    openMouseLabel: String,
    dimLabel: String,
    floatLabel: String,
    backgroundLabel: String,
    compact: Boolean,
    onOpenMouse: (String) -> Unit,
    onSingleMouse: () -> Unit,
    onDimNow: () -> Unit,
    onFloatTile: () -> Unit,
    onKeepInBackground: () -> Unit,
    onToggleMicMute: () -> Unit,
) {
    val maxHeight = if (compact) COMPACT_EXPANDED_LIST_MAX_HEIGHT else REGULAR_EXPANDED_LIST_MAX_HEIGHT
    Column(modifier = Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState())) {
        DishWrapRow(horizontalSpacing = DishSpace.s4, verticalSpacing = DishSpace.s3) {
            if (ui.micLive) {
                MicLivePill(
                    label = if (ui.micMuted) stringResource(R.string.session_bar_mic_muted) else micLiveLabel,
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
                onOpenMouse = onSingleMouse,
                onDimNow = onDimNow,
                onFloatTile = onFloatTile,
                onKeepInBackground = onKeepInBackground,
            )
        }
        if (ui.entries.size > 1) {
            DishDivider(modifier = Modifier.padding(vertical = DishSpace.s2))
            SessionEntriesList(ui.entries, openMouseLabel, onOpenMouse)
        }
    }
}

@Composable
private fun SessionBarSummaryLabel(
    ui: DishSessionBarUi,
    modifier: Modifier,
) {
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = modifier,
    ) {
        DishStatusDot(tone = DishTone.SUCCESS)
        Column {
            DishText(
                text = ui.summaryText,
                style = DishType.detail,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (ui.detailText.isNotBlank()) {
                DishText(
                    text = ui.detailText,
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
    if (ui.canOpenMouse && ui.entries.size == 1) {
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
                    .semantics { toggleableState = ToggleableState(!muted) }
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
    onOpenMouse: (String) -> Unit,
) {
    val colors = DishTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3), modifier = Modifier.fillMaxWidth()) {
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
                    val spoken = stringResource(R.string.session_bar_open_mouse_on, entry.pcName)
                    DishTextButton(
                        text = openMouseLabel,
                        modifier = Modifier.semantics { contentDescription = spoken },
                        onClick = { onOpenMouse(entry.connectionId) },
                    )
                }
            }
        }
    }
}

private val CompactBarPadding = PaddingValues(horizontal = DishSpace.s5, vertical = DishSpace.s2)
private val RegularBarPadding = PaddingValues(DishSpace.cardInsetDense)
private val COMPACT_EXPANDED_LIST_MAX_HEIGHT = 120.dp
private val REGULAR_EXPANDED_LIST_MAX_HEIGHT = 220.dp
