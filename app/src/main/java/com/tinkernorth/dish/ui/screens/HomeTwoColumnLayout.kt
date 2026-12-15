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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishPcCardUi
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import kotlin.math.max

@Composable
internal fun HomeTwoColumnLayout(
    ui: HomeScreenUi,
    listState: LazyListState,
    pageInset: Dp,
    verticalPad: Dp,
    bottomClearance: Dp,
    compactHeight: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val controllersEmpty = ui.showNoControllersEmpty || ui.controllers.isEmpty()
    val connectionsEmpty = ui.connections.isEmpty()
    val leftCount = if (controllersEmpty) 1 else ui.controllers.size
    val rightCount = if (connectionsEmpty) 1 else ui.connections.size
    val rowCount = max(leftCount, rightCount)
    val showSeeAll = homeShowsSeeAllControllers(ui)
    val showManage = homeShowsManageConnections(ui)

    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = pageInset, top = verticalPad, end = pageInset, bottom = verticalPad + bottomClearance),
            verticalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            modifier = Modifier.widthIn(max = DishLayout.contentMaxGrid).fillMaxSize(),
        ) {
            item(key = "header", contentType = "home_header") {
                HomeTopHeaderRow(compactHeight = compactHeight, headerAccessory = headerAccessory)
            }
            item(key = "section_headers", contentType = "section_headers_row") {
                HomeTwoColumnSectionHeaders(showSeeAllControllers = showSeeAll, showManageConnections = showManage, onIntent = onIntent)
            }
            items(
                count = rowCount,
                key = { row ->
                    val controllerId = if (controllersEmpty) null else ui.controllers.getOrNull(row)?.id
                    val connectionId = if (connectionsEmpty) null else ui.connections.getOrNull(row)?.id
                    homeTwoColumnRowKey(row, controllersEmpty, controllerId, connectionsEmpty, connectionId)
                },
                contentType = { row ->
                    homeTwoColumnRowContentType(row, controllersEmpty, leftCount, connectionsEmpty, rightCount)
                },
            ) { index ->
                HomeTwoColumnRowSlot(index, controllersEmpty, connectionsEmpty, ui, onIntent)
            }
        }
    }
}

private fun homeTwoColumnRowContentType(
    row: Int,
    controllersEmpty: Boolean,
    leftCount: Int,
    connectionsEmpty: Boolean,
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
            connectionsEmpty && row == 0 -> "empty"
            row < rightCount -> "pc"
            else -> "spacer"
        }
    return "${left}_$right"
}

@Composable
private fun HomeTwoColumnRowSlot(
    index: Int,
    controllersEmpty: Boolean,
    connectionsEmpty: Boolean,
    ui: HomeScreenUi,
    onIntent: (HomeIntent) -> Unit,
) {
    val showEmptyConn = connectionsEmpty && index == 0
    HomeTwoColumnRow(
        showEmptyControllers = controllersEmpty && index == 0,
        controller = if (controllersEmpty) null else ui.controllers.getOrNull(index),
        showEmptyConnections = showEmptyConn,
        connection = if (connectionsEmpty) null else ui.connections.getOrNull(index),
        scanningConnections = showEmptyConn && ui.scanningConnections,
        localNetworkNeedsPermission = showEmptyConn && ui.localNetworkNeedsPermission,
        localNetworkDenied = showEmptyConn && ui.localNetworkDenied,
        onIntent = onIntent,
    )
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
    showEmptyConnections: Boolean,
    connection: DishPcCardUi?,
    scanningConnections: Boolean,
    localNetworkNeedsPermission: Boolean,
    localNetworkDenied: Boolean,
    onIntent: (HomeIntent) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            when {
                showEmptyControllers -> HomeEmptyControllersCard(onIntent = onIntent)
                controller != null -> HomeControllerCardItem(card = controller, onIntent = onIntent)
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
                connection != null -> HomeConnectionCardItem(card = connection, onIntent = onIntent)
                else -> Spacer(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
