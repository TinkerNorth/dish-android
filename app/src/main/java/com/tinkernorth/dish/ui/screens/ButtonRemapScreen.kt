// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishDivider
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishMap
import com.tinkernorth.dish.ui.kit.DishOverlayDetailTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishPredictiveBackContainer
import com.tinkernorth.dish.ui.kit.DishRadioIndicator
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.LocalDishModalGuard
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.rememberDishClearedContentPadding
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Per-controller button remap editor (D-70), backed by [com.tinkernorth.dish.source.store.ButtonRemapStore].
 */
@Composable
fun ButtonRemapScreen(
    controllerName: String,
    overrides: DishMap<RemapButton, RemapButton>,
    onSetMapping: (source: RemapButton, target: RemapButton) -> Unit,
    onResetAll: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pickingFor by rememberSaveable { mutableStateOf<RemapButton?>(null) }
    DishPredictiveBackContainer(
        enabled = true,
        onBack = onBack,
        modifier = modifier.fillMaxSize(),
    ) {
        Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
            DishOverlayDetailTopAppBarContainer(
                title = stringResource(id = R.string.controller_remap_title),
                subtitle = controllerName,
                showBackButton = true,
                backDescription = stringResource(id = R.string.action_back),
                onBack = onBack,
                actions = {
                    if (overrides.isNotEmpty()) {
                        DishTextButton(
                            text = stringResource(id = R.string.action_reset_all),
                            onClick = onResetAll,
                        )
                    }
                },
                modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize(),
            ) { topBarPadding ->
                RemapListContent(
                    overrides = overrides,
                    topBarPadding = topBarPadding,
                    onPickSource = { pickingFor = it },
                )
            }
        }
    }
    val activeSource = pickingFor
    if (activeSource != null) {
        if (LocalIsTelevision.current) {
            TvButtonRemapCaptureOverlay(
                source = activeSource,
                onSetMapping = onSetMapping,
                onDismiss = { pickingFor = null },
            )
        } else {
            RemapPickerDialog(
                source = activeSource,
                current = overrides[activeSource] ?: activeSource,
                onSetMapping = onSetMapping,
                onDismiss = { pickingFor = null },
            )
        }
    }
}

@Composable
private fun TvButtonRemapCaptureOverlay(
    source: RemapButton,
    onSetMapping: (source: RemapButton, target: RemapButton) -> Unit,
    onDismiss: () -> Unit,
) {
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(source) { cancelFocus.requestFocusWithRetry() }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        LocalDishModalGuard.current()
        BackHandler(enabled = true, onBack = onDismiss)
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .padding(horizontal = TV_SAFE_HORIZONTAL, vertical = TV_SAFE_VERTICAL)
                    .onPreviewKeyEvent { handleTvRemapCaptureKey(it, source, onSetMapping, onDismiss) },
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
                modifier =
                    Modifier
                        .widthIn(max = TV_REMAP_DIALOG_MAX_WIDTH)
                        .fillMaxWidth()
                        .drawDishSurface(
                            shape = DishShape.dialog,
                            fillColor = DishTheme.colors.surfaceFloating,
                            borderColor = DishTheme.colors.outline,
                        ).padding(DishSpace.s8),
            ) {
                DishEyebrow(text = stringResource(id = R.string.controller_remap_title))
                DishText(
                    text = stringResource(id = R.string.controller_remap_pick_title, source.label),
                    style = DishType.title,
                    color = DishTheme.colors.onSurface,
                )
                DishText(
                    text = stringResource(id = R.string.dish_tv_remap_press_button),
                    style = DishType.detail,
                    color = DishTheme.colors.muted,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
                    modifier = Modifier.align(Alignment.End),
                ) {
                    DishTextButton(
                        text = stringResource(id = R.string.dish_reset_to_default),
                        onClick = { applyRemapSelection(source, source, onSetMapping, onDismiss) },
                    )
                    DishSecondaryButton(
                        text = stringResource(id = R.string.dish_cancel),
                        onClick = onDismiss,
                        modifier = Modifier.focusRequester(cancelFocus),
                    )
                }
            }
        }
    }
}

private fun handleTvRemapCaptureKey(
    event: KeyEvent,
    source: RemapButton,
    onSetMapping: (source: RemapButton, target: RemapButton) -> Unit,
    onDismiss: () -> Unit,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val mapped = remapButtonForTvKey(event.key) ?: return false
    applyRemapSelection(source, mapped, onSetMapping, onDismiss)
    return true
}

internal fun remapButtonForTvKey(key: Key): RemapButton? =
    when (key) {
        Key.ButtonA -> RemapButton.SOUTH
        Key.ButtonB -> RemapButton.EAST
        Key.ButtonX -> RemapButton.WEST
        Key.ButtonY -> RemapButton.NORTH
        Key.ButtonL1 -> RemapButton.L1
        Key.ButtonR1 -> RemapButton.R1
        Key.ButtonThumbLeft -> RemapButton.L3
        Key.ButtonThumbRight -> RemapButton.R3
        Key.ButtonStart -> RemapButton.START
        Key.ButtonSelect -> RemapButton.SELECT
        else -> null
    }

private val TV_REMAP_DIALOG_MAX_WIDTH = 520.dp

@Composable
private fun RemapListContent(
    overrides: DishMap<RemapButton, RemapButton>,
    topBarPadding: Dp,
    onPickSource: (RemapButton) -> Unit,
) {
    val contentPadding =
        rememberDishClearedContentPadding(
            start = DishSpace.s8,
            top = topBarPadding + DishSpace.s6,
            end = DishSpace.s8,
            baseBottom = DishSpace.s6,
        )
    LazyColumn(
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(items = RemapButton.entries, key = { it.wireKey }, contentType = { "remap_row" }) { source ->
            val target = overrides[source] ?: source
            val remapped = target != source
            DishCard(onClick = { onPickSource(source) }) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    DishText(text = source.label, style = DishType.detail, color = DishTheme.colors.onSurface)
                    DishText(
                        text = target.label,
                        style = DishType.monoDetail,
                        color = if (remapped) DishTheme.colors.primary else DishTheme.colors.muted,
                    )
                }
            }
        }
    }
}

@Composable
private fun RemapPickerDialog(
    source: RemapButton,
    current: RemapButton,
    onSetMapping: (source: RemapButton, target: RemapButton) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DishText(text = stringResource(id = R.string.controller_remap_pick_title, source.label), style = DishType.heading) },
        text = {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .selectableGroup(),
            ) {
                RemapButton.entries.forEachIndexed { index, option ->
                    RemapPickerOptionRow(
                        label = option.label,
                        selected = option == current,
                        onClick = { applyRemapSelection(source, option, onSetMapping, onDismiss) },
                    )
                    if (index < RemapButton.entries.lastIndex) {
                        DishDivider()
                    }
                }
            }
        },
        confirmButton = {
            DishTextButton(
                text = stringResource(id = R.string.dish_cancel),
                onClick = onDismiss,
            )
        },
    )
}

@Composable
private fun RemapPickerOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DishSize.target)
                .dishFocusRing(shape = DishShape.control, color = colors.primary)
                .clip(DishShape.control)
                .selectable(
                    selected = selected,
                    interactionSource = null,
                    indication = LocalIndication.current,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).padding(horizontal = DishSpace.s3, vertical = DishSpace.s4),
    ) {
        DishRadioIndicator(
            selected = selected,
            activeColor = colors.primary,
            inactiveColor = colors.muted,
        )
        DishText(
            text = label,
            style = DishType.detail,
            color = if (selected) colors.primary else colors.onSurface,
        )
    }
}

private fun applyRemapSelection(
    source: RemapButton,
    option: RemapButton,
    onSetMapping: (source: RemapButton, target: RemapButton) -> Unit,
    onDismiss: () -> Unit,
) {
    onSetMapping(source, option)
    onDismiss()
}
