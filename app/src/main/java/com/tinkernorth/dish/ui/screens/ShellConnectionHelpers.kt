// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SESSION_POINTER
import com.tinkernorth.dish.core.net.parseHostPortInput
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.MouseOverlayActivity

@Stable
internal class ShellSettingsCallbacks(
    private val settings: DishSettingsViewModel,
    private val nav: DishNavigator,
    private val hooks: MainShellActivityHooks,
    private val platform: ShellPlatformBridge,
) : SettingsNavigationCallbacks {
    override fun openUpdateDownload() {
        val url = settings.checkOrDownloadUrl() ?: return
        hooks.openExternalUrl(url)
    }

    override fun openSetupWizard() = nav.toSetupInput(fromSettings = true)

    override fun openHelp() = nav.toHelp()

    override fun requestAddQuickSettingsTile() = hooks.performSessionAction(ShellSessionAction.RequestAddQsTile)

    override fun turnOnNotifications() = hooks.turnOnNotifications()

    override fun openDiagnostics() = nav.toDiagnostics()

    override fun openPrivacyPolicy() =
        hooks.performSessionAction(
            ShellSessionAction.OpenExternalUrl(
                platform.string(R.string.url_privacy_policy),
                platform.string(R.string.menu_privacy_policy),
            ),
        )

    override fun openLicenses() = nav.toLicenses()

    override fun openSupportDish() = nav.toDonate()
}

@Immutable
internal data class LiveMouseTarget(
    val connectionId: String,
    val slotId: String,
)

internal fun resolveLiveMouseTarget(
    connectionId: String?,
    connections: List<ConnectionSummary>,
    features: Map<String, HostFeatureSet>,
): LiveMouseTarget? =
    connections.firstNotNullOfOrNull { summary ->
        val matchesId = connectionId == null || summary.id == connectionId
        val feat = features[summary.id]
        val mouseSupported = feat?.mouseControl ?: HostFeatureSet.SATELLITE_DEFAULT.mouseControl
        val sessionScopedPointer = (feat?.protocolVersion ?: 0) >= DISH_PROTOCOL_SESSION_POINTER
        val slotId =
            when {
                !matchesId || summary.kind != ConnectionKind.SATELLITE || summary.live != LinkState.Connected -> null
                !mouseSupported -> null
                summary.boundSlotIds.isNotEmpty() -> summary.boundSlotIds.first()
                sessionScopedPointer -> MouseOverlayActivity.SLOT_SESSION_POINTER
                else -> null
            }
        slotId?.let { LiveMouseTarget(summary.id, it) }
    }

internal fun findConnectionIdForPairRelay(
    relay: DishDeepLink.PairRelay,
    connectionsUi: ConnectionsUiState,
    wantMoonlight: Boolean,
): String? {
    val hostPrefix =
        relay.host
            ?.let { parseHostPortInput(it)?.host }
            ?.trim()
            .orEmpty()
    val name = relay.pcName?.trim().orEmpty()
    val sat = if (!wantMoonlight) findSatellitePairRelayMatch(connectionsUi, hostPrefix, name) else null
    return sat ?: findMoonlightPairRelayMatch(connectionsUi, hostPrefix, name)
}

private fun findSatellitePairRelayMatch(
    connectionsUi: ConnectionsUiState,
    hostPrefix: String,
    name: String,
): String? {
    val known =
        connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { row ->
            matchesRelayHostOrName(row.summary.detail, row.summary.label, hostPrefix, name, prefixMatch = true)
        }
    if (known != null) return known.summary.id
    val disc =
        connectionsUi.satelliteRows.filterIsInstance<SatelliteRow.Discovered>().firstOrNull { row ->
            matchesRelayHostOrName(row.server.ip, row.server.name, hostPrefix, name, prefixMatch = false)
        }
    return disc?.let { satelliteConnectionIdFor(it.server) }
}

private fun findMoonlightPairRelayMatch(
    connectionsUi: ConnectionsUiState,
    hostPrefix: String,
    name: String,
): String? {
    val known =
        connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Known>().firstOrNull { row ->
            matchesRelayHostOrName(row.summary.detail, row.summary.label, hostPrefix, name, prefixMatch = true)
        }
    if (known != null) return known.summary.id
    val disc =
        connectionsUi.moonlightRows.filterIsInstance<MoonlightRow.Discovered>().firstOrNull { row ->
            matchesRelayHostOrName(row.host.address, row.host.name, hostPrefix, name, prefixMatch = false)
        }
    return disc?.host?.id
}

private fun matchesRelayHostOrName(
    addressField: String,
    labelField: String,
    hostPrefix: String,
    name: String,
    prefixMatch: Boolean,
): Boolean {
    val hostMatch =
        hostPrefix.isNotEmpty() &&
            if (prefixMatch) {
                addressField.startsWith(hostPrefix, ignoreCase = true)
            } else {
                addressField.equals(hostPrefix, ignoreCase = true)
            }
    return hostMatch || (name.isNotEmpty() && labelField.equals(name, ignoreCase = true))
}
