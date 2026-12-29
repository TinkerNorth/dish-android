// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishBindingCard
import com.tinkernorth.dish.ui.kit.DishBindingCardUi
import com.tinkernorth.dish.ui.kit.DishControllerCard
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPlayCardUi
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTvEmptyHomeCard
import com.tinkernorth.dish.ui.kit.DishTvPlayLane
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import com.tinkernorth.dish.ui.tv.TvHomeFocusTarget
import com.tinkernorth.dish.ui.tv.TvLaneActionKind

internal fun LazyListScope.tvHomePlaySections(
    playCards: DishList<DishPlayCardUi>,
    focusRegistry: TvHomeFocusRegistry,
    onFocusedTarget: (TvHomeFocusTarget) -> Unit,
    onIntent: (HomeIntent) -> Unit,
) {
    if (playCards.isEmpty()) {
        item(key = "tv_empty_home", contentType = "tv_empty_home") {
            TvHomeEmptyCardItem(
                focusRegistry = focusRegistry,
                onFocusedTarget = onFocusedTarget,
                onIntent = onIntent,
            )
        }
    } else {
        item(key = "tv_play_eyebrow", contentType = "tv_section_eyebrow") {
            DishEyebrow(
                text = stringResource(id = R.string.dish_play),
                modifier = Modifier.padding(bottom = TV_SECTION_EYEBROW_BOTTOM),
            )
        }
        items(items = playCards, key = { it.id }, contentType = { "tv_play_lane" }) { card ->
            TvHomePlayLaneItem(card, focusRegistry, onFocusedTarget, onIntent)
        }
    }
}

@Composable
private fun TvHomeEmptyCardItem(
    focusRegistry: TvHomeFocusRegistry,
    onFocusedTarget: (TvHomeFocusTarget) -> Unit,
    onIntent: (HomeIntent) -> Unit,
) {
    DishTvEmptyHomeCard(
        onAddConnection = { onIntent(HomeIntent.OpenConnections) },
        actionFocusRequester = focusRegistry.requesterFor(TvHomeFocusTarget.EmptyAction),
        onActionFocused = { onFocusedTarget(TvHomeFocusTarget.EmptyAction) },
        modifier = Modifier.tvLeftEdgeOpensDrawer(),
    )
}

internal fun LazyListScope.tvHomeControllerSections(
    bindingRows: List<DishList<DishBindingCardUi>>,
    controllerRows: List<DishList<DishControllerCardUi>>,
    hasPlayCards: Boolean,
    cards: HomeCardCallbacks?,
    focusRegistry: TvHomeFocusRegistry,
    onFocusedTarget: (TvHomeFocusTarget) -> Unit,
    onIntent: (HomeIntent) -> Unit,
) {
    if (bindingRows.isNotEmpty()) {
        item(key = "tv_bindings_eyebrow", contentType = "tv_section_eyebrow") {
            DishEyebrow(
                text = stringResource(id = R.string.home_section_bindings),
                modifier = Modifier.padding(top = TV_SECTION_NOTE_TOP_GAP),
            )
        }
        items(items = bindingRows, key = { row -> "tv_bind_row_${row.first().id}" }, contentType = { "tv_bind_row" }) { pair ->
            TvHomeBindingPairRow(pair, cards, focusRegistry, onFocusedTarget, onIntent)
        }
    }
    if (controllerRows.isNotEmpty()) {
        item(key = "tv_controllers_eyebrow", contentType = "tv_section_eyebrow") {
            DishEyebrow(
                text = stringResource(id = R.string.home_section_controllers),
                modifier = Modifier.padding(top = TV_SECTION_NOTE_TOP_GAP),
            )
        }
        items(items = controllerRows, key = { row -> "tv_ctrl_row_${row.first().id}" }, contentType = { "tv_ctrl_row" }) { pair ->
            TvHomeControllerPairRow(pair, cards, focusRegistry, onFocusedTarget)
        }
    }
    if (hasPlayCards && bindingRows.isEmpty() && controllerRows.isEmpty()) {
        item(key = "tv_controllers_note", contentType = "tv_controllers_note") {
            DishText(
                text = stringResource(id = R.string.dish_tv_empty_controllers_note),
                style = DishType.detail,
                color = DishTheme.colors.muted,
                modifier = Modifier.padding(top = TV_SECTION_NOTE_TOP_GAP),
            )
        }
    }
}

@Composable
private fun TvHomeBindingPairRow(
    pair: DishList<DishBindingCardUi>,
    cards: HomeCardCallbacks?,
    focusRegistry: TvHomeFocusRegistry,
    onFocusedTarget: (TvHomeFocusTarget) -> Unit,
    onIntent: (HomeIntent) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = Modifier.fillMaxWidth(),
    ) {
        pair.forEachIndexed { index, item ->
            val edgeModifier = if (index == 0) Modifier.tvLeftEdgeOpensDrawer() else Modifier
            val cardModifier =
                Modifier
                    .weight(1f)
                    .then(edgeModifier)
                    .focusRequester(focusRegistry.requesterFor(TvHomeFocusTarget.BindingCard(item.id)))
                    .onFocusChanged { notifyFocusedTarget(it) { onFocusedTarget(TvHomeFocusTarget.BindingCard(item.id)) } }
            DishBindingCard(
                ui = item,
                onEditBinding = { onIntent(HomeIntent.OpenBinding(item.id)) },
                batteryBadge = cards?.bindingBatteryBadge?.let { badge -> { badge(item.id) } },
                telemetryFooter = cards?.bindingTelemetryFooter?.let { footer -> { footer(item.id) } },
                modifier = cardModifier,
            )
        }
        if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
    }
}

@Composable
private fun TvHomeControllerPairRow(
    pair: DishList<DishControllerCardUi>,
    cards: HomeCardCallbacks?,
    focusRegistry: TvHomeFocusRegistry,
    onFocusedTarget: (TvHomeFocusTarget) -> Unit,
) {
    val controllerActions = cards?.controllers
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = Modifier.fillMaxWidth(),
    ) {
        pair.forEachIndexed { index, item ->
            val edgeModifier = if (index == 0) Modifier.tvLeftEdgeOpensDrawer() else Modifier
            val cardModifier =
                Modifier
                    .weight(1f)
                    .then(edgeModifier)
                    .focusRequester(focusRegistry.requesterFor(TvHomeFocusTarget.ControllerCard(item.id)))
                    .onFocusChanged { notifyFocusedTarget(it) { onFocusedTarget(TvHomeFocusTarget.ControllerCard(item.id)) } }
            DishControllerCard(
                ui = item,
                onOpenDetail = { controllerActions?.onSelectSlot?.invoke(item.id) },
                onPrimaryAction = { controllerActions?.onPrimaryAction?.invoke(item.id) },
                onFixAction = { controllerActions?.onFixAction?.invoke(item.id) },
                batteryBadge = controllerActions?.batteryBadge?.let { badge -> { badge(item.id) } },
                modifier = cardModifier,
            )
        }
        if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
    }
}

@Composable
private fun TvHomePlayLaneItem(
    card: DishPlayCardUi,
    focusRegistry: TvHomeFocusRegistry,
    onFocusedTarget: (TvHomeFocusTarget) -> Unit,
    onIntent: (HomeIntent) -> Unit,
) {
    val actionKind =
        when {
            card.fixAction != null -> TvLaneActionKind.FIX
            card.liveActions.isNotEmpty() -> TvLaneActionKind.STOP
            card.stopAction != null -> TvLaneActionKind.STOP
            else -> null
        }
    DishTvPlayLane(
        ui = card,
        onOpenDetail = { onIntent(HomeIntent.OpenPlayDetail(card.id)) },
        onTileClick = { appId -> onIntent(HomeIntent.PlayTile(card.id, appId)) },
        onStopClick = { onIntent(HomeIntent.PlayStop(card.id)) },
        onFixClick = { onIntent(HomeIntent.PlayFix(card.id)) },
        onLiveActionClick = { actionId -> onIntent(HomeIntent.PlayLiveAction(card.id, actionId)) },
        modifier = Modifier.tvLeftEdgeOpensDrawer(),
        headerFocusRequester = focusRegistry.requesterFor(TvHomeFocusTarget.LaneHeader(card.id)),
        tileFocusRequesterFor = { index, tileId ->
            focusRegistry.requesterFor(TvHomeFocusTarget.LaneTile(card.id, index, tileId))
        },
        actionFocusRequester =
            actionKind?.let { kind ->
                focusRegistry.requesterFor(TvHomeFocusTarget.LaneAction(card.id, kind))
            },
        onHeaderFocused = { onFocusedTarget(TvHomeFocusTarget.LaneHeader(card.id)) },
        onTileFocused = { index, tileId -> onFocusedTarget(TvHomeFocusTarget.LaneTile(card.id, index, tileId)) },
        onActionFocused = actionKind?.let { kind -> { onFocusedTarget(TvHomeFocusTarget.LaneAction(card.id, kind)) } },
    )
}

private val TV_SECTION_EYEBROW_BOTTOM = 0.dp
private val TV_SECTION_NOTE_TOP_GAP = 4.dp
