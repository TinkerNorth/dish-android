// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.net.moonlight.AUTO
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import com.tinkernorth.dish.ui.common.bundledControllerTypeLabelRes
import com.tinkernorth.dish.ui.common.moonlightTypeLabelRes

internal enum class CardButtonEmphasis {
    FILLED,
    TONAL,
}

internal enum class ControllerFixTarget {
    USE_DIRECT,
    CHECK_BUTTONS,
    OPEN_BINDING,
}

internal enum class ControllerPrimaryTarget {
    OPEN_BINDING,
}

internal sealed interface CardTextSpec {
    val resId: Int
    val intArg1: Int?
    val intArg2: Int?
    val intArg3: Int?
    val intArg4: Int?
    val stringArg: String?

    data class Text(
        @param:StringRes override val resId: Int,
        override val intArg1: Int? = null,
        override val intArg2: Int? = null,
        override val intArg3: Int? = null,
        override val intArg4: Int? = null,
        override val stringArg: String? = null,
    ) : CardTextSpec

    data class Plural(
        @param:PluralsRes override val resId: Int,
        val quantity: Int,
        override val intArg1: Int = quantity,
        override val intArg2: Int? = null,
        override val intArg3: Int? = null,
        override val intArg4: Int? = null,
    ) : CardTextSpec {
        override val stringArg: String? = null
    }
}

internal fun resolveCardText(
    ctx: Context,
    spec: CardTextSpec,
): String =
    when (spec) {
        is CardTextSpec.Text -> resolveTextSpec(ctx, spec)
        is CardTextSpec.Plural -> resolvePluralSpec(ctx, spec)
    }

private fun resolveTextSpec(
    ctx: Context,
    spec: CardTextSpec.Text,
): String =
    when {
        spec.intArg1 != null && spec.intArg2 != null && spec.intArg3 != null && spec.intArg4 != null ->
            ctx.getString(spec.resId, spec.intArg1, spec.intArg2, spec.intArg3, spec.intArg4)
        spec.intArg1 != null && spec.intArg2 != null && spec.intArg3 != null ->
            ctx.getString(spec.resId, spec.intArg1, spec.intArg2, spec.intArg3)
        spec.intArg1 != null && spec.intArg2 != null && spec.stringArg != null ->
            ctx.getString(spec.resId, spec.intArg1, spec.intArg2, spec.stringArg)
        spec.intArg1 != null && spec.intArg2 != null ->
            ctx.getString(spec.resId, spec.intArg1, spec.intArg2)
        spec.intArg1 != null ->
            ctx.getString(spec.resId, spec.intArg1)
        spec.stringArg != null ->
            ctx.getString(spec.resId, spec.stringArg)
        else -> ctx.getString(spec.resId)
    }

private fun resolvePluralSpec(
    ctx: Context,
    spec: CardTextSpec.Plural,
): String =
    when {
        spec.intArg2 != null && spec.intArg3 != null && spec.intArg4 != null ->
            ctx.resources.getQuantityString(spec.resId, spec.quantity, spec.intArg1, spec.intArg2, spec.intArg3, spec.intArg4)
        spec.intArg2 != null && spec.intArg3 != null ->
            ctx.resources.getQuantityString(spec.resId, spec.quantity, spec.intArg1, spec.intArg2, spec.intArg3)
        spec.intArg2 != null ->
            ctx.resources.getQuantityString(spec.resId, spec.quantity, spec.intArg1, spec.intArg2)
        else ->
            ctx.resources.getQuantityString(spec.resId, spec.quantity, spec.intArg1)
    }

internal data class ControllerBatteryDisplay(
    @param:DrawableRes val iconRes: Int,
    val percent: Int?,
    val showFullText: Boolean,
    val isLow: Boolean,
    val charging: Boolean,
    @param:StringRes val spokenStateRes: Int,
)

internal data class ControllerStatusDisplay(
    val mark: StatusMarkKind,
    val tone: StatusTone,
    val text: CardTextSpec,
    val banded: Boolean,
    val fix: ControllerFixDisplay? = null,
)

internal data class ControllerFixDisplay(
    @param:StringRes val labelRes: Int,
    val target: ControllerFixTarget,
)

internal data class ControllerBindingFactDisplay(
    val mark: StatusMarkKind?,
    val markTone: StatusTone,
    val textTone: StatusTone,
    @param:StringRes val prefixRes: Int,
    val hostName: String?,
    val muted: Boolean,
)

internal sealed interface EmulateAsDisplay {
    data object NotSet : EmulateAsDisplay

    data class ResourceLabel(
        @param:StringRes val resId: Int,
    ) : EmulateAsDisplay

    data class RawLabel(
        val text: String,
    ) : EmulateAsDisplay
}

internal sealed interface RateValueDisplay {
    data class Measured(
        val hz: Int,
    ) : RateValueDisplay

    data class Peak(
        val hz: Int,
    ) : RateValueDisplay

    data object Pending : RateValueDisplay
}

internal sealed interface RatesDisplay {
    data class Empty(
        @param:StringRes val labelRes: Int,
    ) : RatesDisplay

    data class Active(
        val input: RateValueDisplay,
        val motion: RateValueDisplay?,
    ) : RatesDisplay
}

internal data class ControllerActionBarDisplay(
    @param:StringRes val primaryLabelRes: Int,
    val emphasis: CardButtonEmphasis,
    @param:DrawableRes val primaryIconRes: Int?,
    val primaryTarget: ControllerPrimaryTarget,
)

internal data class ControllerCardDisplay(
    val slotId: String,
    @param:DrawableRes val tileIconRes: Int,
    val name: String,
    @param:StringRes val connectionRes: Int,
    val battery: ControllerBatteryDisplay?,
    val status: ControllerStatusDisplay,
    val supportedGlyphs: List<ControllerCapabilityGlyphSpec>,
    val bindingFact: ControllerBindingFactDisplay,
    val actionBar: ControllerActionBarDisplay?,
)

private const val BATTERY_FULL_PERCENT = 100

/**
 * Pure D-88 mapper for Place 2 hardware [DishControllerCard]: hardware status only, monochrome
 * capability glyphs, finite-first `Binding` summary, and `Bind` / `Open binding` / collapsed
 * action bar (zero play buttons).
 */
internal fun mapControllerCard(row: ControllerRow): ControllerCardDisplay {
    val slot = row.slot
    return ControllerCardDisplay(
        slotId = slot.id,
        tileIconRes = if (slot.inputType == SlotInputType.VIRTUAL) R.drawable.ic_phone else R.drawable.ic_gamepad,
        name = slot.name,
        connectionRes = controllerConnectionRes(slot.inputType, row.pathCard),
        battery = controllerBatteryDisplay(slot),
        status = controllerStatusDisplay(row),
        supportedGlyphs = controllerSupportedGlyphs(row),
        bindingFact = controllerBindingFactDisplay(row),
        actionBar = controllerActionBarDisplay(row),
    )
}

@StringRes
internal fun controllerConnectionRes(
    inputType: SlotInputType,
    pathCard: PathCard?,
): Int =
    when {
        inputType == SlotInputType.VIRTUAL -> R.string.dish_this_phone
        pathCard?.transport == Transport.Usb && pathCard.currentMode == InputPathMode.Direct -> R.string.dish_usb_direct
        pathCard?.transport == Transport.Usb -> R.string.dish_usb_standard
        else -> R.string.dish_bluetooth
    }

internal fun controllerBatteryDisplay(slot: ControllerSlot): ControllerBatteryDisplay? {
    if (slot.inputType == SlotInputType.VIRTUAL || slot.isDisconnecting) return null
    val battery = slot.battery ?: return null
    val showFull = battery.charging && battery.level == BATTERY_FULL_PERCENT
    return ControllerBatteryDisplay(
        iconRes = batteryIconRes(battery),
        percent = battery.level,
        showFullText = showFull,
        isLow = battery.isLow,
        charging = battery.charging,
        spokenStateRes = batteryStateRes(battery),
    )
}

internal fun controllerEmulateAsDisplay(slot: ControllerSlot): EmulateAsDisplay {
    val bound = slot.boundStatus ?: return EmulateAsDisplay.NotSet
    return when (bound.kind) {
        ConnectionKind.BLUETOOTH -> {
            val profile = bound.btProfile?.takeIf { it.isNotBlank() }
            if (profile != null) EmulateAsDisplay.RawLabel(profile) else EmulateAsDisplay.NotSet
        }

        ConnectionKind.MOONLIGHT -> {
            val type = bound.satelliteControllerTypes[slot.id] ?: AUTO
            EmulateAsDisplay.ResourceLabel(moonlightTypeLabelRes(type))
        }

        ConnectionKind.SATELLITE -> {
            val type = bound.satelliteControllerTypes[slot.id] ?: CONTROLLER_TYPE_XBOX
            EmulateAsDisplay.ResourceLabel(bundledControllerTypeLabelRes(type))
        }
    }
}

internal fun controllerRatesDisplayFor(
    row: ControllerRow,
    inputRates: SlotInputRates?,
    screenPeakHz: Int,
    directPollHz: Int?,
): RatesDisplay {
    val slot = row.slot
    val bound = slot.boundStatus
    if (bound?.kind == ConnectionKind.BLUETOOTH) {
        return RatesDisplay.Empty(R.string.dish_direct_link)
    }
    if (slot.isDisconnecting || !isSlotStreaming(bound, row.slotAssignment)) {
        return RatesDisplay.Empty(R.string.dish_paused)
    }
    val inputRate = primaryRateDisplayFor(row, inputRates, screenPeakHz, directPollHz)
    val motionRate =
        if (motionRateUserFacingOn(row.motionCap, bound)) {
            val hz = inputRates?.gyroHz ?: 0
            if (hz > 0) RateValueDisplay.Measured(hz) else RateValueDisplay.Pending
        } else {
            null
        }
    return RatesDisplay.Active(input = inputRate, motion = motionRate)
}

internal fun primaryRateDisplayFor(
    row: ControllerRow,
    inputRates: SlotInputRates?,
    screenPeakHz: Int,
    directPollHz: Int?,
): RateValueDisplay {
    if (row.slot.inputType == SlotInputType.VIRTUAL) {
        return if (screenPeakHz > 0) RateValueDisplay.Peak(screenPeakHz) else RateValueDisplay.Pending
    }
    val directHz = directPollHz ?: 0
    if (row.pathCard?.currentMode == InputPathMode.Direct && directHz > 0) {
        return RateValueDisplay.Measured(directHz)
    }
    val measuredHz = inputRates?.controllerHz ?: 0
    if (measuredHz > 0) return RateValueDisplay.Measured(measuredHz)
    val peakHz = inputRates?.controllerPeakHz ?: 0
    return if (peakHz > 0) RateValueDisplay.Peak(peakHz) else RateValueDisplay.Pending
}

private fun controllerActionBarDisplay(row: ControllerRow): ControllerActionBarDisplay? {
    val slot = row.slot
    if (slot.isDisconnecting || isPathUnreadable(row.pathCard)) return null
    val bound = slot.boundStatus
    return if (bound == null) {
        ControllerActionBarDisplay(
            primaryLabelRes = R.string.dish_bind,
            emphasis = CardButtonEmphasis.FILLED,
            primaryIconRes = null,
            primaryTarget = ControllerPrimaryTarget.OPEN_BINDING,
        )
    } else {
        ControllerActionBarDisplay(
            primaryLabelRes = R.string.dish_open_binding,
            emphasis = CardButtonEmphasis.TONAL,
            primaryIconRes = R.drawable.ic_overlay_link,
            primaryTarget = ControllerPrimaryTarget.OPEN_BINDING,
        )
    }
}
