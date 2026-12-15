// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.theme.DishLayout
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
    overrides: Map<RemapButton, RemapButton>,
    onSetMapping: (source: RemapButton, target: RemapButton) -> Unit,
    onResetAll: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pickingFor by rememberSaveable { mutableStateOf<RemapButton?>(null) }
    BackHandler(onBack = onBack)
    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize()) {
            RemapTopBar(
                controllerName = controllerName,
                hasOverrides = overrides.isNotEmpty(),
                onBack = onBack,
                onResetAll = onResetAll,
            )
            RemapListContent(
                overrides = overrides,
                onPickSource = { pickingFor = it },
            )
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
    overrides: Map<RemapButton, RemapButton>,
    onPickSource: (RemapButton) -> Unit,
) {
    val bottomClearance = LocalDishBottomChromeClearance.current
    LazyColumn(
        contentPadding =
            PaddingValues(
                start = DishSpace.s8,
                top = DishSpace.s6,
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
                    Text(text = source.label, style = DishType.detail, color = DishTheme.colors.onSurface)
                    Text(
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
private fun RemapTopBar(
    controllerName: String,
    hasOverrides: Boolean,
    onBack: () -> Unit,
    onResetAll: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = DishSpace.s4, vertical = DishSpace.s4),
    ) {
        IconButton(onClick = onBack) {
            Icon(
                painter = painterResource(id = R.drawable.ic_chevron_left),
                contentDescription = stringResource(id = R.string.action_back),
                tint = DishTheme.colors.onSurface,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(id = R.string.controller_remap_title),
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
            )
            Text(
                text = controllerName,
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
        if (hasOverrides) {
            TextButton(onClick = onResetAll) {
                Text(text = stringResource(id = R.string.action_reset_all), color = DishTheme.colors.primary)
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
        title = { Text(text = stringResource(id = R.string.controller_remap_pick_title, source.label)) },
        text = {
            LazyColumn {
                items(RemapButton.entries, key = { it.wireKey }, contentType = { "remap_option" }) { option ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = DishSize.target)
                                .clickable(onClick = { applyRemapSelection(option, onPick, onDismiss) })
                                .padding(vertical = DishSpace.s4),
                    ) {
                        Text(
                            text = option.label,
                            style = DishType.detail,
                            color = if (option == current) DishTheme.colors.primary else DishTheme.colors.onSurface,
                        )
                    }
                    HorizontalDivider(color = DishTheme.colors.outlineSubtle)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(id = R.string.dish_cancel))
            }
        },
    )
}

private fun applyRemapSelection(
    option: RemapButton,
    onPick: (RemapButton) -> Unit,
    onDismiss: () -> Unit,
) {
    onPick(option)
    onDismiss()
}
