// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayDomainNotice
import com.tinkernorth.dish.composer.PlayOriginScope

/** Pure Layer-4 mapper translating typed Layer-3 [PlayDomainNotice] values into localized strings. */
@StringRes
fun playNoticeStringRes(notice: PlayDomainNotice): Int =
    when (notice) {
        PlayDomainNotice.WakingPc -> R.string.dish_waking_pc
        is PlayDomainNotice.CastTargetGone -> R.string.cast_target_gone_s
        PlayDomainNotice.CastCouldNotShowOnTv -> R.string.cast_could_not_show_on_tv
        PlayDomainNotice.EncoderCapacityExhausted -> R.string.multistream_encoder_shared_note
    }

fun formatPlayNotice(
    context: Context,
    notice: PlayDomainNotice,
): String =
    when (notice) {
        is PlayDomainNotice.CastTargetGone -> context.getString(R.string.cast_target_gone_s, notice.targetName)
        else -> context.getString(playNoticeStringRes(notice))
    }

internal fun DishPlace.toPlayOriginScope(): PlayOriginScope =
    when (this) {
        DishPlace.HOME -> PlayOriginScope.HOME
        DishPlace.CONNECTIONS -> PlayOriginScope.PC_DETAIL
        else -> PlayOriginScope.OTHER
    }
