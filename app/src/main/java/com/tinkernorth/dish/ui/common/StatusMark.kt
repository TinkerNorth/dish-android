// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.core.widget.TextViewCompat
import com.tinkernorth.dish.R

internal enum class StatusMarkKind {
    DOT,
    RING,
    SPINNER,
    TRIANGLE,
    CROSS,
    DASH,
}

internal enum class StatusTone {
    SUCCESS,
    PRIMARY,
    MUTED,
    WARNING,
    ERROR,
}

@DrawableRes
internal fun statusMarkDrawableRes(kind: StatusMarkKind): Int =
    when (kind) {
        StatusMarkKind.DOT -> R.drawable.ic_mark_dot
        StatusMarkKind.RING -> R.drawable.ic_mark_ring
        StatusMarkKind.SPINNER -> R.drawable.ic_mark_ring
        StatusMarkKind.TRIANGLE -> R.drawable.ic_mark_triangle
        StatusMarkKind.CROSS -> R.drawable.ic_mark_cross
        StatusMarkKind.DASH -> R.drawable.ic_mark_dash
    }

@ColorRes
internal fun statusToneColorRes(tone: StatusTone): Int =
    when (tone) {
        StatusTone.SUCCESS -> R.color.colorSuccess
        StatusTone.PRIMARY -> R.color.colorPrimary
        StatusTone.MUTED -> R.color.colorMuted
        StatusTone.WARNING -> R.color.colorWarning
        StatusTone.ERROR -> R.color.colorError
    }

@DrawableRes
internal fun statusBandDrawableRes(tone: StatusTone): Int? =
    when (tone) {
        StatusTone.WARNING -> R.drawable.bg_status_band_warning
        StatusTone.ERROR -> R.drawable.bg_status_band_error
        StatusTone.SUCCESS, StatusTone.PRIMARY, StatusTone.MUTED -> null
    }

@ColorRes
internal fun statusWordsColorRes(
    tone: StatusTone,
    onBand: Boolean,
): Int =
    when {
        onBand -> R.color.colorOnSurface
        tone == StatusTone.MUTED -> R.color.colorMuted
        else -> statusToneColorRes(tone)
    }

internal fun bindStatusMark(
    iconView: ImageView,
    spinnerView: ProgressBar,
    kind: StatusMarkKind,
    tone: StatusTone,
) {
    val color = ContextCompat.getColor(iconView.context, statusToneColorRes(tone))
    val isSpinner = kind == StatusMarkKind.SPINNER
    iconView.isVisible = !isSpinner
    spinnerView.isVisible = isSpinner
    if (isSpinner) {
        spinnerView.indeterminateTintList = ColorStateList.valueOf(color)
    } else {
        iconView.setImageResource(statusMarkDrawableRes(kind))
        ImageViewCompat.setImageTintList(iconView, ColorStateList.valueOf(color))
    }
}

internal fun bindStatusBand(
    bandView: View,
    tone: StatusTone,
    banded: Boolean,
) {
    val bgRes = if (banded) statusBandDrawableRes(tone) else null
    if (bgRes != null) {
        bandView.setBackgroundResource(bgRes)
    } else {
        bandView.background = null
    }
}

internal fun bindCompoundMark(
    textView: TextView,
    kind: StatusMarkKind,
    tone: StatusTone,
    sizePx: Int,
) {
    val context = textView.context
    val drawable = ContextCompat.getDrawable(context, statusMarkDrawableRes(kind))?.mutate()
    drawable?.setBounds(0, 0, sizePx, sizePx)
    textView.setCompoundDrawablesRelative(drawable, null, null, null)
    val tint = ContextCompat.getColor(context, statusToneColorRes(tone))
    TextViewCompat.setCompoundDrawableTintList(textView, ColorStateList.valueOf(tint))
}

internal fun bindCompoundIcon(
    textView: TextView,
    @DrawableRes iconRes: Int,
    @ColorRes tintRes: Int,
    sizePx: Int,
) {
    val context = textView.context
    val drawable = ContextCompat.getDrawable(context, iconRes)?.mutate()
    drawable?.setBounds(0, 0, sizePx, sizePx)
    textView.setCompoundDrawablesRelative(drawable, null, null, null)
    val tint = ContextCompat.getColor(context, tintRes)
    TextViewCompat.setCompoundDrawableTintList(textView, ColorStateList.valueOf(tint))
}

internal fun dpToPx(
    context: Context,
    dp: Int,
): Int = (dp * context.resources.displayMetrics.density + HALF_PIXEL).toInt()

private const val HALF_PIXEL = 0.5f
