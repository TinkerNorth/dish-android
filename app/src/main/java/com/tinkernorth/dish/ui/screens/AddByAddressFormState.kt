// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.ui.connections.HostPortProblem
import com.tinkernorth.dish.ui.connections.HostPortResult
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.SatelliteAddressResult
import com.tinkernorth.dish.ui.connections.parseHostPort
import com.tinkernorth.dish.ui.connections.parseSatelliteAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Immutable
sealed interface CustomConnectionSubmitResult {
    data object Done : CustomConnectionSubmitResult

    data class Error(
        val message: String,
    ) : CustomConnectionSubmitResult
}

internal sealed interface AddByAddressValidation {
    data class SatelliteReady(
        val address: ParsedSatelliteAddress,
    ) : AddByAddressValidation

    data class MoonlightReady(
        val hostPort: ParsedHostPort,
    ) : AddByAddressValidation

    data class Rejected(
        val hostErrorRes: Int? = null,
        val udpError: Boolean = false,
    ) : AddByAddressValidation
}

@Immutable
internal data class AddByAddressFormState(
    val kind: AddHostTargetKind = AddHostTargetKind.SATELLITE,
    val hostPortText: String = "",
    val showAdvancedUdp: Boolean = false,
    val udpPortText: String = "",
    val hostErrorRes: Int? = null,
    val udpError: Boolean = false,
    val probeErrorMessage: String? = null,
    val probing: Boolean = false,
)

internal fun validateCustomConnectionInput(
    kind: AddHostTargetKind,
    hostPort: String,
    udpPort: String,
): AddByAddressValidation =
    when (kind) {
        AddHostTargetKind.SATELLITE ->
            when (val res = parseSatelliteAddress(hostPort, udpPort)) {
                is SatelliteAddressResult.Accepted -> AddByAddressValidation.SatelliteReady(res.value)
                is SatelliteAddressResult.Rejected ->
                    AddByAddressValidation.Rejected(
                        hostErrorRes = res.hostProblem?.let(HOST_PORT_ERROR_RES::get),
                        udpError = res.udpPortInvalid,
                    )
            }
        AddHostTargetKind.MOONLIGHT ->
            when (val res = parseHostPort(hostPort, MoonlightHost.DEFAULT_HTTP_PORT)) {
                is HostPortResult.Accepted -> AddByAddressValidation.MoonlightReady(res.value)
                is HostPortResult.Rejected ->
                    AddByAddressValidation.Rejected(
                        hostErrorRes = HOST_PORT_ERROR_RES.getValue(res.problem),
                        udpError = false,
                    )
            }
    }

internal suspend fun runAddByAddressSubmit(
    state: AddByAddressFormState,
    onStateChange: (AddByAddressFormState) -> Unit,
    onSubmitSatellite: suspend (ParsedSatelliteAddress) -> CustomConnectionSubmitResult,
    onSubmitMoonlight: suspend (ParsedHostPort) -> CustomConnectionSubmitResult,
    onDone: () -> Unit,
    onConfirm: () -> Unit = {},
    onReject: () -> Unit = {},
) {
    if (state.probing) return
    val udpText = if (state.showAdvancedUdp) state.udpPortText else ""
    val validated = validateCustomConnectionInput(state.kind, state.hostPortText, udpText)
    if (validated is AddByAddressValidation.Rejected) {
        onReject()
        onStateChange(
            state.copy(
                hostErrorRes = validated.hostErrorRes,
                udpError = validated.udpError,
                probeErrorMessage = null,
            ),
        )
        return
    }
    val probingState = state.copy(hostErrorRes = null, udpError = false, probeErrorMessage = null, probing = true)
    onStateChange(probingState)
    val outcome =
        when (validated) {
            is AddByAddressValidation.SatelliteReady -> onSubmitSatellite(validated.address)
            is AddByAddressValidation.MoonlightReady -> onSubmitMoonlight(validated.hostPort)
        }
    when (outcome) {
        CustomConnectionSubmitResult.Done -> {
            onConfirm()
            onStateChange(probingState.copy(probing = false, probeErrorMessage = null))
            onDone()
        }
        is CustomConnectionSubmitResult.Error -> {
            onReject()
            onStateChange(probingState.copy(probing = false, probeErrorMessage = outcome.message))
        }
    }
}

internal fun launchCustomConnectionProbe(
    currentJob: Job?,
    scope: CoroutineScope,
    state: AddByAddressFormState,
    onStateChange: (AddByAddressFormState) -> Unit,
    onSubmitSatellite: suspend (ParsedSatelliteAddress) -> CustomConnectionSubmitResult,
    onSubmitMoonlight: suspend (ParsedHostPort) -> CustomConnectionSubmitResult,
    onDone: () -> Unit,
    onConfirm: () -> Unit = {},
    onReject: () -> Unit = {},
): Job? =
    if (state.probing) {
        currentJob
    } else {
        scope.launch {
            runAddByAddressSubmit(state, onStateChange, onSubmitSatellite, onSubmitMoonlight, onDone, onConfirm, onReject)
        }
    }

internal fun cancelCustomConnectionProbe(
    job: Job?,
    state: AddByAddressFormState,
    onStateChange: (AddByAddressFormState) -> Unit,
    onDismiss: () -> Unit,
): Job? {
    job?.cancel()
    onStateChange(state.copy(probing = false))
    onDismiss()
    return null
}

private val HOST_PORT_ERROR_RES: Map<HostPortProblem, Int> =
    mapOf(
        HostPortProblem.HOST_MISSING to R.string.add_satellite_error_host,
        HostPortProblem.HOST_INVALID to R.string.add_host_error_invalid,
        HostPortProblem.PORT_INVALID to R.string.add_satellite_error_port,
    )
