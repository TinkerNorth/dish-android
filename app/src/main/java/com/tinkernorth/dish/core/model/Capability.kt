// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.model

import com.tinkernorth.dish.core.net.DISH_PROTOCOL_EXTENDED_MOUSE
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SESSION_POINTER
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.dishProtocolCompatFor

enum class Direction { SEND, RECEIVE }

enum class Feature(
    val direction: Direction,
    val catalogSlug: String?,
) {
    GAMEPAD(Direction.SEND, null),
    ANALOG_TRIGGERS(Direction.SEND, "analogTriggers"),
    MOTION(Direction.SEND, "motion"),
    TOUCHPAD(Direction.SEND, "touchpad"),

    MOUSE(Direction.SEND, null),

    // Modelled but never user-offered: there is no phone-side keyboard source.
    KEYBOARD(Direction.SEND, null),

    // Over Moonlight this maps to CAP_BATTERY in the arrival advertisement.
    BATTERY(Direction.SEND, null),
    RUMBLE(Direction.RECEIVE, "rumble"),

    // Xbox One impulse-trigger motors; Moonlight-only on the wire (RUMBLE_TRIGGERS).
    TRIGGER_RUMBLE(Direction.RECEIVE, null),

    // Actuated on a Direct-claimed DS4/DualSense, and on a Bluetooth one through the Android
    // lights API (API 31+); a USB framework pad's bar is unreachable there and comes from Direct.
    LIGHTBAR(Direction.RECEIVE, "lightbar"),

    // Replayed verbatim into a Direct-claimed DualSense (satellite MSG_TRIGGER_EFFECTS only).
    TRIGGER_EFFECTS(Direction.RECEIVE, "triggerEffects"),

    // Player-indicator LEDs (DualSense bar, Switch Pro lights), Direct path only.
    PLAYER_LEDS(Direction.RECEIVE, "playerLeds"),

    // Also gates the mic-mute lamp coming back (MSG_MIC_LED).
    MIC(Direction.SEND, "mic"),

    SPEAKER(Direction.RECEIVE, "speaker"),

    // Protocol 3: channels 3/4 of the DualSense's audio OUT stream. Advertised only where
    // that 4-channel endpoint is reachable at full width; the host reduces the lanes to
    // RUMBLE everywhere else. Rides the speaker toggle, being the same endpoint.
    HAPTIC_AUDIO(Direction.RECEIVE, "hapticAudio"),

    // Protocol 4: the INPUT extended-buttons word. The controller layer says the pad sources it;
    // the type layer says the emulated pad renders some of it.
    EXTENDED_BUTTONS(Direction.SEND, "extendedButtons"),
}

@JvmInline
value class CapabilitySet(
    val features: Set<Feature>,
) {
    operator fun contains(feature: Feature): Boolean = feature in features

    infix fun intersect(other: CapabilitySet): CapabilitySet = CapabilitySet(features intersect other.features)

    operator fun minus(other: CapabilitySet): CapabilitySet = CapabilitySet(features - other.features)

    fun sends(): List<Feature> = features.filter { it.direction == Direction.SEND }

    fun receives(): List<Feature> = features.filter { it.direction == Direction.RECEIVE }

    companion object {
        val EMPTY = CapabilitySet(emptySet())
    }
}

fun capabilitySetOf(vararg features: Feature): CapabilitySet = CapabilitySet(features.toSet())

// Every host advertises these; the per-type surfaces are the type layer's job and the host layer
// passes them through. Only the flags below toCapabilitySet vary per host.
private val HOST_WIDE_FEATURES =
    setOf(
        Feature.GAMEPAD,
        Feature.ANALOG_TRIGGERS,
        Feature.MOTION,
        Feature.TOUCHPAD,
        Feature.BATTERY,
        Feature.LIGHTBAR,
        Feature.TRIGGER_EFFECTS,
        Feature.PLAYER_LEDS,
        Feature.EXTENDED_BUTTONS,
    )

data class SlotCapabilities(
    val controller: CapabilitySet,
    val transport: CapabilitySet,
    val type: CapabilitySet,
    val host: CapabilitySet,
    val userEnabled: CapabilitySet,
    val runtimeDown: CapabilitySet,
) {
    val available: CapabilitySet get() = controller intersect transport intersect type intersect host
    val enabled: CapabilitySet get() = available intersect userEnabled
    val live: CapabilitySet get() = enabled - runtimeDown

    fun isAvailable(feature: Feature): Boolean = feature in available

    fun isEnabled(feature: Feature): Boolean = feature in enabled

    fun userWants(feature: Feature): Boolean = feature in userEnabled

    fun inputOk(feature: Feature): Boolean = feature in controller

    fun destinationOk(feature: Feature): Boolean = feature in transport && feature in host

    fun typeOk(feature: Feature): Boolean = feature in type

    companion object {
        val NONE =
            SlotCapabilities(
                controller = CapabilitySet.EMPTY,
                transport = CapabilitySet.EMPTY,
                type = CapabilitySet.EMPTY,
                host = CapabilitySet.EMPTY,
                userEnabled = CapabilitySet.EMPTY,
                runtimeDown = CapabilitySet.EMPTY,
            )
    }
}

enum class HostDisplayStrategy(
    val wire: String,
) {
    VIRTUAL_DRIVER_ENCODE("virtual_driver_encode"),
    VIRTUAL_CAPTURE("virtual_capture"),
    PHYSICAL_MIRROR("physical_mirror"),
}

internal fun hostDisplayStrategyOf(wire: String?): HostDisplayStrategy? = HostDisplayStrategy.entries.firstOrNull { it.wire == wire }

enum class HostSoundStrategy(
    val wire: String,
) {
    VIRTUAL_SINK("virtual_sink"),
    LOOPBACK_SHARED("loopback_shared"),
}

internal fun hostSoundStrategyOf(wire: String?): HostSoundStrategy? = HostSoundStrategy.entries.firstOrNull { it.wire == wire }

enum class StreamHdrProfile(
    val wire: String,
) {
    SDR("sdr"),
    HDR10("hdr10"),
}

internal fun streamHdrProfileOf(wire: String?): StreamHdrProfile? = StreamHdrProfile.entries.firstOrNull { it.wire == wire }

// Additive D-95/D-103 host screen and sound strategy + encoder metadata from GET /api/server/capabilities.
// Null on pre-D-95 Satellites that do not advertise strategy or encoder metadata.
data class HostScreenEncoder(
    val codec: String,
    val maxWidth: Int = 0,
    val maxHeight: Int = 0,
    val hdr10: Boolean = false,
    val chroma444: Boolean = false,
)

data class HostScreenPipeline(
    val displayStrategyConfigured: String? = null,
    val displayStrategyActive: HostDisplayStrategy? = null,
    val hdrMode: String? = null,
    val hdr10Supported: Boolean = false,
    val hdr10ExplicitlyUnsupported: Boolean = false,
    val encoderName: String? = null,
    val softwareEncoder: Boolean = false,
    val soundStrategyConfigured: String? = null,
    val soundStrategyActive: HostSoundStrategy? = null,
    val soundPeriodMs: Double? = null,
    val codecs: List<String>? = null,
    val encoders: List<HostScreenEncoder>? = null,
    val chroma444: Boolean? = null,
    val pyrowave: Boolean? = null,
    val virtualDisplayMaxWidth: Int? = null,
    val virtualDisplayMaxHeight: Int? = null,
    val virtualDisplayMaxRefreshHz: Int? = null,
    val physicalMaxRefreshHz: Int? = null,
    val liveReconfigureSupported: Boolean? = null,
    val pacingModes: List<String>? = null,
) {
    val virtualDisplaySupported: Boolean?
        get() =
            if (virtualDisplayMaxWidth != null || virtualDisplayMaxHeight != null) {
                (virtualDisplayMaxWidth ?: 0) > 0 && (virtualDisplayMaxHeight ?: 0) > 0
            } else {
                null
            }
}

data class HostFeatureSet(
    val hasCatalog: Boolean,
    val mouseControl: Boolean,
    val keyboardControl: Boolean,
    val rumbleReturn: Boolean,
    // Two fields and not one verdict: the host moves the directions independently, and a
    // single boolean would offer a microphone whose frames a speaker-only host drops.
    val controllerMic: Boolean = false,
    val controllerSpeaker: Boolean = false,
    val controllerHapticAudio: Boolean = false,
    // The PC can show its screen and play its own sound. Off until a document says so: an older
    // satellite names neither, and nothing may be offered on a guess.
    val screen: Boolean = false,
    val sound: Boolean = false,
    // The version the satellite advertised; 0 = never fetched.
    val protocolVersion: Int = 0,
    // Machine-readable mouse-control deny cause: "disabledByHost" (P17) vs "notSupported" (P25).
    val mouseControlDenyReason: String? = null,
    // Separate passive capabilities-probe and live controller-apply backend unavailability flags.
    val backendStatus: HostBackendStatus = HostBackendStatus.HEALTHY,
    // Additive D-95 host pipeline metadata; null for pre-D-95 hosts.
    val screenPipeline: HostScreenPipeline? = null,
) {
    val backendUnavailable: Boolean get() = backendStatus.unavailable

    val probedBackendUnavailable: Boolean get() = backendStatus.probedUnavailable

    val applyBackendUnavailable: Boolean get() = backendStatus.applyUnavailable

    val extendedMouse: Boolean get() = mouseControl && protocolVersion >= DISH_PROTOCOL_EXTENDED_MOUSE

    val sessionScopedPointer: Boolean get() = mouseControl && protocolVersion >= DISH_PROTOCOL_SESSION_POINTER

    val compat: DishProtocolCompat get() = dishProtocolCompatFor(protocolVersion.takeIf { it > 0 })

    fun toCapabilitySet(): CapabilitySet {
        val out = HOST_WIDE_FEATURES.toMutableSet()
        if (mouseControl) out += Feature.MOUSE
        if (keyboardControl) out += Feature.KEYBOARD
        if (rumbleReturn) out += Feature.RUMBLE
        // Audio is the exception: it is the one host-wide runtime switch.
        if (controllerMic) out += Feature.MIC
        if (controllerSpeaker) out += Feature.SPEAKER
        if (controllerHapticAudio) out += Feature.HAPTIC_AUDIO
        return CapabilitySet(out)
    }

    companion object {
        // Audio waits for a probe rather than being assumed: offering a microphone that
        // cannot land would cost the user a permission prompt for nothing.
        val SATELLITE_DEFAULT =
            HostFeatureSet(
                hasCatalog = false,
                mouseControl = true,
                keyboardControl = false,
                rumbleReturn = true,
                controllerMic = false,
                controllerSpeaker = false,
            )

        const val MOUSE_DENY_DISABLED_BY_HOST = "disabledByHost"
        const val MOUSE_DENY_NOT_SUPPORTED = "notSupported"
    }
}

internal fun hostFeaturesFromCatalog(catalog: CatalogDto): HostFeatureSet {
    val mouse = catalog.hostFeatures["mouseControl"]
    val mouseSupported = mouse?.supported == true
    val denyReason =
        when {
            mouseSupported -> null
            !mouse?.reason.isNullOrBlank() -> mouse.reason
            else -> HostFeatureSet.MOUSE_DENY_DISABLED_BY_HOST
        }
    return HostFeatureSet(
        hasCatalog = true,
        mouseControl = mouseSupported,
        keyboardControl = catalog.hostFeatures["keyboardControl"]?.supported == true,
        rumbleReturn = catalog.hostFeatures["rumble"]?.supported ?: true,
        // No audio here: the catalog is cached on server version + locale, so an
        // install-time switch must not move it. SatelliteHostFeaturesStore carries
        // the probed directions across a catalog write instead.
        screen = catalog.hostFeatures["screen"]?.supported == true,
        sound = catalog.hostFeatures["sound"]?.supported == true,
        protocolVersion = catalog.protocolVersion,
        mouseControlDenyReason = denyReason,
    )
}

// Pre-bind, pre-catalog host read (GET /api/server/capabilities). Caller must
// gate on host.catalog.supported first: an older satellite omits the block, and
// mapping its all-false default would wrongly report everything unsupported.
internal fun hostFeaturesFromServerCapabilities(caps: ServerCapabilitiesDto): HostFeatureSet {
    // The fallback for a satellite that carries audio but predates the host block.
    val perBackend = caps.backends.any { it.available && it.audio }
    // Nullable because an ABSENT block is unknown, not off.
    val block = caps.controllerAudio
    val mouseDto = caps.host.mouseControl
    val mouseAllowed = mouseDto.supported
    val denyReason = resolveMouseDenyReason(mouseDto, hasHostBlock = caps.host.catalog.supported)
    val backendDown =
        if (caps.backend.id.isNotBlank()) {
            !caps.backend.available
        } else {
            caps.backends.any { it.id.isNotBlank() } && caps.backends.none { it.available }
        }
    return HostFeatureSet(
        hasCatalog = caps.host.catalog.supported,
        mouseControl = mouseAllowed,
        keyboardControl = caps.host.keyboardControl.supported,
        rumbleReturn = caps.host.rumble.supported,
        controllerMic = block?.let { it.enabled && it.mic } ?: perBackend,
        controllerSpeaker = block?.let { it.enabled && it.speaker } ?: perBackend,
        controllerHapticAudio = block?.let { it.enabled && it.hapticAudio } ?: false,
        screen = caps.host.screen.supported,
        sound = caps.host.sound.supported,
        protocolVersion = caps.protocolVersion,
        mouseControlDenyReason = denyReason,
        backendStatus = HostBackendStatus(probedUnavailable = backendDown),
        screenPipeline = hostScreenPipelineFrom(caps.host.screen, caps.host.sound),
    )
}

internal fun hostScreenPipelineFrom(
    screen: ServerHostScreenDto,
    sound: ServerHostSoundDto,
): HostScreenPipeline? {
    if (!hasAnyPipelineMeta(screen, sound)) return null
    val parsedEncoders =
        screen.encoders
            ?.filter { it.codec.isNotBlank() }
            ?.map { HostScreenEncoder(it.codec.lowercase(), it.maxWidth, it.maxHeight, it.hdr10, it.chroma444) }
    val parsedCodecs = screen.codecs?.map { it.lowercase() }?.filter(String::isNotBlank)
    val parsedPacing = screen.pacingModes?.map { it.lowercase() }?.filter(String::isNotBlank)
    return HostScreenPipeline(
        displayStrategyConfigured = screen.strategyConfigured,
        displayStrategyActive = hostDisplayStrategyOf(screen.strategyActive),
        hdrMode = screen.hdrMode,
        hdr10Supported = screen.hdr10Supported == true,
        hdr10ExplicitlyUnsupported = screen.hdr10Supported == false,
        encoderName = screen.encoderName?.takeIf { it.isNotBlank() },
        softwareEncoder = screen.softwareEncoder == true,
        soundStrategyConfigured = sound.strategyConfigured,
        soundStrategyActive = hostSoundStrategyOf(sound.strategyActive),
        soundPeriodMs = sound.periodMs,
        codecs = parsedCodecs,
        encoders = parsedEncoders,
        chroma444 = screen.chroma444,
        pyrowave = screen.pyrowave,
        virtualDisplayMaxWidth = screen.virtualDisplayMaxWidth?.coerceAtLeast(0),
        virtualDisplayMaxHeight = screen.virtualDisplayMaxHeight?.coerceAtLeast(0),
        virtualDisplayMaxRefreshHz = screen.virtualDisplayMaxRefreshHz?.coerceAtLeast(0),
        physicalMaxRefreshHz = screen.physicalMaxRefreshHz?.coerceAtLeast(0),
        liveReconfigureSupported = screen.liveReconfigureSupported,
        pacingModes = parsedPacing,
    )
}

private fun hasAnyPipelineMeta(
    screen: ServerHostScreenDto,
    sound: ServerHostSoundDto,
): Boolean =
    listOf(
        screen.strategyActive,
        screen.strategyConfigured,
        screen.hdrMode,
        screen.hdr10Supported,
        screen.softwareEncoder,
        screen.encoderName?.takeIf { it.isNotBlank() },
        screen.codecs,
        screen.encoders,
        screen.chroma444,
        screen.pyrowave,
        screen.virtualDisplayMaxWidth,
        screen.virtualDisplayMaxHeight,
        screen.virtualDisplayMaxRefreshHz,
        screen.physicalMaxRefreshHz,
        screen.liveReconfigureSupported,
        screen.pacingModes,
        sound.strategyActive,
        sound.strategyConfigured,
        sound.periodMs,
    ).any { it != null }

internal fun resolveMouseDenyReason(
    feature: ServerHostFeatureDto,
    hasHostBlock: Boolean = true,
): String? =
    when {
        !hasHostBlock -> null
        !feature.reason.isNullOrBlank() -> feature.reason
        feature.supported -> null
        else -> HostFeatureSet.MOUSE_DENY_DISABLED_BY_HOST
    }
