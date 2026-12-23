// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.dishAnimateItem
import com.tinkernorth.dish.ui.theme.DishSpace

internal fun homeCanPullToRefresh(ui: HomeScreenUi): Boolean =
    !ui.localNetworkNeedsPermission && !ui.localNetworkDenied && !ui.discoveryBlockedByNetwork

internal fun homePullRefreshIndicatorActive(ui: HomeScreenUi): Boolean = homeCanPullToRefresh(ui) && ui.manualScanningConnections

internal fun <T> LazyListScope.homeCardSection(
    kind: String,
    label: Int,
    cards: DishList<T>,
    columns: Int,
    reduceMotion: Boolean,
    id: (T) -> String,
    render: @Composable (T) -> Unit,
) {
    if (cards.isEmpty()) return
    item(key = "header:$kind", contentType = "section_header") {
        DishEyebrow(text = stringResource(id = label))
    }
    items(
        count = (cards.size + columns - 1) / columns,
        key = { row ->
            val left = id(cards[row * columns])
            val right = if (columns == 2) cards.getOrNull(row * columns + 1)?.let(id) else null
            homeCardRowKey(kind, left, right)
        },
        contentType = { row ->
            val paired = columns == 2 && row * columns + 1 < cards.size
            if (paired) "pair:$kind" else "single:$kind"
        },
    ) { row ->
        Row(
            horizontalArrangement = Arrangement.spacedBy(DishSpace.cardGap),
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth().dishAnimateItem(this, reduceMotion),
        ) {
            repeat(columns) { column ->
                val card = cards.getOrNull(row * columns + column)
                Box(modifier = Modifier.weight(1f)) {
                    if (card != null) {
                        key(id(card)) { render(card) }
                    }
                }
            }
        }
    }
}

internal fun homeCardRowKey(
    kind: String,
    leftId: String,
    rightId: String?,
): String = if (rightId != null) "row:$kind:$leftId:$kind:$rightId" else "row:$kind:$leftId:spacer"
