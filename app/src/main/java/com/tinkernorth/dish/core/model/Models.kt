// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.model

import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

const val VIRTUAL_SLOT_ID = "virtual"

// Not a wire field, assigned client-side by the discovery merge.
enum class DiscoverySource(
    @param:StringRes val labelRes: Int,
) {
    BROADCAST(R.string.discovery_source_broadcast),
    MDNS(R.string.discovery_source_mdns),
    BOTH(R.string.discovery_source_both),
    MANUAL(R.string.discovery_source_manual),
}

@Serializable
data class DiscoveredServer(
    val name: String = "",
    val ip: String = "",
    val udpPort: Int = 9876,
    // Pairing and the connection API share the satellite HTTPS server on 9443.
    val pairPort: Int = 9443,
    val httpPort: Int = 9443,
    // Stable per-install id from the broadcast beacon ("machineId") / mDNS TXT
    // ("mid"). Empty for satellites that predate it. See [stableKey].
    val machineId: String = "",
    val macAddress: String = "",
    @Transient val source: DiscoverySource = DiscoverySource.BROADCAST,
)

/**
 * The stable identity a dish keys a satellite on. Prefers [DiscoveredServer.machineId],
 * a persisted per-install id that survives DHCP address changes, and falls back to
 * ip:udpPort for older satellites that don't advertise one. Both discovery paths and
 * the remembered-satellite store key on this, so the same physical receiver collapses
 * to a single entry instead of one row per IP.
 */
val DiscoveredServer.stableKey: String
    get() = if (machineId.isNotBlank()) "mid:$machineId" else "$ip:$udpPort"

@Serializable
data class PairResponse(
    val ok: Boolean = false,
    val error: String? = null,
    val code: String? = null,
    val retryAfterSec: Int? = null,
    val sharedKey: String? = null,
    // 409 protocol rejection echo: the ONE version this satellite speaks.
    val supported: Int = 0,
)

// Wire DTOs for the declarative session contract (satellite docs/contract.md).
// `result` / `code` / feature slugs are protocol constants, never localized;
// the client maps the ones it knows onto UI strings and shows the raw code
// otherwise.

@Serializable
data class SessionMotionDto(
    val sinkSupportedForType: Boolean = false,
    val backendOk: Boolean = false,
)

@Serializable
data class ControllerApplyDto(
    val ctrlIdx: Int = 0,
    val result: String = "",
    val appliedType: Int = 0,
    // The id of the driver that backs the slot's pad; null when the host named none.
    val backend: String? = null,
    val motion: SessionMotionDto = SessionMotionDto(),
) {
    val ok: Boolean get() = result == APPLY_OK

    // replugFailed leaves the PREVIOUS pad untouched and working
    // (appliedType reports it): the slot is still live, just not the
    // requested type. Streams must keep flowing to it.
    val slotIsLive: Boolean get() = ok || result == APPLY_REPLUG_FAILED

    companion object {
        const val APPLY_OK = "ok"
        const val APPLY_REPLUG_FAILED = "replugFailed"
        const val APPLY_BACKEND_UNAVAILABLE = "backendUnavailable"
    }
}

@Serializable
data class HostFeatureGrantDto(
    val granted: Boolean = false,
    val reason: String? = null,
)

@Serializable
data class HostFeaturesDto(
    val mouseControl: HostFeatureGrantDto = HostFeatureGrantDto(),
    // Protocol 6; null from a PC that says nothing about it.
    val screen: HostFeatureGrantDto? = null,
)

/** PUT /api/connections response. Also doubles as the error body (`error`/`code`). */
@Serializable
data class SessionResponse(
    val connectionId: String? = null,
    val token: String? = null,
    val sessionSalt: String? = null,
    val epoch: Int = 0,
    val maxControllers: Int = 16,
    val protocolVersion: Int = 1,
    val controllers: List<ControllerApplyDto> = emptyList(),
    val hostFeatures: HostFeaturesDto = HostFeaturesDto(),
    val error: String? = null,
    // Machine-readable 401 cause: NOT_PAIRED | BAD_PROOF. Either is terminal:
    // stop retrying and surface "re-pair needed".
    val code: String? = null,
    // 409 protocol rejection echo: the ONE version this satellite speaks.
    val supported: Int = 0,
) {
    val unauthorized: Boolean get() = code == CODE_NOT_PAIRED || code == CODE_BAD_PROOF

    companion object {
        const val CODE_NOT_PAIRED = "NOT_PAIRED"
        const val CODE_BAD_PROOF = "BAD_PROOF"
    }
}

/** PUT /api/connections/{id}/controllers/{idx} response. */
@Serializable
data class ControllerPutResponse(
    val epoch: Int = 0,
    val controller: ControllerApplyDto? = null,
    val error: String? = null,
    val code: String? = null,
)

@Serializable
data class SessionViewControllerDto(
    val ctrlIdx: Int = 0,
    val active: Boolean = false,
    val appliedType: Int = 0,
    val touchpadMode: String = "off",
)

/** GET /api/connections/{id}: the reconcile endpoint's applied state. */
@Serializable
data class SessionViewDto(
    val connectionId: String? = null,
    val epoch: Int = 0,
    val controllers: List<SessionViewControllerDto> = emptyList(),
    val hostFeatures: HostFeaturesDto = HostFeaturesDto(),
    val error: String? = null,
    val code: String? = null,
)

// GET /api/catalog: the satellite's localized controller-type catalog. Type
// NAMES/descriptions render from here (server-owned emulation targets; new
// types must work on old apps); feature slugs are capability data the client
// only offers when it has code for them.

@Serializable
data class CatalogFeatureDto(
    val supported: Boolean = false,
    val requires: String? = null,
    // Explicit mode slugs a type-feature offers (e.g. touchpad → ["ds4"]). The client
    // reads these instead of inferring from the type id; empty means a pre-modes
    // catalog, so callers fall back to their legacy assumption for back-compat.
    val modes: List<String> = emptyList(),
)

@Serializable
data class CatalogImageDto(
    val href: String = "",
    val etag: String = "",
)

@Serializable
data class CatalogTypeDto(
    val id: Int = 0,
    val slug: String = "",
    val name: String = "",
    val shortName: String = "",
    val description: String = "",
    val image: CatalogImageDto = CatalogImageDto(),
    val features: Map<String, CatalogFeatureDto> = emptyMap(),
)

@Serializable
data class CatalogHostFeatureDto(
    val supported: Boolean = false,
    val modes: List<String> = emptyList(),
    val reason: String? = null,
)

@Serializable
data class CatalogDto(
    val locale: String = "en",
    val protocolVersion: Int = 1,
    val serverVersion: String = "",
    // Catalog schema version. Absent ⇒ a satellite predating it, parsed as 1 (legacy); the
    // repository substitutes a known catalog for legacy versions (see LegacyCatalogTranslator).
    val catalogVersion: Int = 1,
    val controllerTypes: List<CatalogTypeDto> = emptyList(),
    val hostFeatures: Map<String, CatalogHostFeatureDto> = emptyMap(),
)

// GET /api/server/capabilities: the satellite's CURRENT dynamic state (contract.md
// layer 2). Read BEFORE pairing or any catalog round-trip, so the host layer reflects
// the real receiver instead of an optimistic default. `host` enumerates the receiver's
// own capabilities (presence) and their runtime availability.

// The capabilities probe reports driver availability independently of bus activity.
@Serializable
data class ServerBackendDto(
    val id: String = "",
    val supported: Boolean = false,
    val available: Boolean = false,
    val errorCode: String? = null,
    // Only the `backends[]` entries carry this: whether the backend will materialize a
    // pad with real audio endpoints right now (its own ability AND the host's
    // controllerAudio setting). Absent on the singular `backend` object above and on
    // satellites predating controller audio, both of which read as false.
    val audio: Boolean = false,
)

@Serializable
data class ServerMotionDto(
    val available: Boolean = false,
)

@Serializable
data class ServerHostFeatureDto(
    val supported: Boolean = false,
    // Runtime read: present (`supported`) but currently down (e.g. backend driver
    // missing). Absent on features with no runtime distinction (catalog, keyboard).
    val available: Boolean = false,
    // Machine-readable denial reason when disabled or unsupported ("disabledByHost" vs "notSupported").
    val reason: String? = null,
)

@Serializable
data class ServerHostStrategyOptionDto(
    val id: String = "",
    val supported: Boolean = false,
    val available: Boolean = false,
    val reason: String? = null,
)

@Serializable
data class ServerVirtualDisplayDriverDto(
    val id: String = "",
    val installed: Boolean = false,
    val version: String? = null,
    val bundledVersion: String? = null,
    val versionState: String? = null,
    val inDriverEncode: Boolean = false,
    val maxRefreshHz: Int = 0,
)

@Serializable
data class ServerHostDisplayDto(
    val id: String = "",
    val label: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val refreshHz: Int = 0,
    val hdr10: Boolean = false,
    val primary: Boolean = false,
    val virtual: Boolean = false,
)

@Serializable
data class ServerHostEncoderDto(
    val codec: String = "",
    val maxWidth: Int = 0,
    val maxHeight: Int = 0,
    val hdr10: Boolean = false,
    val chroma444: Boolean = false,
)

@Serializable
data class ServerHostScreenDto(
    val supported: Boolean = false,
    val available: Boolean = false,
    val reason: String? = null,
    val strategyConfigured: String? = null,
    val strategyActive: String? = null,
    val strategies: List<ServerHostStrategyOptionDto> = emptyList(),
    val virtualDisplayDriver: ServerVirtualDisplayDriverDto? = null,
    val hdrMode: String? = null,
    val hdr10Supported: Boolean? = null,
    val matchClientMode: Boolean? = null,
    val refreshMultiplier: String? = null,
    val blankPhysicalSupported: Boolean? = null,
    val blankPhysicalEnabled: Boolean? = null,
    val encoderName: String? = null,
    val softwareEncoder: Boolean? = null,
    val displays: List<ServerHostDisplayDto> = emptyList(),
    // Additive D-103 host stream capability fields (null on pre-D-103 Satellites).
    val codecs: List<String>? = null,
    val encoders: List<ServerHostEncoderDto>? = null,
    val chroma444: Boolean? = null,
    val pyrowave: Boolean? = null,
    val virtualDisplayMaxWidth: Int? = null,
    val virtualDisplayMaxHeight: Int? = null,
    val virtualDisplayMaxRefreshHz: Int? = null,
    val physicalMaxRefreshHz: Int? = null,
    val liveReconfigureSupported: Boolean? = null,
    val pacingModes: List<String>? = null,
)

@Serializable
data class ServerHostSoundDto(
    val supported: Boolean = false,
    val available: Boolean = false,
    val reason: String? = null,
    val strategyConfigured: String? = null,
    val strategyActive: String? = null,
    val strategies: List<ServerHostStrategyOptionDto> = emptyList(),
    val periodMs: Double? = null,
)

@Serializable
data class ServerHostDto(
    val catalog: ServerHostFeatureDto = ServerHostFeatureDto(),
    val mouseControl: ServerHostFeatureDto = ServerHostFeatureDto(),
    val keyboardControl: ServerHostFeatureDto = ServerHostFeatureDto(),
    val rumble: ServerHostFeatureDto = ServerHostFeatureDto(),
    // Protocol 6: the PC's picture (with its apps) and its own sound.
    val screen: ServerHostScreenDto = ServerHostScreenDto(),
    val sound: ServerHostSoundDto = ServerHostSoundDto(),
)

// The host's controller-audio switch as the HOST sees it, split by direction (additive;
// absent on older satellites). `enabled` is the setting ANDed with whether any enumerated
// backend can carry audio at all; `mic` and `speaker` are the two per-direction switches,
// already ANDed with it server-side. They gate the WIRE and not the persona (the emulated
// pad keeps both endpoints either way), which is why the host may flip them under a live
// stream while `enabled` only moves at the next plug. A field missing from a PRESENT block
// reads as false, the same opt-out the rest of this document takes: a host that stopped
// sending `enabled` would be a host we no longer understand, and offering a microphone it
// will not plug costs the user a permission prompt for nothing.
@Serializable
data class ServerControllerAudioDto(
    val enabled: Boolean = false,
    val mic: Boolean = false,
    val speaker: Boolean = false,
    // Protocol 3; absent on an older host, which reads false: that host never sends
    // the stream either.
    val hapticAudio: Boolean = false,
)

@Serializable
data class ServerCapabilitiesDto(
    val protocolVersion: Int = 1,
    val serverVersion: String = "",
    val maxControllers: Int = 16,
    val backend: ServerBackendDto = ServerBackendDto(),
    // The host's full backend option list, most-preferred first (additive; absent on
    // older satellites). Read for the runtime-switched `audio` flag; the singular
    // `backend` above stays the preferred-available one every other caller uses.
    val backends: List<ServerBackendDto> = emptyList(),
    // Absent (no motion block) is unknown, not down: callers treat null as backend-up.
    val motion: ServerMotionDto? = null,
    // Absent (older satellite that predates the host block) → catalog.supported stays
    // false, the signal callers use to know the host block is real before trusting it.
    val host: ServerHostDto = ServerHostDto(),
    // NULLABLE like `motion` and unlike `host`, because absence here is UNKNOWN and not
    // off: a satellite predating this block still carries audio and still reports it on
    // the per-backend `audio` flag, so reading a missing block as two falses would mute
    // every older host. Absent ⇒ fall back to `backends`; present ⇒ it is the truth, and
    // the per-backend flag stays only the answer to WHICH backend carries it.
    val controllerAudio: ServerControllerAudioDto? = null,
)

data class ControllerEntry(
    val id: Int,
    val name: String,
    val controllerIndex: Int,
    val isDisconnected: Boolean = false,
    val disconnectTimeLeft: Int = 0,
)
