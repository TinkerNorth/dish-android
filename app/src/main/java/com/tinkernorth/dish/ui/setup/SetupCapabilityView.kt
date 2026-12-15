// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.setup

import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.SetupCapabilityRowBinding
import com.tinkernorth.dish.ui.common.setTrailingIcon

// Renders the resolved capability rows into a type card's container so the
// Bluetooth-host pick-type screen and the configure screen draw the table the
// same way.
fun LinearLayout.bindCapabilityRows(rows: List<SetupCapabilityRow>) {
    if (childCount > rows.size) {
        removeViews(rows.size, childCount - rows.size)
    }
    val existingCount = childCount
    var inflater: LayoutInflater? = null
    for (i in rows.indices) {
        val row = rows[i]
        val existing = if (i < existingCount) getChildAt(i) else null
        if (existing != null) {
            if (existing.tag == row) continue
            bindCapabilityRow(SetupCapabilityRowBinding.bind(existing), row)
            existing.tag = row
        } else {
            val resolvedInflater = inflater ?: LayoutInflater.from(context).also { inflater = it }
            val rowBinding = SetupCapabilityRowBinding.inflate(resolvedInflater, this, false)
            bindCapabilityRow(rowBinding, row)
            rowBinding.root.tag = row
            addView(rowBinding.root)
        }
    }
}

private fun bindCapabilityRow(
    rowBinding: SetupCapabilityRowBinding,
    row: SetupCapabilityRow,
) {
    val context = rowBinding.root.context
    rowBinding.capName.setText(capabilityNameRes(row.kind))
    val statusRes =
        when {
            row.available -> R.string.setup_cap_available
            row.unknown -> R.string.setup_cap_unknown
            else -> R.string.setup_cap_off
        }
    rowBinding.capStatus.setText(statusRes)
    rowBinding.capStatus.setTextColor(context.getColor(if (row.available) R.color.colorSuccess else R.color.colorMuted))
    if (row.inputUnknown) applyUnknown(rowBinding.capInput) else applyCheck(rowBinding.capInput, row.inputOk)
    applyCheck(rowBinding.capDestination, row.destinationOk)
    applyCheck(rowBinding.capType, row.typeOk)
}

private fun capabilityNameRes(kind: SetupCapabilityKind): Int =
    when (kind) {
        SetupCapabilityKind.RUMBLE -> R.string.setup_cap_rumble
        SetupCapabilityKind.MOTION -> R.string.setup_cap_motion
        SetupCapabilityKind.TOUCHPAD -> R.string.setup_cap_touchpad
        SetupCapabilityKind.BATTERY -> R.string.setup_cap_battery
        SetupCapabilityKind.LIGHTBAR -> R.string.setup_cap_lightbar
        SetupCapabilityKind.TRIGGER_RUMBLE -> R.string.setup_cap_trigger_rumble
        SetupCapabilityKind.TRIGGER_EFFECTS -> R.string.setup_cap_trigger_effects
        SetupCapabilityKind.PLAYER_LEDS -> R.string.setup_cap_player_leds
        SetupCapabilityKind.MICROPHONE -> R.string.setup_cap_mic
        SetupCapabilityKind.SPEAKER -> R.string.setup_cap_speaker
        SetupCapabilityKind.HAPTICS -> R.string.setup_cap_haptics
    }

private fun applyCheck(
    view: TextView,
    ok: Boolean,
) {
    view.setTrailingIcon(
        if (ok) R.drawable.ic_check_circle else R.drawable.ic_cancel,
        R.dimen.config_callout_icon_size,
        view.context.getColor(if (ok) R.color.colorSuccess else R.color.colorMuted),
    )
}

private fun applyUnknown(view: TextView) {
    view.setTrailingIcon(R.drawable.ic_help, R.dimen.config_callout_icon_size, view.context.getColor(R.color.colorMuted))
}
