// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.ui.kit.DishActionUi
import com.tinkernorth.dish.ui.kit.DishBindingCardUi
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.main.BindingCardDisplay
import com.tinkernorth.dish.ui.main.BindingRatesDisplay
import com.tinkernorth.dish.ui.main.CardButtonEmphasis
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
    selected: Boolean = false,
): DishBindingCardUi? =
    mapBindingCard(row, rttMs = rttMs, hostFeatures = hostFeatures)?.let {
        bindingCardUiFromDisplay(context, it, selected)
    }

internal fun bindingCardUiFromDisplay(
    context: Context,
    card: BindingCardDisplay,
    selected: Boolean = false,
): DishBindingCardUi {
    val primary =
        card.primaryAction?.let { action ->
            DishActionUi(
                label = context.getString(action.labelRes),
                iconRes = action.iconRes,
                filled = action.emphasis == CardButtonEmphasis.FILLED,
            )
        }
    return DishBindingCardUi(
        id = card.slotId,
        name = card.name,
        glyphRes = card.tileIconRes,
        destinationName = card.destinationName,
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
        primaryAction = primary,
        editActionLabel = context.getString(R.string.dish_edit_binding),
        editIconRes = R.drawable.ic_tune,
        fixActionLabel = card.status.fix?.let { context.getString(it.labelRes) },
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
            val rateText = formatBindingRateValue(rates.input)
            val latencyText = rates.rttMs?.let { String.format(Locale.ROOT, "%d ms", it) }
            val value =
                when {
                    rateText != null && latencyText != null -> "$rateText · $latencyText"
                    rateText != null -> rateText
                    latencyText != null -> latencyText
                    else -> context.getString(R.string.dish_streaming)
                }
            DishFactRowUi(
                label = context.getString(R.string.dish_rates),
                value = value,
                tone = DishTone.ON_SURFACE,
            )
        }
    }

private fun formatBindingRateValue(value: RateValueDisplay): String? =
    when (value) {
        is RateValueDisplay.Measured -> String.format(Locale.ROOT, "%d Hz", value.hz)
        is RateValueDisplay.Peak -> String.format(Locale.ROOT, "≤%d Hz", value.hz)
        RateValueDisplay.Pending -> null
    }
