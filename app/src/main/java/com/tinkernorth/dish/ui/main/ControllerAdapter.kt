// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.graphics.drawable.Animatable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.databinding.ItemControllerBinding
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.ui.common.CardMetrics
import com.tinkernorth.dish.ui.common.bindCompoundIcon
import com.tinkernorth.dish.ui.common.bindCompoundMark
import com.tinkernorth.dish.ui.common.bindStatusBand
import com.tinkernorth.dish.ui.common.bindStatusMark
import com.tinkernorth.dish.ui.common.cardMetricsFor
import com.tinkernorth.dish.ui.common.dpToPx
import com.tinkernorth.dish.ui.common.statusWordsColorRes

interface SlotActionListener {
    fun onConfigure(slotId: String)

    fun onOpenGamepad(slotId: String)

    fun onOpenTouchpad(slotId: String)

    fun onSwitchToDirect(slotId: String)

    fun onCheckButtons(
        slotId: String,
        deviceName: String,
    )

    fun onRetryBind(slotId: String)
}

class ControllerAdapter(
    private val listener: SlotActionListener,
) : ListAdapter<ControllerRow, ControllerAdapter.VH>(ControllerRowDiff()) {
    fun submitSlots(
        slots: List<ControllerSlot>,
        connections: List<ConnectionSummary>,
        motionCapabilities: Map<String, SlotCapabilities> = emptyMap(),
        pointerBySlot: Map<String, PointerSlotUi> = emptyMap(),
        pathCards: Map<String, PathCard> = emptyMap(),
        inputRates: Map<String, SlotInputRates> = emptyMap(),
        screenPeakHz: Int = 0,
        hostCompat: Map<String, DishProtocolCompat> = emptyMap(),
        slotAssignments: Map<String, SlotAssignment> = emptyMap(),
    ) {
        submitList(
            slots.map { slot ->
                ControllerRow(
                    slot = slot,
                    connections = connections,
                    motionCap = motionCapabilities[slot.id] ?: SlotCapabilities.NONE,
                    pointer = pointerBySlot[slot.id],
                    pathCard = pathCards[slot.id],
                    inputRates = inputRates[slot.id],
                    screenPeakHz = screenPeakHz,
                    hostCompat = slot.boundConnectionId?.let { hostCompat[it] } ?: DishProtocolCompat.UNKNOWN,
                    slotAssignment = slotAssignments[slot.id],
                )
            },
        )
    }

    inner class VH(
        private val b: ItemControllerBinding,
    ) : RecyclerView.ViewHolder(b.root) {
        private val ctx: Context get() = b.root.context

        fun bind(row: ControllerRow) {
            val model = mapControllerCard(row)
            val metrics = cardMetricsFor(ctx.resources.configuration.fontScale)
            applyMetrics(metrics)
            bindHeader(model)
            bindStatus(model, metrics)
            bindSendsTo(model.sendsTo)
            bindEmulateAs(model.emulateAs)
            bindRates(model.rates)
            bindActions(model, metrics)
            b.cardController.setOnClickListener { listener.onConfigure(model.slotId) }
        }

        private fun applyMetrics(metrics: CardMetrics) {
            b.cardController.minimumHeight = dpToPx(ctx, metrics.controllerHeightDp)
            b.glyphTile.isVisible = metrics.showTile
            b.tvStatusWords.maxLines = metrics.statusMaxLines
            applyFactRowLayout(b.factSendsToRow, b.tvSendsToLabel, b.tvSendsToValue, metrics.factsVertical)
            applyFactRowLayout(b.factEmulateRow, b.tvEmulateLabel, b.tvEmulateValue, metrics.factsVertical)
            applyFactRowLayout(b.factRatesRow, b.tvRatesLabel, b.ratesValueGroup, metrics.factsVertical)
            b.actionBar.orientation = if (metrics.stackControllerBar) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            applyPrimaryButtonLayout(b.btnPrimaryFilled, metrics.stackControllerBar)
            applyPrimaryButtonLayout(b.btnPrimaryTonal, metrics.stackControllerBar)
        }

        private fun applyFactRowLayout(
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
                topMargin = if (vertical) dpToPx(ctx, STACKED_FACT_TOP_DP) else 0
            }
        }

        private fun applyPrimaryButtonLayout(
            button: MaterialButton,
            stacked: Boolean,
        ) {
            button.updateLayoutParams<LinearLayout.LayoutParams> {
                width = if (stacked) ViewGroup.LayoutParams.MATCH_PARENT else 0
                weight = if (stacked) 0f else 1f
            }
        }

        private fun bindHeader(model: ControllerCardDisplay) {
            b.ivControllerIcon.setImageResource(model.tileIconRes)
            b.tvControllerName.text = model.name
            b.tvConnectionDetail.setText(model.connectionRes)
            bindBattery(model.battery)
        }

        private fun bindBattery(battery: ControllerBatteryDisplay?) {
            val visible = battery != null
            b.ivBattery.isVisible = visible
            b.tvBattery.isVisible = visible
            if (battery == null) return

            b.ivBattery.setImageResource(battery.iconRes)
            (b.ivBattery.drawable as? Animatable)?.start()

            val text =
                when {
                    battery.showFullText -> ctx.getString(R.string.card_battery_full)
                    battery.percent != null -> ctx.getString(R.string.battery_percent, battery.percent)
                    else -> ctx.getString(R.string.battery_unknown_level)
                }
            b.tvBattery.text = text
            val colorRes = if (battery.isLow) R.color.colorWarning else R.color.colorMuted
            b.tvBattery.setTextColor(ctx.getColor(colorRes))
            val spokenLevel =
                battery.percent?.let { ctx.getString(R.string.battery_percent, it) }
                    ?: ctx.getString(R.string.battery_desc_level_unknown)
            b.tvBattery.contentDescription =
                ctx.getString(R.string.battery_desc, spokenLevel, ctx.getString(battery.spokenStateRes))
        }

        private fun bindStatus(
            model: ControllerCardDisplay,
            metrics: CardMetrics,
        ) {
            val status = model.status
            bindStatusBand(b.statusBand, status.tone, status.banded)
            bindStatusMark(b.ivStatusMark, b.pbStatusSpinner, status.mark, status.tone)
            b.tvStatusWords.text = resolveCardText(ctx, status.text)
            b.tvStatusWords.setTextColor(ctx.getColor(statusWordsColorRes(status.tone, status.banded)))

            val fix = status.fix
            val showInline = fix != null && !metrics.stackControllerFix
            val showStacked = fix != null && metrics.stackControllerFix
            b.btnStatusFixInline.isVisible = showInline
            b.btnStatusFixStacked.isVisible = showStacked
            if (fix != null) {
                val targetButton = if (showStacked) b.btnStatusFixStacked else b.btnStatusFixInline
                bindFixButton(targetButton, fix, model)
            }
        }

        private fun bindFixButton(
            button: MaterialButton,
            fix: ControllerFixDisplay,
            model: ControllerCardDisplay,
        ) {
            button.setText(fix.labelRes)
            button.contentDescription =
                ctx.getString(R.string.card_a11y_for_target, ctx.getString(fix.labelRes), model.name)
            button.setOnClickListener { dispatchFix(fix.target, model) }
        }

        private fun bindSendsTo(sendsTo: SendsToDisplay) {
            val markSize = ctx.resources.getDimensionPixelSize(R.dimen.card_fact_mark_size)
            bindCompoundMark(b.tvSendsToValue, sendsTo.mark, sendsTo.tone, markSize)
            val prefixText = sendsTo.prefix?.let { resolveCardText(ctx, it) }
            b.tvSendsToValue.text =
                when {
                    prefixText != null && sendsTo.hostName != null ->
                        ctx.getString(R.string.card_prefix_and_name, prefixText, sendsTo.hostName)
                    prefixText != null -> prefixText
                    else -> sendsTo.hostName.orEmpty()
                }
            val colorRes = if (sendsTo.muted) R.color.colorMuted else R.color.colorOnSurface
            b.tvSendsToValue.setTextColor(ctx.getColor(colorRes))
        }

        private fun bindEmulateAs(emulateAs: EmulateAsDisplay) {
            when (emulateAs) {
                EmulateAsDisplay.NotSet -> {
                    b.tvEmulateValue.setText(R.string.card_value_not_set)
                    b.tvEmulateValue.setTextColor(ctx.getColor(R.color.colorMuted))
                }
                is EmulateAsDisplay.ResourceLabel -> {
                    b.tvEmulateValue.setText(emulateAs.resId)
                    b.tvEmulateValue.setTextColor(ctx.getColor(R.color.colorOnSurface))
                }
                is EmulateAsDisplay.RawLabel -> {
                    b.tvEmulateValue.text = emulateAs.text
                    b.tvEmulateValue.setTextColor(ctx.getColor(R.color.colorOnSurface))
                }
            }
        }

        private fun bindRates(rates: RatesDisplay) {
            val iconSize = ctx.resources.getDimensionPixelSize(R.dimen.card_rate_icon_size)
            when (rates) {
                is RatesDisplay.Empty -> {
                    b.tvRatesEmpty.isVisible = true
                    b.tvRatesEmpty.setText(rates.labelRes)
                    b.tvRateInput.isVisible = false
                    b.tvRateMotion.isVisible = false
                }
                is RatesDisplay.Active -> {
                    b.tvRatesEmpty.isVisible = false
                    b.tvRateInput.isVisible = true
                    bindCompoundIcon(b.tvRateInput, R.drawable.ic_gamepad, R.color.colorMuted, iconSize)
                    val inputText = rateValueText(ctx, rates.input)
                    b.tvRateInput.text = inputText
                    b.tvRateInput.contentDescription = ctx.getString(R.string.card_a11y_rates_input, inputText)

                    val motion = rates.motion
                    b.tvRateMotion.isVisible = motion != null
                    if (motion != null) {
                        bindCompoundIcon(b.tvRateMotion, R.drawable.ic_motion, R.color.colorMuted, iconSize)
                        val motionText = rateValueText(ctx, motion)
                        b.tvRateMotion.text = motionText
                        b.tvRateMotion.contentDescription = ctx.getString(R.string.card_a11y_rates_motion, motionText)
                    }
                }
            }
        }

        private fun bindActions(
            model: ControllerCardDisplay,
            metrics: CardMetrics,
        ) {
            val bar = model.actionBar
            val filled = bar.emphasis == CardButtonEmphasis.FILLED
            b.btnPrimaryFilled.isVisible = filled
            b.btnPrimaryTonal.isVisible = !filled
            val primaryButton = if (filled) b.btnPrimaryFilled else b.btnPrimaryTonal
            primaryButton.setText(bar.primaryLabelRes)
            if (bar.primaryIconRes != null) primaryButton.setIconResource(bar.primaryIconRes) else primaryButton.icon = null
            primaryButton.contentDescription =
                ctx.getString(R.string.card_a11y_for_target, ctx.getString(bar.primaryLabelRes), model.name)
            primaryButton.setOnClickListener { dispatchPrimary(bar.primaryTarget, model.slotId) }

            val showIcon = bar.showConfigureIcon && !metrics.stackControllerBar
            val showStacked = bar.showConfigureIcon && metrics.stackControllerBar
            b.btnConfigureIcon.isVisible = showIcon
            b.btnConfigureStacked.isVisible = showStacked
            val configDesc =
                ctx.getString(
                    R.string.card_a11y_for_target,
                    ctx.getString(R.string.binding_action_configure),
                    model.name,
                )
            b.btnConfigureIcon.contentDescription = configDesc
            b.btnConfigureStacked.contentDescription = configDesc
            b.btnConfigureIcon.setOnClickListener { listener.onConfigure(model.slotId) }
            b.btnConfigureStacked.setOnClickListener { listener.onConfigure(model.slotId) }
        }

        private fun dispatchFix(
            target: ControllerFixTarget,
            model: ControllerCardDisplay,
        ) {
            when (target) {
                ControllerFixTarget.USE_DIRECT -> listener.onSwitchToDirect(model.slotId)
                ControllerFixTarget.CHECK_BUTTONS -> listener.onCheckButtons(model.slotId, model.name)
                ControllerFixTarget.OPEN_CONFIG -> listener.onConfigure(model.slotId)
            }
        }

        private fun dispatchPrimary(
            target: ControllerPrimaryTarget,
            slotId: String,
        ) {
            when (target) {
                ControllerPrimaryTarget.OPEN_CONFIG -> listener.onConfigure(slotId)
                ControllerPrimaryTarget.RETRY_BIND -> listener.onRetryBind(slotId)
                ControllerPrimaryTarget.OPEN_GAMEPAD -> listener.onOpenGamepad(slotId)
                ControllerPrimaryTarget.OPEN_TOUCHPAD -> listener.onOpenTouchpad(slotId)
            }
        }
    }

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): VH = VH(ItemControllerBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(
        holder: VH,
        position: Int,
    ) = holder.bind(getItem(position))
}

private fun rateValueText(
    ctx: Context,
    value: RateValueDisplay,
): String =
    when (value) {
        is RateValueDisplay.Measured -> ctx.getString(R.string.binding_rate_hz, value.hz)
        is RateValueDisplay.Peak -> ctx.getString(R.string.binding_rate_hz_peak, value.hz)
        RateValueDisplay.Pending -> ctx.getString(R.string.binding_rate_pending)
    }

private class ControllerRowDiff : DiffUtil.ItemCallback<ControllerRow>() {
    override fun areItemsTheSame(
        o: ControllerRow,
        n: ControllerRow,
    ) = o.slot.id == n.slot.id

    override fun areContentsTheSame(
        o: ControllerRow,
        n: ControllerRow,
    ) = o == n
}

private const val STACKED_FACT_TOP_DP = 2
