// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.net

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val descriptorJson = Json { encodeDefaults = true }

@Serializable
private data class ControllerCapsDto(
    val rumble: Boolean,
    val motion: Boolean,
    val analogTriggers: Boolean,
    val lightbar: Boolean,
    val triggerEffects: Boolean,
    val playerLeds: Boolean,
    val mic: Boolean,
    val speaker: Boolean,
    val hapticAudio: Boolean,
    val extendedButtons: Boolean,
)

@Serializable
private data class ControllerDescriptorDto(
    val ctrlIdx: Int,
    val type: Int,
    val caps: ControllerCapsDto,
    val touchpadMode: String,
)

/**
 * Builds the `controllers` array of the session PUT (and the single-descriptor
 * body of the controller PUT). A descriptor is always sent WHOLE: a toggle is
 * a re-send with one field changed; the satellite converges
 * (docs/contract.md §Controller).
 */
data class ControllerDescriptor(
    val ctrlIdx: Int,
    val type: Int,
    val caps: Int,
    val touchpadMode: String,
) {
    val wantsMouseControl: Boolean get() = touchpadMode == TOUCHPAD_MODE_MOUSE

    fun toJson(): String = descriptorJson.encodeToString(ControllerDescriptorDto.serializer(), toDto())

    companion object {
        // Mirror of satellite core/types.h CAP_*: wire constants.
        const val CAP_ANALOG_TRIGGERS = 0x0001
        const val CAP_RUMBLE = 0x0002
        const val CAP_MOTION = 0x0004
        const val CAP_LIGHTBAR = 0x0008
        const val CAP_TRIGGER_EFFECTS = 0x0010
        const val CAP_PLAYER_LEDS = 0x0020

        // Controller audio. Like the feedback caps these advertise the CLIENT's own
        // source/actuator: `mic` lets the host accept MSG_MIC_AUDIO (and send the mute
        // lamp back), `speaker` lets it send MSG_SPEAKER_AUDIO. Independent directions.
        const val CAP_MIC = 0x0040
        const val CAP_SPEAKER = 0x0080

        // Protocol 3: this client plays the DualSense's haptic WAVEFORM into the pad's own
        // 4-channel endpoint. Without it the host reduces those lanes to RUMBLE.
        const val CAP_HAPTIC_AUDIO = 0x0100

        // Protocol 4: this slot's pad sources the INPUT extended-buttons word (paddles, the
        // Steam "..." button, pad and trigger clicks, capacitive touches). A claim, not a gate:
        // the host reads the word whatever the cap says.
        const val CAP_EXTENDED_BUTTONS = 0x0200

        // Protocol constants (never localized): valid descriptor touchpadMode values.
        const val TOUCHPAD_MODE_DS4 = "ds4"
        const val TOUCHPAD_MODE_MOUSE = "mouse"
        const val TOUCHPAD_MODE_OFF = "off"
    }
}

private fun ControllerDescriptor.toDto(): ControllerDescriptorDto {
    val mode =
        when (touchpadMode) {
            ControllerDescriptor.TOUCHPAD_MODE_DS4,
            ControllerDescriptor.TOUCHPAD_MODE_MOUSE,
            ControllerDescriptor.TOUCHPAD_MODE_OFF,
            -> touchpadMode
            else -> ControllerDescriptor.TOUCHPAD_MODE_OFF
        }
    return ControllerDescriptorDto(
        ctrlIdx = ctrlIdx,
        type = type,
        caps =
            ControllerCapsDto(
                rumble = (caps and ControllerDescriptor.CAP_RUMBLE) != 0,
                motion = (caps and ControllerDescriptor.CAP_MOTION) != 0,
                analogTriggers = (caps and ControllerDescriptor.CAP_ANALOG_TRIGGERS) != 0,
                lightbar = (caps and ControllerDescriptor.CAP_LIGHTBAR) != 0,
                triggerEffects = (caps and ControllerDescriptor.CAP_TRIGGER_EFFECTS) != 0,
                playerLeds = (caps and ControllerDescriptor.CAP_PLAYER_LEDS) != 0,
                mic = (caps and ControllerDescriptor.CAP_MIC) != 0,
                speaker = (caps and ControllerDescriptor.CAP_SPEAKER) != 0,
                hapticAudio = (caps and ControllerDescriptor.CAP_HAPTIC_AUDIO) != 0,
                extendedButtons = (caps and ControllerDescriptor.CAP_EXTENDED_BUTTONS) != 0,
            ),
        touchpadMode = mode,
    )
}

fun controllersArrayJson(descriptors: List<ControllerDescriptor>): String =
    descriptorJson.encodeToString(ListSerializer(ControllerDescriptorDto.serializer()), descriptors.map(ControllerDescriptor::toDto))
