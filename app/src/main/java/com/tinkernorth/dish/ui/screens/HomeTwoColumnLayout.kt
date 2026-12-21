// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.kit.DishBindingCardUi
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishCollapsingExpandedTitle
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.kit.rememberDishClearedContentPadding
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace

internal fun homeCanPullToRefresh(ui: HomeScreenUi): Boolean =
    !ui.localNetworkNeedsPermission && !ui.localNetworkDenied && !ui.discoveryBlockedByNetwork

internal fun homePullRefreshIndicatorActive(ui: HomeScreenUi): Boolean = homeCanPullToRefresh(ui) && ui.manualScanningConnections

@Composable
internal fun HomeTwoColumnLayout(
    ui: HomeScreenUi,
    title: String,
    listState: LazyListState,
    pageInset: Dp,
    verticalPad: Dp,
    compactHeight: Boolean,
    useMediumTopBar: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onResolveBindingMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    bindingBatteryBadge: (@Composable (String) -> Unit)?,
    bindingTelemetryFooter: (@Composable (String) -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalDishReduceMotion.current
    val bindings = ui.bindings
    val rowCount = (bindings.size + 1) / 2
    val topPad = if (useMediumTopBar) 0.dp else verticalPad
    val contentPadding = rememberDishClearedContentPadding(pageInset, topPad, pageInset, verticalPad)

    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            modifier = Modifier.widthIn(max = DishLayout.contentMaxGrid).fillMaxSize(),
        ) {
            if (useMediumTopBar) {
                item(key = "expanded_title", contentType = "expanded_title") {
                    DishCollapsingExpandedTitle(title = title, listState = listState)
                }
            } else {
                item(key = "header", contentType = "home_header") {
                    HomeTopHeaderRow(compactHeight = compactHeight, headerAccessory = headerAccessory)
                }
            }
            homeReadinessStripItems(ui = ui, onIntent = onIntent)
            item(key = "bindings_hdr", contentType = "section_header") {
                HomeBindingsHeader(showAction = homeShowsHeaderAddBinding(ui), onIntent = onIntent)
            }
            if (bindings.isEmpty()) {
                item(key = "bindings_empty", contentType = "bindings_empty_card") {
                    HomeEmptyBindingsCard(onIntent = onIntent)
                }
            } else {
                items(
                    count = rowCount,
                    key = { rowIndex ->
                        val left = bindings[rowIndex * 2]
                        val right = bindings.getOrNull(rowIndex * 2 + 1)
                        homeTwoColumnBindingRowKey(leftId = left.id, rightId = right?.id)
                    },
                    contentType = { rowIndex ->
                        val hasRight = rowIndex * 2 + 1 < bindings.size
                        homeTwoColumnBindingRowContentType(hasRight = hasRight)
                    },
                ) { rowIndex ->
                    val left = bindings[rowIndex * 2]
                    val right = bindings.getOrNull(rowIndex * 2 + 1)
                    HomeTwoColumnBindingRow(
                        left = left,
                        right = right,
                        onResolveBindingMenuItems = onResolveBindingMenuItems,
                        bindingBatteryBadge = bindingBatteryBadge,
                        bindingTelemetryFooter = bindingTelemetryFooter,
                        onIntent = onIntent,
                        modifier = Modifier.dishAnimateItem(this, reduceMotion),
                    )
                }
            }
        }
    }
}

internal fun homeTwoColumnBindingRowKey(
    leftId: String,
    rightId: String?,
): String = if (rightId != null) "row:bind:$leftId:bind:$rightId" else "row:bind:$leftId:spacer"

internal fun homeTwoColumnBindingRowContentType(hasRight: Boolean): String = if (hasRight) "bind_bind" else "bind_spacer"

@Composable
private fun HomeTwoColumnBindingRow(
    left: DishBindingCardUi,
    right: DishBindingCardUi?,
    onResolveBindingMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    bindingBatteryBadge: (@Composable (String) -> Unit)?,
    bindingTelemetryFooter: (@Composable (String) -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
        verticalAlignment = Alignment.Top,
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            key(left.id) {
                HomeBindingCardItem(
                    card = left,
                    onResolveMenuItems = onResolveBindingMenuItems,
                    batteryBadge = bindingBatteryBadge,
                    telemetryFooter = bindingTelemetryFooter,
                    onIntent = onIntent,
                )
            }
        }
        Box(modifier = Modifier.weight(1f)) {
            if (right != null) {
                key(right.id) {
                    HomeBindingCardItem(
                        card = right,
                        onResolveMenuItems = onResolveBindingMenuItems,
                        batteryBadge = bindingBatteryBadge,
                        telemetryFooter = bindingTelemetryFooter,
                        onIntent = onIntent,
                    )
                }
            } else {
                Spacer(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
