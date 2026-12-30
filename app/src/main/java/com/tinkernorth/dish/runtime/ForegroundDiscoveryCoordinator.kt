// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.di.UserPrefs
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.lowpower.LowPowerSignal
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.source.system.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

internal const val FOREGROUND_SWEEP_INTERVAL_MS = 12_000L

internal interface LocalNetworkProbe {
    fun isGranted(): Boolean

    fun wasRequested(): Boolean = false

    fun markRequested() = Unit

    fun isDenied(): Boolean = false

    fun setDenied(denied: Boolean) = Unit
}

// What Android on this phone was asked about the local network, in a file of its own, which every backup
// leaves out (backup_rules.xml, data_extraction_rules.xml): restored onto another phone it would say
// Android there had been asked.
internal class AndroidLocalNetworkProbe(
    private val context: Context,
    shared: SharedPreferences,
) : LocalNetworkProbe {
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        takeAnswersFrom(shared)
    }

    // The answers used to be in the file the stores share, which backups carry. An update finds this
    // phone's there. A fresh install finds what a backup brought, and Android has asked it nothing.
    private fun takeAnswersFrom(shared: SharedPreferences) {
        val answered = listOf(KEY_REQUESTED, KEY_DENIED).filter(shared::contains)
        if (answered.isEmpty()) return
        if (cameByUpdate()) prefs.edit { answered.forEach { putBoolean(it, shared.getBoolean(it, false)) } }
        shared.edit { answered.forEach { remove(it) } }
    }

    private fun cameByUpdate(): Boolean {
        val installed = context.packageManager.getPackageInfo(context.packageName, 0)
        return installed.lastUpdateTime > installed.firstInstallTime
    }

    override fun isGranted(): Boolean = isGranted(context)

    override fun wasRequested(): Boolean = prefs.getBoolean(KEY_REQUESTED, false)

    override fun markRequested() {
        prefs.edit { putBoolean(KEY_REQUESTED, true) }
    }

    override fun isDenied(): Boolean = prefs.getBoolean(KEY_DENIED, false)

    override fun setDenied(denied: Boolean) {
        if (isDenied() != denied) prefs.edit { putBoolean(KEY_DENIED, denied) }
    }

    private companion object {
        const val PREFS_NAME = "local_network_asks"
        const val KEY_REQUESTED = "local_network_permission_requested"
        const val KEY_DENIED = "local_network_permission_denied"
    }
}

internal data class ForegroundDiscoveryPolicyState(
    val processStarted: Boolean = false,
    val anyTrackedScreenSeen: Boolean = false,
    val mainActivityStarted: Boolean = false,
    val mainShellOnConnectionsTab: Boolean = false,
    val setupActivityStarted: Boolean = false,
    val setupDestinationActive: Boolean = false,
    val permissionGranted: Boolean = true,
    val permissionDenied: Boolean = false,
    val activeStreaming: Boolean = false,
    val inPlayOverlay: Boolean = false,
    val lowPowerDimmed: Boolean = false,
) {
    val foregroundActive: Boolean
        get() =
            processStarted &&
                (
                    !anyTrackedScreenSeen ||
                        mainActivityStarted ||
                        setupActivityStarted
                )

    val onConnectionsOrSetup: Boolean
        get() =
            (mainActivityStarted && mainShellOnConnectionsTab) ||
                (setupActivityStarted && setupDestinationActive)
}

internal fun shouldRunForegroundDiscovery(policy: ForegroundDiscoveryPolicyState): Boolean =
    policy.foregroundActive &&
        policy.permissionGranted &&
        !policy.inPlayOverlay &&
        !policy.lowPowerDimmed &&
        (policy.onConnectionsOrSetup || !policy.activeStreaming)

internal fun isActiveControllerStreaming(play: PlayState): Boolean = play.playing.isNotEmpty() || play.waitingForTheWindow.isNotEmpty()

/**
 * Coordinates continuous foreground LAN discovery (Satellite + Moonlight) while Dish is on screen
 * and pauses automatically on background/sleep, OLED dim, full-screen play overlays, or active
 * streaming sessions outside Connections/Setup.
 */
@Singleton
class ForegroundDiscoveryCoordinator
    internal constructor(
        private val scope: CoroutineScope,
        private val satellite: SatelliteConnectionManager,
        private val moonlight: MoonlightConnectionManager,
        private val play: PlayComposer,
        private val lowPowerSignal: LowPowerSignal = LowPowerSignal(),
        private val localNetworkProbe: LocalNetworkProbe,
        private val tvFormFactor: TvFormFactor = TvFormFactor(isTelevision = false),
    ) : DefaultLifecycleObserver {
        @Inject
        constructor(
            @ApplicationContext context: Context,
            @UserPrefs shared: SharedPreferences,
            scope: CoroutineScope,
            satellite: SatelliteConnectionManager,
            moonlight: MoonlightConnectionManager,
            play: PlayComposer,
            lowPowerSignal: LowPowerSignal,
            tvFormFactor: TvFormFactor,
        ) : this(
            scope = scope,
            satellite = satellite,
            moonlight = moonlight,
            play = play,
            lowPowerSignal = lowPowerSignal,
            localNetworkProbe = AndroidLocalNetworkProbe(context, shared),
            tvFormFactor = tvFormFactor,
        )

        private var policy = initialPolicyState(localNetworkProbe, lowPowerSignal.state.value)
        private val lock = Any()
        private var loopJob: Job? = null
        private var observePlayJob: Job? = null
        private var observeLowPowerJob: Job? = null

        private val _foregroundDiscoveryActive = MutableStateFlow(false)
        val foregroundDiscoveryActive: StateFlow<Boolean> = _foregroundDiscoveryActive.asStateFlow()

        private val _localNetworkNeedsPermission = MutableStateFlow(!policy.permissionGranted)
        val localNetworkNeedsPermission: StateFlow<Boolean> = _localNetworkNeedsPermission.asStateFlow()

        private val _localNetworkDenied = MutableStateFlow(policy.permissionDenied)
        val localNetworkDenied: StateFlow<Boolean> = _localNetworkDenied.asStateFlow()

        /** Starts observing streaming and OLED-dim state so foreground discovery pauses cleanly. */
        fun install() {
            synchronized(lock) {
                if (observePlayJob != null) return
                observePlayJob =
                    scope.launch {
                        play.state
                            .map(::isActiveControllerStreaming)
                            .distinctUntilChanged()
                            .collect(::onActiveStreamingChanged)
                    }
                observeLowPowerJob =
                    scope.launch {
                        lowPowerSignal.state
                            .collect(::onLowPowerDimChanged)
                    }
            }
        }

        override fun onStart(owner: LifecycleOwner) {
            install()
            val granted = localNetworkProbe.isGranted()
            val denied = resolveDeniedState(granted, shouldShowRationale = null, localNetworkProbe)
            see {
                it.copy(
                    processStarted = true,
                    permissionGranted = granted,
                    permissionDenied = denied,
                    activeStreaming = isActiveControllerStreaming(play.state.value),
                    lowPowerDimmed = lowPowerSignal.state.value,
                )
            }
        }

        override fun onStop(owner: LifecycleOwner) {
            // Cancel immediately on background/sleep so active mDNS sweeps release MulticastLock in finally.
            see { it.copy(processStarted = false) }
        }

        /** Updates whether the MainActivity shell is started and whether Connections is visible. */
        fun setMainActivityShellState(
            started: Boolean,
            onConnectionsTab: Boolean,
        ) {
            see {
                it.copy(
                    anyTrackedScreenSeen = true,
                    mainActivityStarted = started,
                    mainShellOnConnectionsTab = started && onConnectionsTab,
                )
            }
        }

        /** Updates whether SetupConnectionActivity is started and on the Destination stage. */
        fun setSetupConnectionState(
            started: Boolean,
            destinationActive: Boolean,
        ) {
            see {
                it.copy(
                    anyTrackedScreenSeen = true,
                    setupActivityStarted = started,
                    setupDestinationActive = started && destinationActive,
                )
            }
        }

        /** Pauses discovery unconditionally while a full-screen input overlay is active. */
        fun setInPlayOverlay(active: Boolean) {
            see { it.copy(inPlayOverlay = active) }
        }

        /** Records an OS Local Network permission prompt outcome and updates recovery state. */
        fun onPermissionResult(
            granted: Boolean,
            shouldShowRationale: Boolean,
        ) {
            localNetworkProbe.markRequested()
            val effectiveGranted = granted && localNetworkProbe.isGranted()
            val denied = !effectiveGranted && !shouldShowRationale
            localNetworkProbe.setDenied(denied)
            see {
                it.copy(
                    permissionGranted = effectiveGranted,
                    permissionDenied = denied,
                )
            }
        }

        /** Re-reads platform Local Network permission without requiring a Boolean return consumer. */
        fun syncPermission(shouldShowRationale: Boolean? = null) {
            refreshPermission(shouldShowRationale)
        }

        /** Re-reads platform Local Network permission and returns the current grant state. */
        fun refreshPermission(shouldShowRationale: Boolean? = null): Boolean {
            val granted = localNetworkProbe.isGranted()
            val denied = resolveDeniedState(granted, shouldShowRationale, localNetworkProbe)
            see {
                it.copy(
                    permissionGranted = granted,
                    permissionDenied = denied,
                )
            }
            return granted
        }

        /** Triggers an immediate foreground probe across Satellite (and Moonlight on handhelds) if permitted. */
        fun scanNow(): Boolean {
            if (!refreshPermission()) return false
            satellite.startDiscovery()
            if (tvFormFactor.policy.supportsMoonlight) {
                moonlight.startDiscovery()
            }
            return true
        }

        private fun onActiveStreamingChanged(streaming: Boolean) {
            see { it.copy(activeStreaming = streaming) }
        }

        private fun onLowPowerDimChanged(dimmed: Boolean) {
            see { it.copy(lowPowerDimmed = dimmed) }
        }

        private fun see(change: (ForegroundDiscoveryPolicyState) -> ForegroundDiscoveryPolicyState) {
            var jobToCancel: Job? = null
            var shouldKeepRunning = false
            synchronized(lock) {
                val next = change(policy)
                policy = next
                _localNetworkNeedsPermission.value = !next.permissionGranted
                _localNetworkDenied.value = !next.permissionGranted && next.permissionDenied
                val active = shouldRunForegroundDiscovery(next)
                _foregroundDiscoveryActive.value = active
                if (active) {
                    shouldKeepRunning = true
                    if (loopJob?.isActive != true) {
                        loopJob = scope.launch { runContinuousSweeps() }
                    }
                } else {
                    jobToCancel = loopJob
                    loopJob = null
                }
            }
            if (!shouldKeepRunning) {
                jobToCancel?.cancel()
                satellite.stopDiscovery()
                if (tvFormFactor.policy.supportsMoonlight) {
                    moonlight.stopDiscovery()
                }
            }
        }

        private suspend fun runContinuousSweeps() {
            while (coroutineContext.isActive) {
                if (!refreshPermission()) return
                coroutineScope {
                    val satJob = launch(start = CoroutineStart.UNDISPATCHED) { satellite.sweepDiscoveryOnce() }
                    val mlJob =
                        if (tvFormFactor.policy.supportsMoonlight) {
                            launch(start = CoroutineStart.UNDISPATCHED) { moonlight.sweepDiscoveryOnce() }
                        } else {
                            null
                        }
                    satJob.join()
                    mlJob?.join()
                }
                delay(FOREGROUND_SWEEP_INTERVAL_MS)
            }
        }
    }

private fun initialPolicyState(
    probe: LocalNetworkProbe,
    lowPowerDimmed: Boolean,
): ForegroundDiscoveryPolicyState {
    val granted = probe.isGranted()
    val denied = resolveDeniedState(granted, shouldShowRationale = null, probe = probe)
    return ForegroundDiscoveryPolicyState(
        permissionGranted = granted,
        permissionDenied = denied,
        lowPowerDimmed = lowPowerDimmed,
    )
}

private fun resolveDeniedState(
    granted: Boolean,
    shouldShowRationale: Boolean?,
    probe: LocalNetworkProbe,
): Boolean =
    when {
        granted -> {
            probe.setDenied(false)
            false
        }
        shouldShowRationale != null && probe.wasRequested() -> {
            val permanentlyDenied = !shouldShowRationale
            probe.setDenied(permanentlyDenied)
            permanentlyDenied
        }
        else -> probe.isDenied()
    }
