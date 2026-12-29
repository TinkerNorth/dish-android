// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.content.Context
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.net.moonlight.MoonlightApp
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightIdentity
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Orchestrates the Moonlight host path: discovery, PIN pairing, app launch, the
 * RTSP stream setup, and the live control session.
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

        private val converger =
            MoonlightSessionConverger(
                deps =
                    MoonlightConvergerDeps(
                        scope = scope,
                        ioDispatcher = ioDispatcher,
                        gateway = gateway,
                        store = store,
                        bindings = bindings,
                        hostFacts = hostFacts,
                        discoveryController = discoveryController,
                        epochs = epochs,
                        convergeLock = convergeLock,
                    ),
                flows =
                    MoonlightSessionStateFlows(
                        connections = _connections,
                        verifiedHostIds = _verifiedHostIds,
                        sessionHostIds = _sessionHostIds,
                        activeVideoPlaying = _activeVideoPlaying,
                        takenOverHostIds = _takenOverHostIds,
                        events = _events,
                    ),
                launcherProvider = { sessionLauncher },
            )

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
                callbacks =
                    MoonlightPairingCallbacksAdapter(
                        addressMigrator = { addressMigrator },
                        libraryClient = { libraryClient },
                        verifiedHostIds = _verifiedHostIds,
                    ),
            )

        private val sessionLauncher: MoonlightSessionLauncher =
            MoonlightSessionLauncher(
                scope = scope,
                gateway = gateway,
                deviceIdentity = deviceIdentity,
                store = store,
                pairing = pairingCoordinator,
                events = _events,
                callbacks =
                    MoonlightSessionCallbacksAdapter(
                        onPublishSessionHosts = converger::publishSessionHosts,
                        libraryClient = { libraryClient },
                    ),
            )

        private val libraryClient: MoonlightLibraryClient =
            MoonlightLibraryClient(
                ioDispatcher = ioDispatcher,
                gateway = gateway,
                deviceIdentity = deviceIdentity,
                store = store,
                hostFacts = hostFacts,
                pairingCoordinator = pairingCoordinator,
                sessionLauncher = sessionLauncher,
                host = MoonlightLibraryHostAdapter(converger::hostFor, _connections, converger::findOrCreate),
            )

        private val addressMigrator: MoonlightAddressMigrator =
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
                host =
                    MoonlightAddressMigrationHostAdapter(
                        pairingCoordinator = pairingCoordinator,
                        libraryClient = libraryClient,
                        discoveryController = discoveryController,
                        connections = _connections,
                        verifiedHostIds = _verifiedHostIds,
                        takenOverHostIds = _takenOverHostIds,
                        hostLookup = converger::hostFor,
                        releaseSession = converger::releaseSessionFor,
                        publishSessions = converger::publishSessionHosts,
                    ),
            )

        init {
            scope.launch { _events.collect(converger::trackTakeoverEvent) }
            addressMigrator.fileHostsUnderTheirAddresses()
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

        suspend fun probe(host: MoonlightHost): MoonlightProbe = pairingCoordinator.probe(host)

        suspend fun pairHost(host: MoonlightHost): Boolean = pairingCoordinator.pairHost(host)

        fun applyDesired(desired: Map<String, List<MoonlightPadRequest>>) = converger.applyDesired(desired)

        fun retrySessions() = converger.converge()

        fun quitHostApp(host: MoonlightHost) {
            scope.launch(ioDispatcher) {
                _connections.value[host.id]?.let { conn ->
                    conn.pads.value.keys
                        .toList()
                        .forEach(conn::releasePad)
                    conn.markDisconnected()
                }
                sessionLauncher.cancelHostApp(host)
                converger.publishSessionHosts()
                _events.emit(MoonlightConnectionEvent.AppCloseRequested(host))
            }
        }

        fun disconnect(id: String) {
            _connections.value[id]?.markDisconnected()
            converger.refreshActiveVideoPlaying()
            converger.publishSessionHosts()
        }

        fun disconnectAll() {
            val active = _connections.value.values.toList()
            for (conn in active) {
                conn.stopMediaViewer()
                conn.markDisconnected()
            }
            converger.refreshActiveVideoPlaying()
            converger.publishSessionHosts()
        }

        fun forget(id: String) = converger.forget(id)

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

        fun rememberedHost(hostId: String): MoonlightHost? = converger.hostFor(hostId)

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
    }

private const val EVENT_BUFFER = 8
