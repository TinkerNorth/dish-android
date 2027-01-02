// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.os.Build
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.kit.rememberDishClearedContentPadding
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace

@Composable
internal fun rememberConnectionsPlaceUi(
    sources: MainShellComposeSources,
    connUi: ConnectionsUiState,
    selectedConnectionId: String?,
    isTv: Boolean,
): ConnectionsScreenUi {
    val context = LocalContext.current
    val blockers by sources.blockerFeed.blockers.collectAsStateWithLifecycle(initialValue = emptyList())
    val fgDiscovery by sources.foregroundDiscovery.foregroundDiscoveryActive.collectAsStateWithLifecycle()
    val needsLocalNetwork by sources.foregroundDiscovery.localNetworkNeedsPermission.collectAsStateWithLifecycle()
    val deniedLocalNetwork by sources.foregroundDiscovery.localNetworkDenied.collectAsStateWithLifecycle()
    val partitionedCards =
        remember(context, connUi, selectedConnectionId, isTv) {
            partitionedPcCardsForPlatform(context, connUi, selectedConnectionId, includeLiveTelemetry = false, isTelevision = isTv)
        }
    val manualScanning = connUi.scanning || connUi.moonlightScanning
    val supportsBluetooth = !isTv && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    return remember(
        partitionedCards,
        blockers,
        fgDiscovery,
        manualScanning,
        needsLocalNetwork,
        deniedLocalNetwork,
        selectedConnectionId,
        supportsBluetooth,
    ) {
        ConnectionsScreenUi(
            pairedCards = partitionedCards.paired,
            foundCards = partitionedCards.found,
            blockers = blockers,
            scanning = fgDiscovery || manualScanning,
            manualScanning = manualScanning,
            localNetworkNeedsPermission = needsLocalNetwork,
            localNetworkDenied = deniedLocalNetwork,
            selectedConnectionId = selectedConnectionId,
            supportsBluetoothHost = supportsBluetooth,
        )
    }
}

internal val LocalConnectionsStandaloneHost = compositionLocalOf { false }

@Composable
internal fun rememberConnectionsListPadding(
    isTv: Boolean,
    inset: Dp,
    compactHeight: Boolean,
    extraBottomPadding: Dp,
    standaloneHost: Boolean = false,
): PaddingValues {
    val verticalPad = if (compactHeight) DishSpace.s4 else DishSpace.s6
    return if (isTv) {
        rememberDishClearedContentPadding(
            start = if (standaloneHost) TV_SAFE_HORIZONTAL else TV_HALO_GUTTER,
            top = if (standaloneHost) TV_SAFE_VERTICAL else DishSpace.s4,
            end = TV_SAFE_HORIZONTAL,
            baseBottom = TV_SAFE_VERTICAL + extraBottomPadding,
        )
    } else {
        rememberDishClearedContentPadding(inset, verticalPad, inset, verticalPad + extraBottomPadding)
    }
}

internal fun Modifier.connectionsScanBarPadding(
    isTv: Boolean,
    standaloneHost: Boolean,
    inset: Dp,
): Modifier =
    if (isTv) {
        padding(
            start = if (standaloneHost) TV_SAFE_HORIZONTAL else TV_HALO_GUTTER,
            end = TV_SAFE_HORIZONTAL,
            top = DishSpace.s2,
            bottom = DishSpace.s2,
        )
    } else {
        padding(horizontal = inset, vertical = DishSpace.s2)
    }

internal fun LazyListScope.connectionsSectionCards(
    cards: List<DishPcCardUi>,
    selectedConnectionId: String?,
    prefix: String,
    isTv: Boolean,
    reduceMotion: Boolean,
    callbacks: ConnectionCardCallbacks,
) {
    if (isTv) {
        tvConnectionsCardPairs(cards, selectedConnectionId, prefix, reduceMotion, callbacks)
    } else {
        items(items = cards, key = { it.id }, contentType = { "pc_card" }) { card ->
            ConnectionsCardRow(
                card = card,
                selected = card.id == selectedConnectionId,
                callbacks = callbacks,
                modifier = Modifier.dishAnimateItem(this, reduceMotion),
            )
        }
    }
}

private fun LazyListScope.tvConnectionsCardPairs(
    cards: List<DishPcCardUi>,
    selectedConnectionId: String?,
    prefix: String,
    reduceMotion: Boolean,
    callbacks: ConnectionCardCallbacks,
) {
    val pairs = cards.chunked(2)
    items(
        items = pairs,
        key = { row -> homeCardRowKey(prefix, row[0].id, row.getOrNull(1)?.id) },
        contentType = { "tv_pc_card_row" },
    ) { pair ->
        Row(
            horizontalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            modifier = Modifier.fillMaxWidth().tvLeftEdgeOpensDrawer().dishAnimateItem(this, reduceMotion),
        ) {
            ConnectionsCardRow(
                card = pair[0],
                selected = pair[0].id == selectedConnectionId,
                callbacks = callbacks,
                modifier = Modifier.weight(1f),
            )
            val right = pair.getOrNull(1)
            if (right != null) {
                ConnectionsCardRow(
                    card = right,
                    selected = right.id == selectedConnectionId,
                    callbacks = callbacks,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun ConnectionsSinglePaneSlot(
    isTv: Boolean,
    paneActive: Boolean,
    animatedConnectionId: String?,
    listFocusRequester: FocusRequester,
    detailFocusRequester: FocusRequester,
    listContent: @Composable (Modifier) -> Unit,
    detailPane: @Composable (showBackButton: Boolean, connectionId: String?) -> Unit,
    listFallbackFocusRequester: FocusRequester = FocusRequester.Default,
) {
    val paneGateModifier =
        if (isTv) {
            Modifier
                .fillMaxSize()
                .focusProperties {
                    if (!paneActive) {
                        canFocus = false
                        onEnter = { cancelFocusChange() }
                    }
                }.focusGroup()
        } else {
            Modifier.fillMaxSize()
        }
    Box(modifier = paneGateModifier) {
        if (animatedConnectionId != null) {
            val detailModifier =
                if (isTv) {
                    Modifier.fillMaxSize().focusRequester(detailFocusRequester).focusGroup()
                } else {
                    Modifier.fillMaxSize()
                }
            Box(modifier = detailModifier) {
                detailPane(true, animatedConnectionId)
            }
        } else {
            val paneModifier =
                if (isTv) {
                    Modifier
                        .fillMaxSize()
                        .focusRequester(listFocusRequester)
                        .focusRestorer(fallback = listFallbackFocusRequester)
                        .focusGroup()
                } else {
                    Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize()
                }
            Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
                listContent(paneModifier)
            }
        }
    }
}

internal enum class ConnectionsHeaderFirstFocus {
    CUSTOM,
    BLUETOOTH,
    SCAN,
    NONE,
}

internal fun firstHeaderFocusFor(actions: ConnectionsHeaderActionsUi): ConnectionsHeaderFirstFocus =
    when {
        actions.showCustomConnection -> ConnectionsHeaderFirstFocus.CUSTOM
        actions.showPairBluetooth -> ConnectionsHeaderFirstFocus.BLUETOOTH
        actions.showScanAgain -> ConnectionsHeaderFirstFocus.SCAN
        else -> ConnectionsHeaderFirstFocus.NONE
    }

internal fun Modifier.headerFocusIf(
    isFirst: Boolean,
    requester: FocusRequester?,
): Modifier = if (isFirst && requester != null) focusRequester(requester) else this
