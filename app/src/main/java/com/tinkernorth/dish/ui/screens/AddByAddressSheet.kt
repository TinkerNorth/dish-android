// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.ui.connections.HostPortProblem
import com.tinkernorth.dish.ui.connections.HostPortResult
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.SatelliteAddressResult
import com.tinkernorth.dish.ui.connections.parseHostPort
import com.tinkernorth.dish.ui.connections.parseSatelliteAddress
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Unified single-field `host[:port]` add sheet (D-68, D-80 Law 4):
 * capped to `sheetMaxWidth` (`560 dp`), scrollable, single-applied
 * `navigationBars | displayCutout | ime` insets, `ImeAction.Done` submission, and state retained
 * across rotation / theme changes.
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
        sheetMaxWidth = DishLayout.sheetMaxWidth,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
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
    val sheetInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout).union(WindowInsets.ime)
    var kind by rememberSaveable { mutableStateOf(initialKind) }
    var hostPortText by rememberSaveable { mutableStateOf("") }
    var showAdvancedUdp by rememberSaveable { mutableStateOf(false) }
    var udpPortText by rememberSaveable { mutableStateOf("") }
    var hostErrorRes by rememberSaveable { mutableStateOf<Int?>(null) }
    var udpError by rememberSaveable { mutableStateOf(false) }

    val triggerSubmit = {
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
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(sheetInsets)
                .padding(horizontal = DishSpace.s8, vertical = DishSpace.s5),
    ) {
        Text(
            text = stringResource(id = R.string.connections_add_by_address),
            style = DishType.heading,
            color = DishTheme.colors.onSurface,
        )
        AddHostKindRow(kind = kind, onSelectKind = { kind = it })
        HostAddressField(
            value = hostPortText,
            errorRes = hostErrorRes,
            onValueChange = { hostPortText = it },
            onSubmit = triggerSubmit,
        )
        if (kind == AddHostTargetKind.SATELLITE) {
            SatelliteUdpDisclosure(
                expanded = showAdvancedUdp,
                udpPortText = udpPortText,
                udpError = udpError,
                onToggle = { showAdvancedUdp = !showAdvancedUdp },
                onUdpChange = { udpPortText = it },
                onSubmit = triggerSubmit,
            )
        }
        AddByAddressButtons(onDismiss = onDismiss, onConnect = triggerSubmit)
        Spacer(modifier = Modifier.height(DishSpace.s2))
    }
}

@Composable
private fun HostAddressField(
    value: String,
    errorRes: Int?,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        label = { Text(text = stringResource(id = R.string.add_host_address_label)) },
        placeholder = { Text(text = stringResource(id = R.string.add_host_address_placeholder)) },
        isError = errorRes != null,
        supportingText = errorRes?.let { res -> { Text(text = stringResource(id = res)) } },
        modifier = Modifier.fillMaxWidth(),
    )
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
    onSubmit: () -> Unit,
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
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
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
