// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.lifecycle.ViewModel
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.SatellitePairingPort
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.generatePin
import com.tinkernorth.dish.source.connection.nextDistinctPairingPin
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.SatelliteRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject

private const val PAIRING_COUNTDOWN_MS = 120_000L

@Immutable
internal data class ActivePairingState(
    val server: DiscoveredServer,
    val clientPin: String,
    val expiresAtElapsedMs: Long? = null,
    val awaitingApproval: Boolean = true,
    val submittingPin: Boolean = false,
    val wrongPinCount: Int = 0,
    val errorMessage: String? = null,
) {
    val serverId: String get() = satelliteConnectionIdFor(server)

    fun isActiveFor(
        targetId: String,
        nowElapsedMs: Long,
    ): Boolean =
        awaitingApproval &&
            serverId == targetId &&
            (expiresAtElapsedMs ?: 0L) > nowElapsedMs
}

internal val LocalActivePairingState = compositionLocalOf<ActivePairingState?> { null }

/**
 * Sole owner of active Satellite pairing state (Path A PIN entry + Path B reverse-approval
 * countdown) across configuration changes, completely isolated from [ShellNavigationState].
 */
@HiltViewModel
class SatellitePairingViewModel internal constructor(
    private val pairingPort: SatellitePairingPort,
    private val clockElapsedMs: () -> Long,
    private val generateFreshPin: () -> String,
) : ViewModel() {
    @Inject
    constructor(pairingPort: SatellitePairingPort) : this(
        pairingPort = pairingPort,
        clockElapsedMs = SystemClock::elapsedRealtime,
        generateFreshPin = ::generatePin,
    )

    private val activePairingFlow = MutableStateFlow<ActivePairingState?>(null)
    internal val activePairing: StateFlow<ActivePairingState?> = activePairingFlow.asStateFlow()

    fun openPairing(server: DiscoveredServer) {
        val targetId = satelliteConnectionIdFor(server)
        val now = clockElapsedMs()
        if (activePairingFlow.value?.isActiveFor(targetId, now) == true) return
        val pin = generateFreshPin()
        activePairingFlow.value =
            ActivePairingState(
                server = server,
                clientPin = pin,
                expiresAtElapsedMs = now + PAIRING_COUNTDOWN_MS,
            )
        pairingPort.requestApproval(server, pin)
    }

    fun openPairingById(connectionId: String): Boolean {
        val active = activePairingFlow.value
        if (active != null && satelliteConnectionIdFor(active.server) == connectionId) {
            openPairing(active.server)
            return true
        }
        val server = pairingPort.resolveServerForPairing(connectionId) ?: return false
        openPairing(server)
        return true
    }

    fun submitPin(pin: String) {
        val active = activePairingFlow.value ?: return
        activePairingFlow.value = active.copy(submittingPin = true, errorMessage = null)
        pairingPort.pairWithPin(active.server, pin)
    }

    fun retryApproval() {
        val active = activePairingFlow.value ?: return
        val nextPin = nextDistinctPairingPin(active.clientPin, generateFreshPin)
        val deadline = clockElapsedMs() + PAIRING_COUNTDOWN_MS
        activePairingFlow.value =
            active.copy(
                clientPin = nextPin,
                awaitingApproval = true,
                expiresAtElapsedMs = deadline,
                errorMessage = null,
            )
        pairingPort.requestApproval(active.server, nextPin)
    }

    fun onPairingError(
        message: String,
        error: ConnectionError? = null,
    ) {
        activePairingFlow.update { active ->
            active?.let { reducePairingError(it, message, error) }
        }
    }

    fun dismiss() {
        val active = activePairingFlow.value
        activePairingFlow.value = null
        active?.server?.let { pairingPort.cancelPairing(satelliteConnectionIdFor(it)) }
    }

    fun dismissIfConnected(connections: ConnectionsUiState) {
        val active = activePairingFlow.value ?: return
        if (isSatelliteConnectedInUi(connections, satelliteConnectionIdFor(active.server))) {
            activePairingFlow.value = null
        }
    }

    fun dismissOnConnect() {
        activePairingFlow.value = null
    }
}

internal fun PcDetailUi.withActivePairingPin(activePairing: ActivePairingState?): PcDetailUi {
    val pin =
        activePairing
            ?.takeIf { it.awaitingApproval && satelliteConnectionIdFor(it.server) == id }
            ?.clientPin
    return if (pin == activePairingPin) this else copy(activePairingPin = pin)
}

internal fun isSatelliteConnectedInUi(
    connections: ConnectionsUiState,
    connectionId: String,
): Boolean =
    connections.satelliteRows.any {
        it is SatelliteRow.Known && it.summary.id == connectionId && it.summary.live == LinkState.Connected
    }

internal fun isPathBTerminalPairingError(error: ConnectionError?): Boolean =
    when (error) {
        ConnectionError.ApprovalDeclined,
        ConnectionError.ApprovalTimedOut,
        ConnectionError.PairingWindowClosed,
        ConnectionError.IdentityChanged,
        ConnectionError.SatelliteUpdateRequired,
        ConnectionError.AppUpdateRequired,
        -> true
        else -> false
    }

/**
 * Isolates Path A PIN submission errors from the active Path B approval countdown: a wrong PIN
 * reports the error and clears `submittingPin` while keeping `awaitingApproval` and
 * `expiresAtElapsedMs` intact so confirming the code on the PC still succeeds.
 */
internal fun reducePairingError(
    active: ActivePairingState,
    message: String,
    error: ConnectionError? = null,
): ActivePairingState {
    val isPinAttemptError =
        error is ConnectionError.PairingRefused ||
            error is ConnectionError.PairingFailed ||
            (error == null && active.submittingPin)
    if (isPinAttemptError) {
        return active.copy(
            submittingPin = false,
            wrongPinCount = active.wrongPinCount + 1,
            errorMessage = message,
        )
    }
    val stopsCountdown = isPathBTerminalPairingError(error) || error is ConnectionError.PairingRateLimited
    val nextAwaiting = if (stopsCountdown) false else active.awaitingApproval
    val nextDeadline = if (stopsCountdown) null else active.expiresAtElapsedMs
    return active.copy(
        awaitingApproval = nextAwaiting,
        expiresAtElapsedMs = nextDeadline,
        submittingPin = false,
        errorMessage = message,
    )
}
