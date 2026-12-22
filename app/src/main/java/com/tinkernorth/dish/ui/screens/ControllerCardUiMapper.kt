// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import com.tinkernorth.dish.ui.kit.DishActionUi
import com.tinkernorth.dish.ui.kit.DishCapabilityGlyphUi
import com.tinkernorth.dish.ui.kit.DishControllerCardUi
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.BatteryUi
import com.tinkernorth.dish.ui.main.CardButtonEmphasis
import com.tinkernorth.dish.ui.main.ControllerBatteryDisplay
import com.tinkernorth.dish.ui.main.ControllerBindingFactDisplay
import com.tinkernorth.dish.ui.main.ControllerCardDisplay
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.EmulateAsDisplay
import com.tinkernorth.dish.ui.main.RateValueDisplay
import com.tinkernorth.dish.ui.main.RatesDisplay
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

internal fun controllerCardUiFromDisplay(
    context: Context,
    card: ControllerCardDisplay,
    selected: Boolean = false,
): DishControllerCardUi {
    val primary =
        card.actionBar?.let { actionBar ->
            DishActionUi(
                label = context.getString(actionBar.primaryLabelRes),
                iconRes = actionBar.primaryIconRes,
                filled = actionBar.emphasis == CardButtonEmphasis.FILLED,
            )
        }
    val glyphs =
        card.supportedGlyphs
            .map { spec ->
                DishCapabilityGlyphUi(
                    iconRes = spec.iconRes,
                    label = context.getString(spec.labelRes),
                )
            }.toDishList()
    return DishControllerCardUi(
        id = card.slotId,
        name = card.name,
        glyphRes = card.tileIconRes,
        transportLabel = context.getString(card.connectionRes),
        batteryText = card.battery?.let { formatBatteryDisplayBadge(context, it) },
        batteryTone = if (card.battery?.isLow == true) DishTone.WARNING else DishTone.MUTED,
        status =
            DishStatusUi(
                mark = card.status.mark.toDishMark(),
                tone = card.status.tone.toDishTone(),
                label = resolveCardText(context, card.status.text),
                banded = card.status.banded,
            ),
        supportsLabel = context.getString(R.string.dish_supports),
        capabilityGlyphs = glyphs,
        supportsFallbackText = context.getString(R.string.dish_sticks_buttons),
        bindingFact = formatBindingFact(context, card.bindingFact),
        primaryAction = primary,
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

internal fun formatBatteryDisplayBadge(
    context: Context,
    battery: ControllerBatteryDisplay,
): String {
    if (battery.showFullText) return context.getString(R.string.dish_full)
    val pct = battery.percent ?: return context.getString(battery.spokenStateRes)
    val base = String.format(Locale.ROOT, "%d%%", pct)
    return if (battery.charging) "$base · ${context.getString(R.string.dish_charging)}" else base
}

internal fun formatBindingFact(
    context: Context,
    binding: ControllerBindingFactDisplay,
): DishFactRowUi {
    val prefix = context.getString(binding.prefixRes)
    val host = binding.hostName
    val value = if (!host.isNullOrBlank()) "$prefix · $host" else prefix
    return DishFactRowUi(
        label = context.getString(R.string.dish_binding),
        value = value,
        tone = if (binding.muted) DishTone.MUTED else DishTone.ON_SURFACE,
        mark = binding.mark?.toDishMark(),
        markTone = binding.markTone.toDishTone(),
    )
}

internal fun formatEmulateAsFact(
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
