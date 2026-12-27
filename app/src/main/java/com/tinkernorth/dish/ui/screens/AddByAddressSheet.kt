// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.annotation.StringRes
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSegmentOption
import com.tinkernorth.dish.ui.kit.DishSegmentedChoice
import com.tinkernorth.dish.ui.kit.DishSlotText
import com.tinkernorth.dish.ui.kit.DishSpinner
import com.tinkernorth.dish.ui.kit.DishSuspendCallback
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.dishBoundedSheetHeight
import com.tinkernorth.dish.ui.kit.dishConfirm
import com.tinkernorth.dish.ui.kit.dishIsolateSheetScroll
import com.tinkernorth.dish.ui.kit.dishReject
import com.tinkernorth.dish.ui.kit.dishSegmentOptionsOf
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.Job

/**
 * Unified single-field `host[:port]` add sheet (D-68, D-80 Law 4, D-83):
 * capped to `sheetMaxWidth` (`560 dp`), scrollable, single-applied
 * `statusBars(Horizontal) | navigationBars | displayCutout | ime` insets, `ImeAction.Done`
 * submission, `@Stable` field holder isolating keystroke recomposition, inline probing indicator,
 * and error retention until connection succeeds or enters PIN pairing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddByAddressModalSheet(
    initialKind: AddHostTargetKind = AddHostTargetKind.SATELLITE,
    initialHostPort: String = "",
    initialUdpPort: String = "",
    @StringRes titleRes: Int = R.string.dish_custom_connection,
    @StringRes submitLabelRes: Int = R.string.dish_connect,
    lockKind: Boolean = false,
    onSubmitSatellite: DishSuspendCallback<ParsedSatelliteAddress, CustomConnectionSubmitResult>,
    onSubmitMoonlight: DishSuspendCallback<ParsedHostPort, CustomConnectionSubmitResult>,
    onDismiss: () -> Unit,
) {
    if (LocalIsTelevision.current) {
        TvAddByAddressDialog(
            initialKind = initialKind,
            initialHostPort = initialHostPort,
            initialUdpPort = initialUdpPort,
            titleRes = titleRes,
            submitLabelRes = submitLabelRes,
            lockKind = lockKind,
            onSubmitSatellite = onSubmitSatellite,
            onSubmitMoonlight = onSubmitMoonlight,
            onDismiss = onDismiss,
        )
        return
    }
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = MODAL_SHEET_ENABLED_VALUES,
        )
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
            titleRes = titleRes,
            submitLabelRes = submitLabelRes,
            lockKind = lockKind,
            onSubmitSatellite = onSubmitSatellite,
            onSubmitMoonlight = onSubmitMoonlight,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun TvAddByAddressDialog(
    initialKind: AddHostTargetKind,
    initialHostPort: String,
    initialUdpPort: String,
    @StringRes titleRes: Int,
    @StringRes submitLabelRes: Int,
    lockKind: Boolean,
    onSubmitSatellite: DishSuspendCallback<ParsedSatelliteAddress, CustomConnectionSubmitResult>,
    onSubmitMoonlight: DishSuspendCallback<ParsedHostPort, CustomConnectionSubmitResult>,
    onDismiss: () -> Unit,
) {
    val colors = DishTheme.colors
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = TV_SAFE_HORIZONTAL, vertical = TV_SAFE_VERTICAL),
        ) {
            Box(
                modifier =
                    Modifier
                        .widthIn(max = DishLayout.sheetMaxWidth)
                        .fillMaxWidth()
                        .drawDishSurface(
                            shape = DishShape.card,
                            fillColor = colors.surface,
                            borderColor = colors.outline,
                            borderWidth = 1.dp,
                        ),
            ) {
                AddByAddressForm(
                    initialKind = initialKind,
                    initialHostPort = initialHostPort,
                    initialUdpPort = initialUdpPort,
                    titleRes = titleRes,
                    submitLabelRes = submitLabelRes,
                    lockKind = lockKind,
                    onSubmitSatellite = onSubmitSatellite,
                    onSubmitMoonlight = onSubmitMoonlight,
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

@Stable
private class AddByAddressFormHolder(
    initialKind: AddHostTargetKind,
    initialHostPort: String,
    initialShowAdvancedUdp: Boolean,
    initialUdpPort: String,
    initialHostErrorRes: Int? = null,
    initialUdpError: Boolean = false,
    initialProbeErrorMessage: String? = null,
) {
    var kind by mutableStateOf(initialKind)
    var hostPortText by mutableStateOf(initialHostPort)
    var showAdvancedUdp by mutableStateOf(initialShowAdvancedUdp)
    var udpPortText by mutableStateOf(initialUdpPort)
    var hostErrorRes by mutableStateOf(initialHostErrorRes)
    var udpError by mutableStateOf(initialUdpError)
    var probeErrorMessage by mutableStateOf(initialProbeErrorMessage)
    var probing by mutableStateOf(false)

    fun snapshot(): AddByAddressFormState =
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

    fun apply(next: AddByAddressFormState) {
        kind = next.kind
        hostPortText = next.hostPortText
        showAdvancedUdp = next.showAdvancedUdp
        udpPortText = next.udpPortText
        hostErrorRes = next.hostErrorRes
        udpError = next.udpError
        probeErrorMessage = next.probeErrorMessage
        probing = next.probing
    }

    fun selectKind(next: AddHostTargetKind) {
        kind = next
        hostErrorRes = null
        udpError = false
        probeErrorMessage = null
    }

    fun updateHostPort(next: String) {
        hostPortText = next
        hostErrorRes = null
        probeErrorMessage = null
    }

    fun toggleAdvancedUdp() {
        showAdvancedUdp = !showAdvancedUdp
    }

    fun updateUdpPort(next: String) {
        udpPortText = next
        udpError = false
        probeErrorMessage = null
    }
}

private class AddByAddressFormHolderSaver : Saver<AddByAddressFormHolder, List<Any?>> {
    override fun SaverScope.save(value: AddByAddressFormHolder): List<Any?> =
        listOf(
            value.kind.name,
            value.hostPortText,
            value.showAdvancedUdp,
            value.udpPortText,
            value.hostErrorRes,
            value.udpError,
            value.probeErrorMessage,
        )

    override fun restore(value: List<Any?>): AddByAddressFormHolder {
        val kindName = value.getOrNull(IDX_KIND) as? String
        val kind = AddHostTargetKind.entries.firstOrNull { it.name == kindName } ?: AddHostTargetKind.SATELLITE
        return AddByAddressFormHolder(
            initialKind = kind,
            initialHostPort = (value.getOrNull(IDX_HOST_PORT) as? String).orEmpty(),
            initialShowAdvancedUdp = value.getOrNull(IDX_SHOW_UDP) as? Boolean ?: false,
            initialUdpPort = (value.getOrNull(IDX_UDP_PORT) as? String).orEmpty(),
            initialHostErrorRes = value.getOrNull(IDX_HOST_ERROR) as? Int,
            initialUdpError = value.getOrNull(IDX_UDP_ERROR) as? Boolean ?: false,
            initialProbeErrorMessage = value.getOrNull(IDX_PROBE_ERROR) as? String,
        )
    }
}

@Composable
private fun AddByAddressForm(
    initialKind: AddHostTargetKind,
    initialHostPort: String,
    initialUdpPort: String,
    @StringRes titleRes: Int,
    @StringRes submitLabelRes: Int,
    lockKind: Boolean,
    onSubmitSatellite: DishSuspendCallback<ParsedSatelliteAddress, CustomConnectionSubmitResult>,
    onSubmitMoonlight: DishSuspendCallback<ParsedHostPort, CustomConnectionSubmitResult>,
    onDismiss: () -> Unit,
) {
    val holder =
        rememberSaveable(initialKind, initialHostPort, initialUdpPort, saver = FORM_HOLDER_SAVER) {
            AddByAddressFormHolder(
                initialKind = initialKind,
                initialHostPort = initialHostPort,
                initialShowAdvancedUdp = initialUdpPort.isNotBlank(),
                initialUdpPort = initialUdpPort,
            )
        }
    val haptics = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    var activeProbeJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose { activeProbeJob?.cancel() }
    }

    val onSubmit =
        remember(holder, coroutineScope, onSubmitSatellite, onSubmitMoonlight, onDismiss, haptics) {
            {
                activeProbeJob =
                    launchCustomConnectionProbe(
                        currentJob = activeProbeJob,
                        scope = coroutineScope,
                        state = holder.snapshot(),
                        onStateChange = holder::apply,
                        onSubmitSatellite = onSubmitSatellite::invoke,
                        onSubmitMoonlight = onSubmitMoonlight::invoke,
                        onDone = onDismiss,
                        onConfirm = haptics::dishConfirm,
                        onReject = haptics::dishReject,
                    )
            }
        }
    val onCancel =
        remember(holder, onDismiss) {
            {
                activeProbeJob = cancelCustomConnectionProbe(activeProbeJob, holder.snapshot(), holder::apply, onDismiss)
            }
        }

    AddByAddressFormBody(
        holder = holder,
        titleRes = titleRes,
        submitLabelRes = submitLabelRes,
        lockKind = lockKind,
        onSubmit = onSubmit,
        onCancel = onCancel,
    )
}

@Composable
private fun AddByAddressFormBody(
    holder: AddByAddressFormHolder,
    @StringRes titleRes: Int,
    @StringRes submitLabelRes: Int,
    lockKind: Boolean,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
) {
    val sheetInsets =
        WindowInsets.statusBars
            .only(WindowInsetsSides.Horizontal)
            .union(WindowInsets.navigationBars)
            .union(WindowInsets.displayCutout)
            .union(WindowInsets.ime)
    val scrollState = rememberScrollState()
    Box(modifier = Modifier.fillMaxWidth().windowInsetsPadding(sheetInsets)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .dishBoundedSheetHeight()
                    .dishIsolateSheetScroll(
                        enabled = { scrollState.canScrollForward || scrollState.canScrollBackward },
                    ).verticalScroll(scrollState)
                    .padding(horizontal = DishSpace.s8, vertical = DishSpace.s5),
        ) {
            DishText(
                text = stringResource(id = titleRes),
                style = DishType.heading,
                color = DishTheme.colors.onSurface,
            )
            HostAddressSection(holder = holder, onSubmit = onSubmit)
            AdvancedProtocolAndUdpSection(holder = holder, lockKind = lockKind, onSubmit = onSubmit)
            AddByAddressStatusAndButtons(
                holder = holder,
                submitLabelRes = submitLabelRes,
                onCancel = onCancel,
                onSubmit = onSubmit,
            )
            Spacer(modifier = Modifier.height(DishSpace.s2))
        }
    }
}

@Composable
private fun AddHostKindSection(holder: AddByAddressFormHolder) {
    val satelliteLabel = stringResource(id = R.string.dish_satellite)
    val moonlightLabel = stringResource(id = R.string.dish_moonlight_host)
    val options =
        remember(satelliteLabel, moonlightLabel) {
            dishSegmentOptionsOf(
                DishSegmentOption(AddHostTargetKind.SATELLITE, satelliteLabel),
                DishSegmentOption(AddHostTargetKind.MOONLIGHT, moonlightLabel),
            )
        }
    DishSegmentedChoice(
        options = options,
        selected = holder.kind,
        onSelect = holder::selectKind,
        enabled = !holder.probing,
    )
}

@Composable
private fun HostAddressSection(
    holder: AddByAddressFormHolder,
    onSubmit: () -> Unit,
) {
    val errorRes = holder.hostErrorRes
    val isTv = LocalIsTelevision.current
    val hostFocusRequester = remember { FocusRequester() }
    val textInputFocus = LocalDishTextInputFocusState.current
    DisposableEffect(textInputFocus) {
        onDispose { textInputFocus?.updateFocused(false) }
    }
    if (isTv) {
        LaunchedEffect(Unit) {
            hostFocusRequester.requestFocusWithRetry()
        }
    }
    OutlinedTextField(
        value = holder.hostPortText,
        onValueChange = holder::updateHostPort,
        enabled = !holder.probing,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        label = { DishSlotText(text = stringResource(id = R.string.add_host_address_label)) },
        placeholder = { DishSlotText(text = stringResource(id = R.string.add_host_address_placeholder)) },
        isError = errorRes != null,
        supportingText = errorRes?.let { res -> { DishSlotText(text = stringResource(id = res)) } },
        modifier =
            Modifier
                .fillMaxWidth()
                .focusRequester(hostFocusRequester)
                .onFocusChanged { textInputFocus?.updateFocused(it.isFocused) },
    )
}

@Composable
private fun AdvancedProtocolAndUdpSection(
    holder: AddByAddressFormHolder,
    lockKind: Boolean,
    onSubmit: () -> Unit,
) {
    val enabled = !holder.probing
    DishTextButton(
        text = stringResource(id = R.string.dish_advanced),
        onClick = holder::toggleAdvancedUdp,
        enabled = enabled,
    )
    if (!holder.showAdvancedUdp) return
    if (!lockKind) {
        AddHostKindSection(holder = holder)
    }
    if (holder.kind != AddHostTargetKind.SATELLITE) return
    DishText(
        text = stringResource(id = R.string.add_host_custom_udp_toggle),
        style = DishType.caption,
        color = DishTheme.colors.muted,
    )
    val udpError = holder.udpError
    val supporting: (@Composable () -> Unit)? =
        if (udpError) {
            { DishSlotText(text = stringResource(id = R.string.add_satellite_error_port)) }
        } else {
            null
        }
    OutlinedTextField(
        value = holder.udpPortText,
        onValueChange = holder::updateUdpPort,
        enabled = enabled,
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        label = { DishSlotText(text = stringResource(id = R.string.add_host_udp_port_label)) },
        isError = udpError,
        supportingText = supporting,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun AddByAddressStatusAndButtons(
    holder: AddByAddressFormHolder,
    @StringRes submitLabelRes: Int,
    onCancel: () -> Unit,
    onSubmit: () -> Unit,
) {
    val probing = holder.probing
    val probeError = holder.probeErrorMessage
    if (probing) {
        AddByAddressProbingRow()
    } else if (probeError != null) {
        DishErrorBanner(message = probeError)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s4), modifier = Modifier.fillMaxWidth()) {
        DishSecondaryButton(
            text = stringResource(id = R.string.dish_cancel),
            onClick = onCancel,
            maxLines = 2,
            modifier = Modifier.weight(1f),
        )
        DishPrimaryButton(
            text = stringResource(id = submitLabelRes),
            onClick = onSubmit,
            enabled = !probing,
            maxLines = 2,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun AddByAddressProbingRow() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishSpinner(
            color = DishTheme.colors.primary,
            size = DishSize.glyphSm,
            strokeWidth = PROBE_SPINNER_STROKE,
        )
        DishText(
            text = stringResource(id = R.string.dish_connecting),
            style = DishType.detail,
            color = DishTheme.colors.mutedStrong,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private val MODAL_SHEET_ENABLED_VALUES = setOf(SheetValue.Hidden, SheetValue.Expanded)
private val FORM_HOLDER_SAVER: Saver<AddByAddressFormHolder, List<Any?>> = AddByAddressFormHolderSaver()
private val PROBE_SPINNER_STROKE = 2.dp
private const val IDX_KIND = 0
private const val IDX_HOST_PORT = 1
private const val IDX_SHOW_UDP = 2
private const val IDX_UDP_PORT = 3
private const val IDX_HOST_ERROR = 4
private const val IDX_UDP_ERROR = 5
private const val IDX_PROBE_ERROR = 6
