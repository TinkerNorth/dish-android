// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.tinkernorth.dish.ui.theme.dishTabular

@Composable
fun DishControllerCard(
    ui: DishControllerCardUi,
    onOpenDetail: () -> Unit,
    onPrimaryAction: () -> Unit,
    onSecondaryAction: () -> Unit,
    onFixAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DishCard(
        selected = ui.selected,
        bandTone = if (ui.status.banded) ui.status.tone else null,
        onClick = onOpenDetail,
        modifier = modifier,
    ) {
        CardHeaderRow(
            glyphRes = ui.glyphRes,
            title = ui.name,
            subtitle = ui.transportLabel,
            trailingBadge = ui.batteryText,
            trailingTone = ui.batteryTone,
            showChevron = true,
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        CardStatusStrip(status = ui.status, fixLabel = ui.fixActionLabel, onFix = onFixAction)
        Spacer(modifier = Modifier.height(DishSpace.s4))
        CardFactRow(fact = ui.sendsTo)
        Spacer(modifier = Modifier.height(DishSpace.rowGap))
        CardFactRow(fact = ui.emulateAs)
        if (ui.rates != null) {
            Spacer(modifier = Modifier.height(DishSpace.rowGap))
            CardFactRow(fact = ui.rates)
        }
        CardActionRow(
            primary = ui.primaryAction,
            secondary = ui.secondaryAction,
            onPrimary = onPrimaryAction,
            onSecondary = onSecondaryAction,
        )
    }
}

@Composable
fun DishPcCard(
    ui: DishPcCardUi,
    onOpenDetail: () -> Unit,
    onPrimaryAction: () -> Unit,
    onSecondaryAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val subtitle =
        if (ui.address.isNullOrBlank()) ui.kindLabel else "${ui.kindLabel} · ${ui.address}"
    DishCard(
        selected = ui.selected,
        bandTone = if (ui.status.banded) ui.status.tone else null,
        onClick = onOpenDetail,
        modifier = modifier,
    ) {
        CardHeaderRow(
            glyphRes = ui.glyphRes,
            title = ui.name,
            subtitle = subtitle,
            showChevron = true,
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        CardStatusStrip(status = ui.status, fixLabel = null, onFix = null)
        Spacer(modifier = Modifier.height(DishSpace.s4))
        CardFactRow(fact = ui.sessionFact)
        if (ui.showSlotMeter && ui.maxSlots > 0) {
            Spacer(modifier = Modifier.height(DishSpace.s3))
            DishSlotMeter(
                ownSlots = ui.ownSlots,
                otherSlots = ui.otherSlots,
                maxSlots = ui.maxSlots,
            )
        }
        Spacer(modifier = Modifier.height(DishSpace.rowGap))
        CardFactRow(fact = ui.pointerFact)
        CardActionRow(
            primary = ui.primaryAction,
            secondary = ui.secondaryAction,
            onPrimary = onPrimaryAction,
            onSecondary = onSecondaryAction,
        )
    }
}

@Composable
fun DishEmptyCard(
    @DrawableRes iconRes: Int,
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DishCard(modifier = modifier) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = DishSpace.s6),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        .size(DishSize.glyphXl)
                        .clip(DishShape.tile)
                        .background(DishTheme.colors.primaryFill),
            ) {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = null,
                    tint = DishTheme.colors.primary,
                    modifier = Modifier.size(DishSize.glyphMd),
                )
            }
            Text(text = title, style = DishType.heading, color = DishTheme.colors.onSurface)
            Text(text = body, style = DishType.detail, color = DishTheme.colors.muted)
            Button(onClick = onAction) {
                Text(text = actionLabel)
            }
        }
    }
}

@Composable
private fun CardHeaderRow(
    @DrawableRes glyphRes: Int,
    title: String,
    subtitle: String,
    trailingBadge: String? = null,
    trailingTone: DishTone = DishTone.MUTED,
    showChevron: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .size(DishSize.glyphXl)
                    .clip(DishShape.tile)
                    .background(DishTheme.colors.primaryFill),
        ) {
            Icon(
                painter = painterResource(id = glyphRes),
                contentDescription = null,
                tint = DishTheme.colors.primary,
                modifier = Modifier.size(DishSize.glyphMd),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = DishType.caption,
                color = DishTheme.colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trailingBadge != null) {
            Text(
                text = trailingBadge,
                style = DishType.monoDetail.dishTabular(),
                color = trailingTone.foreground(),
            )
        }
        if (showChevron) {
            Icon(
                painter = painterResource(id = R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = DishTheme.colors.muted,
                modifier = Modifier.size(DishSize.glyphSm),
            )
        }
    }
}

@Composable
private fun CardStatusStrip(
    status: DishStatusUi,
    fixLabel: String?,
    onFix: (() -> Unit)?,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        ) {
            DishStatusMark(mark = status.mark, tone = status.tone)
            Text(
                text = status.label,
                style = DishType.detail,
                color = status.tone.foreground(),
            )
        }
        if (status.latencyText != null) {
            Text(
                text = status.latencyText,
                style = DishType.monoDetail.dishTabular(),
                color = DishTheme.colors.muted,
            )
        }
        if (status.secondaryText != null) {
            Text(
                text = status.secondaryText,
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
        if (status.showUpdateReady && status.updateReadyLabel != null) {
            Text(
                text = status.updateReadyLabel,
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
        if (fixLabel != null && onFix != null) {
            TextButton(onClick = onFix) {
                Text(text = fixLabel, color = DishTheme.colors.primary)
            }
        }
    }
}

@Composable
private fun CardFactRow(fact: DishFactRowUi) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = fact.label,
            style = DishType.caption,
            color = DishTheme.colors.muted,
            modifier = Modifier.width(FACT_LABEL_WIDTH),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
            modifier = Modifier.weight(1f),
        ) {
            if (fact.mark != null) {
                DishStatusMark(mark = fact.mark, tone = fact.tone)
            }
            Text(
                text = fact.value,
                style = DishType.detail.dishTabular(),
                color = fact.tone.foreground(),
            )
        }
    }
}

@Composable
private fun CardActionRow(
    primary: DishActionUi?,
    secondary: DishActionUi?,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
) {
    if (primary == null && secondary == null) return
    Spacer(modifier = Modifier.height(DishSpace.s6))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.clusterGap),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (primary != null) {
            DishActionButton(action = primary, onClick = onPrimary)
        }
        if (secondary != null) {
            DishActionButton(action = secondary, onClick = onSecondary)
        }
    }
    val reason = primary?.takeIf { !it.enabled }?.disabledReason
    if (reason != null) {
        Text(
            text = reason,
            style = DishType.caption,
            color = DishTheme.colors.muted,
            modifier = Modifier.padding(top = DishSpace.s2),
        )
    }
}

@Composable
private fun DishActionButton(
    action: DishActionUi,
    onClick: () -> Unit,
) {
    if (action.filled) {
        Button(onClick = onClick, enabled = action.enabled) {
            ActionButtonLabel(action = action)
        }
    } else {
        FilledTonalButton(onClick = onClick, enabled = action.enabled) {
            ActionButtonLabel(action = action)
        }
    }
}

@Composable
private fun ActionButtonLabel(action: DishActionUi) {
    if (action.iconRes != null) {
        Icon(
            painter = painterResource(id = action.iconRes),
            contentDescription = null,
            modifier = Modifier.size(DishSize.glyphSm),
        )
        Spacer(modifier = Modifier.width(DishSpace.s3))
    }
    Text(text = action.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

private val FACT_LABEL_WIDTH = 74.dp
