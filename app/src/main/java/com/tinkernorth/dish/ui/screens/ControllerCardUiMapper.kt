// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import com.tinkernorth.dish.ui.kit.DishActionUi
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.main.BatteryUi
import com.tinkernorth.dish.ui.main.CardButtonEmphasis
import com.tinkernorth.dish.ui.main.ControllerBatteryDisplay
import com.tinkernorth.dish.ui.main.ControllerCardDisplay
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.EmulateAsDisplay
import com.tinkernorth.dish.ui.main.RateValueDisplay
import com.tinkernorth.dish.ui.main.RatesDisplay
import com.tinkernorth.dish.ui.main.SendsToDisplay
import com.tinkernorth.dish.ui.main.batteryStateRes
import com.tinkernorth.dish.ui.main.mapControllerCard
import com.tinkernorth.dish.ui.main.resolveCardText
import java.util.Locale

internal fun StatusMarkKind.toDishMark(): DishMarkKind =
    when (this) {
        StatusMarkKind.DOT -> DishMarkKind.DOT
        StatusMarkKind.RING -> DishMarkKind.RING
        StatusMarkKind.SPINNER -> DishMarkKind.SPINNER
        StatusMarkKind.TRIANGLE -> DishMarkKind.TRIANGLE
        StatusMarkKind.CROSS -> DishMarkKind.CROSS
        StatusMarkKind.DASH -> DishMarkKind.DASH
    }

internal fun StatusTone.toDishTone(): DishTone =
    when (this) {
        StatusTone.SUCCESS -> DishTone.SUCCESS
        StatusTone.PRIMARY -> DishTone.PRIMARY
        StatusTone.MUTED -> DishTone.MUTED
        StatusTone.WARNING -> DishTone.WARNING
        StatusTone.ERROR -> DishTone.ERROR
    }

internal fun controllerCardUiFrom(
    context: Context,
    row: ControllerRow,
    selected: Boolean = false,
): DishControllerCardUi = controllerCardUiFromDisplay(context, mapControllerCard(row), selected)

private fun controllerCardUiFromDisplay(
    context: Context,
    card: ControllerCardDisplay,
    selected: Boolean,
): DishControllerCardUi {
    val actionBar = card.actionBar
    val primary =
        DishActionUi(
            label = context.getString(actionBar.primaryLabelRes),
            iconRes = actionBar.primaryIconRes,
            filled = actionBar.emphasis == CardButtonEmphasis.FILLED,
        )
    val secondary =
        if (actionBar.showConfigureIcon) {
            DishActionUi(
                label = context.getString(R.string.dish_configure_binding),
                iconRes = R.drawable.ic_tune,
            )
        } else {
            null
        }
    return DishControllerCardUi(
        id = card.slotId,
        name = card.name,
        glyphRes = card.tileIconRes,
        transportLabel = context.getString(card.connectionRes),
        batteryText = card.battery?.let { formatBatteryBadge(context, it) },
        batteryTone = if (card.battery?.isLow == true) DishTone.WARNING else DishTone.MUTED,
        status =
            DishStatusUi(
                mark = card.status.mark.toDishMark(),
                tone = card.status.tone.toDishTone(),
                label = resolveCardText(context, card.status.text),
                banded = card.status.banded,
            ),
        sendsTo = formatSendsToFact(context, card.sendsTo),
        emulateAs = formatEmulateAsFact(context, card.emulateAs),
        rates = formatRatesFact(context, card.rates),
        primaryAction = primary,
        secondaryAction = secondary,
        fixActionLabel = card.status.fix?.let { context.getString(it.labelRes) },
        selected = selected,
    )
}

internal fun formatBatteryUiBadge(
    context: Context,
    battery: BatteryUi,
): String {
    val pct = battery.level ?: return context.getString(batteryStateRes(battery))
    val base = String.format(Locale.ROOT, "%d%%", pct)
    return if (battery.charging) "$base · ${context.getString(R.string.dish_charging)}" else base
}

private fun formatBatteryBadge(
    context: Context,
    battery: ControllerBatteryDisplay,
): String {
    val pct = battery.percent ?: return context.getString(battery.spokenStateRes)
    val base = String.format(Locale.ROOT, "%d%%", pct)
    return if (battery.charging) "$base · ${context.getString(R.string.dish_charging)}" else base
}

private fun formatSendsToFact(
    context: Context,
    sendsTo: SendsToDisplay,
): DishFactRowUi {
    val prefix = sendsTo.prefix?.let { resolveCardText(context, it) }
    val host = sendsTo.hostName
    val value =
        when {
            prefix != null && !host.isNullOrBlank() -> "$host · $prefix"
            !host.isNullOrBlank() -> host
            prefix != null -> prefix
            else -> context.getString(R.string.dish_not_bound)
        }
    return DishFactRowUi(
        label = context.getString(R.string.dish_sends_to),
        value = value,
        tone = if (sendsTo.muted) DishTone.MUTED else sendsTo.tone.toDishTone(),
        mark = sendsTo.mark.toDishMark(),
    )
}

private fun formatEmulateAsFact(
    context: Context,
    emulateAs: EmulateAsDisplay,
): DishFactRowUi {
    val value =
        when (emulateAs) {
            EmulateAsDisplay.NotSet -> context.getString(R.string.dish_not_set)
            is EmulateAsDisplay.ResourceLabel -> context.getString(emulateAs.resId)
            is EmulateAsDisplay.RawLabel -> emulateAs.text
        }
    val muted = emulateAs is EmulateAsDisplay.NotSet
    return DishFactRowUi(
        label = context.getString(R.string.dish_emulate_as),
        value = value,
        tone = if (muted) DishTone.MUTED else DishTone.ON_SURFACE,
    )
}

internal fun formatRatesFact(
    context: Context,
    rates: RatesDisplay,
): DishFactRowUi =
    when (rates) {
        is RatesDisplay.Empty ->
            DishFactRowUi(
                label = context.getString(R.string.dish_rates),
                value = context.getString(rates.labelRes),
                tone = DishTone.MUTED,
            )
        is RatesDisplay.Active -> {
            val input = formatRateValue(rates.input)
            val value =
                rates.motion?.let { motion ->
                    "$input · ${context.getString(R.string.dish_motion)} ${formatRateValue(motion)}"
                } ?: input
            DishFactRowUi(
                label = context.getString(R.string.dish_rates),
                value = value,
                tone = DishTone.ON_SURFACE,
            )
        }
    }

private fun formatRateValue(value: RateValueDisplay): String =
    when (value) {
        is RateValueDisplay.Measured -> String.format(Locale.ROOT, "%d Hz", value.hz)
        is RateValueDisplay.Peak -> String.format(Locale.ROOT, "≤%d Hz", value.hz)
        RateValueDisplay.Pending -> "—"
    }
