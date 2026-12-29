// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.content.Context
import android.util.Log
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.net.moonlight.AUTO
import com.tinkernorth.dish.core.net.moonlight.MoonlightApp
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightIdentity
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.core.net.moonlight.ServerInfo
import com.tinkernorth.dish.core.net.moonlight.appAsset
import com.tinkernorth.dish.core.net.moonlight.foldedRecords
import com.tinkernorth.dish.core.net.moonlight.fromStored
import com.tinkernorth.dish.core.net.moonlight.moonlightHostIdFor
import com.tinkernorth.dish.core.net.moonlight.trustedOf
import com.tinkernorth.dish.di.IoDispatcher
import com.tinkernorth.dish.repository.MoonlightBindingRepository
import com.tinkernorth.dish.repository.RememberedBinding
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.RememberedMacStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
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
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Orchestrates the Moonlight host path: discovery, PIN pairing, app launch, the
 * RTSP stream setup, and the live control session. The sibling of
 * [com.tinkernorth.dish.source.connection.SatelliteConnectionManager]; it holds
 * the same shape (a connections map, a discovered list, an events flow) so the
 * composer and coordinator treat both paths uniformly.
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

        private val discovery: MdnsMoonlightDiscovery get() = discoveryBundle.mdns
        private val punktfunkDiscovery: MdnsPunktfunkDiscovery? get() = discoveryBundle.punktfunk
        private val rememberedMacs: RememberedMacStore? get() = discoveryBundle.rememberedMacs
        private val _connections = MutableStateFlow<Map<String, MoonlightConnection>>(emptyMap())
        val connections: StateFlow<Map<String, MoonlightConnection>> = _connections.asStateFlow()

        private val _discovered = MutableStateFlow<List<MoonlightHost>>(emptyList())
        val discovered: StateFlow<List<MoonlightHost>> = _discovered.asStateFlow()
        private val discoveryLock = Mutex()
        private var manualDiscoveryJob: Job? = null

        private val _isScanning = MutableStateFlow(false)
        val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

        /**
         * Hosts that have answered a mutual-TLS call in THIS process. There is no
         * liveness in this protocol, so "Paired" is a word that wants proof and the
         * only proof there is, is a call the host authorised.
         */
        private val _verifiedHostIds = MutableStateFlow<Set<String>>(emptySet())
        val verifiedHostIds: StateFlow<Set<String>> = _verifiedHostIds.asStateFlow()

        private val _sessionHostIds = MutableStateFlow<Set<String>>(emptySet())

        /** Hosts this device is holding a session open for; the foreground service follows it. */
        val sessionHostIds: StateFlow<Set<String>> = _sessionHostIds.asStateFlow()

        private val _activeVideoPlaying = MutableStateFlow(false)

        /** True whenever any live Moonlight connection is actively rendering a video stream (AND-P0-1). */
        val activeVideoPlaying: StateFlow<Boolean> = _activeVideoPlaying.asStateFlow()

        /** Hosts whose active session was ended / taken over by another client (P28). */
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

        // Serialises the whole converge so two emissions cannot both decide they are
        // the first pad on a host and launch it twice. A forget takes it too.
        private val convergeLock = Mutex()

        @Volatile private var desired: Map<String, List<MoonlightPadRequest>> = emptyMap()

        init {
            scope.launch {
                _events.collect(::trackTakeoverEvent)
            }
        }

        private fun trackTakeoverEvent(event: MoonlightConnectionEvent) {
            when (event) {
                is MoonlightConnectionEvent.EndedByHost -> _takenOverHostIds.value += event.host.id
                is MoonlightConnectionEvent.AppAlreadyRunning ->
                    if (!event.resumable) _takenOverHostIds.value += event.host.id
                else -> Unit
            }
        }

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

        init {
            fileHostsUnderTheirAddresses()
        }

        fun get(id: String): MoonlightConnection? = _connections.value[id]

        // An earlier version filed a host under its uniqueid once it knew it, which named one machine
        // twice. Each such record moves to the address, with the pin of the record whose trust is kept;
        // at start-up, before any binding exists to point at the old name.
        private fun fileHostsUnderTheirAddresses() {
            for (record in store.all()) {
                val addressId = moonlightHostIdFor(record.address, record.httpPort)
                if (record.id == addressId) continue
                Log.i(TAG, "filing ${record.id} under $addressId")
                val filed = store.get(addressId)
                // A pin at the address with no record behind it was written on first use, by a probe of
                // whoever answered there, and pairs with nothing: the record's own pin outranks it.
                if (filed == null) gateway.forgetPin(addressId)
                val trustedId = filed?.let { trustedOf(it, record).id } ?: record.id
                val pinsAgree = gateway.foldPins(record.id, addressId, trustedHostId = trustedId)
                store.put(foldedRecords(filed = filed, refiled = record.copy(id = addressId), pinsAgree = pinsAgree))
                store.remove(record.id)
            }
        }

        /**
         * Browse for hosts and MERGE the answer into what is already known.
         */
        fun startDiscovery() {
            if (!_isScanning.compareAndSet(expect = false, update = true)) return
            manualDiscoveryJob =
                scope.launch {
                    try {
                        sweepDiscoveryOnce()
                    } finally {
                        _isScanning.value = false
                    }
                }
        }

        fun stopDiscovery() {
            manualDiscoveryJob?.cancel()
            manualDiscoveryJob = null
        }

        /**
         * Runs one bounded mDNS discovery sweep and updates [discovered] only when
         * the canonical host list changed, so idle foreground sweeps emit zero churn.
         */
        suspend fun sweepDiscoveryOnce() {
            discoveryLock.withLock {
                val found =
                    coroutineScope {
                        val mlJob =
                            async {
                                runCatching { discovery.discover(DISCOVERY_TIMEOUT_MS) }
                                    .onFailure(::logDiscoveryFailure)
                                    .getOrDefault(emptyList())
                            }
                        val pfJob =
                            async {
                                runCatching { punktfunkDiscovery?.discover(DISCOVERY_TIMEOUT_MS).orEmpty() }
                                    .onFailure(::logDiscoveryFailure)
                                    .getOrDefault(emptyList())
                            }
                        mlJob.await() + pfJob.await()
                    }
                found.forEach { host -> rememberedMacs?.learnMac(host.id, host.macAddress) }
                val current = _discovered.value
                val merged = mergeDiscoveredMoonlightHosts(current, found)
                if (moonlightHostsDiffer(current, merged)) {
                    Log.i(TAG, "discovery found ${found.size} host(s), had ${current.size} -> ${merged.size}")
                    _discovered.value = merged
                }
            }
        }

        private fun logDiscoveryFailure(error: Throwable) {
            if (error is CancellationException) throw error
            Log.w(TAG, "discovery failed: ${error.message}", error)
        }

        /** Probe a manually typed address and add it if it answers /serverinfo. */
        suspend fun probeAndAddManualHost(
            address: String,
            httpPort: Int,
        ): MoonlightManualAddResult =
            withContext(ioDispatcher) {
                val info = pairingCoordinator.probeServerInfo(address, httpPort)
                if (info == null) {
                    Log.w(TAG, "manual add: nothing answered /serverinfo at $address:$httpPort")
                    return@withContext MoonlightManualAddResult.Failed(MoonlightError.NoHostAnswered(address, httpPort))
                }
                val host = manualHostFrom(address, httpPort, info)
                rememberedMacs?.learnMac(host.id, info.mac)
                Log.i(TAG, "manual add: a host at $address:$httpPort as ${host.id}")
                _discovered.mergeHost(host)
                rememberInterest(host)
                keepFirstUniqueId(host.id, info)
                val alreadyPaired = store.get(host.id)?.paired == true
                MoonlightManualAddResult.Added(host = host, alreadyPaired = alreadyPaired)
            }

        /**
         * Probes `/serverinfo` at [address]:[httpPort], rejects collisions with sibling records
         * without touching any pin, refreshes `httpsPort` and identity checks, retargets bindings
         * before dropping [oldHostId], and folds pins safely without preserving stale trust.
         */
        suspend fun updateRememberedAddress(
            oldHostId: String,
            address: String,
            httpPort: Int,
            beforeRemoveOld: (oldId: String, newId: String) -> Unit = { _, _ -> },
        ): MoonlightManualAddResult =
            withContext(ioDispatcher) {
                val normalized = address.trim()
                if (store.get(oldHostId) == null) {
                    return@withContext MoonlightManualAddResult.Failed(MoonlightError.NoHostAnswered(normalized, httpPort))
                }
                val newId = moonlightHostIdFor(normalized, httpPort)
                if (newId != oldHostId && store.get(newId) != null) {
                    return@withContext MoonlightManualAddResult.Failed(MoonlightError.AddressAlreadyInUse(normalized, httpPort))
                }
                val info =
                    pairingCoordinator.probeServerInfo(normalized, httpPort)
                        ?: return@withContext MoonlightManualAddResult.Failed(MoonlightError.NoHostAnswered(normalized, httpPort))
                commitRememberedAddressUpdate(oldHostId, normalized, httpPort, newId, info, beforeRemoveOld)
            }

        private suspend fun commitRememberedAddressUpdate(
            oldHostId: String,
            address: String,
            httpPort: Int,
            newId: String,
            info: ServerInfo,
            beforeRemoveOld: (oldId: String, newId: String) -> Unit,
        ): MoonlightManualAddResult =
            convergeLock.withLock {
                val existing =
                    store.get(oldHostId)
                        ?: return@withLock MoonlightManualAddResult.Failed(MoonlightError.NoHostAnswered(address, httpPort))
                if (newId != oldHostId && store.get(newId) != null) {
                    return@withLock MoonlightManualAddResult.Failed(MoonlightError.AddressAlreadyInUse(address, httpPort))
                }
                val uniqueIdChanged =
                    existing.uniqueId.isNotEmpty() && info.uniqueId.isNotEmpty() && info.uniqueId != existing.uniqueId
                val nextHttpsPort = info.httpsPort?.takeIf { it > 0 } ?: existing.httpsPort
                val idChanged = newId != oldHostId
                val sessionInvalidated = idChanged || uniqueIdChanged || nextHttpsPort != existing.httpsPort
                if (sessionInvalidated) {
                    val oldHost = if (idChanged) hostFor(oldHostId) else existing.toHost()
                    epochs.bump(oldHostId)
                    releaseSessionFor(oldHostId, oldHost)
                }
                val pinsAgree = foldPinsForAddressEdit(oldHostId, newId, uniqueIdChanged)
                val refiled =
                    existing.copy(
                        id = newId,
                        address = address,
                        httpPort = httpPort,
                        httpsPort = nextHttpsPort,
                        uniqueId = info.uniqueId.ifEmpty { if (uniqueIdChanged) "" else existing.uniqueId },
                        paired = existing.paired && !uniqueIdChanged,
                    )
                val merged = foldedRecords(filed = null, refiled = refiled, pinsAgree = pinsAgree)
                val host = merged.toHost()
                store.put(merged)
                if (idChanged) {
                    migrateMoonlightHostBindingsAndCleanup(oldHostId, newId, beforeRemoveOld)
                } else {
                    cleanupSameIdAddressEdit(oldHostId, sessionInvalidated, uniqueIdChanged)
                }
                hostFacts.note(newId, info)
                _discovered.mergeHost(host)
                publishSessionHosts()
                MoonlightManualAddResult.Added(host = host, alreadyPaired = merged.paired)
            }

        private fun cleanupSameIdAddressEdit(
            hostId: String,
            sessionInvalidated: Boolean,
            uniqueIdChanged: Boolean,
        ) {
            if (sessionInvalidated) {
                _connections.updateAndGet { it - hostId }
            }
            if (uniqueIdChanged) {
                _verifiedHostIds.value = _verifiedHostIds.value - hostId
                _takenOverHostIds.value = _takenOverHostIds.value - hostId
            }
        }

        private fun foldPinsForAddressEdit(
            oldHostId: String,
            newId: String,
            uniqueIdChanged: Boolean,
        ): Boolean =
            when {
                uniqueIdChanged -> {
                    gateway.forgetPin(oldHostId)
                    if (newId != oldHostId) gateway.forgetPin(newId)
                    false
                }
                newId != oldHostId -> gateway.foldPins(oldHostId, newId, trustedHostId = oldHostId)
                else -> true
            }

        private fun migrateMoonlightHostBindingsAndCleanup(
            oldHostId: String,
            newId: String,
            beforeRemoveOld: (oldId: String, newId: String) -> Unit,
        ) {
            bindings.forHost(oldHostId).forEach { binding ->
                bindings.put(binding.copy(hostId = newId))
            }
            beforeRemoveOld(oldHostId, newId)
            store.remove(oldHostId)
            hostFacts.forget(oldHostId)
            _connections.updateAndGet { it - oldHostId }
            _discovered.value = _discovered.value.filterNot { it.id == oldHostId }
            _verifiedHostIds.value = _verifiedHostIds.value - oldHostId
            _takenOverHostIds.value = _takenOverHostIds.value - oldHostId
        }

        /** Probe a manually typed address and add it if it answers /serverinfo. */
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

        private fun keepFirstUniqueId(
            hostId: String,
            info: ServerInfo,
        ) {
            val record = store.get(hostId) ?: return
            val isTheFirstAnswer = record.uniqueId.isEmpty() && info.uniqueId.isNotEmpty()
            if (isTheFirstAnswer) store.put(record.copy(uniqueId = info.uniqueId))
        }

        private fun MutableStateFlow<List<MoonlightHost>>.mergeHost(host: MoonlightHost) {
            value = value.filterNot { it.id == host.id } + host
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

        /**
         * Re-verify what we know about [host] without touching a session.
         */
        suspend fun probe(host: MoonlightHost): MoonlightProbe = pairingCoordinator.probe(host)

        /**
         * Pair with [host]: emits [MoonlightConnectionEvent.PairingPinReady] with
         * the generated PIN, runs the 5 phases, and returns true when paired.
         */
        suspend fun pairHost(host: MoonlightHost): Boolean = pairingCoordinator.pairHost(host)

        /**
         * Converge every host's session on the pads its bindings ask for.
         */
        fun applyDesired(desired: Map<String, List<MoonlightPadRequest>>) {
            this.desired = desired
            Log.i(TAG, "desired pads: ${desired.entries.joinToString { "${it.key}=${it.value.size}" }.ifEmpty { "none" }}")
            converge()
        }

        /**
         * Re-run the converge against the pads the bindings already asked for.
         */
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
                    seedPads(conn, wanted.values)
                    sessionLauncher.openStream(conn, host)
                }
                MoonlightConverge.ANNOUNCE -> announcePads(conn, host, wanted.values)
                MoonlightConverge.RELEASE, MoonlightConverge.CANCEL -> releaseHost(hostId)
            }
        }

        private suspend fun announcePads(
            conn: MoonlightConnection,
            host: MoonlightHost,
            pads: Collection<MoonlightPadRequest>,
        ) {
            for (pad in placeMoonlightPads(conn, pads)) _events.emit(MoonlightConnectionEvent.HostFull(host))
        }

        private fun seedPads(
            conn: MoonlightConnection,
            pads: Collection<MoonlightPadRequest>,
        ) {
            placeMoonlightPads(conn, pads)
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
                ?: _discovered.value.firstOrNull { it.id == hostId }

        /**
         * Tell [host] to end the app it is running.
         */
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

        /** Disconnects every active Moonlight session and media viewer immediately (AND-P0-5). */
        fun disconnectAll() {
            val active = _connections.value.values.toList()
            for (conn in active) {
                conn.stopMediaViewer()
                conn.markDisconnected()
            }
            refreshActiveVideoPlaying()
            publishSessionHosts()
        }

        /**
         * Drop every trace of [id] this device holds: the session, the remembered
         * record, and the pinned host certificate.
         */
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
            _discovered.value = _discovered.value.filterNot { it.id == id }
            _verifiedHostIds.value = _verifiedHostIds.value - id
            _takenOverHostIds.value = _takenOverHostIds.value - id
            epochs.bump(id)
        }

        private fun markVerified(hostId: String) {
            _verifiedHostIds.value = _verifiedHostIds.value + hostId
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

        /** Remember which app the session settled on so the next binding can say it is joining it. */
        fun rememberApp(
            hostId: String,
            appId: String,
            appName: String,
        ) {
            val entry = store.get(hostId)
            if (entry == null) {
                val host = hostFor(hostId)
                if (host == null) {
                    Log.w(TAG, "app pick for unknown host $hostId discarded")
                    return
                }
                Log.i(TAG, "app pick $appId for $hostId on a host with no record yet; recording interest")
                rememberPaired(host, appId, appName, paired = false)
                return
            }
            Log.i(TAG, "app for $hostId settled on $appId ($appName)")
            store.put(entry.copy(lastAppId = appId, lastAppName = appName))
        }

        /** Record a host the user has committed to without claiming it is paired. */
        fun rememberInterest(host: MoonlightHost) {
            if (store.get(host.id) != null) return
            Log.i(TAG, "remembering ${host.address} as ${host.id} (not paired)")
            rememberPaired(host, paired = false)
        }

        /** The same, for a host known only by id (the binding hub has no [MoonlightHost]). */
        fun rememberInterest(hostId: String) {
            val host = hostFor(hostId)
            if (host == null) {
                Log.w(TAG, "cannot remember unknown Moonlight host $hostId")
                return
            }
            rememberInterest(host)
        }

        private fun rememberPaired(
            host: MoonlightHost,
            appId: String = store.get(host.id)?.lastAppId.orEmpty(),
            appName: String = store.get(host.id)?.lastAppName.orEmpty(),
            paired: Boolean,
            answeredUniqueId: String = "",
        ) {
            val known = store.get(host.id)
            store.put(
                buildRememberedMoonlightRecord(
                    host = host,
                    known = known,
                    appId = appId,
                    appName = appName,
                    emulatedType = rememberedEmulatedType(host.id),
                    paired = paired,
                    answeredUniqueId = answeredUniqueId,
                ),
            )
        }

        /** The remembered emulated-device pick for [hostId], defaulting to Auto. */
        fun rememberedEmulatedType(hostId: String): Int = fromStored(store.get(hostId)?.emulatedType ?: AUTO)

        /** The remembered last-launched app id for [hostId], or empty. */
        fun rememberedAppId(hostId: String): String = store.get(hostId)?.lastAppId.orEmpty()

        /** The remembered last-launched app title for [hostId], or empty. */
        fun rememberedAppName(hostId: String): String = store.get(hostId)?.lastAppName.orEmpty()

        /** The standing binding of the pad with [descriptor], kept across restarts. */
        fun rememberBinding(
            descriptor: String,
            hostId: String,
            controllerType: Int,
        ) {
            bindings.put(RememberedBinding(descriptor, hostId, controllerType))
        }

        fun forgetBinding(descriptor: String) = bindings.remove(descriptor)

        val rememberedBindings: List<RememberedBinding> get() = bindings.all()

        fun rememberedHost(hostId: String): MoonlightHost? = hostFor(hostId)

        /** Fetches the host's paired `/applist` over mutual TLS (empty when unreachable or unpaired). */
        suspend fun fetchAppList(hostId: String): List<MoonlightApp> =
            withContext(ioDispatcher) {
                val host = hostFor(hostId) ?: return@withContext emptyList()
                runCatching { pairingCoordinator.fetchAppList(host) }.getOrDefault(emptyList())
            }

        /** Fetches box-art bytes for [appId] via `/appasset?appid=...&AssetType=2&AssetIdx=0` over mTLS. */
        suspend fun fetchAppAssetBytes(
            hostId: String,
            appId: String,
        ): MoonlightHttpGateway.BinaryReply =
            withContext(ioDispatcher) {
                val host = hostFor(hostId) ?: return@withContext MoonlightHttpGateway.BinaryReply(0, ByteArray(0))
                val url = appAsset(host.address, host.httpsPort, deviceIdentity.deviceId, appId)
                gateway.getHttpsBytes(url, host.id)
            }

        /** Updates native Moonlight decoder frame pacing locally (zero network round-trip). */
        fun setLocalPicturePacing(
            hostId: String,
            pacing: StreamFramePacing,
        ) {
            _connections.value[hostId]?.setPicturePacing(pacing.nativeCode)
        }

        /** Launches or resumes a full Moonlight play stream with D-103 resolved stream settings. */
        suspend fun playAppStream(
            hostId: String,
            appId: String,
            appName: String,
            resolved: ResolvedStreamSettings,
            device: ViewerDeviceSource,
        ): Boolean =
            withContext(ioDispatcher) {
                val host = hostFor(hostId) ?: return@withContext false
                val conn = findOrCreate(host)
                conn.updateHost(host)
                val info = hostFacts.state.value[hostId]
                val request = buildMoonlightPlayStreamRequest(host, info, appId, appName, resolved, device)
                sessionLauncher.openPlayStream(conn, host, request)
            }

        /** Re-negotiates an active Moonlight stream mid-session via `/resume` + RTSP `ANNOUNCE`. */
        suspend fun reconfigureLiveStream(
            hostId: String,
            resolved: ResolvedStreamSettings,
            device: ViewerDeviceSource,
        ): Boolean =
            withContext(ioDispatcher) {
                val host = hostFor(hostId) ?: return@withContext false
                val conn = _connections.value[hostId] ?: return@withContext false
                val appId = conn.sessionAppId ?: store.get(hostId)?.lastAppId ?: return@withContext false
                val appName = conn.sessionAppName ?: store.get(hostId)?.lastAppName.orEmpty()
                val info = hostFacts.state.value[hostId]
                val request = buildMoonlightPlayStreamRequest(host, info, appId, appName, resolved, device)
                sessionLauncher.reconfigurePlayStream(conn, host, request)
            }

        private inner class PairingCallbacksImpl : MoonlightPairingCallbacks {
            override fun keepFirstUniqueId(
                hostId: String,
                info: ServerInfo,
            ) = this@MoonlightConnectionManager.keepFirstUniqueId(hostId, info)

            override fun markVerified(hostId: String) = this@MoonlightConnectionManager.markVerified(hostId)

            override fun rememberPaired(
                host: MoonlightHost,
                paired: Boolean,
                answeredUniqueId: String,
            ) = this@MoonlightConnectionManager.rememberPaired(
                host = host,
                paired = paired,
                answeredUniqueId = answeredUniqueId,
            )
        }

        private inner class SessionCallbacksImpl : MoonlightSessionCallbacks {
            override fun publishSessionHosts() = this@MoonlightConnectionManager.publishSessionHosts()

            override fun rememberLiveSession(
                host: MoonlightHost,
                appId: String,
                appName: String,
            ) = this@MoonlightConnectionManager.rememberPaired(
                host = host,
                appId = appId,
                appName = appName,
                paired = true,
            )
        }
    }

private const val TAG = "MoonlightConnectionMgr"
private const val EVENT_BUFFER = 8
private const val DISCOVERY_TIMEOUT_MS = 4000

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

private fun buildRememberedMoonlightRecord(
    host: MoonlightHost,
    known: RememberedMoonlight?,
    appId: String,
    appName: String,
    emulatedType: Int,
    paired: Boolean,
    answeredUniqueId: String,
): RememberedMoonlight =
    RememberedMoonlight(
        id = host.id,
        name = host.name,
        address = host.address,
        httpPort = host.httpPort,
        httpsPort = host.httpsPort,
        uniqueId = answeredUniqueId.ifEmpty { known?.uniqueId.orEmpty() },
        lastAppId = appId,
        lastAppName = appName,
        emulatedType = emulatedType,
        paired = paired || known?.paired == true,
    )

private data class MoonlightHostProjection(
    val id: String,
    val name: String,
    val address: String,
    val httpPort: Int,
    val httpsPort: Int,
    val uniqueId: String,
)

private fun moonlightHostProjection(host: MoonlightHost): MoonlightHostProjection =
    MoonlightHostProjection(
        id = host.id,
        name = host.name,
        address = host.address,
        httpPort = host.httpPort,
        httpsPort = host.httpsPort,
        uniqueId = host.uniqueId,
    )

private fun moonlightHostsDiffer(
    current: List<MoonlightHost>,
    merged: List<MoonlightHost>,
): Boolean = current.map(::moonlightHostProjection) != merged.map(::moonlightHostProjection)

private fun mergeDiscoveredMoonlightHosts(
    current: List<MoonlightHost>,
    found: List<MoonlightHost>,
): List<MoonlightHost> {
    if (found.isEmpty()) return current
    val incomingById = found.associateBy { it.id }
    val existingIds = current.mapTo(mutableSetOf()) { it.id }
    val updated =
        current.map { old ->
            val incoming = incomingById[old.id]
            if (incoming == null) {
                old
            } else {
                incoming.copy(
                    httpsPort = if (incoming.httpsPort != MoonlightHost.DEFAULT_HTTPS_PORT) incoming.httpsPort else old.httpsPort,
                    uniqueId = incoming.uniqueId.ifEmpty { old.uniqueId },
                    manual = old.manual || incoming.manual,
                )
            }
        }
    val added =
        found
            .filterNot { it.id in existingIds }
            .sortedWith(compareBy(MoonlightHost::name, MoonlightHost::address, MoonlightHost::httpPort))
    return updated + added
}
