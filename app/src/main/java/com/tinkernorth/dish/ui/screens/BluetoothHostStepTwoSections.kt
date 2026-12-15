// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.dishIsolateSheetScroll
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import com.tinkernorth.dish.ui.theme.dishTabular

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

    Column(modifier = Modifier.fillMaxWidth()) {
        // Pinned header stays outside the scroll barrier so dragging the drag handle or title
        // cleanly dismisses the sheet without colliding with list scrolling.
        HostPairingHeader(profileTitle = profileTitle)
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .dishIsolateSheetScroll(),
        ) {
            HostPairingLazyBody(
                ui = ui,
                resolvedError = resolvedError,
                actions = actions,
            )
        }
        PinnedBluetoothSheetFooter(
            leftLabel = stringResource(id = R.string.action_back),
            onLeftClick = actions::onBackStep,
            rightLabel = stringResource(id = R.string.action_cancel),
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
        Text(
            text = stringResource(id = R.string.dialog_bt_device_title),
            style = DishType.heading,
            color = DishTheme.colors.onSurface,
        )
        Text(
            text = stringResource(id = R.string.bt_sheet_host_subtitle, profileTitle),
            style = DishType.detail,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
private fun HostPairingLazyBody(
    ui: BluetoothHostSheetUi,
    resolvedError: String?,
    actions: BluetoothHostSheetActions,
) {
    val (bonded, nearby) = remember(ui.devices) { ui.devices.partition { it.bonded } }
    val hasFooter = hostDiscoveryNote(ui.hostDiscovery) != null || ui.hostDiscovery == HostDiscovery.SystemSettings
    LazyColumn(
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
        item(key = "discoverability_banner", contentType = "discoverability_banner") {
            DiscoverabilityOrConnectBanner(
                ui = ui,
                onMakeDiscoverable = actions::onMakeDiscoverable,
                onCancelConnect = { actions.onRecovery(BluetoothHostRecoveryAction.CANCEL_CONNECT) },
            )
        }
        if (bonded.isNotEmpty()) {
            item(key = "paired_header", contentType = "section_header") {
                DishEyebrow(text = stringResource(id = R.string.bt_sheet_paired_devices))
            }
            items(items = bonded, key = { "bonded_${it.mac}" }, contentType = { "bt_device_row" }) { device ->
                BluetoothDeviceRow(device = device, onClick = { actions.onSelectDevice(device) })
            }
        }
        if (ui.scanning) {
            item(key = "scanning_indicator", contentType = "scanning_indicator") {
                Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(stringResource(id = R.string.bt_sheet_scanning_devices), style = DishType.caption, color = DishTheme.colors.muted)
                }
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
        if (bonded.isEmpty() && nearby.isEmpty() && !ui.scanning) {
            item(key = "empty_devices", contentType = "empty_devices") {
                Text(stringResource(id = R.string.bt_device_empty), style = DishType.detail, color = DishTheme.colors.muted)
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
            Icon(
                painter = painterResource(id = R.drawable.ic_bluetooth_off),
                contentDescription = null,
                tint = DishTheme.colors.warning,
                modifier = Modifier.size(DishSize.glyphMd),
            )
            Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.weight(1f)) {
                Text(text = title, style = DishType.body, color = DishTheme.colors.onSurface)
                Text(text = body, style = DishType.caption, color = DishTheme.colors.muted)
                if (actionLabel != null && onAction != null) {
                    Spacer(modifier = Modifier.height(DishSpace.s2))
                    DishPrimaryButton(text = actionLabel, onClick = onAction)
                }
            }
        }
    }
}

@Composable
private fun DiscoverabilityOrConnectBanner(
    ui: BluetoothHostSheetUi,
    onMakeDiscoverable: () -> Unit,
    onCancelConnect: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s4), modifier = Modifier.fillMaxWidth()) {
        if (ui.connectingHostName != null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(id = R.string.bt_sheet_connecting_host, ui.connectingHostName),
                    style = DishType.detail,
                    color = DishTheme.colors.primary,
                    modifier = Modifier.weight(1f),
                )
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_cancel),
                    onClick = onCancelConnect,
                    maxLines = 2,
                )
            }
            return@Column
        }
        if (ui.discoverableRemainingSec > 0) {
            DiscoverableActiveCard(remainingSec = ui.discoverableRemainingSec)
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
            Text(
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
private fun DiscoverableActiveCard(remainingSec: Int) {
    DishCard(bandTone = DishTone.PRIMARY) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_bluetooth_searching),
                contentDescription = null,
                tint = DishTheme.colors.primary,
                modifier = Modifier.size(DishSize.glyphMd),
            )
            Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s1), modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(id = R.string.bt_sheet_discoverable_active, remainingSec),
                    style = BodyTabularStyle,
                    color = DishTheme.colors.primary,
                )
                Text(
                    text = stringResource(id = R.string.bt_sheet_discoverable_hint),
                    style = DishType.caption,
                    color = DishTheme.colors.muted,
                )
            }
        }
    }
}

@Composable
private fun BluetoothDeviceRow(
    device: BluetoothDeviceScanner.Device,
    onClick: () -> Unit,
) {
    val borderColor = DishTheme.colors.outlineSubtle
    val border = remember(borderColor) { BorderStroke(1.dp, borderColor) }
    Surface(
        onClick = onClick,
        shape = DishShape.control,
        color = DishTheme.colors.controlFill,
        border = border,
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = DishSize.target),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.fillMaxWidth().padding(horizontal = DishSpace.s6, vertical = DishSpace.s3),
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_bluetooth),
                contentDescription = null,
                tint = DishTheme.colors.primary,
                modifier = Modifier.size(DishSize.glyphMd),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name?.ifBlank { null } ?: stringResource(id = R.string.bt_sheet_device_unnamed),
                    style = DishType.detail,
                    color = DishTheme.colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(text = device.mac, style = DishType.monoDetail, color = DishTheme.colors.muted)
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
}

private val BodyTabularStyle = DishType.body.dishTabular()
