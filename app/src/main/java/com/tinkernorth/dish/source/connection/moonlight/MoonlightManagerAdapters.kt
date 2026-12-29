// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.ServerInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet

internal class MoonlightPairingCallbacksAdapter(
    private val addressMigrator: () -> MoonlightAddressMigrator,
    private val libraryClient: () -> MoonlightLibraryClient,
    private val verifiedHostIds: MutableStateFlow<Set<String>>,
) : MoonlightPairingCallbacks {
    override fun keepFirstUniqueId(
        hostId: String,
        info: ServerInfo,
    ) = addressMigrator().keepFirstUniqueId(hostId, info)

    override fun markVerified(hostId: String) {
        verifiedHostIds.value += hostId
    }

    override fun rememberPaired(
        host: MoonlightHost,
        paired: Boolean,
        answeredUniqueId: String,
    ) = libraryClient().rememberPaired(host, paired = paired, answeredUniqueId = answeredUniqueId)
}

internal class MoonlightSessionCallbacksAdapter(
    private val onPublishSessionHosts: () -> Unit,
    private val libraryClient: () -> MoonlightLibraryClient,
) : MoonlightSessionCallbacks {
    override fun publishSessionHosts() = onPublishSessionHosts()

    override fun rememberLiveSession(
        host: MoonlightHost,
        appId: String,
        appName: String,
    ) = libraryClient().rememberPaired(host, appId = appId, appName = appName, paired = true)
}

internal class MoonlightLibraryHostAdapter(
    private val hostLookup: (String) -> MoonlightHost?,
    private val connections: MutableStateFlow<Map<String, MoonlightConnection>>,
    private val findOrCreate: (MoonlightHost) -> MoonlightConnection,
) : MoonlightLibraryHost {
    override fun hostFor(hostId: String): MoonlightHost? = hostLookup(hostId)

    override fun connectionFor(hostId: String): MoonlightConnection? = connections.value[hostId]

    override fun findOrCreateConnection(host: MoonlightHost): MoonlightConnection = findOrCreate(host)
}

internal class MoonlightAddressMigrationHostAdapter(
    private val pairingCoordinator: MoonlightPairingCoordinator,
    private val libraryClient: MoonlightLibraryClient,
    private val discoveryController: MoonlightDiscoveryController,
    private val connections: MutableStateFlow<Map<String, MoonlightConnection>>,
    private val verifiedHostIds: MutableStateFlow<Set<String>>,
    private val takenOverHostIds: MutableStateFlow<Set<String>>,
    private val hostLookup: (String) -> MoonlightHost?,
    private val releaseSession: (String, MoonlightHost?) -> Unit,
    private val publishSessions: () -> Unit,
) : MoonlightAddressMigrationHost {
    override suspend fun probeServerInfo(
        address: String,
        httpPort: Int,
    ): ServerInfo? = pairingCoordinator.probeServerInfo(address, httpPort)

    override fun hostFor(hostId: String): MoonlightHost? = hostLookup(hostId)

    override fun rememberInterest(host: MoonlightHost) = libraryClient.rememberInterest(host)

    override fun releaseSessionFor(
        hostId: String,
        host: MoonlightHost?,
    ) = releaseSession(hostId, host)

    override fun removeConnection(hostId: String) {
        connections.updateAndGet { it - hostId }
    }

    override fun clearHostFlags(hostId: String) {
        verifiedHostIds.value -= hostId
        takenOverHostIds.value -= hostId
    }

    override fun mergeDiscoveredHost(host: MoonlightHost) = discoveryController.mergeHost(host)

    override fun removeDiscoveredHost(hostId: String) = discoveryController.removeHost(hostId)

    override fun publishSessionHosts() = publishSessions()
}

internal fun placeMoonlightPads(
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
