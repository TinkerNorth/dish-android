// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.ui.common.appCloseRequestedText
import com.tinkernorth.dish.ui.common.moonlightErrorText
import com.tinkernorth.dish.ui.main.ContextStringLookup

internal fun postMoonlightEventNotification(
    context: Context,
    notifications: DishNotifications,
    event: MoonlightConnectionEvent,
) {
    when (event) {
        is MoonlightConnectionEvent.Paired ->
            notifications.info(
                glyph = R.drawable.ic_pc_monitor,
                title = context.getString(R.string.ml_paired_title, event.host.name),
                body = context.getString(R.string.ml_paired_body),
                key = "moonlight-paired",
            )
        is MoonlightConnectionEvent.PairingFailed ->
            notifications.error(
                glyph = R.drawable.ic_pc_monitor,
                title = context.getString(R.string.ml_pair_failed_title, event.host.name),
                body = context.getString(R.string.ml_pair_failed_body),
            )
        is MoonlightConnectionEvent.AppCloseRequested ->
            notifications.info(
                glyph = R.drawable.ic_pc_monitor,
                title = context.getString(R.string.section_moonlight_hosts),
                body = appCloseRequestedText(event.host.name, ContextStringLookup(context)),
                key = "moonlight-notice",
            )
        is MoonlightConnectionEvent.Error ->
            notifications.error(
                glyph = R.drawable.ic_pc_monitor,
                title = context.getString(R.string.section_moonlight_hosts),
                body = moonlightErrorText(event.error, ContextStringLookup(context)),
            )
        else -> Unit
    }
}
