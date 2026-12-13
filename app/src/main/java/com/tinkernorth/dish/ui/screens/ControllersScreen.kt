// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishControllerCard
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishEmptyCard
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Controllers place (D-62, D-70): adaptive single-pane (< 840 dp) or two-pane (>= 840 dp)
 * list-detail surface hosting controller cards and the active detail pane.
 */
@Composable
fun ControllersScreen(
    controllers: List<DishControllerCardUi>,
    selectedSlotId: String?,
    showNoControllersEmpty: Boolean,
    onSelectSlot: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    onFixAction: (String) -> Unit,
    onAddController: () -> Unit,
    detailPane: @Composable (showBackButton: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val twoPane = maxWidth >= LIST_DETAIL_BREAKPOINT
        if (twoPane) {
            Row(modifier = Modifier.fillMaxSize()) {
                ControllersListPane(
                    controllers = controllers,
                    selectedSlotId = selectedSlotId,
                    showNoControllersEmpty = showNoControllersEmpty,
                    onSelectSlot = onSelectSlot,
                    onPrimaryAction = onPrimaryAction,
                    onSecondaryAction = onSecondaryAction,
                    onFixAction = onFixAction,
                    onAddController = onAddController,
                    modifier = Modifier.weight(LIST_PANE_WEIGHT),
                )
                VerticalDivider(color = DishTheme.colors.outlineSubtle)
                Column(modifier = Modifier.weight(DETAIL_PANE_WEIGHT).fillMaxHeight()) {
                    detailPane(false)
                }
            }
        } else if (selectedSlotId != null) {
            detailPane(true)
        } else {
            ControllersListPane(
                controllers = controllers,
                selectedSlotId = null,
                showNoControllersEmpty = showNoControllersEmpty,
                onSelectSlot = onSelectSlot,
                onPrimaryAction = onPrimaryAction,
                onSecondaryAction = onSecondaryAction,
                onFixAction = onFixAction,
                onAddController = onAddController,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ControllersListPane(
    controllers: List<DishControllerCardUi>,
    selectedSlotId: String?,
    showNoControllersEmpty: Boolean,
    onSelectSlot: (String) -> Unit,
    onPrimaryAction: (String) -> Unit,
    onSecondaryAction: (String) -> Unit,
    onFixAction: (String) -> Unit,
    onAddController: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = DishSpace.s8, vertical = DishSpace.s8),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = modifier.fillMaxSize(),
    ) {
        item(key = "hdr") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(bottom = DishSpace.s2),
            ) {
                Text(
                    text = stringResource(id = R.string.nav_controllers),
                    style = DishType.display,
                    color = DishTheme.colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(onClick = onAddController) {
                    Text(text = stringResource(id = R.string.action_add))
                }
            }
        }
        if (showNoControllersEmpty || controllers.isEmpty()) {
            item(key = "empty") {
                DishEmptyCard(
                    iconRes = R.drawable.ic_gamepad,
                    title = stringResource(id = R.string.dish_no_controllers_yet),
                    body = stringResource(id = R.string.dish_wired_bluetooth_or_on_screen),
                    actionLabel = stringResource(id = R.string.dish_add_a_controller),
                    onAction = onAddController,
                )
            }
        } else {
            items(controllers, key = { it.id }) { card ->
                DishControllerCard(
                    ui = card.copy(selected = card.id == selectedSlotId),
                    onOpenDetail = { onSelectSlot(card.id) },
                    onPrimaryAction = { onPrimaryAction(card.id) },
                    onSecondaryAction = { onSecondaryAction(card.id) },
                    onFixAction = { onFixAction(card.id) },
                )
            }
        }
    }
}

private val LIST_DETAIL_BREAKPOINT = 840.dp
private const val LIST_PANE_WEIGHT = 0.44f
private const val DETAIL_PANE_WEIGHT = 0.56f
