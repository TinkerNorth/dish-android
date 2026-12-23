// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.ui.kit.DishCapabilityGlyphUi
import com.tinkernorth.dish.ui.kit.DishDirectionUi
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.BindingCardDisplay
import com.tinkernorth.dish.ui.main.ControllerCapabilityGlyphSpec

private val OUTBOUND_FEATURES =
    listOf(
        ControllerCapabilityGlyphSpec(Feature.GAMEPAD, R.drawable.ic_gamepad, R.string.dish_sticks_buttons),
        ControllerCapabilityGlyphSpec(Feature.MOTION, R.drawable.ic_motion, R.string.dish_motion),
        ControllerCapabilityGlyphSpec(Feature.TOUCHPAD, R.drawable.ic_touchpad, R.string.dish_touchpad),
        ControllerCapabilityGlyphSpec(Feature.EXTENDED_BUTTONS, R.drawable.ic_gamepad_virtual, R.string.setup_cap_extended_buttons),
        ControllerCapabilityGlyphSpec(Feature.MIC, R.drawable.ic_mic, R.string.dish_microphone),
    )

private val RETURN_FEATURES =
    listOf(
        ControllerCapabilityGlyphSpec(Feature.RUMBLE, R.drawable.ic_rumble, R.string.dish_rumble),
        ControllerCapabilityGlyphSpec(Feature.TRIGGER_RUMBLE, R.drawable.ic_trigger_rumble, R.string.setup_cap_trigger_rumble),
        ControllerCapabilityGlyphSpec(Feature.TRIGGER_EFFECTS, R.drawable.ic_trigger_effects, R.string.dish_adaptive_triggers),
        ControllerCapabilityGlyphSpec(Feature.LIGHTBAR, R.drawable.ic_lightbar, R.string.dish_light_bar),
        ControllerCapabilityGlyphSpec(Feature.PLAYER_LEDS, R.drawable.ic_player_leds, R.string.setup_cap_player_leds),
        ControllerCapabilityGlyphSpec(Feature.MIC, R.drawable.ic_mic, R.string.feature_mic_mute_led),
        ControllerCapabilityGlyphSpec(Feature.SPEAKER, R.drawable.ic_speaker, R.string.dish_speaker),
        ControllerCapabilityGlyphSpec(Feature.HAPTIC_AUDIO, R.drawable.ic_rumble, R.string.feature_haptic_audio),
    )

internal fun bindingDirections(
    context: Context,
    card: BindingCardDisplay,
): Pair<DishDirectionUi, DishDirectionUi> {
    val device = card.destinationKind == null || card.destinationKind == ConnectionKind.BLUETOOTH
    val send = if (device) R.string.binding_to_device else R.string.binding_to_pc
    val receive = if (device) R.string.binding_from_device else R.string.binding_from_pc
    val feedback = if (card.hasMicLamp) RETURN_FEATURES else RETURN_FEATURES.filterNot { it.feature == Feature.MIC }
    return bindingDirection(context, card, OUTBOUND_FEATURES, context.getString(send)) to
        bindingDirection(context, card, feedback, context.getString(receive))
}

private fun bindingDirection(
    context: Context,
    card: BindingCardDisplay,
    features: List<ControllerCapabilityGlyphSpec>,
    label: String,
): DishDirectionUi {
    val glyphs =
        features
            .filter { it.feature in card.liveFeatures }
            .map { DishCapabilityGlyphUi(it.iconRes, context.getString(it.labelRes)) }
            .toDishList()
    val names = glyphs.joinToString(", ", transform = DishCapabilityGlyphUi::label).ifEmpty { "–" }
    val destination = card.destinationName ?: context.getString(R.string.dish_waiting)
    return DishDirectionUi(label, glyphs, "$label · $destination · $names")
}
