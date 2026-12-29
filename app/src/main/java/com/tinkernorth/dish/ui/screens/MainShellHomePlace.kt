// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.ui.kit.DishBindingCardUi
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.ControllerRow

@Composable
internal fun HomePlaceHost(
    sources: MainShellComposeSources,
    listState: LazyListState,
    compactUpdateSlot: (@Composable () -> Unit)?,
    onIntent: (ShellIntent) -> Unit,
) {
    val context = LocalContext.current
    val mainVm = sources.viewModels.main
    val connVm = sources.viewModels.connections
    val mainUi by mainVm.structuralUiState.collectAsStateWithLifecycle()
    val connUi by connVm.ui.collectAsStateWithLifecycle()
    val hostFeatures by sources.hostFeatures.state.collectAsStateWithLifecycle()
    val micPermissionGranted by sources.viewModels.detail.micPermissionGranted
        .collectAsStateWithLifecycle()
    val needsLocalNetwork by sources.foregroundDiscovery.localNetworkNeedsPermission.collectAsStateWithLifecycle()
    val deniedLocalNetwork by sources.foregroundDiscovery.localNetworkDenied.collectAsStateWithLifecycle()
    val networkBlocked by sources.blockerFeed.isNetworkBlocked.collectAsStateWithLifecycle()
    val rows = remember(mainUi) { controllerRowsFrom(mainUi) }
    val rowsById = remember(rows) { rows.associateBy { it.slot.id } }
    val playCards = rememberHomePlayCards(context, sources, connUi, hostFeatures)
    val bindingCards = rememberHomeBindingCards(context, rows, hostFeatures, micPermissionGranted)
    val availableControllers =
        remember(context, rows) {
            availableControllerRows(rows).map { controllerCardUiFrom(context, it) }.toDishList()
        }
    val playCardIds = remember(playCards) { playCards.mapTo(hashSetOf()) { it.id } }
    val availableConnections =
        remember(context, connUi, rowsById, playCardIds) {
            availableConnectionCards(context, connUi, rowsById, excludeIds = playCardIds)
        }
    val homeUi =
        homeScreenUiFor(
            playCards,
            bindingCards,
            availableControllers,
            availableConnections,
            connUi,
            needsLocalNetwork,
            deniedLocalNetwork,
            networkBlocked,
        )
    val resolveBindingMenu =
        remember(context, mainVm, sources.hostFeatures) {
            { slotId: String -> resolveBindingMenuForSlot(context, mainVm, sources.hostFeatures.state.value, slotId) }
        }
    HomeScreen(
        ui = homeUi,
        listState = listState,
        onIntent = { onIntent(mapHomeIntent(it)) },
        headerAccessory = compactUpdateSlot,
        cards =
            HomeCardCallbacks(
                controllerCardActions(mainVm, rowsById, onIntent),
                connectionCardActions(connVm, onIntent),
                resolveBindingMenu,
                rememberResolvePlayMenu(context, sources),
                { id -> ControllerBatteryLeaf(id, rowsById[id], mainVm) },
                { id -> BindingRateLeaf(id, rowsById[id], mainVm) },
            ),
    )
}

@Composable
private fun rememberHomeBindingCards(
    context: Context,
    rows: List<ControllerRow>,
    hostFeatures: Map<String, HostFeatureSet>,
    micPermissionGranted: Boolean,
): DishList<DishBindingCardUi> =
    remember(context, rows, hostFeatures, micPermissionGranted) {
        rows
            .mapNotNull { row ->
                val features = row.slot.boundConnectionId?.let { hostFeatures[it] }
                bindingCardUiFrom(context, row, hostFeatures = features, micPermissionGranted = micPermissionGranted)
            }.toDishList()
    }
