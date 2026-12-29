// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Play card (D-91) built purely on Foundation primitives ([DishCard], [DishText], [DishIcon],
 * [DishStatusMark], custom single-pass [Layout]).
 */
@Composable
fun DishPlayCard(
    ui: DishPlayCardUi,
    onOpenDetail: () -> Unit,
    onTileClick: (String) -> Unit,
    onSoundToggle: () -> Unit,
    onStopClick: () -> Unit,
    onFixClick: () -> Unit,
    modifier: Modifier = Modifier,
    onDestinationClick: () -> Unit = {},
    hasContextMenu: Boolean = false,
    onResolveMenuItems: (() -> DishList<DishCardMenuItem>)? = null,
    menuActionLabel: String? = null,
    onMenuItemClick: (String) -> Unit = {},
) {
    var openMenuItems by remember { mutableStateOf<DishList<DishCardMenuItem>?>(null) }
    val canOpenMenu = hasContextMenu && onResolveMenuItems != null
    val openMenu: (() -> Unit)? =
        if (canOpenMenu) {
            { openMenuItems = onResolveMenuItems().takeIf { it.isNotEmpty() } }
        } else {
            null
        }
    DishCard(
        bandTone = if (ui.status.banded) ui.status.tone else null,
        onClick = onOpenDetail,
        onLongClick = openMenu,
        onLongClickLabel = menuActionLabel,
        modifier = modifier.semantics { isTraversalGroup = true },
    ) {
        PlayCardHeaderAndStatus(ui = ui)
        val destination = ui.destinationPill
        if (destination != null) {
            PlayCardDestinationPillRow(
                pill = destination,
                onClick = onDestinationClick,
                modifier = Modifier.padding(top = DishSpace.s3),
            )
        }
        DishPlayAppRow(
            tiles = ui.tiles,
            knownTileNames = ui.knownTileNames,
            onTileClick = onTileClick,
            modifier = Modifier.fillMaxWidth().padding(top = DishSpace.s4),
        )
        PlayCardActionBar(
            ui = ui,
            onSoundToggle = onSoundToggle,
            onStopClick = onStopClick,
            onFixClick = onFixClick,
        )
        val menuItems = openMenuItems
        if (menuItems != null) {
            DishCardContextMenu(
                expanded = true,
                items = menuItems,
                onDismiss = { openMenuItems = null },
                onSelectItem = onMenuItemClick,
            )
        }
    }
}

@Composable
private fun PlayCardHeaderAndStatus(ui: DishPlayCardUi) {
    val subtitle =
        remember(ui.kindLabel, ui.address) {
            if (ui.address.isNullOrBlank()) ui.kindLabel else "${ui.kindLabel} · ${ui.address}"
        }
    CardHeaderRow(
        glyphRes = ui.glyphRes,
        title = ui.name,
        subtitle = subtitle,
        subtitleOverflow = TextOverflow.MiddleEllipsis,
        showChevron = true,
        modifier =
            Modifier.clearAndSetSemantics {
                contentDescription = ui.spokenCardLabel
                traversalIndex = CARD_TRAVERSAL_SUMMARY
            },
    )
    PlayCardStatusRow(
        status = ui.status,
        prefix = ui.statusPrefix,
        deviceName = ui.statusDeviceName,
        tailMuted = ui.statusTailMuted,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = DishSpace.s4)
                .clearAndSetSemantics { traversalIndex = CARD_TRAVERSAL_SUMMARY },
    )
}

@Composable
private fun PlayCardStatusRow(
    status: DishStatusUi,
    prefix: String?,
    deviceName: String?,
    tailMuted: String?,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val bandFill = if (status.banded) status.tone.fill(colors) else Color.Transparent
    val wordsColor = if (status.banded) colors.onSurface else status.tone.foreground(colors)
    val rowModifier =
        if (status.banded) {
            modifier
                .defaultMinSize(minHeight = STATUS_BAND_MIN_HEIGHT)
                .drawDishSurface(shape = DishShape.control, fillColor = bandFill)
                .padding(horizontal = DishSpace.s4, vertical = DishSpace.s4)
        } else {
            modifier.defaultMinSize(minHeight = STATUS_ROW_MIN_HEIGHT)
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = rowModifier,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.width(STATUS_MARK_COLUMN_WIDTH),
        ) {
            DishStatusMark(mark = status.mark, tone = status.tone)
        }
        PlayStatusWords(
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
private fun PlayStatusWords(
    label: String,
    prefix: String?,
    deviceName: String?,
    tailMuted: String?,
    wordsColor: Color,
    modifier: Modifier = Modifier,
) {
    val mutedColor = DishTheme.colors.muted
    if (deviceName == null && tailMuted == null) {
        DishText(text = label, style = DishType.buttonLabel, color = wordsColor, modifier = modifier)
        return
    }
    if (tailMuted == null && prefix != null && deviceName != null) {
        PlayDeviceStatusLine(prefix = prefix, deviceName = deviceName, color = wordsColor, modifier = modifier)
        return
    }
    val tail = tailMuted ?: return
    val textMeasurer = rememberTextMeasurer()
    val measurePolicy =
        remember(textMeasurer, prefix, deviceName, label, tail) {
            PlayStatusTailMeasurePolicy(textMeasurer, DishType.buttonLabel, prefix, deviceName, label, tail)
        }
    Layout(
        content = {
            PlayStatusInlineWithTail(label, prefix, deviceName, tail, wordsColor, mutedColor)
            PlayStatusWrappedWithTail(label, prefix, deviceName, tail, wordsColor, mutedColor)
        },
        modifier = modifier,
        measurePolicy = measurePolicy,
    )
}

@Composable
private fun PlayDeviceStatusLine(
    prefix: String,
    deviceName: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        DishText(text = "$prefix ", style = DishType.buttonLabel, color = color, maxLines = 1)
        DishText(
            text = deviceName,
            style = DishType.buttonLabel,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun PlayStatusInlineWithTail(
    label: String,
    prefix: String?,
    deviceName: String?,
    tail: String,
    wordsColor: Color,
    mutedColor: Color,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (prefix != null && deviceName != null) {
            PlayDeviceStatusLine(prefix = prefix, deviceName = deviceName, color = wordsColor)
        } else {
            DishText(text = label, style = DishType.buttonLabel, color = wordsColor, maxLines = 1)
        }
        DishText(text = " · $tail", style = DishType.buttonLabel, color = mutedColor, maxLines = 1)
    }
}

@Composable
private fun PlayStatusWrappedWithTail(
    label: String,
    prefix: String?,
    deviceName: String?,
    tail: String,
    wordsColor: Color,
    mutedColor: Color,
) {
    Column {
        if (prefix != null && deviceName != null) {
            PlayDeviceStatusLine(prefix = prefix, deviceName = deviceName, color = wordsColor)
        } else {
            DishText(text = label, style = DishType.buttonLabel, color = wordsColor)
        }
        DishText(text = tail, style = DishType.buttonLabel, color = mutedColor)
    }
}

private data class PlayStatusTailMeasurePolicy(
    val textMeasurer: TextMeasurer,
    val style: TextStyle,
    val prefix: String?,
    val deviceName: String?,
    val fullLabel: String,
    val tail: String,
) : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val tailPx = textMeasurer.measure(" · $tail", style = style, maxLines = 1).size.width
        val placeMinPx =
            if (prefix != null && deviceName != null) {
                textMeasurer.measure("$prefix ", style = style, maxLines = 1).size.width + DEVICE_NAME_MIN_WIDTH.roundToPx()
            } else {
                textMeasurer.measure(fullLabel, style = style, maxLines = 1).size.width
            }
        val inlineFits = placeMinPx + tailPx <= constraints.maxWidth
        val chosen = if (inlineFits) measurables[0].measure(constraints) else measurables[1].measure(constraints)
        return layout(chosen.width, chosen.height) { chosen.placeRelative(0, 0) }
    }
}

@Composable
private fun PlayCardActionBar(
    ui: DishPlayCardUi,
    onSoundToggle: () -> Unit,
    onStopClick: () -> Unit,
    onFixClick: () -> Unit,
) {
    val fix = ui.fixAction
    if (fix != null) {
        DishActionButton(
            action = fix,
            onClick = onFixClick,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = DishSpace.s4)
                    .semantics {
                        ui.fixSpokenDescription?.let { stateDescription = it }
                        traversalIndex = CARD_TRAVERSAL_PRIMARY
                    },
        )
        return
    }
    val sound = ui.soundAction
    val stop = ui.stopAction
    when {
        sound == null && stop == null -> Spacer(modifier = Modifier.height(DishSpace.s2))
        sound != null && stop != null ->
            PlaySoundAndStopBar(
                sound = sound,
                stop = stop,
                stopSpokenDescription = ui.stopSpokenDescription,
                onSoundToggle = onSoundToggle,
                onStopClick = onStopClick,
                modifier = Modifier.fillMaxWidth().padding(top = DishSpace.s4),
            )
        sound != null ->
            DishPlaySoundToggleButton(
                action = sound,
                onClick = onSoundToggle,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = DishSpace.s4)
                        .semantics { traversalIndex = CARD_TRAVERSAL_PRIMARY },
            )
        stop != null ->
            DishActionButton(
                action = stop,
                onClick = onStopClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = DishSpace.s4)
                        .semantics {
                            ui.stopSpokenDescription?.let { stateDescription = it }
                            traversalIndex = CARD_TRAVERSAL_PRIMARY
                        },
            )
    }
}

@Composable
private fun PlaySoundAndStopBar(
    sound: DishPlaySoundActionUi,
    stop: DishActionUi,
    stopSpokenDescription: String?,
    onSoundToggle: () -> Unit,
    onStopClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val policy = remember { PlaySoundStopBarPolicy }
    Layout(
        content = {
            DishPlaySoundToggleButton(
                action = sound,
                onClick = onSoundToggle,
                modifier = Modifier.semantics { traversalIndex = CARD_TRAVERSAL_PRIMARY },
            )
            DishActionButton(
                action = stop,
                onClick = onStopClick,
                modifier =
                    Modifier.semantics {
                        stopSpokenDescription?.let { stateDescription = it }
                        traversalIndex = CARD_TRAVERSAL_SECONDARY
                    },
            )
        },
        modifier = modifier,
        measurePolicy = policy,
    )
}

private object PlaySoundStopBarPolicy : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val gapPx = DishSpace.clusterGap.roundToPx()
        val maxW = constraints.maxWidth
        val soundW = measurables[0].maxIntrinsicWidth(Constraints.Infinity)
        val stopW = measurables[1].maxIntrinsicWidth(Constraints.Infinity)
        return if (soundW + gapPx + stopW <= maxW) {
            val stopPlaceable = measurables[1].measure(Constraints(minWidth = 0, maxWidth = maxW))
            val soundRoom = (maxW - gapPx - stopPlaceable.width).coerceAtLeast(1)
            val soundPlaceable = measurables[0].measure(Constraints(minWidth = soundRoom, maxWidth = soundRoom))
            val rowH = maxOf(soundPlaceable.height, stopPlaceable.height)
            layout(maxW, rowH) {
                soundPlaceable.placeRelative(0, (rowH - soundPlaceable.height) / 2)
                stopPlaceable.placeRelative(soundRoom + gapPx, (rowH - stopPlaceable.height) / 2)
            }
        } else {
            val full = Constraints(minWidth = maxW, maxWidth = maxW)
            val soundPlaceable = measurables[0].measure(full)
            val stopPlaceable = measurables[1].measure(full)
            layout(maxW, soundPlaceable.height + gapPx + stopPlaceable.height) {
                soundPlaceable.placeRelative(0, 0)
                stopPlaceable.placeRelative(0, soundPlaceable.height + gapPx)
            }
        }
    }
}

@Composable
private fun DishPlaySoundToggleButton(
    action: DishPlaySoundActionUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val containerColor = if (action.enabled) colors.primaryFill else colors.disabledFill
    val contentColor = if (action.enabled) colors.onPrimaryFill else colors.disabled
    val borderColor =
        when {
            !action.on -> null
            action.enabled -> colors.primary
            else -> colors.disabled
        }
    val ripple = remember(contentColor) { DishColorRipple(color = contentColor) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4, Alignment.CenterHorizontally),
        modifier =
            modifier
                .dishMinTouchTarget()
                .defaultMinSize(minWidth = PLAY_SOUND_MIN_WIDTH, minHeight = PLAY_BUTTON_MIN_HEIGHT)
                .dishFocusRing(shape = DishShape.control, color = colors.primary)
                .clip(DishShape.control)
                .drawDishSurface(
                    shape = DishShape.control,
                    fillColor = containerColor,
                    borderColor = borderColor,
                    borderWidth = if (action.on) SOUND_ON_BORDER_WIDTH else 0.dp,
                ).clickable(
                    interactionSource = null,
                    indication = ripple,
                    enabled = action.enabled,
                    role = Role.Switch,
                    onClick = onClick,
                ).semantics {
                    toggleableState = if (action.on) ToggleableState.On else ToggleableState.Off
                    stateDescription = action.spokenDescription
                    if (!action.enabled) disabled()
                }.padding(PlaySoundButtonPadding),
    ) {
        DishIcon(iconRes = action.iconRes, tint = contentColor, size = DishSize.glyphMd)
        DishText(
            text = action.label,
            style = CenteredButtonLabelStyle,
            color = contentColor,
            maxLines = MAX_TILE_NAME_LINES,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val PlaySoundButtonPadding =
    PaddingValues(
        start = DishSpace.s8,
        top = DishSpace.s4,
        end = DishSpace.s12,
        bottom = DishSpace.s4,
    )

private val CenteredButtonLabelStyle = DishType.buttonLabel.copy(textAlign = TextAlign.Center)
private val SOUND_ON_BORDER_WIDTH = 2.dp
private val PLAY_BUTTON_MIN_HEIGHT = 40.dp
private val PLAY_SOUND_MIN_WIDTH = 58.dp
private val STATUS_BAND_MIN_HEIGHT = 40.dp
private val STATUS_ROW_MIN_HEIGHT = 40.dp
private val STATUS_MARK_COLUMN_WIDTH = 20.dp
private val DEVICE_NAME_MIN_WIDTH = 48.dp
