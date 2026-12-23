// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.source.bluetooth.BluetoothDeviceScanner
import com.tinkernorth.dish.ui.connections.BluetoothHostGate
import com.tinkernorth.dish.ui.connections.BluetoothHostRecoveryAction
import com.tinkernorth.dish.ui.connections.BluetoothHostSheetActions
import com.tinkernorth.dish.ui.connections.BluetoothHostSheetUi
import com.tinkernorth.dish.ui.connections.HostDiscovery
import com.tinkernorth.dish.ui.connections.hostDiscoveryNote
import com.tinkernorth.dish.ui.kit.DishCallout
import com.tinkernorth.dish.ui.kit.DishCapabilityChip
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishLinearIndeterminateBar
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.dishIsolateSheetScroll
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun HostPairingContent(
    ui: BluetoothHostSheetUi,
    actions: BluetoothHostSheetActions,
) {
    val profileTitleRes =
        if (ui.selectedProfile == GamepadProfile.PLAYSTATION) {
            R.string.setup_bth_type_playstation
        } else {
            R.string.setup_bth_type_xbox
        }
    val profileTitle = stringResource(id = profileTitleRes)
    val resolvedError =
        ui.errorMessage ?: ui.pairingError?.let { error ->
            if (error.hostName.isNotEmpty()) {
                stringResource(id = error.kind.messageRes, error.hostName)
            } else {
                stringResource(id = error.kind.messageRes)
            }
        }
    val listState = rememberLazyListState()
    val connecting = ui.gate == BluetoothHostGate.READY && ui.connectingHostName != null
    val dismissLabel = if (connecting) R.string.action_close else R.string.action_cancel

    Column(modifier = Modifier.fillMaxWidth()) {
        // Pinned header stays outside the scroll barrier so dragging the drag handle or title
        // cleanly dismisses the sheet without colliding with list scrolling.
        HostPairingHeader(profileTitle = profileTitle)
        if (ui.gate == BluetoothHostGate.READY) {
            HostPairingProgress(ui, actions)
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .dishIsolateSheetScroll(
                        enabled = { listState.canScrollForward || listState.canScrollBackward },
                    ),
        ) {
            HostPairingLazyBody(
                ui = ui,
                listState = listState,
                resolvedError = resolvedError,
                actions = actions,
            )
        }
        PinnedBluetoothSheetFooter(
            leftLabel = stringResource(id = R.string.action_back),
            onLeftClick = actions::onBackStep,
            rightLabel = stringResource(id = dismissLabel),
            onRightClick = actions::onDismiss,
            useSecondaryRight = true,
        )
    }
}

@Composable
private fun HostPairingHeader(profileTitle: String) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = DishSpace.s10)
                .padding(bottom = DishSpace.s4),
    ) {
        DishText(
            text = stringResource(id = R.string.dialog_bt_device_title),
            style = DishType.heading,
            color = DishTheme.colors.onSurface,
        )
        if (!currentDishWindowMetrics().isCompactHeight) {
            DishText(
                text = stringResource(id = R.string.bt_sheet_host_subtitle, profileTitle),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
        }
    }
}

@Composable
private fun HostPairingLazyBody(
    ui: BluetoothHostSheetUi,
    listState: LazyListState,
    resolvedError: String?,
    actions: BluetoothHostSheetActions,
) {
    val (bonded, nearby) = remember(ui.devices) { ui.devices.partition { it.bonded } }
    val hasFooter = hostDiscoveryNote(ui.hostDiscovery) != null || ui.hostDiscovery == HostDiscovery.SystemSettings
    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        contentPadding = PaddingValues(start = DishSpace.s10, end = DishSpace.s10, bottom = DishSpace.s4),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (resolvedError != null) {
            item(key = "error_banner", contentType = "error_banner") { HostErrorBanner(resolvedError, ui.canRetryError, actions) }
        }
        if (ui.gate != BluetoothHostGate.READY) {
            item(key = "gate_${ui.gate.name}", contentType = "gate") { HostGateBlock(ui = ui, actions = actions) }
            return@LazyColumn
        }
        if (ui.connectingHostName == null) {
            item(key = "discoverability_banner", contentType = "discoverability_banner") {
                DiscoverabilityBanner(ui, actions::onMakeDiscoverable)
            }
        }
        if (bonded.isNotEmpty()) {
            item(key = "paired_header", contentType = "section_header") {
                DishEyebrow(text = stringResource(id = R.string.bt_sheet_paired_devices))
            }
            items(items = bonded, key = { "bonded_${it.mac}" }, contentType = { "bt_device_row" }) { device ->
                BluetoothDeviceRow(device = device, onClick = { actions.onSelectDevice(device) })
            }
        }
        if (nearby.isNotEmpty()) {
            item(key = "nearby_header", contentType = "section_header") {
                DishEyebrow(text = stringResource(id = R.string.bt_sheet_nearby_devices))
            }
            items(items = nearby, key = { "nearby_${it.mac}" }, contentType = { "bt_device_row" }) { device ->
                BluetoothDeviceRow(device = device, onClick = { actions.onSelectDevice(device) })
            }
        }
        if (ui.devices.isEmpty() && !ui.scanning && ui.connectingHostName == null) {
            item(key = "empty_devices", contentType = "empty_devices") {
                DishText(text = stringResource(id = R.string.bt_device_empty), style = DishType.detail, color = DishTheme.colors.muted)
            }
        }
        if (hasFooter) {
            item(key = "discovery_footer", contentType = "discovery_footer") {
                HostDiscoveryFooter(ui.hostDiscovery, actions::onOpenBluetoothSettings)
            }
        }
    }
}

@Composable
private fun HostPairingProgress(
    ui: BluetoothHostSheetUi,
    actions: BluetoothHostSheetActions,
) {
    val host = ui.connectingHostName
    if (host == null && !ui.scanning) return
    val compact = currentDishWindowMetrics().isCompactHeight
    val label =
        when {
            host != null -> stringResource(id = R.string.bt_sheet_connecting_host, host)
            compact -> stringResource(id = R.string.action_scanning)
            else -> stringResource(id = R.string.bt_sheet_scanning_devices)
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth().padding(horizontal = DishSpace.s10).padding(bottom = DishSpace.s4),
    ) {
        DishLinearIndeterminateBar(
            label = label,
            modifier = Modifier.weight(1f),
            maxLines =
                if (host == null) {
                    Int.MAX_VALUE
                } else if (compact) {
                    1
                } else {
                    2
                },
        )
        if (host != null) {
            DishSecondaryButton(
                text = stringResource(id = R.string.dish_cancel),
                onClick = { actions.onRecovery(BluetoothHostRecoveryAction.CANCEL_CONNECT) },
                maxLines = 2,
            )
        }
    }
}

@Composable
private fun HostErrorBanner(
    message: String,
    canRetry: Boolean,
    actions: BluetoothHostSheetActions,
) {
    if (canRetry) {
        DishErrorBanner(
            message = message,
            actionLabel = stringResource(id = R.string.dish_try_again),
            onAction = { actions.onRecovery(BluetoothHostRecoveryAction.RETRY_CONNECTION) },
        )
    } else {
        DishErrorBanner(message = message)
    }
}

@Composable
private fun HostGateBlock(
    ui: BluetoothHostSheetUi,
    actions: BluetoothHostSheetActions,
) {
    when (ui.gate) {
        BluetoothHostGate.UNSUPPORTED ->
            GateBlock(
                title = stringResource(id = R.string.notif_bt_unsupported_title),
                body = stringResource(id = R.string.notif_bt_unsupported_body),
                actionLabel = null,
                onAction = null,
            )
        BluetoothHostGate.ADAPTER_OFF ->
            GateBlock(
                title = stringResource(id = R.string.notif_bt_adapter_off_title),
                body = stringResource(id = R.string.notif_bt_adapter_off_body),
                actionLabel = stringResource(id = R.string.bt_sheet_turn_on),
                onAction = actions::onTurnOnBluetooth,
            )
        BluetoothHostGate.NEEDS_PERMISSION ->
            GateBlock(
                title = stringResource(id = R.string.notif_bt_permission_title),
                body =
                    stringResource(
                        id =
                            if (ui.permissionPermanentlyDenied) {
                                R.string.bt_permission_denied_settings_body
                            } else {
                                R.string.setup_bth_permission_callout_body
                            },
                    ),
                actionLabel =
                    stringResource(
                        id =
                            if (ui.permissionPermanentlyDenied) {
                                R.string.local_network_open_settings
                            } else {
                                R.string.bt_sheet_allow_bluetooth
                            },
                    ),
                onAction = actions::onGrantPermission,
            )
        BluetoothHostGate.READY -> Unit
    }
}

@Composable
private fun GateBlock(
    title: String,
    body: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
) {
    DishCard(bandTone = DishTone.WARNING) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishIcon(
                iconRes = R.drawable.ic_bluetooth_off,
                tint = DishTheme.colors.warning,
                size = DishSize.glyphMd,
            )
            Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.weight(1f)) {
                DishText(text = title, style = DishType.body, color = DishTheme.colors.onSurface)
                DishText(text = body, style = DishType.caption, color = DishTheme.colors.muted)
                if (actionLabel != null && onAction != null) {
                    Spacer(modifier = Modifier.height(DishSpace.s2))
                    DishPrimaryButton(text = actionLabel, onClick = onAction)
                }
            }
        }
    }
}

@Composable
private fun DiscoverabilityBanner(
    ui: BluetoothHostSheetUi,
    onMakeDiscoverable: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s4), modifier = Modifier.fillMaxWidth()) {
        val discoverableUntil = ui.discoverableUntilElapsedMs
        if (discoverableUntil != null) {
            DiscoverableActiveCard(untilElapsedMs = discoverableUntil)
            return@Column
        }
        if (ui.discoverabilityExpired) {
            DishCallout(
                message =
                    "${stringResource(id = R.string.notif_discoverability_expired_title)} · " +
                        stringResource(id = R.string.notif_discoverability_expired_body),
                tone = DishTone.WARNING,
                iconRes = R.drawable.ic_bluetooth_off,
            )
        }
        DishTonalButton(
            text = stringResource(id = R.string.bt_sheet_make_discoverable),
            onClick = onMakeDiscoverable,
            iconRes = R.drawable.ic_bluetooth_searching,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun HostDiscoveryFooter(
    hostDiscovery: HostDiscovery,
    onOpenBluetoothSettings: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3), modifier = Modifier.fillMaxWidth()) {
        val discoveryNoteRes = hostDiscoveryNote(hostDiscovery)
        if (discoveryNoteRes != null) {
            DishText(
                text = stringResource(id = discoveryNoteRes),
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
        if (hostDiscovery == HostDiscovery.SystemSettings) {
            DishSecondaryButton(
                text = stringResource(id = R.string.bt_open_bluetooth_settings),
                onClick = onOpenBluetoothSettings,
                iconRes = R.drawable.ic_bluetooth,
            )
        }
    }
}

@Composable
private fun BluetoothDeviceRow(
    device: BluetoothDeviceScanner.Device,
    onClick: () -> Unit,
) {
    val colors = DishTheme.colors
    val ripple = remember(colors.onSurface) { DishColorRipple(color = colors.onSurface) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DishSize.target)
                .dishFocusRing(shape = DishShape.control, color = colors.primary)
                .clip(DishShape.control)
                .drawDishSurface(
                    shape = DishShape.control,
                    fillColor = colors.controlFill,
                    borderColor = colors.outlineSubtle,
                ).clickable(
                    interactionSource = null,
                    indication = ripple,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = DishSpace.s6, vertical = DishSpace.s3),
    ) {
        DishIcon(
            iconRes = R.drawable.ic_bluetooth,
            tint = colors.primary,
            size = DishSize.glyphMd,
        )
        Column(modifier = Modifier.weight(1f)) {
            DishText(
                text = device.name?.ifBlank { null } ?: stringResource(id = R.string.bt_sheet_device_unnamed),
                style = DishType.detail,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            DishText(text = device.mac, style = DishType.monoDetail, color = colors.muted)
        }
        DishCapabilityChip(
            label =
                stringResource(
                    id = if (device.bonded) R.string.bt_device_tag_paired else R.string.bt_device_tag_available,
                ),
            tone = if (device.bonded) DishTone.PRIMARY else DishTone.MUTED,
        )
    }
}
