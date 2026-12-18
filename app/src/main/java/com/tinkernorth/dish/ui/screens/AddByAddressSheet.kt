// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.dishConfirm
import com.tinkernorth.dish.ui.kit.dishIsolateSheetScroll
import com.tinkernorth.dish.ui.kit.dishReject
import com.tinkernorth.dish.ui.kit.dishSheetMaxBodyHeight
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.Job

/**
 * Unified single-field `host[:port]` add sheet (D-68, D-80 Law 4, D-83):
 * capped to `sheetMaxWidth` (`560 dp`), scrollable, single-applied
 * `navigationBars | displayCutout | ime` insets, `ImeAction.Done` submission, inline probing
 * indicator and error retention until connection succeeds or enters PIN pairing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddByAddressModalSheet(
    initialKind: AddHostTargetKind = AddHostTargetKind.SATELLITE,
    initialHostPort: String = "",
    initialUdpPort: String = "",
    onSubmitSatellite: suspend (ParsedSatelliteAddress) -> CustomConnectionSubmitResult,
    onSubmitMoonlight: suspend (ParsedHostPort) -> CustomConnectionSubmitResult,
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
            initialHostPort = initialHostPort,
            initialUdpPort = initialUdpPort,
            onSubmitSatellite = onSubmitSatellite,
            onSubmitMoonlight = onSubmitMoonlight,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun AddByAddressForm(
    initialKind: AddHostTargetKind,
    initialHostPort: String,
    initialUdpPort: String,
    onSubmitSatellite: suspend (ParsedSatelliteAddress) -> CustomConnectionSubmitResult,
    onSubmitMoonlight: suspend (ParsedHostPort) -> CustomConnectionSubmitResult,
    onDismiss: () -> Unit,
) {
    var kind by rememberSaveable { mutableStateOf(initialKind) }
    var hostPortText by rememberSaveable { mutableStateOf(initialHostPort) }
    var showAdvancedUdp by rememberSaveable { mutableStateOf(initialUdpPort.isNotBlank()) }
    var udpPortText by rememberSaveable { mutableStateOf(initialUdpPort) }
    var hostErrorRes by rememberSaveable { mutableStateOf<Int?>(null) }
    var udpError by rememberSaveable { mutableStateOf(false) }
    var probeErrorMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var probing by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    var activeProbeJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose { activeProbeJob?.cancel() }
    }

    val state =
        AddByAddressFormState(
            kind = kind,
            hostPortText = hostPortText,
            showAdvancedUdp = showAdvancedUdp,
            udpPortText = udpPortText,
            hostErrorRes = hostErrorRes,
            udpError = udpError,
            probeErrorMessage = probeErrorMessage,
            probing = probing,
        )
    val applyState: (AddByAddressFormState) -> Unit = { next ->
        kind = next.kind
        hostPortText = next.hostPortText
        showAdvancedUdp = next.showAdvancedUdp
        udpPortText = next.udpPortText
        hostErrorRes = next.hostErrorRes
        udpError = next.udpError
        probeErrorMessage = next.probeErrorMessage
        probing = next.probing
    }

    AddByAddressFormBody(
        state = state,
        onStateChange = applyState,
        onSubmit = {
            activeProbeJob =
                launchCustomConnectionProbe(
                    currentJob = activeProbeJob,
                    scope = coroutineScope,
                    state = state,
                    onStateChange = applyState,
                    onSubmitSatellite = onSubmitSatellite,
                    onSubmitMoonlight = onSubmitMoonlight,
                    onDone = onDismiss,
                    onConfirm = haptics::dishConfirm,
                    onReject = haptics::dishReject,
                )
        },
        onCancel = {
            activeProbeJob = cancelCustomConnectionProbe(activeProbeJob, state, applyState, onDismiss)
        },
    )
}

@Composable
private fun AddByAddressFormBody(
    state: AddByAddressFormState,
    onStateChange: (AddByAddressFormState) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
) {
    val sheetInsets =
        WindowInsets.statusBars
            .only(WindowInsetsSides.Horizontal)
            .union(WindowInsets.navigationBars)
            .union(WindowInsets.displayCutout)
            .union(WindowInsets.ime)
    val maxBodyHeight = dishSheetMaxBodyHeight()
    val scrollState = rememberScrollState()
    Box(modifier = Modifier.fillMaxWidth().windowInsetsPadding(sheetInsets)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxBodyHeight)
                    .dishIsolateSheetScroll(
                        enabled = { scrollState.canScrollForward || scrollState.canScrollBackward },
                    ).verticalScroll(scrollState)
                    .padding(horizontal = DishSpace.s8, vertical = DishSpace.s5),
        ) {
            Text(
                text = stringResource(id = R.string.dish_custom_connection),
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
            )
            AddByAddressFields(state = state, onStateChange = onStateChange, onSubmit = onSubmit)
            AddByAddressStatusAndButtons(state = state, onCancel = onCancel, onSubmit = onSubmit)
            Spacer(modifier = Modifier.height(DishSpace.s2))
        }
    }
}

@Composable
private fun AddByAddressFields(
    state: AddByAddressFormState,
    onStateChange: (AddByAddressFormState) -> Unit,
    onSubmit: () -> Unit,
) {
    AddHostKindRow(
        kind = state.kind,
        enabled = !state.probing,
        onSelectKind = {
            onStateChange(state.copy(kind = it, hostErrorRes = null, udpError = false, probeErrorMessage = null))
        },
    )
    HostAddressField(
        value = state.hostPortText,
        errorRes = state.hostErrorRes,
        enabled = !state.probing,
        onValueChange = {
            onStateChange(state.copy(hostPortText = it, hostErrorRes = null, probeErrorMessage = null))
        },
        onSubmit = onSubmit,
    )
    if (state.kind == AddHostTargetKind.SATELLITE) {
        SatelliteUdpDisclosure(
            expanded = state.showAdvancedUdp,
            udpPortText = state.udpPortText,
            udpError = state.udpError,
            enabled = !state.probing,
            onToggle = { onStateChange(state.copy(showAdvancedUdp = !state.showAdvancedUdp)) },
            onUdpChange = {
                onStateChange(state.copy(udpPortText = it, udpError = false, probeErrorMessage = null))
            },
            onSubmit = onSubmit,
        )
    }
}

@Composable
private fun AddByAddressStatusAndButtons(
    state: AddByAddressFormState,
    onCancel: () -> Unit,
    onSubmit: () -> Unit,
) {
    if (state.probing) {
        AddByAddressProbingRow()
    } else if (state.probeErrorMessage != null) {
        DishErrorBanner(message = state.probeErrorMessage)
    }
    AddByAddressButtons(probing = state.probing, onDismiss = onCancel, onConnect = onSubmit)
}

@Composable
private fun AddByAddressProbingRow() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(DishSize.glyphSm),
            color = DishTheme.colors.primary,
            strokeWidth = PROBE_SPINNER_STROKE,
        )
        Text(
            text = stringResource(id = R.string.dish_connecting),
            style = DishType.detail,
            color = DishTheme.colors.mutedStrong,
        )
    }
}

@Composable
private fun HostAddressField(
    value: String,
    errorRes: Int?,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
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
    enabled: Boolean,
    onSelectKind: (AddHostTargetKind) -> Unit,
) {
    val options =
        listOf(
            DishSegmentOption(
                value = AddHostTargetKind.SATELLITE,
                label = stringResource(id = R.string.dish_satellite),
            ),
            DishSegmentOption(
                value = AddHostTargetKind.MOONLIGHT,
                label = stringResource(id = R.string.dish_moonlight_host),
            ),
        )
    DishSegmentedChoice(
        options = options,
        selected = kind,
        onSelect = onSelectKind,
        enabled = enabled,
        maxContainerWidth = DishLayout.sheetMaxWidth,
        horizontalChromeInset = DishSpace.s8 * 2,
    )
}

@Composable
private fun SatelliteUdpDisclosure(
    expanded: Boolean,
    udpPortText: String,
    udpError: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    onUdpChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    TextButton(enabled = enabled, onClick = onToggle) {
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
            enabled = enabled,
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
    probing: Boolean,
    onDismiss: () -> Unit,
    onConnect: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s4), modifier = Modifier.fillMaxWidth()) {
        DishSecondaryButton(
            text = stringResource(id = R.string.dish_cancel),
            onClick = onDismiss,
            maxLines = 2,
            modifier = Modifier.weight(1f),
        )
        DishPrimaryButton(
            text = stringResource(id = R.string.dish_connect),
            onClick = onConnect,
            enabled = !probing,
            maxLines = 2,
            modifier = Modifier.weight(1f),
        )
    }
}

private val PROBE_SPINNER_STROKE = 2.dp
