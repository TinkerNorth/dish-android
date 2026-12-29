// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.content.Context
import android.util.Log
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.net.moonlight.MoonlightApp
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightIdentity
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.core.net.moonlight.ServerInfo
import com.tinkernorth.dish.di.IoDispatcher
import com.tinkernorth.dish.repository.MoonlightBindingRepository
import com.tinkernorth.dish.repository.RememberedBinding
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.RememberedMacStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Orchestrates the Moonlight host path: discovery, PIN pairing, app launch, the
 * RTSP stream setup, and the live control session.
 *
 * ONE SESSION PER HOST, OWNED BY THE BINDINGS. [applyDesired] is the whole
 * lifecycle: the first pad on a host launches (or resumes) and streams, later
 * pads only announce themselves on the live stream, and the last pad leaving is
 * what sends /cancel. Nothing else starts or stops a session.
 */
@Singleton
class MoonlightDiscoveryBundle
    internal constructor(
        val mdns: MdnsMoonlightDiscovery,
        val punktfunk: MdnsPunktfunkDiscovery?,
        val rememberedMacs: RememberedMacStore?,
    ) {
        @Inject
        constructor(
            mdns: MdnsMoonlightDiscovery,
            punktfunk: Provider<MdnsPunktfunkDiscovery>,
            rememberedMacs: Provider<RememberedMacStore>,
        ) : this(
            mdns = mdns,
            punktfunk = punktfunk.get(),
            rememberedMacs = rememberedMacs.get(),
        )
    }

@Singleton
class MoonlightConnectionManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val scope: CoroutineScope,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        private val discoveryBundle: MoonlightDiscoveryBundle,
        private val gateway: MoonlightHttpGateway,
        private val identity: MoonlightIdentity,
        private val store: RememberedMoonlightRepository,
        private val bindings: MoonlightBindingRepository,
        private val hostFacts: MoonlightHostFactsStore = MoonlightHostFactsStore(),
    ) {
        internal constructor(
            context: Context,
            scope: CoroutineScope,
            ioDispatcher: CoroutineDispatcher,
            discovery: MdnsMoonlightDiscovery,
            gateway: MoonlightHttpGateway,
            identity: MoonlightIdentity,
            store: RememberedMoonlightRepository,
            bindings: MoonlightBindingRepository,
            hostFacts: MoonlightHostFactsStore = MoonlightHostFactsStore(),
        ) : this(
            context = context,
            scope = scope,
            ioDispatcher = ioDispatcher,
            discoveryBundle = MoonlightDiscoveryBundle(discovery, punktfunk = null, rememberedMacs = null),
            gateway = gateway,
            identity = identity,
            store = store,
            bindings = bindings,
            hostFacts = hostFacts,
        )

        private val _connections = MutableStateFlow<Map<String, MoonlightConnection>>(emptyMap())
        val connections: StateFlow<Map<String, MoonlightConnection>> = _connections.asStateFlow()

        private val discoveryController =
            MoonlightDiscoveryController(
                scope = scope,
                discoverMoonlight = discoveryBundle.mdns::discover,
                discoverPunktfunk = discoveryBundle.punktfunk?.let { pf -> pf::discover },
                rememberedMacs = discoveryBundle.rememberedMacs,
            )
        val discovered: StateFlow<List<MoonlightHost>> get() = discoveryController.discovered
        val isScanning: StateFlow<Boolean> get() = discoveryController.isScanning

        private val _verifiedHostIds = MutableStateFlow<Set<String>>(emptySet())
        val verifiedHostIds: StateFlow<Set<String>> = _verifiedHostIds.asStateFlow()

        private val _sessionHostIds = MutableStateFlow<Set<String>>(emptySet())
        val sessionHostIds: StateFlow<Set<String>> = _sessionHostIds.asStateFlow()

        private val _activeVideoPlaying = MutableStateFlow(false)
        val activeVideoPlaying: StateFlow<Boolean> = _activeVideoPlaying.asStateFlow()

        private val _takenOverHostIds = MutableStateFlow<Set<String>>(emptySet())
        val takenOverHostIds: StateFlow<Set<String>> = _takenOverHostIds.asStateFlow()

        private val _events =
            MutableSharedFlow<MoonlightConnectionEvent>(
                replay = 0,
                extraBufferCapacity = EVENT_BUFFER,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )
        val events: SharedFlow<MoonlightConnectionEvent> = _events.asSharedFlow()

        val remembered: StateFlow<List<RememberedMoonlight>> get() = store.entries

        private val deviceIdentity = MoonlightDeviceIdentity(context)
        private val epochs = MoonlightHostEpochs()
        private val convergeLock = Mutex()

        @Volatile private var desired: Map<String, List<MoonlightPadRequest>> = emptyMap()

        private val pairingCoordinator =
            MoonlightPairingCoordinator(
                ioDispatcher = ioDispatcher,
                gateway = gateway,
                identity = identity,
                deviceIdentity = deviceIdentity,
                store = store,
                hostFacts = hostFacts,
                epochs = epochs,
                events = _events,
                callbacks = PairingCallbacksImpl(),
            )

        private val sessionLauncher =
            MoonlightSessionLauncher(
                scope = scope,
                gateway = gateway,
                deviceIdentity = deviceIdentity,
                store = store,
                pairing = pairingCoordinator,
                events = _events,
                callbacks = SessionCallbacksImpl(),
            )

        private val libraryClient =
            MoonlightLibraryClient(
                ioDispatcher = ioDispatcher,
                gateway = gateway,
                deviceIdentity = deviceIdentity,
                store = store,
                hostFacts = hostFacts,
                pairingCoordinator = pairingCoordinator,
                sessionLauncher = sessionLauncher,
                host = LibraryHostImpl(),
            )

        private val addressMigrator =
            MoonlightAddressMigrator(
                deps =
                    MoonlightAddressMigrationDeps(
                        ioDispatcher = ioDispatcher,
                        gateway = gateway,
                        store = store,
                        bindings = bindings,
                        hostFacts = hostFacts,
                        rememberedMacs = discoveryBundle.rememberedMacs,
                        epochs = epochs,
                        convergeLock = convergeLock,
                    ),
                host = AddressMigrationHostImpl(),
            )

        init {
            scope.launch { _events.collect(::trackTakeoverEvent) }
            addressMigrator.fileHostsUnderTheirAddresses()
        }

        private fun trackTakeoverEvent(event: MoonlightConnectionEvent) {
            when (event) {
                is MoonlightConnectionEvent.EndedByHost -> _takenOverHostIds.value += event.host.id
                is MoonlightConnectionEvent.AppAlreadyRunning ->
                    if (!event.resumable) _takenOverHostIds.value += event.host.id
                else -> Unit
            }
        }

        fun get(id: String): MoonlightConnection? = _connections.value[id]

        fun startDiscovery() = discoveryController.startDiscovery()

        fun stopDiscovery() = discoveryController.stopDiscovery()

        suspend fun sweepDiscoveryOnce() = discoveryController.sweepDiscoveryOnce()

        suspend fun probeAndAddManualHost(
            address: String,
            httpPort: Int,
        ): MoonlightManualAddResult = addressMigrator.probeAndAddManualHost(address, httpPort)

        suspend fun updateRememberedAddress(
            oldHostId: String,
            address: String,
            httpPort: Int,
            beforeRemoveOld: (oldId: String, newId: String) -> Unit = { _, _ -> },
        ): MoonlightManualAddResult = addressMigrator.updateRememberedAddress(oldHostId, address, httpPort, beforeRemoveOld)

        fun addManualHost(
            address: String,
            httpPort: Int,
        ) {
            scope.launch(ioDispatcher) {
                val outcome = probeAndAddManualHost(address, httpPort)
                if (outcome is MoonlightManualAddResult.Failed) {
                    _events.emit(MoonlightConnectionEvent.Error(outcome.error))
                }
            }
        }

        private fun findOrCreate(host: MoonlightHost): MoonlightConnection {
            val id = host.id
            val updated =
                _connections.updateAndGet { map ->
                    if (map.containsKey(id)) {
                        map
                    } else {
                        map + (id to MoonlightConnection(id, host, scope, ioDispatcher, ::refreshActiveVideoPlaying))
                    }
                }
            return updated.getValue(id)
        }

        private fun refreshActiveVideoPlaying() {
            _activeVideoPlaying.value = _connections.value.values.any { it.activeVideo != null }
        }

        suspend fun probe(host: MoonlightHost): MoonlightProbe = pairingCoordinator.probe(host)

        suspend fun pairHost(host: MoonlightHost): Boolean = pairingCoordinator.pairHost(host)

        fun applyDesired(desired: Map<String, List<MoonlightPadRequest>>) {
            this.desired = desired
            Log.i(TAG, "desired pads: ${desired.entries.joinToString { "${it.key}=${it.value.size}" }.ifEmpty { "none" }}")
            converge()
        }

        fun retrySessions() = converge()

        private fun converge() {
            val desired = this.desired
            scope.launch(ioDispatcher) {
                convergeLock.withLock {
                    for ((hostId, pads) in desired) {
                        if (pads.isEmpty()) continue
                        runCatching { convergeHost(hostId, pads) }
                            .onFailure { Log.w(TAG, "converge failed for $hostId: ${it.message}", it) }
                    }
                    for (hostId in _connections.value.keys - desired.filterValues { it.isNotEmpty() }.keys) {
                        runCatching { releaseHost(hostId) }
                            .onFailure { Log.w(TAG, "release failed for $hostId: ${it.message}", it) }
                    }
                    publishSessionHosts()
                }
            }
        }

        private suspend fun convergeHost(
            hostId: String,
            pads: List<MoonlightPadRequest>,
        ) {
            val host = hostFor(hostId)
            if (host == null) {
                Log.w(TAG, "no host for $hostId; ${pads.size} pad(s) cannot be placed")
                return
            }
            val conn = findOrCreate(host)
            conn.updateHost(host)
            val wanted = pads.associateBy { it.slotId }
            for (slotId in conn.pads.value.keys - wanted.keys) conn.releasePad(slotId)
            when (moonlightConverge(conn.state.value, wanted.size)) {
                MoonlightConverge.WAIT -> Unit
                MoonlightConverge.OPEN -> {
                    placeMoonlightPads(conn, wanted.values)
                    sessionLauncher.openStream(conn, host)
                }
                MoonlightConverge.ANNOUNCE -> {
                    for (pad in placeMoonlightPads(conn, wanted.values)) _events.emit(MoonlightConnectionEvent.HostFull(host))
                }
                MoonlightConverge.RELEASE, MoonlightConverge.CANCEL -> releaseHost(hostId)
            }
        }

        private fun releaseHost(hostId: String) {
            val conn = _connections.value[hostId] ?: return
            conn.pads.value.keys
                .toList()
                .forEach(conn::releasePad)
            val cancels = moonlightConverge(conn.state.value, wantedPads = 0) == MoonlightConverge.CANCEL
            conn.markDisconnected()
            if (cancels) bestEffort { sessionLauncher.cancelHostApp(conn.host.value) }
        }

        private fun publishSessionHosts() {
            val active =
                _connections.value
                    .filterValues { it.pads.value.isNotEmpty() && it.state.value != MoonlightSessionState.Idle }
                    .keys
            _sessionHostIds.value = active
            if (active.isNotEmpty()) _takenOverHostIds.value -= active
        }

        private fun hostFor(hostId: String): MoonlightHost? =
            _connections.value[hostId]?.host?.value
                ?: store.get(hostId)?.toHost()
                ?: discoveryController.findById(hostId)

        fun quitHostApp(host: MoonlightHost) {
            scope.launch(ioDispatcher) {
                _connections.value[host.id]?.let { conn ->
                    conn.pads.value.keys
                        .toList()
                        .forEach(conn::releasePad)
                    conn.markDisconnected()
                }
                sessionLauncher.cancelHostApp(host)
                publishSessionHosts()
                _events.emit(MoonlightConnectionEvent.AppCloseRequested(host))
            }
        }

        fun disconnect(id: String) {
            _connections.value[id]?.markDisconnected()
            refreshActiveVideoPlaying()
            publishSessionHosts()
        }

        fun disconnectAll() {
            val active = _connections.value.values.toList()
            for (conn in active) {
                conn.stopMediaViewer()
                conn.markDisconnected()
            }
            refreshActiveVideoPlaying()
            publishSessionHosts()
        }

        fun forget(id: String) {
            scope.launch(ioDispatcher) {
                convergeLock.withLock {
                    epochs.bump(id)
                    val host = hostFor(id)
                    Log.i(TAG, "forgetting ${host?.address ?: id}")
                    releaseSessionFor(id, host)
                    epochs.alone { erase(id) }
                    publishSessionHosts()
                }
            }
        }

        private fun erase(id: String) {
            store.remove(id)
            bindings.forHost(id).forEach { bindings.remove(it.descriptor) }
            gateway.forgetPin(id)
            hostFacts.forget(id)
            _connections.updateAndGet { it - id }
            discoveryController.removeHost(id)
            _verifiedHostIds.value = _verifiedHostIds.value - id
            _takenOverHostIds.value = _takenOverHostIds.value - id
            epochs.bump(id)
        }

        private fun releaseSessionFor(
            id: String,
            host: MoonlightHost?,
        ) {
            val conn = _connections.value[id] ?: return
            val live = conn.state.value == MoonlightSessionState.Live
            conn.pads.value.keys
                .toList()
                .forEach(conn::releasePad)
            conn.markDisconnected()
            if (live && host != null) bestEffort { sessionLauncher.cancelHostApp(host) }
        }

        fun rememberApp(
            hostId: String,
            appId: String,
            appName: String,
        ) = libraryClient.rememberApp(hostId, appId, appName)

        fun rememberInterest(host: MoonlightHost) = libraryClient.rememberInterest(host)

        fun rememberInterest(hostId: String) = libraryClient.rememberInterest(hostId)

        fun rememberedEmulatedType(hostId: String): Int = libraryClient.rememberedEmulatedType(hostId)

        fun rememberedAppId(hostId: String): String = libraryClient.rememberedAppId(hostId)

        fun rememberedAppName(hostId: String): String = libraryClient.rememberedAppName(hostId)

        fun rememberBinding(
            descriptor: String,
            hostId: String,
            controllerType: Int,
        ) = bindings.put(RememberedBinding(descriptor, hostId, controllerType))

        fun forgetBinding(descriptor: String) = bindings.remove(descriptor)

        val rememberedBindings: List<RememberedBinding> get() = bindings.all()

        fun rememberedHost(hostId: String): MoonlightHost? = hostFor(hostId)

        suspend fun fetchAppList(hostId: String): List<MoonlightApp> = libraryClient.fetchAppList(hostId)

        suspend fun fetchAppAssetBytes(
            hostId: String,
            appId: String,
        ): MoonlightHttpGateway.BinaryReply = libraryClient.fetchAppAssetBytes(hostId, appId)

        fun setLocalPicturePacing(
            hostId: String,
            pacing: StreamFramePacing,
        ) = libraryClient.setLocalPicturePacing(hostId, pacing)

        suspend fun playAppStream(
            hostId: String,
            appId: String,
            appName: String,
            resolved: ResolvedStreamSettings,
            device: ViewerDeviceSource,
        ): Boolean = libraryClient.playAppStream(hostId, appId, appName, resolved, device)

        suspend fun reconfigureLiveStream(
            hostId: String,
            resolved: ResolvedStreamSettings,
            device: ViewerDeviceSource,
        ): Boolean = libraryClient.reconfigureLiveStream(hostId, resolved, device)

        private inner class PairingCallbacksImpl : MoonlightPairingCallbacks {
            override fun keepFirstUniqueId(
                hostId: String,
                info: ServerInfo,
            ) = addressMigrator.keepFirstUniqueId(hostId, info)

            override fun markVerified(hostId: String) {
                _verifiedHostIds.value = _verifiedHostIds.value + hostId
            }

            override fun rememberPaired(
                host: MoonlightHost,
                paired: Boolean,
                answeredUniqueId: String,
            ) = libraryClient.rememberPaired(host, paired = paired, answeredUniqueId = answeredUniqueId)
        }

        private inner class SessionCallbacksImpl : MoonlightSessionCallbacks {
            override fun publishSessionHosts() = this@MoonlightConnectionManager.publishSessionHosts()

            override fun rememberLiveSession(
                host: MoonlightHost,
                appId: String,
                appName: String,
            ) = libraryClient.rememberPaired(host, appId = appId, appName = appName, paired = true)
        }

        private inner class LibraryHostImpl : MoonlightLibraryHost {
            override fun hostFor(hostId: String): MoonlightHost? = this@MoonlightConnectionManager.hostFor(hostId)

            override fun connectionFor(hostId: String): MoonlightConnection? = _connections.value[hostId]

            override fun findOrCreateConnection(host: MoonlightHost): MoonlightConnection = findOrCreate(host)
        }

        private inner class AddressMigrationHostImpl : MoonlightAddressMigrationHost {
            override suspend fun probeServerInfo(
                address: String,
                httpPort: Int,
            ): ServerInfo? = pairingCoordinator.probeServerInfo(address, httpPort)

            override fun hostFor(hostId: String): MoonlightHost? = this@MoonlightConnectionManager.hostFor(hostId)

            override fun rememberInterest(host: MoonlightHost) = libraryClient.rememberInterest(host)

            override fun releaseSessionFor(
                hostId: String,
                host: MoonlightHost?,
            ) = this@MoonlightConnectionManager.releaseSessionFor(hostId, host)

            override fun removeConnection(hostId: String) {
                _connections.updateAndGet { it - hostId }
            }

            override fun clearHostFlags(hostId: String) {
                _verifiedHostIds.value = _verifiedHostIds.value - hostId
                _takenOverHostIds.value = _takenOverHostIds.value - hostId
            }

            override fun mergeDiscoveredHost(host: MoonlightHost) = discoveryController.mergeHost(host)

            override fun removeDiscoveredHost(hostId: String) = discoveryController.removeHost(hostId)

            override fun publishSessionHosts() = this@MoonlightConnectionManager.publishSessionHosts()
        }
    }

private const val TAG = "MoonlightConnectionMgr"
private const val EVENT_BUFFER = 8

private fun placeMoonlightPads(
    conn: MoonlightConnection,
    pads: Collection<MoonlightPadRequest>,
): List<MoonlightPadRequest> {
    val unplaced = mutableListOf<MoonlightPadRequest>()
    for (pad in pads) {
        when (padPlacement(conn.padFor(pad.slotId), pad)) {
            PadPlacement.ACQUIRE -> {
                val acquired = conn.acquirePad(pad.slotId, pad.emulatedType, pad.capabilities, pad.supportedButtons)
                if (acquired == null) unplaced += pad
            }
            PadPlacement.REANNOUNCE -> conn.reannouncePad(pad.slotId, pad.emulatedType, pad.capabilities, pad.supportedButtons)
            PadPlacement.KEEP -> Unit
        }
    }
    return unplaced
}
