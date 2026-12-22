// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.ui.connections.DEFAULT_MOONLIGHT_SLOTS
import com.tinkernorth.dish.ui.connections.DEFAULT_SATELLITE_SLOTS
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.main.BindingLink
import com.tinkernorth.dish.ui.main.HostDestinationMeta
import java.util.Locale

internal fun destinationStatusTone(summary: ConnectionSummary?): DishTone =
    when (summary?.live) {
        LinkState.Connected -> DishTone.SUCCESS
        LinkState.Unstable -> DishTone.WARNING
        LinkState.Connecting, LinkState.Ready, LinkState.Found -> DishTone.PRIMARY
        LinkState.Saved, LinkState.Stale, null -> DishTone.MUTED
    }

internal fun destinationStatusLabel(
    context: Context,
    kind: ConnectionKind,
    summary: ConnectionSummary?,
    rttMs: Long?,
): String {
    val stateText =
        when (summary?.live) {
            LinkState.Connected -> context.getString(R.string.dish_online)
            LinkState.Connecting -> context.getString(R.string.dish_connecting)
            LinkState.Unstable -> context.getString(R.string.dish_not_responding)
            LinkState.Stale -> context.getString(R.string.dish_needs_pairing)
            LinkState.Ready -> context.getString(R.string.dish_ready)
            LinkState.Found -> context.getString(R.string.dish_found)
            LinkState.Saved ->
                context.getString(if (summary.closedByThePerson) R.string.dish_ready else R.string.dish_offline)
            null ->
                context.getString(if (kind == ConnectionKind.MOONLIGHT) R.string.dish_ready else R.string.dish_offline)
        }
    return if (rttMs != null && summary?.live == LinkState.Connected) {
        String.format(Locale.ROOT, "%s · %d ms", stateText, rttMs)
    } else {
        stateText
    }
}

internal fun destinationSlotSummary(
    context: Context,
    kind: ConnectionKind,
    summary: ConnectionSummary?,
    meta: HostDestinationMeta?,
): String =
    when (kind) {
        ConnectionKind.BLUETOOTH -> context.getString(R.string.binding_one_slot)
        ConnectionKind.MOONLIGHT -> {
            val used = meta?.usedSlots ?: (summary?.boundSlotIds?.size ?: 0)
            val max = meta?.maxSlots?.takeIf { it > 0 } ?: DEFAULT_MOONLIGHT_SLOTS
            context.getString(R.string.dish_n_of_n, used, max)
        }
        ConnectionKind.SATELLITE -> {
            val used = meta?.usedSlots ?: (summary?.registeredSlotIds?.size ?: 0)
            val max = meta?.maxSlots?.takeIf { it > 0 } ?: DEFAULT_SATELLITE_SLOTS
            context.getString(R.string.dish_n_of_n, used, max)
        }
    }

internal fun kindLabelRes(kind: ConnectionKind): Int =
    when (kind) {
        ConnectionKind.SATELLITE -> R.string.pc_kind_satellite
        ConnectionKind.MOONLIGHT -> R.string.pc_kind_moonlight
        ConnectionKind.BLUETOOTH -> R.string.pc_kind_bluetooth
    }

internal fun transportLabelForLink(
    context: Context,
    link: BindingLink,
): String =
    when (link) {
        BindingLink.ONSCREEN -> context.getString(R.string.binding_link_onscreen)
        BindingLink.BLUETOOTH -> context.getString(R.string.binding_link_bluetooth)
        BindingLink.USB -> context.getString(R.string.dish_usb_standard)
    }
