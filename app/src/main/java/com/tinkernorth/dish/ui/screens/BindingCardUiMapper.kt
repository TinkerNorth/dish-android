// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.ui.kit.DishBindingCardUi
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.main.BindingCardDisplay
import com.tinkernorth.dish.ui.main.BindingRatesDisplay
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.RateValueDisplay
import com.tinkernorth.dish.ui.main.mapBindingCard
import com.tinkernorth.dish.ui.main.resolveCardText
import java.util.Locale

internal fun bindingCardUiFrom(
    context: Context,
    row: ControllerRow,
    rttMs: Long? = null,
    hostFeatures: HostFeatureSet? = null,
    micPermissionGranted: Boolean = false,
    selected: Boolean = false,
): DishBindingCardUi? =
    mapBindingCard(row, rttMs = rttMs, hostFeatures = hostFeatures, micPermissionGranted = micPermissionGranted)?.let {
        bindingCardUiFromDisplay(context, it, selected)
    }

internal fun bindingCardUiFromDisplay(
    context: Context,
    card: BindingCardDisplay,
    selected: Boolean = false,
): DishBindingCardUi {
    val directions = bindingDirections(context, card)
    return DishBindingCardUi(
        id = card.slotId,
        name = card.name,
        glyphRes = card.tileIconRes,
        destinationName = card.destinationName ?: context.getString(R.string.dish_waiting),
        batteryText = card.battery?.let { formatBatteryDisplayBadge(context, it) },
        batteryTone = if (card.battery?.isLow == true) DishTone.WARNING else DishTone.MUTED,
        status =
            DishStatusUi(
                mark = card.status.mark.toDishMark(),
                tone = card.status.tone.toDishTone(),
                label = resolveCardText(context, card.status.text),
                banded = card.status.banded,
            ),
        emulateAs = formatEmulateAsFact(context, card.emulateAs),
        slot =
            DishFactRowUi(
                label = context.getString(R.string.dish_slot),
                value = resolveCardText(context, card.slotFact.text),
                tone = if (card.slotFact.muted) DishTone.MUTED else DishTone.ON_SURFACE,
            ),
        rates = formatBindingRatesFact(context, card.rates),
        toDestination = directions.first,
        fromDestination = directions.second,
        paused = card.rates == BindingRatesDisplay.Paused,
        editActionLabel = context.getString(R.string.dish_edit_binding),
        editIconRes = R.drawable.ic_tune,
        selected = selected,
    )
}

internal fun formatBindingRatesFact(
    context: Context,
    rates: BindingRatesDisplay,
): DishFactRowUi =
    when (rates) {
        BindingRatesDisplay.DirectLink ->
            DishFactRowUi(
                label = context.getString(R.string.dish_rates),
                value = context.getString(R.string.dish_direct_link),
                tone = DishTone.ON_SURFACE,
            )

        BindingRatesDisplay.Paused ->
            DishFactRowUi(
                label = context.getString(R.string.dish_rates),
                value = context.getString(R.string.dish_paused),
                tone = DishTone.MUTED,
            )

        is BindingRatesDisplay.Live -> {
            val value = formatLiveRates(context, rates)
            DishFactRowUi(
                label = context.getString(R.string.dish_rates),
                value = value,
                tone = DishTone.ON_SURFACE,
            )
        }
    }

private fun formatLiveRates(
    context: Context,
    rates: BindingRatesDisplay.Live,
): String {
    val primary = formatBindingRateValue(rates.input)
    val motion = rates.motion?.let(::formatBindingRateValue)?.let { context.getString(R.string.overlay_rate_motion, it) }
    val input =
        when {
            primary == null -> null
            rates.touch -> context.getString(R.string.overlay_rate_touch, primary)
            rates.motion != null -> context.getString(R.string.binding_rate_input, primary)
            else -> primary
        }
    val ordered = if (rates.touch) listOfNotNull(motion, input) else listOfNotNull(input, motion)
    val latency = rates.rttMs?.let { String.format(Locale.ROOT, "%d ms", it) }
    return (ordered + listOfNotNull(latency)).joinToString(" · ").ifEmpty { "–" }
}

private fun formatBindingRateValue(value: RateValueDisplay): String? =
    when (value) {
        is RateValueDisplay.Measured -> String.format(Locale.ROOT, "%d Hz", value.hz)
        is RateValueDisplay.Peak -> String.format(Locale.ROOT, "≤%d Hz", value.hz)
        RateValueDisplay.Pending -> null
    }
