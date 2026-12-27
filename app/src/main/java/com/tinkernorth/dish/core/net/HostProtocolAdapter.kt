// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor

/**
 * Clean protocol seam (D-98) isolating Satellite, Sunshine/Apollo/Vibepollo/Wolf (GameStream),
 * and Punktfunk behind one unified host-protocol model. Punktfunk connects via `--gamestream`
 * initially and can adopt native `punktfunk/2` behind this interface without touching any UI.
 */
enum class HostProtocolKind(
    val wire: String,
) {
    AUTO("auto"),
    SATELLITE("satellite"),
    SUNSHINE_APOLLO("gamestream"),
    PUNKTFUNK("punktfunk"),
}

fun hostProtocolKindOf(wire: String?): HostProtocolKind =
    HostProtocolKind.entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: HostProtocolKind.AUTO

data class HostProtocolCapabilities(
    val protocol: HostProtocolKind,
    val vendor: MoonlightVendor? = null,
    val supportsVideo: Boolean = true,
    val supportsSoundRouting: Boolean = false,
    val supportsCastTargets: Boolean = false,
    val supportsAdaptiveTriggers: Boolean = true,
    val supportsDualSenseAudio: Boolean = false,
    val supportsVirtualDisplay: Boolean = false,
    val supportsOtpPairing: Boolean = false,
    val supportsWakeOnLan: Boolean = true,
    val maxControllers: Int = 16,
)

fun capabilitiesForProtocol(
    protocol: HostProtocolKind,
    vendor: MoonlightVendor? = null,
): HostProtocolCapabilities =
    when (protocol) {
        HostProtocolKind.SATELLITE ->
            HostProtocolCapabilities(
                protocol = protocol,
                supportsSoundRouting = true,
                supportsCastTargets = true,
                supportsDualSenseAudio = true,
                supportsVirtualDisplay = true,
                maxControllers = 16,
            )
        HostProtocolKind.PUNKTFUNK ->
            HostProtocolCapabilities(
                protocol = protocol,
                vendor = MoonlightVendor.PUNKTFUNK,
                supportsVirtualDisplay = true,
                maxControllers = 16,
            )
        HostProtocolKind.SUNSHINE_APOLLO, HostProtocolKind.AUTO ->
            HostProtocolCapabilities(
                protocol = HostProtocolKind.SUNSHINE_APOLLO,
                vendor = vendor,
                supportsVirtualDisplay = vendor == MoonlightVendor.APOLLO || vendor == MoonlightVendor.VIBEPOLLO,
                supportsOtpPairing = vendor == MoonlightVendor.APOLLO || vendor == MoonlightVendor.VIBEPOLLO,
                maxControllers = 16,
            )
    }

/**
 * Adapter seam implemented per host protocol. Punktfunk's Day-1 adapter connects over its
 * `--gamestream` surface while presenting Punktfunk identity and reserving native `punktfunk/2`
 * behind this same contract.
 */
interface HostProtocolAdapter {
    val protocolKind: HostProtocolKind

    fun capabilitiesFor(vendor: MoonlightVendor?): HostProtocolCapabilities = capabilitiesForProtocol(protocolKind, vendor)
}

class PunktfunkTransportAdapter : HostProtocolAdapter {
    override val protocolKind: HostProtocolKind = HostProtocolKind.PUNKTFUNK

    fun usesGamestreamCompatibility(nativeV2Available: Boolean): Boolean = !nativeV2Available
}
