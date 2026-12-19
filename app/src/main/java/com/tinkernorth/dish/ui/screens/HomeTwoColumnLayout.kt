// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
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
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishCollapsingExpandedTitle
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import kotlin.math.max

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
    bottomClearance: Dp,
    compactHeight: Boolean,
    useMediumTopBar: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onResolveControllerMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    onResolveConnectionMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    controllerBatteryBadge: (@Composable (String) -> Unit)?,
    controllerTelemetryFooter: (@Composable (String) -> Unit)?,
    connectionStatusSuffix: (@Composable (String) -> Unit)?,
    connectionSessionTelemetry: (@Composable (DishPcCardUi) -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalDishReduceMotion.current
    val controllersEmpty = ui.showNoControllersEmpty || ui.controllers.isEmpty()
    val connectionsEmpty = ui.connections.isEmpty()
    val leftCount = if (controllersEmpty) 1 else ui.controllers.size
    val rightCount = if (connectionsEmpty) 1 else ui.connections.size
    val rowCount = max(leftCount, rightCount)
    val showSeeAll = homeShowsSeeAllControllers(ui)
    val showManage = homeShowsManageConnections(ui)

    val topPad = if (useMediumTopBar) 0.dp else verticalPad
    val bottomPad = verticalPad + bottomClearance

    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = pageInset, top = topPad, end = pageInset, bottom = bottomPad),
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
            item(key = "section_headers", contentType = "section_headers_row") {
                HomeTwoColumnSectionHeaders(showSeeAllControllers = showSeeAll, showManageConnections = showManage, onIntent = onIntent)
            }
            items(
                count = rowCount,
                key = { row -> "row:$row" },
                contentType = { row ->
                    val needsNet = ui.localNetworkNeedsPermission
                    homeTwoColumnRowContentType(row, controllersEmpty, leftCount, connectionsEmpty, needsNet, rightCount)
                },
            ) { index ->
                HomeTwoColumnRowAt(
                    index = index,
                    ui = ui,
                    controllersEmpty = controllersEmpty,
                    connectionsEmpty = connectionsEmpty,
                    onResolveControllerMenuItems = onResolveControllerMenuItems,
                    onResolveConnectionMenuItems = onResolveConnectionMenuItems,
                    controllerBatteryBadge = controllerBatteryBadge,
                    controllerTelemetryFooter = controllerTelemetryFooter,
                    connectionStatusSuffix = connectionStatusSuffix,
                    connectionSessionTelemetry = connectionSessionTelemetry,
                    onIntent = onIntent,
                    modifier = Modifier.dishAnimateItem(this, reduceMotion),
                )
            }
        }
    }
}

@Composable
private fun HomeTwoColumnRowAt(
    index: Int,
    ui: HomeScreenUi,
    controllersEmpty: Boolean,
    connectionsEmpty: Boolean,
    onResolveControllerMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    onResolveConnectionMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    controllerBatteryBadge: (@Composable (String) -> Unit)?,
    controllerTelemetryFooter: (@Composable (String) -> Unit)?,
    connectionStatusSuffix: (@Composable (String) -> Unit)?,
    connectionSessionTelemetry: (@Composable (DishPcCardUi) -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val showEmptyConn = connectionsEmpty && index == 0
    HomeTwoColumnRow(
        showEmptyControllers = controllersEmpty && index == 0,
        controller = if (controllersEmpty) null else ui.controllers.getOrNull(index),
        onResolveControllerMenuItems = onResolveControllerMenuItems,
        controllerBatteryBadge = controllerBatteryBadge,
        controllerTelemetryFooter = controllerTelemetryFooter,
        showEmptyConnections = showEmptyConn,
        connection = if (connectionsEmpty) null else ui.connections.getOrNull(index),
        onResolveConnectionMenuItems = onResolveConnectionMenuItems,
        connectionStatusSuffix = connectionStatusSuffix,
        connectionSessionTelemetry = connectionSessionTelemetry,
        scanningConnections = showEmptyConn && ui.scanningConnections,
        localNetworkNeedsPermission = showEmptyConn && ui.localNetworkNeedsPermission,
        localNetworkDenied = showEmptyConn && ui.localNetworkDenied,
        onIntent = onIntent,
        modifier = modifier,
    )
}

private fun homeTwoColumnRowContentType(
    row: Int,
    controllersEmpty: Boolean,
    leftCount: Int,
    connectionsEmpty: Boolean,
    localNetworkNeedsPermission: Boolean,
    rightCount: Int,
): String {
    val left =
        when {
            controllersEmpty && row == 0 -> "empty"
            row < leftCount -> "ctrl"
            else -> "spacer"
        }
    val right =
        when {
            connectionsEmpty && row == 0 -> if (localNetworkNeedsPermission) "primer" else "empty"
            row < rightCount -> "pc"
            else -> "spacer"
        }
    return "${left}_$right"
}

internal fun homeTwoColumnRowKey(
    index: Int,
    controllersEmpty: Boolean,
    controllerId: String?,
    connectionsEmpty: Boolean,
    connectionId: String?,
): String {
    val leftPart =
        when {
            controllersEmpty && index == 0 -> "empty_ctrl"
            controllerId != null -> "ctrl:$controllerId"
            else -> "none_ctrl"
        }
    val rightPart =
        when {
            connectionsEmpty && index == 0 -> "empty_conn"
            connectionId != null -> "conn:$connectionId"
            else -> "none_conn"
        }
    return "row:$leftPart:$rightPart"
}

@Composable
private fun HomeTwoColumnRow(
    showEmptyControllers: Boolean,
    controller: DishControllerCardUi?,
    onResolveControllerMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    controllerBatteryBadge: (@Composable (String) -> Unit)?,
    controllerTelemetryFooter: (@Composable (String) -> Unit)?,
    showEmptyConnections: Boolean,
    connection: DishPcCardUi?,
    onResolveConnectionMenuItems: ((String) -> DishList<DishCardMenuItem>)?,
    connectionStatusSuffix: (@Composable (String) -> Unit)?,
    connectionSessionTelemetry: (@Composable (DishPcCardUi) -> Unit)?,
    scanningConnections: Boolean,
    localNetworkNeedsPermission: Boolean,
    localNetworkDenied: Boolean,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
        verticalAlignment = Alignment.Top,
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            when {
                showEmptyControllers -> HomeEmptyControllersCard(onIntent = onIntent)
                controller != null ->
                    key(controller.id) {
                        HomeControllerCardItem(
                            card = controller,
                            onResolveMenuItems = onResolveControllerMenuItems,
                            batteryBadge = controllerBatteryBadge,
                            telemetryFooter = controllerTelemetryFooter,
                            onIntent = onIntent,
                        )
                    }
                else -> Spacer(modifier = Modifier.fillMaxWidth())
            }
        }
        Box(modifier = Modifier.weight(1f)) {
            when {
                showEmptyConnections ->
                    HomeEmptyConnectionsCard(
                        scanningConnections = scanningConnections,
                        localNetworkNeedsPermission = localNetworkNeedsPermission,
                        localNetworkDenied = localNetworkDenied,
                        onIntent = onIntent,
                    )
                connection != null ->
                    key(connection.id) {
                        HomeConnectionCardItem(
                            card = connection,
                            onResolveMenuItems = onResolveConnectionMenuItems,
                            statusSuffix = connectionStatusSuffix,
                            sessionTelemetry = connectionSessionTelemetry,
                            onIntent = onIntent,
                        )
                    }
                else -> Spacer(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
