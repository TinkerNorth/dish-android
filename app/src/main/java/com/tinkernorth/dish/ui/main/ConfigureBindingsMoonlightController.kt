// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.util.Log
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightProbe
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Drives the Moonlight session card on ConfigureBindings: probing the chosen host,
// handling pairing/quit/retry actions, and folding MoonlightConnectionEvents into ConfigUiState.
internal class ConfigureBindingsMoonlightController(
    private val scope: CoroutineScope,
    private val moonlight: MoonlightConnectionManager,
    private val ui: MutableStateFlow<ConfigUiState>,
) {
    internal var loadedSlotId: String? = null
    private var pairingJob: Job? = null

    fun observeEvents() {
        moonlight.events
            .onEach(::onEvent)
            .launchIn(scope)
    }

    fun refresh() {
        val hostId = ui.value.draft?.hostId ?: return
        if (!ui.value.isMoonlightHost) return
        val host = moonlight.rememberedHost(hostId)
        if (host == null) {
            // A destination that resolves to nothing leaves the section stuck on its
            // spinner forever, which is the shape of every silent failure on this
            // path. Unreachable is the honest word and it carries a Retry.
            Log.w(TAG, "no Moonlight host behind $hostId; rendering it unreachable")
            showPlaceholder(MoonlightSessionInput(trust = MoonlightTrustState.UNREACHABLE))
            return
        }
        showPlaceholder(MoonlightSessionInput())
        scope.launch {
            val probe = moonlight.probe(host)
            ui.update { state -> state.copy(moonlight = inputFrom(probe, hostId), moonlightAnswered = true) }
        }
    }

    fun endpoint(hostId: String): String = moonlight.rememberedHost(hostId)?.endpoint.orEmpty()

    fun selectApp(app: MoonlightAppUi) {
        val hostId = ui.value.draft?.hostId ?: return
        moonlight.rememberApp(hostId, app.id, app.title)
        ui.update { state ->
            state.copy(moonlight = state.moonlight?.copy(selectedAppId = app.id, selectedAppName = app.title))
        }
    }

    fun onAction(action: MoonlightAction) {
        val hostId = ui.value.draft?.hostId
        if (hostId == null) {
            Log.w(TAG, "Moonlight action $action with no destination chosen")
            return
        }
        val host = hostOrNull(action, hostId) ?: return
        Log.i(TAG, "Moonlight action $action on ${host.address}")
        apply(action, hostId, host)
    }

    private fun showPlaceholder(placeholder: MoonlightSessionInput) {
        ui.update { it.copy(moonlight = placeholder, moonlightAnswered = false) }
    }

    private fun inputFrom(
        probe: MoonlightProbe,
        hostId: String,
    ): MoonlightSessionInput {
        val conn = moonlight.get(hostId)
        val slotId = loadedSlotId
        val pad = slotId?.let { conn?.padFor(it) }
        val appName = conn?.sessionAppName?.takeIf { it.isNotBlank() } ?: moonlight.rememberedAppName(hostId)
        val phase =
            when {
                conn?.state?.value == MoonlightSessionState.Live && pad != null ->
                    MoonlightPhase.Live(pad.number + 1, appName)
                conn?.state?.value == MoonlightSessionState.Live ->
                    MoonlightPhase.Joining(conn.padCount + 1, appName)
                conn?.state?.value == MoonlightSessionState.Dropped -> MoonlightPhase.Dropped
                conn?.state?.value == MoonlightSessionState.Ended -> MoonlightPhase.Ended
                probe.ownSession -> MoonlightPhase.Joining((conn?.padCount ?: 0) + 1, appName)
                else -> MoonlightPhase.Idle
            }
        val full = (conn?.padCount ?: 0) >= MOONLIGHT_MAX_PADS && pad == null
        return MoonlightSessionInput(
            trust = probe.trust,
            apps = appsUiFrom(probe),
            phase = phase,
            failure = if (full) MoonlightFailure.HostFull else null,
            selectedAppId = moonlight.rememberedAppId(hostId).takeIf { it.isNotEmpty() },
            selectedAppName = moonlight.rememberedAppName(hostId).takeIf { it.isNotEmpty() },
        )
    }

    private fun appsUiFrom(probe: MoonlightProbe): MoonlightApps =
        when {
            probe.trust != MoonlightTrustState.PAIRED -> MoonlightApps.Loading
            probe.appsFailed -> MoonlightApps.Failed
            !probe.appsFetched -> MoonlightApps.Loading
            probe.apps.isEmpty() -> MoonlightApps.Empty
            else -> MoonlightApps.Ready(probe.apps.map { MoonlightAppUi(it.id, it.title.ifEmpty { it.id }) })
        }

    // Null means the remembered host is gone, which has been logged and leaves the card
    // to re-render itself as unreachable.
    private fun hostOrNull(
        action: MoonlightAction,
        hostId: String,
    ): MoonlightHost? {
        val host = moonlight.rememberedHost(hostId)
        if (host == null) {
            Log.w(TAG, "Moonlight action $action for unknown host $hostId")
            refresh()
        }
        return host
    }

    private fun apply(
        action: MoonlightAction,
        hostId: String,
        host: MoonlightHost,
    ) {
        when (action) {
            MoonlightAction.PAIR, MoonlightAction.PAIR_AGAIN, MoonlightAction.TRY_AGAIN,
            MoonlightAction.NEW_CODE,
            -> startPairing(host)
            MoonlightAction.CANCEL -> cancelPairing()
            MoonlightAction.QUIT_APP -> quitApp(host)
            MoonlightAction.RETRY, MoonlightAction.RECONNECT, MoonlightAction.START_SESSION ->
                restartSession(hostId)
            MoonlightAction.SEE_BINDINGS -> Unit
        }
    }

    // A live job is REPLACED, not a reason to do nothing. New code is only ever offered
    // while a pairing is in flight, so an "already pairing" guard here would make the one
    // button that state exists to offer unreachable by construction.
    private fun startPairing(host: MoonlightHost) {
        cancelJob()
        pairingJob =
            scope.launch {
                moonlight.pairHost(host)
                refresh()
            }
    }

    private fun cancelPairing() {
        cancelJob()
        ui.update { it.copy(moonlightPairing = null) }
        refresh()
    }

    private fun cancelJob() {
        pairingJob?.cancel()
        pairingJob = null
    }

    // The quit's own reply proves nothing, so the card waits for the close request to go out
    // and asks the host then (onEvent): asked sooner, it can still report the app being closed.
    private fun quitApp(host: MoonlightHost) {
        moonlight.quitHostApp(host)
        ui.update { it.copy(moonlightFailure = null) }
        showPlaceholder(MoonlightSessionInput())
    }

    private fun restartSession(hostId: String) {
        ui.update { it.copy(moonlightFailure = null) }
        moonlight.disconnect(hostId)
        moonlight.retrySessions()
        refresh()
    }

    private fun onEvent(event: MoonlightConnectionEvent) {
        if (event is MoonlightConnectionEvent.PairingFailed) {
            Log.w(TAG, "pairing with ${event.host.address} failed: ${event.reason}")
        }
        ui.update { it.recordMoonlightEvent(event) }
        if (closeRequestedForTheShownHost(event)) refresh()
    }

    private fun closeRequestedForTheShownHost(event: MoonlightConnectionEvent): Boolean =
        event is MoonlightConnectionEvent.AppCloseRequested && event.host.id == ui.value.draft?.hostId

    private companion object {
        const val TAG = "ConfigureBindingsVM"
    }
}
