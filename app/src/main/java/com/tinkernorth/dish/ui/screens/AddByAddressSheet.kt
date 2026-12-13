// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.ui.connections.HostPortProblem
import com.tinkernorth.dish.ui.connections.HostPortResult
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.SatelliteAddressResult
import com.tinkernorth.dish.ui.connections.parseHostPort
import com.tinkernorth.dish.ui.connections.parseSatelliteAddress
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Unified single-field `host[:port]` add sheet (D-68), supporting IPv4, hostnames, bracketed IPv6
 * (`[fe80::1]`, `[fd00::1]:9443`), bare IPv6, and a collapsed UDP port disclosure for Satellite.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddByAddressModalSheet(
    initialKind: AddHostTargetKind = AddHostTargetKind.SATELLITE,
    onSubmitSatellite: (ParsedSatelliteAddress) -> Unit,
    onSubmitMoonlight: (ParsedHostPort) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = DishTheme.colors.surface,
    ) {
        AddByAddressForm(
            initialKind = initialKind,
            onSubmitSatellite = onSubmitSatellite,
            onSubmitMoonlight = onSubmitMoonlight,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun AddByAddressForm(
    initialKind: AddHostTargetKind,
    onSubmitSatellite: (ParsedSatelliteAddress) -> Unit,
    onSubmitMoonlight: (ParsedHostPort) -> Unit,
    onDismiss: () -> Unit,
) {
    var kind by remember { mutableStateOf(initialKind) }
    var hostPortText by remember { mutableStateOf("") }
    var showAdvancedUdp by remember { mutableStateOf(false) }
    var udpPortText by remember { mutableStateOf("") }
    var hostErrorRes by remember { mutableStateOf<Int?>(null) }
    var udpError by remember { mutableStateOf(false) }

    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
        modifier = Modifier.fillMaxWidth().padding(horizontal = DishSpace.s10, vertical = DishSpace.s6),
    ) {
        Text(
            text = stringResource(id = R.string.connections_add_by_address),
            style = DishType.heading,
            color = DishTheme.colors.onSurface,
        )
        AddHostKindRow(kind = kind, onSelectKind = { kind = it })
        OutlinedTextField(
            value = hostPortText,
            onValueChange = { hostPortText = it },
            singleLine = true,
            label = { Text(text = stringResource(id = R.string.add_host_address_label)) },
            placeholder = { Text(text = stringResource(id = R.string.add_host_address_placeholder)) },
            isError = hostErrorRes != null,
            supportingText = hostErrorRes?.let { res -> { Text(text = stringResource(id = res)) } },
            modifier = Modifier.fillMaxWidth(),
        )
        if (kind == AddHostTargetKind.SATELLITE) {
            SatelliteUdpDisclosure(
                expanded = showAdvancedUdp,
                udpPortText = udpPortText,
                udpError = udpError,
                onToggle = { showAdvancedUdp = !showAdvancedUdp },
                onUdpChange = { udpPortText = it },
            )
        }
        AddByAddressButtons(
            onDismiss = onDismiss,
            onConnect = {
                submitAddressSheet(
                    kind = kind,
                    hostPort = hostPortText,
                    udpPort = if (showAdvancedUdp) udpPortText else "",
                    onHostError = { hostErrorRes = it },
                    onUdpError = { udpError = it },
                    onSatellite = onSubmitSatellite,
                    onMoonlight = onSubmitMoonlight,
                    onDone = onDismiss,
                )
            },
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
    }
}

@Composable
private fun AddHostKindRow(
    kind: AddHostTargetKind,
    onSelectKind: (AddHostTargetKind) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        FilterChip(
            selected = kind == AddHostTargetKind.SATELLITE,
            onClick = { onSelectKind(AddHostTargetKind.SATELLITE) },
            label = { Text(text = stringResource(id = R.string.dish_satellite)) },
        )
        FilterChip(
            selected = kind == AddHostTargetKind.MOONLIGHT,
            onClick = { onSelectKind(AddHostTargetKind.MOONLIGHT) },
            label = { Text(text = stringResource(id = R.string.dish_moonlight_host)) },
        )
    }
}

@Composable
private fun SatelliteUdpDisclosure(
    expanded: Boolean,
    udpPortText: String,
    udpError: Boolean,
    onToggle: () -> Unit,
    onUdpChange: (String) -> Unit,
) {
    TextButton(onClick = onToggle) {
        Text(text = stringResource(id = R.string.add_host_custom_udp_toggle), color = DishTheme.colors.primary)
    }
    if (expanded) {
        val supporting: (@Composable () -> Unit)? =
            if (udpError) {
                { Text(text = stringResource(id = R.string.add_satellite_error_port)) }
            } else {
                null
            }
        OutlinedTextField(
            value = udpPortText,
            onValueChange = onUdpChange,
            singleLine = true,
            label = { Text(text = stringResource(id = R.string.add_host_udp_port_label)) },
            isError = udpError,
            supportingText = supporting,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AddByAddressButtons(
    onDismiss: () -> Unit,
    onConnect: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s4), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
            Text(text = stringResource(id = R.string.dish_cancel))
        }
        Button(onClick = onConnect, modifier = Modifier.weight(1f)) {
            Text(text = stringResource(id = R.string.dish_connect))
        }
    }
}

private fun submitAddressSheet(
    kind: AddHostTargetKind,
    hostPort: String,
    udpPort: String,
    onHostError: (Int?) -> Unit,
    onUdpError: (Boolean) -> Unit,
    onSatellite: (ParsedSatelliteAddress) -> Unit,
    onMoonlight: (ParsedHostPort) -> Unit,
    onDone: () -> Unit,
) {
    when (kind) {
        AddHostTargetKind.SATELLITE ->
            when (val res = parseSatelliteAddress(hostPort, udpPort)) {
                is SatelliteAddressResult.Accepted -> {
                    onHostError(null)
                    onUdpError(false)
                    onSatellite(res.value)
                    onDone()
                }
                is SatelliteAddressResult.Rejected -> {
                    onHostError(res.hostProblem?.let(::hostPortErrorRes))
                    onUdpError(res.udpPortInvalid)
                }
            }
        AddHostTargetKind.MOONLIGHT ->
            when (val res = parseHostPort(hostPort, MoonlightHost.DEFAULT_HTTP_PORT)) {
                is HostPortResult.Accepted -> {
                    onHostError(null)
                    onUdpError(false)
                    onMoonlight(res.value)
                    onDone()
                }
                is HostPortResult.Rejected -> {
                    onHostError(hostPortErrorRes(res.problem))
                    onUdpError(false)
                }
            }
    }
}

private fun hostPortErrorRes(problem: HostPortProblem): Int =
    when (problem) {
        HostPortProblem.HOST_MISSING -> R.string.add_satellite_error_host
        HostPortProblem.HOST_INVALID -> R.string.add_host_error_invalid
        HostPortProblem.PORT_INVALID -> R.string.add_satellite_error_port
    }
