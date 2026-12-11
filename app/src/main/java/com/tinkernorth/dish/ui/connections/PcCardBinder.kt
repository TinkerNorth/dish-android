// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.TypefaceSpan
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.RowConnectionBinding
import com.tinkernorth.dish.ui.common.CardMetrics
import com.tinkernorth.dish.ui.common.bindStatusBand
import com.tinkernorth.dish.ui.common.bindStatusMark
import com.tinkernorth.dish.ui.common.cardMetricsFor
import com.tinkernorth.dish.ui.common.dpToPx
import com.tinkernorth.dish.ui.common.statusToneColorRes
import com.tinkernorth.dish.ui.common.statusWordsColorRes
import com.tinkernorth.dish.ui.main.CardButtonEmphasis
import com.tinkernorth.dish.ui.main.resolveCardText

internal fun RowConnectionBinding.bindPcCard(
    model: PcCardDisplay,
    onAction: (PcActionKind) -> Unit,
    onCardClick: (() -> Unit)? = null,
) {
    val ctx = root.context
    val metrics = cardMetricsFor(ctx.resources.configuration.fontScale)
    applyPcMetrics(ctx, metrics)
    bindPcHeader(model)
    bindPcStatus(ctx, model.status)
    bindPcFact(ctx, tvSessionValue, model.session)
    bindPcFact(ctx, tvPointerValue, model.pointer)
    bindPcAction(ctx, model, onAction)
    if (onCardClick != null) {
        cardConnection.isClickable = true
        cardConnection.setOnClickListener { onCardClick() }
    } else {
        cardConnection.setOnClickListener(null)
        cardConnection.isClickable = false
    }
}

private fun RowConnectionBinding.applyPcMetrics(
    ctx: Context,
    metrics: CardMetrics,
) {
    cardConnection.minimumHeight = dpToPx(ctx, metrics.pcHeightDp)
    pcGlyphTile.isVisible = metrics.showTile
    tvPcStatusWords.maxLines = metrics.pcStatusMaxLines
    tvSessionValue.maxLines = metrics.sessionMaxLines
    applyPcFactRowLayout(ctx, pcFactSessionRow, tvSessionLabel, tvSessionValue, metrics.factsVertical)
    applyPcFactRowLayout(ctx, pcFactPointerRow, tvPointerLabel, tvPointerValue, metrics.factsVertical)
}

private fun applyPcFactRowLayout(
    ctx: Context,
    row: LinearLayout,
    label: View,
    value: View,
    vertical: Boolean,
) {
    row.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
    val res = ctx.resources
    label.updateLayoutParams<LinearLayout.LayoutParams> {
        width = if (vertical) ViewGroup.LayoutParams.MATCH_PARENT else res.getDimensionPixelSize(R.dimen.binding_label_column_width)
        marginEnd = if (vertical) 0 else res.getDimensionPixelSize(R.dimen.spacing_xl)
    }
    value.updateLayoutParams<LinearLayout.LayoutParams> {
        width = if (vertical) ViewGroup.LayoutParams.MATCH_PARENT else 0
        weight = if (vertical) 0f else 1f
        topMargin = if (vertical) dpToPx(ctx, PC_STACKED_FACT_TOP_DP) else 0
    }
}

private fun RowConnectionBinding.bindPcHeader(model: PcCardDisplay) {
    ivRowGlyph.setImageResource(model.glyphRes)
    tvRowTitle.text = model.name
    tvRowKind.setText(model.kindRes)
    val address = model.address
    tvRowAddressSep.isVisible = address != null
    tvRowAddress.isVisible = address != null
    if (address != null) {
        tvRowAddressSep.text = ADDRESS_SEPARATOR
        tvRowAddress.text = address
    }
}

private fun RowConnectionBinding.bindPcStatus(
    ctx: Context,
    status: PcStatusDisplay,
) {
    bindStatusBand(pcStatusBand, status.tone, status.banded)
    bindStatusMark(ivPcStatusMark, pbPcStatusSpinner, status.mark, status.tone)
    val baseColor = ctx.getColor(statusWordsColorRes(status.tone, status.banded))
    val mutedColor = ctx.getColor(R.color.colorMuted)
    tvPcStatusWords.setTextColor(baseColor)

    val builder = SpannableStringBuilder(ctx.getString(status.stateRes))
    if (status.latencyMs != null) {
        appendMutedSeparator(builder, mutedColor)
        val start = builder.length
        builder.append(ctx.getString(R.string.pc_status_latency_ms, status.latencyMs))
        builder.setSpan(ForegroundColorSpan(mutedColor), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        builder.setSpan(TypefaceSpan("monospace"), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        builder.setSpan(RelativeSizeSpan(MONO_RELATIVE_SIZE), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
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
    builder.append(ADDRESS_SEPARATOR)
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

private fun RowConnectionBinding.bindPcAction(
    ctx: Context,
    model: PcCardDisplay,
    onAction: (PcActionKind) -> Unit,
) {
    val action = model.action
    if (action == null) {
        btnPcActionFilled.isVisible = false
        btnPcActionTonal.isVisible = false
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
    button.setOnClickListener {
        if (action.enabled) onAction(action.kind)
    }
}

private const val ADDRESS_SEPARATOR = " · "
private const val MONO_RELATIVE_SIZE = 0.857f
private const val PC_STACKED_FACT_TOP_DP = 2
