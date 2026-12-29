// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.TextAppearanceSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.common.bindStatusBand
import com.tinkernorth.dish.ui.common.bindStatusMark
import com.tinkernorth.dish.ui.common.statusToneColorRes
import com.tinkernorth.dish.ui.common.statusWordsColorRes
import com.tinkernorth.dish.ui.main.CardButtonEmphasis
import com.tinkernorth.dish.ui.main.resolveCardText

internal class PcCardViews(
    val root: View,
) {
    val cardConnection: MaterialCardView = root.findViewById(R.id.cardConnection)
    val ivRowGlyph: ImageView = root.findViewById(R.id.ivRowGlyph)
    val tvRowTitle: TextView = root.findViewById(R.id.tvRowTitle)
    val tvRowKind: TextView = root.findViewById(R.id.tvRowKind)
    val tvRowAddress: TextView = root.findViewById(R.id.tvRowAddress)
    val pcStatusBand: View = root.findViewById(R.id.pcStatusBand)
    val ivPcStatusMark: ImageView = root.findViewById(R.id.ivPcStatusMark)
    val pbPcStatusSpinner: ProgressBar = root.findViewById(R.id.pbPcStatusSpinner)
    val tvPcStatusWords: TextView = root.findViewById(R.id.tvPcStatusWords)
    val tvSessionValue: TextView = root.findViewById(R.id.tvSessionValue)
    val tvPointerValue: TextView = root.findViewById(R.id.tvPointerValue)
    val pcActionBar: View = root.findViewById(R.id.pcActionBar)
    val btnPcActionFilled: MaterialButton = root.findViewById(R.id.btnPcActionFilled)
    val btnPcActionTonal: MaterialButton = root.findViewById(R.id.btnPcActionTonal)
}

internal fun inflatePcCardViews(parent: ViewGroup): PcCardViews {
    val inflater = LayoutInflater.from(parent.context)
    return PcCardViews(inflater.inflate(R.layout.row_connection, parent, false))
}

internal interface PcCardListener {
    fun onAction(kind: PcActionKind)

    fun onCardClick() = Unit
}

internal fun PcCardViews.bindPcCard(
    model: PcCardDisplay,
    listener: PcCardListener,
    cardClickable: Boolean = false,
) {
    val ctx = root.context
    bindPcHeader(model)
    bindPcStatus(ctx, model.status)
    bindPcFact(ctx, tvSessionValue, model.session)
    bindPcFact(ctx, tvPointerValue, model.pointer)
    bindPcAction(ctx, model, listener)
    if (cardClickable) {
        cardConnection.isClickable = true
        cardConnection.setOnClickListener { listener.onCardClick() }
    } else {
        cardConnection.setOnClickListener(null)
        cardConnection.isClickable = false
    }
}

private fun PcCardViews.bindPcHeader(model: PcCardDisplay) {
    ivRowGlyph.setImageResource(model.glyphRes)
    tvRowTitle.text = model.name
    tvRowKind.setText(model.kindRes)
    val address = model.address
    tvRowAddress.isVisible = address != null
    if (address != null) {
        tvRowAddress.text = address
    }
}

private fun PcCardViews.bindPcStatus(
    ctx: Context,
    status: PcStatusDisplay,
) {
    bindStatusBand(pcStatusBand, status.tone, status.banded)
    bindStatusMark(ivPcStatusMark, pbPcStatusSpinner, status.mark, status.tone)
    val baseColor = ctx.getColor(statusWordsColorRes(status.tone, status.banded))
    val mutedColor = ctx.getColor(R.color.colorMuted)
    tvPcStatusWords.setTextColor(baseColor)

    val stateWords = status.formatArg?.let { ctx.getString(status.stateRes, it) } ?: ctx.getString(status.stateRes)
    val builder = SpannableStringBuilder(stateWords)
    if (status.latencyMs != null) {
        appendMutedSeparator(builder, mutedColor)
        val start = builder.length
        builder.append(ctx.getString(R.string.pc_status_latency_ms, status.latencyMs))
        builder.setSpan(
            TextAppearanceSpan(ctx, R.style.TextAppearance_Dish_CardMonoDetail),
            start,
            builder.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
    }
    if (status.showUpdateReady) {
        appendMutedSeparator(builder, mutedColor)
        val start = builder.length
        builder.append(ctx.getString(R.string.pc_status_update_ready))
        builder.setSpan(ForegroundColorSpan(mutedColor), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    tvPcStatusWords.text = builder
}

private fun appendMutedSeparator(
    builder: SpannableStringBuilder,
    mutedColor: Int,
) {
    val start = builder.length
    builder.append(STATUS_SEPARATOR)
    builder.setSpan(ForegroundColorSpan(mutedColor), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}

private fun bindPcFact(
    ctx: Context,
    textView: TextView,
    fact: PcFactValue,
) {
    textView.text = fact.rawText ?: fact.text?.let { resolveCardText(ctx, it) }.orEmpty()
    val colorRes = fact.tone?.let(::statusToneColorRes) ?: R.color.colorOnSurface
    textView.setTextColor(ctx.getColor(colorRes))
}

private fun PcCardViews.bindPcAction(
    ctx: Context,
    model: PcCardDisplay,
    listener: PcCardListener,
) {
    val action = model.action
    pcActionBar.isVisible = action != null
    if (action == null) {
        btnPcActionFilled.isVisible = false
        btnPcActionTonal.isVisible = false
        btnPcActionFilled.setOnClickListener(null)
        btnPcActionTonal.setOnClickListener(null)
        return
    }
    val filled = action.emphasis == CardButtonEmphasis.FILLED
    btnPcActionFilled.isVisible = filled
    btnPcActionTonal.isVisible = !filled
    val button = if (filled) btnPcActionFilled else btnPcActionTonal
    button.setText(action.labelRes)
    if (action.iconRes != null) button.setIconResource(action.iconRes) else button.icon = null
    button.isEnabled = action.enabled
    val label = ctx.getString(action.labelRes)
    button.contentDescription =
        if (!action.enabled && action.disabledReasonRes != null) {
            ctx.getString(R.string.pc_action_disabled_desc, label, ctx.getString(action.disabledReasonRes))
        } else {
            ctx.getString(R.string.card_a11y_for_target, label, model.name)
        }
    button.setOnClickListener { dispatchPcAction(action, listener) }
}

private fun dispatchPcAction(
    action: PcActionDisplay,
    listener: PcCardListener,
) {
    if (action.enabled) listener.onAction(action.kind)
}

private const val STATUS_SEPARATOR = " · "
