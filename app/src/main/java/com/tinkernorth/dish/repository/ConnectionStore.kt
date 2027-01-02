// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ConnectionStore
    @Inject
    constructor(
        val satellites: RememberedSatelliteRepository,
        val bt: RememberedBtRepository,
        val satelliteKeys: SatelliteSharedKeyRepository,
        val satellitePins: SatellitePinRepository,
        val screenGrants: RememberedScreenGrantRepository,
        val screenApps: RememberedScreenAppsRepository,
    ) {
        // Observable projections so the connections composer derives purely from flows, with no
        // out-of-band prefs read that a remember/forget could leave stale.
        val rememberedSatellitesFlow: StateFlow<List<RememberedSatellite>> = satellites.entries
        val rememberedBtFlow: StateFlow<List<RememberedBt>> = bt.entries
        val satelliteSharedKeyIdsFlow: StateFlow<Set<String>> = satelliteKeys.keyedIds
        val refusedSatelliteIdsFlow: StateFlow<Set<String>> = satelliteKeys.refusedIds

        fun remembered(): List<RememberedSatellite> = satellites.all()

        // Identity is machineId-only (satellite docs/contract.md §Identity):
        // one physical receiver is exactly one remembered row. satelliteConnectionIdFor still has
        // to mint an ip:port id while the machineId is unknown (manual add), so
        // the upsert itself keeps the invariant across an identity upgrade:
        // there is no separate reconciliation pass to run, or forget to run.
        fun rememberSatellite(server: DiscoveredServer) {
            if (server.machineId.isBlank() && refreshKnownBox(server)) return
            val id = satelliteConnectionIdFor(server)
            if (server.machineId.isNotBlank()) collapseLegacyGhosts(server, id)
            migratePinOnAddressChange(satellites.get(id)?.ip, server.ip)
            val row =
                RememberedSatellite(
                    id = id,
                    name = server.name,
                    ip = server.ip,
                    udpPort = server.udpPort,
                    pairPort = server.pairPort,
                    httpPort = server.httpPort,
                    machineId = server.machineId,
                )
            if (satellites.get(id) != row) satellites.put(row)
        }

        fun refreshFromDiscovery(discovered: List<DiscoveredServer>) {
            val rows = satellites.all()
            val knownIds = rows.mapTo(mutableSetOf()) { it.id }
            discovered
                .filter { it.machineId.isNotBlank() }
                .filter { isRemembered(it, rows, knownIds) }
                .forEach(::rememberSatellite)
        }

        private fun isRemembered(
            server: DiscoveredServer,
            rows: List<RememberedSatellite>,
            knownIds: Set<String>,
        ): Boolean {
            val isKnownById = satelliteConnectionIdFor(server) in knownIds
            val matchesALegacyRow = rows.any { it.isLegacyRowFor(server) }
            return isKnownById || matchesALegacyRow
        }

        // The box may already be known under its stable id: refresh that row
        // instead of minting an ip:port ghost beside it.
        private fun refreshKnownBox(server: DiscoveredServer): Boolean {
            val stable = satellites.all().firstOrNull { it.isStableRowFor(server) } ?: return false
            satellites.put(
                stable.copy(
                    name = server.name,
                    pairPort = server.pairPort,
                    httpPort = server.httpPort,
                ),
            )
            return true
        }

        // The box just gained a stable id: collapse the legacy ip:port row it
        // leaves behind, carrying its pairing key forward so the upgrade never
        // forces a re-pair.
        private fun collapseLegacyGhosts(
            server: DiscoveredServer,
            id: String,
        ) {
            satellites
                .all()
                .filter { it.isLegacyRowFor(server) }
                .forEach { ghost ->
                    if (satelliteKeys.get(id) == null) {
                        satelliteKeys.get(ghost.id)?.let { satelliteKeys.put(id, it) }
                    }
                    if (satelliteKeys.isRefused(ghost.id)) {
                        satelliteKeys.markRefused(id)
                        satelliteKeys.clearRefused(ghost.id)
                    }
                    screenGrants.move(ghost.id, id)
                    screenApps.move(ghost.id, id)
                    satelliteKeys.remove(ghost.id)
                    satellites.remove(ghost.id)
                }
        }

        /**
         * Updates the network address/ports of an existing remembered satellite without
         * overwriting any sibling host's record or pinned certificate, refusing conflicting
         * target pins before mutating any state, and migrating legacy ip:port ids, shared keys,
         * and verified pins atomically.
         */
        fun updateSatelliteAddress(
            id: String,
            ip: String,
            udpPort: Int,
            httpPort: Int,
            pairPort: Int,
        ): SatelliteAddressUpdateResult {
            val existing = satellites.get(id) ?: return SatelliteAddressUpdateResult.NotFound
            val candidate = existing.copy(ip = ip, udpPort = udpPort, httpPort = httpPort, pairPort = pairPort)
            val newId = satelliteConnectionIdFor(candidate.toDiscovered())
            if (hasAddressCollision(id, newId, ip, udpPort)) return SatelliteAddressUpdateResult.AddressCollision
            if (hasPinConflict(existing.ip, ip)) return SatelliteAddressUpdateResult.PinMismatch
            val updated = candidate.copy(id = newId)
            migratePinOnManualAddressEdit(id = id, oldIp = existing.ip, newIp = ip)
            if (newId != id) {
                if (satelliteKeys.get(newId) == null) {
                    satelliteKeys.get(id)?.let { satelliteKeys.put(newId, it) }
                }
                if (satelliteKeys.isRefused(id)) {
                    satelliteKeys.markRefused(newId)
                    satelliteKeys.clearRefused(id)
                }
                screenGrants.move(id, newId)
                screenApps.move(id, newId)
                satellites.put(updated)
                satelliteKeys.remove(id)
                satellites.remove(id)
            } else if (existing != updated) {
                satellites.put(updated)
            }
            return SatelliteAddressUpdateResult.Updated(updated)
        }

        private fun hasAddressCollision(
            id: String,
            newId: String,
            ip: String,
            udpPort: Int,
        ): Boolean =
            satellites.all().any { other ->
                other.id != id && (other.id == newId || (other.ip == ip && other.udpPort == udpPort))
            }

        internal fun hasPinConflict(
            oldIp: String,
            newIp: String,
        ): Boolean {
            if (oldIp == newIp) return false
            val oldPin = satellitePins.pinnedFingerprint(oldIp) ?: return false
            val newPin = satellitePins.pinnedFingerprint(newIp) ?: return false
            return !oldPin.equals(newPin, ignoreCase = true)
        }

        private fun migratePinOnManualAddressEdit(
            id: String,
            oldIp: String,
            newIp: String,
        ) {
            if (oldIp == newIp) return
            val oldPin = satellitePins.pinnedFingerprint(oldIp) ?: return
            val otherUsesOldIp = satellites.all().any { it.id != id && it.ip == oldIp }
            satellitePins.pin(newIp, oldPin)
            if (!otherUsesOldIp) {
                satellitePins.forget(oldIp)
            }
        }

        private fun migratePinOnAddressChange(
            oldIp: String?,
            newIp: String,
        ) {
            if (oldIp == null || oldIp == newIp) return
            if (satellitePins.pinnedFingerprint(newIp) == null) {
                satellitePins.pinnedFingerprint(oldIp)?.let { satellitePins.pin(newIp, it) }
            }
            satellitePins.forget(oldIp)
        }

        // [reachedAt] is the address this run reached the satellite at, where its pin is too when it
        // was never remembered: a pairing that failed pinned the certificate it met and left no row.
        fun forgetSatellite(
            id: String,
            reachedAt: String?,
        ) {
            setOfNotNull(satellites.get(id)?.ip, reachedAt).forEach(satellitePins::forget)
            // Key first: a crash between removes leaves a re-pairable satellite, not an orphan key.
            forgetSatelliteSharedKey(id)
            satelliteKeys.clearRefused(id)
            satellites.remove(id)
        }

        fun satelliteSharedKey(id: String): String? = satelliteKeys.get(id)

        fun setSatelliteSharedKey(
            id: String,
            keyHex: String,
        ) {
            satelliteKeys.put(id, keyHex)
        }

        fun markSatelliteRefused(id: String) {
            satelliteKeys.markRefused(id)
        }

        fun clearSatelliteRefused(id: String) {
            satelliteKeys.clearRefused(id)
        }

        fun refusedSatelliteIds(): Set<String> = satelliteKeys.refusedIdsSnapshot()

        // What the PC granted this device goes with the pairing it granted it under.
        fun forgetSatelliteSharedKey(id: String) {
            satelliteKeys.remove(id)
            screenGrants.remove(id)
            screenApps.remove(id)
        }

        fun rememberedBt(): List<RememberedBt> = bt.all()

        fun rememberBt(entry: RememberedBt) {
            bt.put(entry)
        }

        fun forgetBt(id: String) {
            bt.remove(id)
        }
    }

sealed interface SatelliteAddressUpdateResult {
    data class Updated(
        val row: RememberedSatellite,
    ) : SatelliteAddressUpdateResult

    data object NotFound : SatelliteAddressUpdateResult

    data object AddressCollision : SatelliteAddressUpdateResult

    data object PinMismatch : SatelliteAddressUpdateResult
}

@Serializable
data class RememberedSatellite(
    val id: String,
    val name: String,
    val ip: String,
    val udpPort: Int,
    val pairPort: Int,
    val httpPort: Int,
    // Stable per-install id; "" for entries remembered before machineId existed
    // (default keeps old persisted JSON deserialising). Lets reconciliation tell
    // a stably-identified satellite apart from a legacy ghost.
    val machineId: String = "",
) {
    fun toDiscovered(): DiscoveredServer =
        DiscoveredServer(
            name = name,
            ip = ip,
            udpPort = udpPort,
            pairPort = pairPort,
            httpPort = httpPort,
            machineId = machineId,
        )
}

@Serializable
data class RememberedBt(
    val id: String,
    val name: String,
    val mac: String,
    val profileName: String,
)

private fun RememberedSatellite.sharesEndpointWith(server: DiscoveredServer): Boolean = ip == server.ip && udpPort == server.udpPort

// A legacy row was remembered before machineId existed, so its address is all that names it.
private fun RememberedSatellite.isLegacyRowFor(server: DiscoveredServer): Boolean = machineId.isBlank() && sharesEndpointWith(server)

private fun RememberedSatellite.isStableRowFor(server: DiscoveredServer): Boolean = machineId.isNotBlank() && sharesEndpointWith(server)
