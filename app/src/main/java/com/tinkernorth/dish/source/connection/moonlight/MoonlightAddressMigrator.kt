// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.util.Log
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.ServerInfo
import com.tinkernorth.dish.core.net.moonlight.foldedRecords
import com.tinkernorth.dish.core.net.moonlight.moonlightHostIdFor
import com.tinkernorth.dish.core.net.moonlight.trustedOf
import com.tinkernorth.dish.repository.MoonlightBindingRepository
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.RememberedMacStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MIGRATOR_TAG = "MoonlightAddrMigrator"

internal interface MoonlightAddressMigrationHost {
    suspend fun probeServerInfo(
        address: String,
        httpPort: Int,
    ): ServerInfo?

    fun hostFor(hostId: String): MoonlightHost?

    fun rememberInterest(host: MoonlightHost)

    fun releaseSessionFor(
        hostId: String,
        host: MoonlightHost?,
    )

    fun removeConnection(hostId: String)

    fun clearHostFlags(hostId: String)

    fun mergeDiscoveredHost(host: MoonlightHost)

    fun removeDiscoveredHost(hostId: String)

    fun publishSessionHosts()
}

internal class MoonlightAddressMigrationDeps(
    val ioDispatcher: CoroutineDispatcher,
    val gateway: MoonlightHttpGateway,
    val store: RememberedMoonlightRepository,
    val bindings: MoonlightBindingRepository,
    val hostFacts: MoonlightHostFactsStore,
    val rememberedMacs: RememberedMacStore?,
    val epochs: MoonlightHostEpochs,
    val convergeLock: Mutex,
)

/**
 * Handles legacy uniqueId-to-address record folding, manual `/serverinfo` probing, and safe
 * in-place or migrated remembered-host address edits with certificate pin preservation.
 */
internal class MoonlightAddressMigrator(
    private val deps: MoonlightAddressMigrationDeps,
    private val host: MoonlightAddressMigrationHost,
) {
    private val ioDispatcher: CoroutineDispatcher get() = deps.ioDispatcher
    private val gateway: MoonlightHttpGateway get() = deps.gateway
    private val store: RememberedMoonlightRepository get() = deps.store
    private val bindings: MoonlightBindingRepository get() = deps.bindings
    private val hostFacts: MoonlightHostFactsStore get() = deps.hostFacts
    private val rememberedMacs: RememberedMacStore? get() = deps.rememberedMacs
    private val epochs: MoonlightHostEpochs get() = deps.epochs
    private val convergeLock: Mutex get() = deps.convergeLock

    /** Moves legacy uniqueid-keyed records under their canonical `address:httpPort` id at startup. */
    fun fileHostsUnderTheirAddresses() {
        for (record in store.all()) {
            val addressId = moonlightHostIdFor(record.address, record.httpPort)
            if (record.id == addressId) continue
            Log.i(MIGRATOR_TAG, "filing ${record.id} under $addressId")
            val filed = store.get(addressId)
            if (filed == null) gateway.forgetPin(addressId)
            val trustedId = filed?.let { trustedOf(it, record).id } ?: record.id
            val pinsAgree = gateway.foldPins(record.id, addressId, trustedHostId = trustedId)
            store.put(foldedRecords(filed = filed, refiled = record.copy(id = addressId), pinsAgree = pinsAgree))
            store.remove(record.id)
        }
    }

    suspend fun probeAndAddManualHost(
        address: String,
        httpPort: Int,
    ): MoonlightManualAddResult =
        withContext(ioDispatcher) {
            val info = host.probeServerInfo(address, httpPort)
            if (info == null) {
                Log.w(MIGRATOR_TAG, "manual add: nothing answered /serverinfo at $address:$httpPort")
                return@withContext MoonlightManualAddResult.Failed(MoonlightError.NoHostAnswered(address, httpPort))
            }
            val addedHost = manualHostFrom(address, httpPort, info)
            rememberedMacs?.learnMac(addedHost.id, info.mac)
            Log.i(MIGRATOR_TAG, "manual add: a host at $address:$httpPort as ${addedHost.id}")
            host.mergeDiscoveredHost(addedHost)
            host.rememberInterest(addedHost)
            keepFirstUniqueId(addedHost.id, info)
            val alreadyPaired = store.get(addedHost.id)?.paired == true
            MoonlightManualAddResult.Added(host = addedHost, alreadyPaired = alreadyPaired)
        }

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
                host.probeServerInfo(normalized, httpPort)
                    ?: return@withContext MoonlightManualAddResult.Failed(MoonlightError.NoHostAnswered(normalized, httpPort))
            commitRememberedAddressUpdate(oldHostId, normalized, httpPort, newId, info, beforeRemoveOld)
        }

    fun keepFirstUniqueId(
        hostId: String,
        info: ServerInfo,
    ) {
        val record = store.get(hostId) ?: return
        val isTheFirstAnswer = record.uniqueId.isEmpty() && info.uniqueId.isNotEmpty()
        if (isTheFirstAnswer) store.put(record.copy(uniqueId = info.uniqueId))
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
                val oldHost = if (idChanged) host.hostFor(oldHostId) else existing.toHost()
                epochs.bump(oldHostId)
                host.releaseSessionFor(oldHostId, oldHost)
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
            val updatedHost = merged.toHost()
            store.put(merged)
            if (idChanged) {
                migrateHostBindingsAndCleanup(oldHostId, newId, beforeRemoveOld)
            } else {
                cleanupSameIdAddressEdit(oldHostId, sessionInvalidated, uniqueIdChanged)
            }
            hostFacts.note(newId, info)
            host.mergeDiscoveredHost(updatedHost)
            host.publishSessionHosts()
            MoonlightManualAddResult.Added(host = updatedHost, alreadyPaired = merged.paired)
        }

    private fun cleanupSameIdAddressEdit(
        hostId: String,
        sessionInvalidated: Boolean,
        uniqueIdChanged: Boolean,
    ) {
        if (sessionInvalidated) host.removeConnection(hostId)
        if (uniqueIdChanged) host.clearHostFlags(hostId)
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

    private fun migrateHostBindingsAndCleanup(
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
        host.removeConnection(oldHostId)
        host.removeDiscoveredHost(oldHostId)
        host.clearHostFlags(oldHostId)
    }
}
