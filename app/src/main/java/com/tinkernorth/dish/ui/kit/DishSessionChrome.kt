// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Docked live session bar (S0-S9, D-62, D-75): surfaces active streaming status,
 * live microphone chip, quick Open mouse and manual OLED Dim actions, and expands
 * when multiple PCs are streaming simultaneously.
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
) {
    if (!ui.visible) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    val multiPc = ui.entries.size > 1
    Surface(
        shape = DishShape.card,
        color = DishTheme.colors.surface,
        border = BorderStroke(1.dp, DishTheme.colors.outline),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(DishSpace.cardInsetDense)) {
            SessionBarPrimaryRow(
                ui = ui,
                micLiveLabel = micLiveLabel,
                openMouseLabel = openMouseLabel,
                dimLabel = dimLabel,
                multiPc = multiPc,
                onExpandToggle = { expanded = !expanded },
                onOpenMouse = { onOpenMouse(ui.entries.firstOrNull()?.connectionId) },
                onDimNow = onDimNow,
                onToggleMicMute = onToggleMicMute,
            )
            if (multiPc && expanded) {
                Spacer(modifier = Modifier.height(DishSpace.s4))
                HorizontalDivider(color = DishTheme.colors.outlineSubtle)
                Spacer(modifier = Modifier.height(DishSpace.s3))
                SessionEntriesList(
                    entries = ui.entries,
                    openMouseLabel = openMouseLabel,
                    onOpenMouse = onOpenMouse,
                )
            }
        }
    }
}

@Composable
private fun SessionBarPrimaryRow(
    ui: DishSessionBarUi,
    micLiveLabel: String,
    openMouseLabel: String,
    dimLabel: String,
    multiPc: Boolean,
    onExpandToggle: () -> Unit,
    onOpenMouse: () -> Unit,
    onDimNow: () -> Unit,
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
            modifier = if (multiPc) Modifier.clickable(onClick = onExpandToggle) else Modifier,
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
        if (ui.canOpenMouse) {
            FilledTonalButton(onClick = onOpenMouse) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_mouse),
                    contentDescription = null,
                    modifier = Modifier.size(DishSize.glyphSm),
                )
                Text(
                    text = openMouseLabel,
                    modifier = Modifier.padding(start = DishSpace.s2),
                )
            }
        }
        if (ui.canDim) {
            TextButton(onClick = onDimNow) {
                Text(text = dimLabel, color = DishTheme.colors.primary)
            }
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
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier =
            Modifier
                .clip(DishShape.pill)
                .background(fill)
                .clickable(onClick = onClick)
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

@Composable
private fun SessionEntriesList(
    entries: List<DishSessionEntryUi>,
    openMouseLabel: String,
    onOpenMouse: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        for (entry in entries) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = entry.pcName, style = DishType.detail, color = DishTheme.colors.onSurface)
                    Text(text = entry.detail, style = DishType.caption, color = DishTheme.colors.muted)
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
 */
@Composable
fun DishUpdateChip(
    ui: DishUpdateChipUi?,
    dismissDescription: String,
    onOpenUpdate: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (ui == null || !ui.visible) return
    Surface(
        onClick = onOpenUpdate,
        shape = DishShape.card,
        color = DishTheme.colors.primaryFill,
        border = BorderStroke(1.dp, DishTheme.colors.outline),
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
