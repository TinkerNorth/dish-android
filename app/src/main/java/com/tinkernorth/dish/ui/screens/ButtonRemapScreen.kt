// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishDivider
import com.tinkernorth.dish.ui.kit.DishMap
import com.tinkernorth.dish.ui.kit.DishOverlayDetailTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishPredictiveBackContainer
import com.tinkernorth.dish.ui.kit.DishRadioIndicator
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.kit.dishFocusRing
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
        RemapPickerDialog(
            source = activeSource,
            current = overrides[activeSource] ?: activeSource,
            onPick = { target -> onSetMapping(activeSource, target) },
            onDismiss = { pickingFor = null },
        )
    }
}

@Composable
private fun RemapListContent(
    overrides: DishMap<RemapButton, RemapButton>,
    topBarPadding: Dp,
    onPickSource: (RemapButton) -> Unit,
) {
    val bottomClearance = LocalDishBottomChromeClearance.current
    LazyColumn(
        contentPadding =
            PaddingValues(
                start = DishSpace.s8,
                top = topBarPadding + DishSpace.s6,
                end = DishSpace.s8,
                bottom = DishSpace.s6 + bottomClearance,
            ),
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
    onPick: (RemapButton) -> Unit,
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
                        onClick = { applyRemapSelection(option, onPick, onDismiss) },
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
    option: RemapButton,
    onPick: (RemapButton) -> Unit,
    onDismiss: () -> Unit,
) {
    onPick(option)
    onDismiss()
}
