// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishLinearIndeterminateBar
import com.tinkernorth.dish.ui.kit.DishPinnedPageTitle
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishCompactUpdateFits
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun ConnectionsLocalNetworkPrimerCard(
    localNetworkDenied: Boolean,
    callbacks: ConnectionsListCallbacks,
) {
    val bodyRes = if (localNetworkDenied) R.string.local_network_denied_body else R.string.local_network_primer_body
    val primaryLabelRes = if (localNetworkDenied) R.string.local_network_open_settings else R.string.action_continue
    val primaryClick = if (localNetworkDenied) callbacks.onOpenLocalNetworkSettings else callbacks.onGrantLocalNetwork
    DishCard(bandTone = DishTone.WARNING, modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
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
            DishWrapRow(
                horizontalSpacing = DishSpace.s3,
                verticalSpacing = DishSpace.s3,
            ) {
                DishPrimaryButton(
                    text = stringResource(id = primaryLabelRes),
                    onClick = primaryClick,
                )
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_custom_connection),
                    onClick = callbacks.onAddByAddress,
                    iconRes = R.drawable.ic_add,
                )
            }
        }
    }
}

@Composable
internal fun ConnectionsEmptyDiscoveryCanvas(
    scanning: Boolean,
    supportsBluetoothHost: Boolean,
    onGetSatellite: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
        modifier = Modifier.fillMaxWidth().tvLeftEdgeOpensDrawer().padding(vertical = DishSpace.s6),
    ) {
        DishIcon(
            iconRes = R.drawable.ic_satellite,
            tint = DishTheme.colors.muted,
            size = DishSize.glyphLg,
        )
        if (!scanning) {
            DishText(
                text = stringResource(id = R.string.connections_no_connections_found_yet),
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
            )
        }
        val isTv = LocalIsTelevision.current
        DishText(
            text =
                stringResource(
                    id =
                        when {
                            isTv -> R.string.connections_empty_hint_tv
                            supportsBluetoothHost -> R.string.connections_discovery_helper
                            else -> R.string.connections_discovery_helper_no_bt
                        },
                ),
            style = DishType.detail,
            color = DishTheme.colors.muted,
        )
        DishTextButton(
            text = stringResource(id = R.string.connections_get_satellite),
            onClick = onGetSatellite,
        )
    }
}

@Composable
internal fun ConnectionsSearchingSectionHeader(
    activeScan: Boolean,
    hasResults: Boolean,
    onGetSatellite: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier = Modifier.fillMaxWidth().tvLeftEdgeOpensDrawer().padding(top = DishSpace.s2),
    ) {
        DishEyebrow(text = stringResource(id = R.string.connections_found_on_network))
        if (!activeScan && !hasResults) {
            DishText(
                text = stringResource(id = R.string.connections_no_new_connections_found),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
            DishTextButton(
                text = stringResource(id = R.string.connections_get_satellite),
                onClick = onGetSatellite,
            )
        }
    }
}

@Immutable
internal data class ConnectionsPaneHeaderPlan(
    val title: String,
    val scanLabel: String?,
    val inlineScan: Boolean,
    val pinUpdate: Boolean,
    val foldTitleIntoList: Boolean,
    val pinnedUpdateAccessory: (@Composable () -> Unit)?,
    val listHeaderAccessory: (@Composable () -> Unit)?,
    val foldedSpec: ConnectionsFoldedTitleSpec?,
)

@Immutable
internal data class ConnectionsFoldedTitleSpec(
    val title: String,
    val inlineScan: Boolean,
    val updateAccessory: (@Composable () -> Unit)?,
)

@Composable
internal fun resolveConnectionsPaneHeaderPlan(
    title: String,
    scanLabel: String?,
    isTv: Boolean,
    compact: Boolean,
    showTitle: Boolean,
    headerAccessory: (@Composable () -> Unit)?,
): ConnectionsPaneHeaderPlan {
    val inlineScan = compact && showTitle && scanLabel != null
    val pinUpdate = showTitle && !inlineScan && headerAccessory != null && dishCompactUpdateFits(title, DishType.heading)
    val foldTitleIntoList = !isTv && compact && showTitle
    val pinnedAccessory = if (pinUpdate) headerAccessory else null
    val listAccessory = if (pinUpdate) null else headerAccessory
    val foldedSpec =
        if (foldTitleIntoList) {
            ConnectionsFoldedTitleSpec(title, inlineScan, pinnedAccessory)
        } else {
            null
        }
    return ConnectionsPaneHeaderPlan(
        title = title,
        scanLabel = scanLabel,
        inlineScan = inlineScan,
        pinUpdate = pinUpdate,
        foldTitleIntoList = foldTitleIntoList,
        pinnedUpdateAccessory = pinnedAccessory,
        listHeaderAccessory = listAccessory,
        foldedSpec = foldedSpec,
    )
}

internal fun LazyListScope.connectionsFoldedTitleItem(
    foldedTitleSpec: ConnectionsFoldedTitleSpec?,
    scanLabel: String?,
) {
    if (foldedTitleSpec == null) return
    item(key = "folded_connections_title", contentType = "connections_title") {
        DishPinnedPageTitle(
            title = foldedTitleSpec.title,
            compactHeight = true,
            compactStyle = DishType.heading,
            wrapTrailingLabel = foldedTitleSpec.inlineScan,
        ) {
            if (foldedTitleSpec.inlineScan && scanLabel != null) {
                DishLinearIndeterminateBar(label = scanLabel)
            } else if (foldedTitleSpec.updateAccessory != null) {
                foldedTitleSpec.updateAccessory()
            }
        }
    }
}
