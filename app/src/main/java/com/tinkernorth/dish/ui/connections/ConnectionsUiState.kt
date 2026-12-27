// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.isSatelliteBackendUnavailable
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SESSION_POINTER
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.dishProtocolCompatFor
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.SatelliteLinkDiagnostics
import com.tinkernorth.dish.source.connection.SatelliteLiveOccupancy
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor

/** Per-host live RTT projection observed by visible PC status leaves. */
@Immutable
data class PcStatusTelemetry(
    val rttMs: Long? = null,
    val latencyText: String? = null,
)

/** Per-host live slot occupancy & retry deadline projection observed by visible PC session leaves. */
@Immutable
data class PcSessionTelemetry(
    val ownSlots: Int = 0,
    val otherSlots: Int = 0,
    val maxSlots: Int = 0,
    val showSlotMeter: Boolean = false,
    val retryAtMs: Long? = null,
    val occupancySummary: String? = null,
)

@Immutable
sealed interface SatelliteRow {
    @Immutable
    data class Known(
        val summary: ConnectionSummary,
        val compat: DishProtocolCompat = DishProtocolCompat.UNKNOWN,
        val mouseControlSupported: Boolean = true,
        val mouseControlDenyReason: String? = null,
        val protocolVersion: Int = 0,
        val boundPadNames: List<String> = emptyList(),
        val registeredPadNames: List<String> = boundPadNames,
        val maxSlots: Int = DEFAULT_SATELLITE_SLOTS,
        val otherSlots: Int = 0,
        val pointerActiveOnPhone: Boolean = false,
        val pointerPadNames: List<String> = emptyList(),
        val rttMs: Long? = null,
        val backendUnavailable: Boolean = false,
        val retryAtMs: Long? = null,
        val retryRemainingSec: Int? = null,
        val closeReason: Int? = null,
        val busy503: Boolean = false,
        val identityChanged: Boolean = false,
        val awaitingApproval: Boolean = false,
    ) : SatelliteRow {
        val sessionScopedPointer: Boolean
            get() = mouseControlSupported && protocolVersion >= DISH_PROTOCOL_SESSION_POINTER
    }

    @Immutable
    data class Discovered(
        val server: DiscoveredServer,
        val awaitingApproval: Boolean = false,
    ) : SatelliteRow

    @Immutable
    data class Empty(
        val message: String,
    ) : SatelliteRow
}

@Immutable
data class BtRowUi(
    val summary: ConnectionSummary,
    val connectingLabel: String?,
    val secondaryIsForget: Boolean,
    val boundPadName: String? = null,
)

@Immutable
sealed interface BluetoothRow {
    @Immutable
    data class Item(
        val ui: BtRowUi,
    ) : BluetoothRow

    @Immutable
    data class Empty(
        val message: String,
    ) : BluetoothRow
}

/** What the PIN dialog of a Moonlight pairing the hosts screen started shows. */
@Immutable
data class MoonlightPinPrompt(
    val hostName: String,
    val pin: String,
)

/** Rows for the Moonlight-hosts section, the sibling of [SatelliteRow]. */
@Immutable
sealed interface MoonlightRow {
    @Immutable
    data class Known(
        val summary: ConnectionSummary,
        val trust: MoonlightTrustState,
        val controllerCount: Int,
        val boundPadNames: List<String> = emptyList(),
        val maxSlots: Int = DEFAULT_MOONLIGHT_SLOTS,
        val rttMs: Long? = null,
        val takenOver: Boolean = false,
    ) : MoonlightRow

    @Immutable
    data class Discovered(
        val host: MoonlightHost,
    ) : MoonlightRow

    @Immutable
    data class Empty(
        val message: String,
    ) : MoonlightRow
}

const val DEFAULT_SATELLITE_SLOTS = 16
const val DEFAULT_MOONLIGHT_SLOTS = 4

@Immutable
data class ConnectionsUiState(
    val satelliteRows: List<SatelliteRow>,
    val bluetoothSummaries: List<ConnectionSummary>,
    val moonlightRows: List<MoonlightRow>,
    val rememberedBtIds: Set<String>,
    val scanning: Boolean,
    val moonlightScanning: Boolean,
    val lastScanAtMs: Long?,
    val padNames: Map<String, String> = emptyMap(),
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

data class SatelliteRowsContext(
    val padNames: Map<String, String> = emptyMap(),
    val maxSlotsById: Map<String, Int> = emptyMap(),
    val openMouseSlots: Set<String> = emptySet(),
    val pointerPadNamesById: Map<String, List<String>> = emptyMap(),
    val occupancyById: Map<String, SatelliteLiveOccupancy> = emptyMap(),
    val diagnosticsById: Map<String, SatelliteLinkDiagnostics> = emptyMap(),
    val nowMs: Long = System.currentTimeMillis(),
)

// Known connections first, then discovered servers not already known under their stable id.
// The compat chip reads the advertised (or negotiated) protocol version; satellites the
// client never probed stay UNKNOWN and show nothing.
fun satelliteRows(
    conns: List<ConnectionSummary>,
    discovered: List<DiscoveredServer>,
    features: Map<String, HostFeatureSet> = emptyMap(),
    context: SatelliteRowsContext = SatelliteRowsContext(),
): List<SatelliteRow> {
    val satConns = conns.filter { it.kind == ConnectionKind.SATELLITE }
    val knownIds = satConns.mapTo(mutableSetOf()) { it.id }
    return buildList {
        satConns.forEach { summary ->
            val feat = features[summary.id]
            val version = feat?.protocolVersion?.takeIf { v -> v > 0 }
            val mouseSupported = feat?.mouseControl ?: HostFeatureSet.SATELLITE_DEFAULT.mouseControl
            val occ = context.occupancyById[summary.id]
            val diag = context.diagnosticsById[summary.id]
            val otherSlots = otherSlotsFor(occ, summary.registeredSlotIds.size)
            val backendDown =
                isSatelliteBackendUnavailable(
                    capabilitiesBackendUnavailable = feat?.backendUnavailable == true,
                    ackBackendAvailable = occ?.vigemAvailable,
                    ackActiveControllers = occ?.totalActiveControllers ?: 0,
                )
            val retrySec = remainingRetrySeconds(diag?.retryAtMs, context.nowMs)
            add(
                SatelliteRow.Known(
                    summary = summary,
                    compat = dishProtocolCompatFor(version),
                    mouseControlSupported = mouseSupported,
                    mouseControlDenyReason = feat?.mouseControlDenyReason,
                    protocolVersion = version ?: 0,
                    boundPadNames = summary.boundSlotIds.mapNotNull { context.padNames[it] },
                    registeredPadNames = summary.registeredSlotIds.mapNotNull { context.padNames[it] },
                    maxSlots = context.maxSlotsById[summary.id] ?: DEFAULT_SATELLITE_SLOTS,
                    otherSlots = otherSlots,
                    pointerActiveOnPhone =
                        summary.id in context.openMouseSlots || summary.boundSlotIds.any { it in context.openMouseSlots },
                    pointerPadNames = context.pointerPadNamesById[summary.id].orEmpty(),
                    backendUnavailable = backendDown,
                    retryAtMs = diag?.retryAtMs,
                    retryRemainingSec = retrySec,
                    closeReason = diag?.closeReason,
                    busy503 = diag?.busy503 == true,
                    identityChanged = diag?.identityChanged == true,
                    awaitingApproval = diag?.awaitingApproval == true,
                ),
            )
        }
        discovered.forEach { server ->
            val id = satelliteConnectionIdFor(server)
            if (id !in knownIds) {
                val awaiting = context.diagnosticsById[id]?.awaitingApproval == true
                add(SatelliteRow.Discovered(server, awaitingApproval = awaiting))
            }
        }
    }
}

internal fun otherSlotsFor(
    occupancy: SatelliteLiveOccupancy?,
    boundCount: Int,
): Int {
    occupancy ?: return 0
    val ownActive = if (occupancy.activeBitmap > 0) occupancy.activeBitmap.countOneBits() else boundCount
    return maxOf(0, occupancy.totalActiveControllers - ownActive)
}

internal fun remainingRetrySeconds(
    retryAtMs: Long?,
    nowMs: Long,
): Int? {
    val target = retryAtMs ?: return null
    val remainingMs = target - nowMs
    if (remainingMs <= 0L) return null
    return ((remainingMs + RETRY_ROUND_MS) / MS_PER_SECOND).toInt().coerceAtLeast(1)
}

private const val MS_PER_SECOND = 1000L
private const val RETRY_ROUND_MS = 999L

fun bluetoothSummaries(conns: List<ConnectionSummary>): List<ConnectionSummary> = conns.filter { it.kind == ConnectionKind.BLUETOOTH }
