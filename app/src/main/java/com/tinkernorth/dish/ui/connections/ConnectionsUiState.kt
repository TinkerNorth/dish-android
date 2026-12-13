// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.dishProtocolCompatFor
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor

sealed interface SatelliteRow {
    data class Known(
        val summary: ConnectionSummary,
        val compat: DishProtocolCompat = DishProtocolCompat.UNKNOWN,
        val mouseControlSupported: Boolean = true,
        val boundPadNames: List<String> = emptyList(),
        val maxSlots: Int = DEFAULT_PC_SLOTS,
        val pointerActiveOnPhone: Boolean = false,
        val pointerPadNames: List<String> = emptyList(),
        val rttMs: Long? = null,
    ) : SatelliteRow

    data class Discovered(
        val server: DiscoveredServer,
    ) : SatelliteRow

    data class Empty(
        val message: String,
    ) : SatelliteRow
}

data class BtRowUi(
    val summary: ConnectionSummary,
    val connectingLabel: String?,
    val secondaryIsForget: Boolean,
    val boundPadName: String? = null,
)

sealed interface BluetoothRow {
    data class Item(
        val ui: BtRowUi,
    ) : BluetoothRow

    data class Empty(
        val message: String,
    ) : BluetoothRow
}

/** What the PIN dialog of a Moonlight pairing the hosts screen started shows. */
data class MoonlightPinPrompt(
    val hostName: String,
    val pin: String,
)

/** Rows for the Moonlight-hosts section, the sibling of [SatelliteRow]. */
sealed interface MoonlightRow {
    data class Known(
        val summary: ConnectionSummary,
        val trust: MoonlightTrustState,
        val controllerCount: Int,
        val boundPadNames: List<String> = emptyList(),
        val maxSlots: Int = DEFAULT_PC_SLOTS,
        val rttMs: Long? = null,
    ) : MoonlightRow

    data class Discovered(
        val host: MoonlightHost,
    ) : MoonlightRow

    data class Empty(
        val message: String,
    ) : MoonlightRow
}

const val DEFAULT_PC_SLOTS = 4

data class ConnectionsUiState(
    val satelliteRows: List<SatelliteRow>,
    val bluetoothSummaries: List<ConnectionSummary>,
    val moonlightRows: List<MoonlightRow>,
    val rememberedBtIds: Set<String>,
    val scanning: Boolean,
    val moonlightScanning: Boolean,
    val lastScanAtMs: Long?,
) {
    companion object {
        val Empty =
            ConnectionsUiState(
                satelliteRows = emptyList(),
                bluetoothSummaries = emptyList(),
                moonlightRows = emptyList(),
                rememberedBtIds = emptySet(),
                scanning = false,
                moonlightScanning = false,
                lastScanAtMs = null,
            )
    }
}

// Known connections first, then discovered servers not already known under their stable id.
// The compat chip reads the advertised (or negotiated) protocol version; satellites the
// client never probed stay UNKNOWN and show nothing.
fun satelliteRows(
    conns: List<ConnectionSummary>,
    discovered: List<DiscoveredServer>,
    features: Map<String, HostFeatureSet> = emptyMap(),
    padNames: Map<String, String> = emptyMap(),
    maxSlotsById: Map<String, Int> = emptyMap(),
    openMouseSlots: Set<String> = emptySet(),
    pointerPadNamesById: Map<String, List<String>> = emptyMap(),
): List<SatelliteRow> {
    val satConns = conns.filter { it.kind == ConnectionKind.SATELLITE }
    val knownIds = satConns.mapTo(mutableSetOf()) { it.id }
    return buildList {
        satConns.forEach { summary ->
            val feat = features[summary.id]
            val version = feat?.protocolVersion?.takeIf { v -> v > 0 }
            val mouseSupported = feat?.mouseControl ?: HostFeatureSet.SATELLITE_DEFAULT.mouseControl
            add(
                SatelliteRow.Known(
                    summary = summary,
                    compat = dishProtocolCompatFor(version),
                    mouseControlSupported = mouseSupported,
                    boundPadNames = summary.boundSlotIds.mapNotNull { padNames[it] },
                    maxSlots = maxSlotsById[summary.id] ?: DEFAULT_PC_SLOTS,
                    pointerActiveOnPhone = summary.boundSlotIds.any { it in openMouseSlots },
                    pointerPadNames = pointerPadNamesById[summary.id].orEmpty(),
                ),
            )
        }
        discovered.forEach { server ->
            if (satelliteConnectionIdFor(server) !in knownIds) add(SatelliteRow.Discovered(server))
        }
    }
}

fun bluetoothSummaries(conns: List<ConnectionSummary>): List<ConnectionSummary> = conns.filter { it.kind == ConnectionKind.BLUETOOTH }
