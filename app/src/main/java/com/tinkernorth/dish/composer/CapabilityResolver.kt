// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.CatalogFeatureDto
import com.tinkernorth.dish.core.model.CatalogTypeDto
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.net.ControllerDescriptor
import com.tinkernorth.dish.repository.TOUCHPAD_MODE_DS4

// Reducer: pure layer math. The composer reads live state once and hands the four layers in here.
// Whatever the pad can do, the host is told about: there is no user switch behind these.
private val HARDWARE_CAPS =
    listOf(
        Feature.LIGHTBAR to ControllerDescriptor.CAP_LIGHTBAR,
        Feature.TRIGGER_EFFECTS to ControllerDescriptor.CAP_TRIGGER_EFFECTS,
        Feature.PLAYER_LEDS to ControllerDescriptor.CAP_PLAYER_LEDS,
        Feature.EXTENDED_BUTTONS to ControllerDescriptor.CAP_EXTENDED_BUTTONS,
    )

// Motion advertises the client's own source like the hardware caps above, but follows its toggle
// as well, and it reads nothing of the host or the runtime: the descriptor must keep advertising
// motion across a link drop, so the session recovers without a re-handshake.
private val TOGGLED_CAPS =
    listOf(
        Feature.MOTION to ControllerDescriptor.CAP_MOTION,
    )

// The audio caps are promises the host acts on alone: it opens a stream on the strength of the
// claim, and for the haptics lane it then never falls back to rumble. The client opens the
// player, or the microphone, only where the whole path carries the lane (`live`: the pad's
// function, the emulated type, the host's grant, the user's switch, and no output the device
// refused), so the claim reads that same set and a lane the client will not play is never
// promised. An advertised cap the client would not honor has the host stream audio into
// nothing and, for the mic, light a mute lamp for a microphone that is not running.
private val AUDIO_CAPS =
    listOf(
        Feature.MIC to ControllerDescriptor.CAP_MIC,
        Feature.SPEAKER to ControllerDescriptor.CAP_SPEAKER,
        Feature.HAPTIC_AUDIO to ControllerDescriptor.CAP_HAPTIC_AUDIO,
    )

internal fun resolve(
    controller: CapabilitySet,
    transport: CapabilitySet,
    type: CapabilitySet,
    host: CapabilitySet,
    userEnabled: CapabilitySet,
    runtimeDown: CapabilitySet,
): SlotCapabilities =
    SlotCapabilities(
        controller = controller,
        transport = transport,
        type = type,
        host = host,
        userEnabled = userEnabled,
        runtimeDown = runtimeDown,
    )

internal fun catalogTypeCapabilities(catalogType: CatalogTypeDto): CapabilitySet {
    // GAMEPAD, MOUSE, KEYBOARD, BATTERY and TRIGGER_RUMBLE have no catalog slug to read: the host
    // and transport layers gate them, so the type layer passes them through.
    val out =
        mutableSetOf(
            Feature.GAMEPAD,
            Feature.MOUSE,
            Feature.KEYBOARD,
            Feature.BATTERY,
            Feature.TRIGGER_RUMBLE,
        )
    for (feature in Feature.entries) {
        val slug = feature.catalogSlug ?: continue
        val dto = catalogType.features[slug]
        if (dto?.supported == true && typeOffersFeature(feature, dto)) out += feature
    }
    return CapabilitySet(out)
}

// Feature.TOUCHPAD is the DS4 PAD mode specifically: offer it only when the type
// advertises that mode, so a touchpad-bearing type with no "ds4" lineage (mouse-only,
// or a future pad with a different mode) gates the pad off. A pre-modes catalog omits
// `modes` → empty means pad-capable (back-compat). Every other feature has no
// sub-mode gate, so it passes once `supported`.
private fun typeOffersFeature(
    feature: Feature,
    dto: CatalogFeatureDto,
): Boolean = feature != Feature.TOUCHPAD || dto.modes.isEmpty() || TOUCHPAD_MODE_DS4 in dto.modes

// The wire describes the EMULATED pad the satellite must plug: a type-driven base
// (analog triggers + rumble, always) plus motion gated on the phone/controller gyro
// and the user toggle. This is a DIFFERENT projection from `available`: the descriptor
// must keep advertising motion across a link drop (recovery without re-handshake).
// The feedback caps (lightbar/triggerEffects/playerLeds) advertise the ACTUATOR:
// they ride only when the bound input can land them (a Direct-claimed pad with the
// hardware), independent of the type layer, since a satellite that cannot source
// them simply never sends the message. The audio caps alone read `live`, the set the
// card's pills and the playout plan read, for the reason given at AUDIO_CAPS.
internal fun wireCaps(slot: SlotCapabilities): Int {
    var caps = ControllerDescriptor.CAP_ANALOG_TRIGGERS or ControllerDescriptor.CAP_RUMBLE
    for ((feature, bit) in HARDWARE_CAPS) {
        if (feature in slot.controller) caps = caps or bit
    }
    for ((feature, bit) in TOGGLED_CAPS) {
        if (feature in slot.controller && feature in slot.userEnabled) caps = caps or bit
    }
    for ((feature, bit) in AUDIO_CAPS) {
        if (feature in slot.live) caps = caps or bit
    }
    return caps
}

// Touch, mouse, battery and the LED/trigger-effect feedback have no user toggle:
// whatever the path can carry is simply on, so they ride here unconditionally and
// the layer intersection does the gating. Trigger rumble is rumble, so it follows
// the rumble toggle. Mic and speaker have toggles of their own: audio is the one
// surface a user turns off for reasons the capability layers cannot see.
internal fun userEnabledCapabilities(
    motionOn: Boolean,
    rumbleOn: Boolean,
    micOn: Boolean,
    speakerOn: Boolean,
    lightBarOn: Boolean = true,
): CapabilitySet {
    val out =
        mutableSetOf(
            Feature.GAMEPAD,
            Feature.ANALOG_TRIGGERS,
            Feature.TOUCHPAD,
            Feature.MOUSE,
            Feature.BATTERY,
            Feature.TRIGGER_EFFECTS,
            Feature.PLAYER_LEDS,
        )
    if (lightBarOn) out += Feature.LIGHTBAR
    if (motionOn) out += Feature.MOTION
    if (rumbleOn) {
        out += Feature.RUMBLE
        out += Feature.TRIGGER_RUMBLE
    }
    if (micOn) out += Feature.MIC
    if (speakerOn) {
        out += Feature.SPEAKER
        // One endpoint, one switch: haptics play into the same output the speaker
        // does, and a user who turned that output off wants the host's rumble
        // fallback, not a waveform nobody plays.
        out += Feature.HAPTIC_AUDIO
    }
    return CapabilitySet(out)
}
