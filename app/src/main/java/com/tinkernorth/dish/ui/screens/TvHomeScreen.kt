// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPlayCardUi
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishTvEmptyHomeCard
import com.tinkernorth.dish.ui.kit.DishTvPlayLane
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import com.tinkernorth.dish.ui.tv.TvHomeFocusTarget
import com.tinkernorth.dish.ui.tv.TvLaneActionKind
import com.tinkernorth.dish.ui.tv.TvLaneFocusSpec
import com.tinkernorth.dish.ui.tv.TvLaneTileSpec
import com.tinkernorth.dish.ui.tv.reconcileTvHomeFocus
import com.tinkernorth.dish.ui.tv.tvHomeStart

/**
 * TV Home screen (`D-92`, `dish-design/renderers/home_screens.py#_render_androidtv`):
 * - Scrolling `DISH` title (`48 dp` row) inside overscan-safe padding (`27 dp` V, `48 dp` end).
 * - Optional local network permission primer / refused banner above the lanes.
 * - Either `A0` (`Nothing to play yet` / `Add a connection`) when no Satellite PC is paired, or
 *   `PLAY` eyebrow + stacked full-width [DishTvPlayLane]s + one muted footer note underneath.
 * - Runs pure [reconcileTvHomeFocus] on launch and state changes so focus starts on the first
 *   playable control and never jumps away after a person has pressed a key.
 */
@Composable
internal fun TvHomeScreen(
    ui: HomeScreenUi,
    listState: LazyListState,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val laneSpecs = remember(ui.playCards) { tvLaneFocusSpecsFrom(ui.playCards) }
    val focusRegistry = remember { TvHomeFocusRegistry() }
    var previousLaneSpecs by remember { mutableStateOf<List<TvLaneFocusSpec>>(emptyList()) }
    var focusedTarget by remember { mutableStateOf<TvHomeFocusTarget?>(null) }
    var userPressedKey by remember { mutableStateOf(false) }

    val tabActive = LocalTvTabActive.current
    val drawerExpanded = LocalTvDrawerExpanded.current
    val drawerClosedToken = LocalTvDrawerClosedToken.current

    LaunchedEffect(laneSpecs, ui.localNetworkNeedsPermission, tabActive, drawerExpanded) {
        val next =
            reconcileTvHomeFocus(
                before = previousLaneSpecs,
                after = laneSpecs,
                current = focusedTarget,
                userPressedKey = userPressedKey,
                primerVisible = ui.localNetworkNeedsPermission,
            )
        previousLaneSpecs = laneSpecs
        val needsFocusMove = focusedTarget == null || next != focusedTarget
        focusedTarget = next
        if (needsFocusMove && tabActive && !drawerExpanded) {
            focusTargetInList(listState, next, laneSpecs, ui.localNetworkNeedsPermission, focusRegistry)
        }
    }

    LaunchedEffect(tabActive, drawerExpanded, drawerClosedToken) {
        val canFocusHome = tabActive && !drawerExpanded
        val needsRestore = drawerClosedToken > 0 || focusedTarget != null
        if (canFocusHome && needsRestore) {
            val target = focusedTarget ?: tvHomeStart(laneSpecs, ui.localNetworkNeedsPermission)
            focusTargetInList(listState, target, laneSpecs, ui.localNetworkNeedsPermission, focusRegistry)
        }
    }

    val keyTracker = remember { TvHomeKeyTracker { userPressedKey = true } }

    TvHomeList(
        ui = ui,
        listState = listState,
        focusRegistry = focusRegistry,
        keyTracker = keyTracker,
        onFocusedTarget = { focusedTarget = it },
        onIntent = onIntent,
        modifier = modifier,
    )
}

@Composable
private fun TvHomeList(
    ui: HomeScreenUi,
    listState: LazyListState,
    focusRegistry: TvHomeFocusRegistry,
    keyTracker: TvHomeKeyTracker,
    onFocusedTarget: (TvHomeFocusTarget) -> Unit,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(top = TV_SAFE_VERTICAL, end = TV_SAFE_HORIZONTAL, bottom = TV_SAFE_VERTICAL),
        verticalArrangement = Arrangement.spacedBy(TV_HOME_ITEM_GAP),
        modifier = modifier.fillMaxSize().onPreviewKeyEvent(keyTracker::handle),
    ) {
        item(key = "tv_title", contentType = "tv_title") { TvHomeTitleRow() }
        if (ui.localNetworkNeedsPermission) {
            item(key = "tv_local_network_primer", contentType = "tv_primer") {
                TvLocalNetworkPrimerCard(
                    denied = ui.localNetworkDenied,
                    focusRequester = focusRegistry.requesterFor(TvHomeFocusTarget.Primer),
                    onFocused = { onFocusedTarget(TvHomeFocusTarget.Primer) },
                    onGrant = { onIntent(HomeIntent.GrantLocalNetwork) },
                    onOpenSettings = { onIntent(HomeIntent.OpenLocalNetworkSettings) },
                )
            }
        }
        if (ui.playCards.isEmpty()) {
            item(key = "tv_empty_home", contentType = "tv_empty_home") {
                DishTvEmptyHomeCard(
                    onAddConnection = { onIntent(HomeIntent.OpenConnections) },
                    actionFocusRequester = focusRegistry.requesterFor(TvHomeFocusTarget.EmptyAction),
                    onActionFocused = { onFocusedTarget(TvHomeFocusTarget.EmptyAction) },
                    modifier = Modifier.tvLeftEdgeOpensDrawer(),
                )
            }
        } else {
            item(key = "tv_play_eyebrow", contentType = "tv_section_eyebrow") {
                DishEyebrow(text = stringResource(id = R.string.dish_play), modifier = Modifier.padding(bottom = TV_EYEBROW_EXTRA_BOTTOM))
            }
            items(items = ui.playCards, key = { it.id }, contentType = { "tv_play_lane" }) { card ->
                TvHomePlayLaneItem(card, focusRegistry, onFocusedTarget, onIntent)
            }
            item(key = "tv_controllers_note", contentType = "tv_controllers_note") {
                DishText(
                    text = stringResource(id = R.string.dish_controllers_connect_through_dish_on_your_phone),
                    style = DishType.detail,
                    color = DishTheme.colors.muted,
                    modifier = Modifier.padding(top = TV_NOTE_TOP_GAP),
                )
            }
        }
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
            card.stopAction != null -> TvLaneActionKind.STOP
            else -> null
        }
    DishTvPlayLane(
        ui = card,
        onOpenDetail = { onIntent(HomeIntent.OpenPlayDetail(card.id)) },
        onTileClick = { appId -> onIntent(HomeIntent.PlayTile(card.id, appId)) },
        onStopClick = { onIntent(HomeIntent.PlayStop(card.id)) },
        onFixClick = { onIntent(HomeIntent.PlayFix(card.id)) },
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

@Composable
private fun TvHomeTitleRow() {
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier.fillMaxWidth().height(TV_HOME_TITLE_HEIGHT),
    ) {
        DishText(
            text = stringResource(id = R.string.brand_name),
            style = DishType.display,
            color = DishTheme.colors.onSurface,
            modifier = Modifier.semantics { heading() },
        )
    }
}

@Composable
private fun TvLocalNetworkPrimerCard(
    denied: Boolean,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onGrant: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val bodyRes = if (denied) R.string.local_network_denied_body else R.string.local_network_primer_body
    val primaryLabelRes = if (denied) R.string.local_network_open_settings else R.string.action_continue
    val onClick = if (denied) onOpenSettings else onGrant
    DishCard(bandTone = DishTone.WARNING, modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishIcon(
                iconRes = R.drawable.ic_satellite,
                tint = DishTheme.colors.warning,
                size = DishSize.glyphLg,
            )
            DishText(
                text = stringResource(id = R.string.local_network_primer_title),
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
            )
            DishText(
                text = stringResource(id = bodyRes),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
            Spacer(modifier = Modifier.height(DishSpace.s1))
            DishPrimaryButton(
                text = stringResource(id = primaryLabelRes),
                onClick = onClick,
                modifier =
                    Modifier
                        .focusRequester(focusRequester)
                        .onFocusChanged { notifyPrimerFocused(it, onFocused) },
            )
        }
    }
}

private fun notifyPrimerFocused(
    state: FocusState,
    onFocused: () -> Unit,
) {
    if (state.isFocused) onFocused()
}

@Stable
private class TvHomeFocusRegistry {
    private val requesters = HashMap<TvHomeFocusTarget, FocusRequester>()

    fun requesterFor(target: TvHomeFocusTarget): FocusRequester = requesters.getOrPut(target) { FocusRequester() }
}

@Stable
private class TvHomeKeyTracker(
    private val onKeyPressed: () -> Unit,
) {
    fun handle(event: KeyEvent): Boolean {
        if (event.type == KeyEventType.KeyDown) {
            onKeyPressed()
        }
        return false
    }
}

internal fun tvLaneFocusSpecsFrom(playCards: DishList<DishPlayCardUi>): List<TvLaneFocusSpec> =
    playCards.map { card ->
        TvLaneFocusSpec(
            id = card.id,
            tiles =
                card.tiles.map { tile ->
                    TvLaneTileSpec(
                        id = tile.id,
                        name = tile.label,
                        isAllApps = tile.isAllApps,
                        enabled = tile.enabled,
                    )
                },
            hasFix = card.fixAction != null,
            hasStop = card.stopAction != null,
        )
    }

private suspend fun focusTargetInList(
    listState: LazyListState,
    target: TvHomeFocusTarget,
    lanes: List<TvLaneFocusSpec>,
    primerVisible: Boolean,
    registry: TvHomeFocusRegistry,
) {
    val itemIndex = tvHomeLazyItemIndexFor(target, lanes, primerVisible)
    if (itemIndex != null) {
        val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == itemIndex }
        if (!visible) {
            listState.scrollToItem(itemIndex)
        }
    }
    registry.requesterFor(target).requestFocusWithRetry()
}

private fun tvHomeLazyItemIndexFor(
    target: TvHomeFocusTarget,
    lanes: List<TvLaneFocusSpec>,
    primerVisible: Boolean,
): Int? {
    val primerOffset = if (primerVisible) 1 else 0
    return when (target) {
        TvHomeFocusTarget.Primer -> if (primerVisible) 1 else null
        TvHomeFocusTarget.EmptyAction -> 1 + primerOffset
        is TvHomeFocusTarget.LaneHeader -> laneItemIndex(target.laneId, lanes, primerOffset)
        is TvHomeFocusTarget.LaneTile -> laneItemIndex(target.laneId, lanes, primerOffset)
        is TvHomeFocusTarget.LaneAction -> laneItemIndex(target.laneId, lanes, primerOffset)
    }
}

private fun laneItemIndex(
    laneId: String,
    lanes: List<TvLaneFocusSpec>,
    primerOffset: Int,
): Int? {
    val lanePos = lanes.indexOfFirst { it.id == laneId }
    if (lanePos < 0) return null
    // index 0 = title, optional primer, eyebrow, then lanes
    return 2 + primerOffset + lanePos
}

private val TV_HOME_TITLE_HEIGHT = 48.dp
private val TV_HOME_ITEM_GAP = 12.dp
private val TV_EYEBROW_EXTRA_BOTTOM = 0.dp
private val TV_NOTE_TOP_GAP = 4.dp
