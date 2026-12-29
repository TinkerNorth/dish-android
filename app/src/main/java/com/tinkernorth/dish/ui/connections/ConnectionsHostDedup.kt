// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.HostProtocolKind
import com.tinkernorth.dish.core.net.ProtocolHostCandidate
import com.tinkernorth.dish.core.net.deduplicateHostCandidates
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor

/**
 * Applies D-98 multi-protocol deduplication (`deduplicateHostCandidates`) across discovered
 * Satellite and Moonlight/Sunshine/Apollo/Punktfunk hosts so one physical PC advertising multiple
 * protocols renders as a single PC card (preferring paired > Satellite > Punktfunk > Apollo > Sunshine).
 */
internal fun deduplicateDiscoveredPeers(
    satDiscovered: List<DiscoveredServer>,
    mlDiscovered: List<MoonlightHost>,
    knownConnections: List<ConnectionSummary>,
    pairedMoonlightIds: Set<String>,
    preferredProtocols: Map<String, HostProtocolKind>,
): Pair<List<DiscoveredServer>, List<MoonlightHost>> {
    if (satDiscovered.isEmpty() || mlDiscovered.isEmpty()) return satDiscovered to mlDiscovered
    val knownSatIds =
        knownConnections
            .filter { it.kind == ConnectionKind.SATELLITE }
            .mapTo(hashSetOf()) { it.id }
    val candidates =
        buildList(satDiscovered.size + mlDiscovered.size) {
            for (srv in satDiscovered) {
                val id = satelliteConnectionIdFor(srv)
                add(
                    ProtocolHostCandidate(
                        id = id,
                        name = srv.name,
                        address = srv.ip,
                        port = srv.httpPort,
                        protocol = HostProtocolKind.SATELLITE,
                        macAddress = srv.macAddress.takeIf(String::isNotBlank),
                        paired = id in knownSatIds,
                    ),
                )
            }
            for (ml in mlDiscovered) {
                val protocol =
                    if (ml.vendor == MoonlightVendor.PUNKTFUNK) {
                        HostProtocolKind.PUNKTFUNK
                    } else {
                        HostProtocolKind.SUNSHINE_APOLLO
                    }
                add(
                    ProtocolHostCandidate(
                        id = ml.id,
                        name = ml.name,
                        address = ml.address,
                        port = ml.httpPort,
                        protocol = protocol,
                        vendor = ml.vendor,
                        macAddress = ml.macAddress,
                        paired = ml.id in pairedMoonlightIds,
                    ),
                )
            }
        }
    val chosenIds =
        deduplicateHostCandidates(candidates, preferredProtocols)
            .mapTo(hashSetOf()) { it.primary.id }
    val keptSat =
        satDiscovered.filter { srv ->
            val id = satelliteConnectionIdFor(srv)
            id in knownSatIds || id in chosenIds
        }
    val keptMl =
        mlDiscovered.filter { host ->
            host.id in pairedMoonlightIds || host.id in chosenIds
        }
    return keptSat to keptMl
}
