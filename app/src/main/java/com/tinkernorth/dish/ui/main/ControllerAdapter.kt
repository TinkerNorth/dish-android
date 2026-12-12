// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.graphics.drawable.Animatable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.ui.common.CardLayoutTier
import com.tinkernorth.dish.ui.common.bindCompoundIcon
import com.tinkernorth.dish.ui.common.bindCompoundMark
import com.tinkernorth.dish.ui.common.bindStatusBand
import com.tinkernorth.dish.ui.common.bindStatusMark
import com.tinkernorth.dish.ui.common.cardLayoutTierFor
import com.tinkernorth.dish.ui.common.scaledBodyTextDp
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

internal class ControllerCardViews(
    val root: View,
    val reserveFixSlot: Boolean,
    val reserveConfigureSlot: Boolean,
) {
    val cardController: MaterialCardView = root.findViewById(R.id.cardController)
    val ivControllerIcon: ImageView? = root.findViewById(R.id.ivControllerIcon)
    val tvControllerName: TextView = root.findViewById(R.id.tvControllerName)
    val tvConnectionDetail: TextView = root.findViewById(R.id.tvConnectionDetail)
    val ivBattery: ImageView = root.findViewById(R.id.ivBattery)
    val tvBattery: TextView = root.findViewById(R.id.tvBattery)
    val statusBand: View = root.findViewById(R.id.statusBand)
    val ivStatusMark: ImageView = root.findViewById(R.id.ivStatusMark)
    val pbStatusSpinner: ProgressBar = root.findViewById(R.id.pbStatusSpinner)
    val tvStatusWords: TextView = root.findViewById(R.id.tvStatusWords)
    val btnStatusFix: MaterialButton = root.findViewById(R.id.btnStatusFix)
    val tvSendsToValue: TextView = root.findViewById(R.id.tvSendsToValue)
    val tvEmulateValue: TextView = root.findViewById(R.id.tvEmulateValue)
    val tvRatesEmpty: TextView = root.findViewById(R.id.tvRatesEmpty)
    val tvRateInput: TextView = root.findViewById(R.id.tvRateInput)
    val tvRateMotion: TextView = root.findViewById(R.id.tvRateMotion)
    val btnPrimaryFilled: MaterialButton = root.findViewById(R.id.btnPrimaryFilled)
    val btnPrimaryTonal: MaterialButton = root.findViewById(R.id.btnPrimaryTonal)
    val btnConfigure: MaterialButton = root.findViewById(R.id.btnConfigure)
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

    inner class VH internal constructor(
        private val views: ControllerCardViews,
    ) : RecyclerView.ViewHolder(views.root) {
        private val ctx: Context get() = views.root.context

        fun bind(row: ControllerRow) {
            val model = mapControllerCard(row)
            bindHeader(model)
            bindStatus(model)
            bindSendsTo(model.sendsTo)
            bindEmulateAs(model.emulateAs)
            bindRates(model.rates)
            bindActions(model)
            views.cardController.setOnClickListener { listener.onConfigure(model.slotId) }
        }

        private fun bindHeader(model: ControllerCardDisplay) {
            views.ivControllerIcon?.setImageResource(model.tileIconRes)
            views.tvControllerName.text = model.name
            views.tvConnectionDetail.setText(model.connectionRes)
            bindBattery(model.battery)
        }

        private fun bindBattery(battery: ControllerBatteryDisplay?) {
            val visibility = if (battery != null) View.VISIBLE else View.INVISIBLE
            views.ivBattery.visibility = visibility
            views.tvBattery.visibility = visibility
            if (battery == null) return

            views.ivBattery.setImageResource(battery.iconRes)
            (views.ivBattery.drawable as? Animatable)?.start()

            val text =
                when {
                    battery.showFullText -> ctx.getString(R.string.card_battery_full)
                    battery.percent != null -> ctx.getString(R.string.battery_percent, battery.percent)
                    else -> ctx.getString(R.string.battery_unknown_level)
                }
            views.tvBattery.text = text
            val colorRes = if (battery.isLow) R.color.colorWarning else R.color.colorMuted
            views.tvBattery.setTextColor(ctx.getColor(colorRes))
            val spokenLevel =
                battery.percent?.let { ctx.getString(R.string.battery_percent, it) }
                    ?: ctx.getString(R.string.battery_desc_level_unknown)
            views.tvBattery.contentDescription =
                ctx.getString(R.string.battery_desc, spokenLevel, ctx.getString(battery.spokenStateRes))
        }

        private fun bindStatus(model: ControllerCardDisplay) {
            val status = model.status
            bindStatusBand(views.statusBand, status.tone, status.banded)
            bindStatusMark(views.ivStatusMark, views.pbStatusSpinner, status.mark, status.tone)
            views.tvStatusWords.text = resolveCardText(ctx, status.text)
            views.tvStatusWords.setTextColor(ctx.getColor(statusWordsColorRes(status.tone, status.banded)))

            val fix = status.fix
            val hiddenVisibility = if (views.reserveFixSlot) View.INVISIBLE else View.GONE
            views.btnStatusFix.visibility = if (fix != null) View.VISIBLE else hiddenVisibility
            if (fix == null) {
                views.btnStatusFix.setOnClickListener(null)
                return
            }
            views.btnStatusFix.setText(fix.labelRes)
            views.btnStatusFix.contentDescription =
                ctx.getString(R.string.card_a11y_for_target, ctx.getString(fix.labelRes), model.name)
            views.btnStatusFix.setOnClickListener { dispatchFix(fix.target, model) }
        }

        private fun bindSendsTo(sendsTo: SendsToDisplay) {
            val markSize = ctx.resources.getDimensionPixelSize(R.dimen.card_fact_mark_size)
            bindCompoundMark(views.tvSendsToValue, sendsTo.mark, sendsTo.tone, markSize)
            val prefixText = sendsTo.prefix?.let { resolveCardText(ctx, it) }
            views.tvSendsToValue.text =
                when {
                    prefixText != null && sendsTo.hostName != null ->
                        ctx.getString(R.string.card_prefix_and_name, prefixText, sendsTo.hostName)
                    prefixText != null -> prefixText
                    else -> sendsTo.hostName.orEmpty()
                }
            val colorRes = if (sendsTo.muted) R.color.colorMuted else R.color.colorOnSurface
            views.tvSendsToValue.setTextColor(ctx.getColor(colorRes))
        }

        private fun bindEmulateAs(emulateAs: EmulateAsDisplay) {
            when (emulateAs) {
                EmulateAsDisplay.NotSet -> {
                    views.tvEmulateValue.setText(R.string.card_value_not_set)
                    views.tvEmulateValue.setTextColor(ctx.getColor(R.color.colorMuted))
                }
                is EmulateAsDisplay.ResourceLabel -> {
                    views.tvEmulateValue.setText(emulateAs.resId)
                    views.tvEmulateValue.setTextColor(ctx.getColor(R.color.colorOnSurface))
                }
                is EmulateAsDisplay.RawLabel -> {
                    views.tvEmulateValue.text = emulateAs.text
                    views.tvEmulateValue.setTextColor(ctx.getColor(R.color.colorOnSurface))
                }
            }
        }

        private fun bindRates(rates: RatesDisplay) {
            val iconSize = ctx.resources.getDimensionPixelSize(R.dimen.card_rate_icon_size)
            when (rates) {
                is RatesDisplay.Empty -> {
                    views.tvRatesEmpty.isVisible = true
                    views.tvRatesEmpty.setText(rates.labelRes)
                    views.tvRateInput.isVisible = false
                    views.tvRateMotion.isVisible = false
                }
                is RatesDisplay.Active -> {
                    views.tvRatesEmpty.isVisible = false
                    views.tvRateInput.isVisible = true
                    bindCompoundIcon(views.tvRateInput, R.drawable.ic_gamepad, R.color.colorMuted, iconSize)
                    val inputText = rateValueText(ctx, rates.input)
                    views.tvRateInput.text = inputText
                    views.tvRateInput.contentDescription = ctx.getString(R.string.card_a11y_rates_input, inputText)

                    val motion = rates.motion
                    views.tvRateMotion.isVisible = motion != null
                    if (motion != null) {
                        bindCompoundIcon(views.tvRateMotion, R.drawable.ic_motion, R.color.colorMuted, iconSize)
                        val motionText = rateValueText(ctx, motion)
                        views.tvRateMotion.text = motionText
                        views.tvRateMotion.contentDescription = ctx.getString(R.string.card_a11y_rates_motion, motionText)
                    }
                }
            }
        }

        private fun bindActions(model: ControllerCardDisplay) {
            val bar = model.actionBar
            val filled = bar.emphasis == CardButtonEmphasis.FILLED
            views.btnPrimaryFilled.isVisible = filled
            views.btnPrimaryTonal.isVisible = !filled
            val primaryButton = if (filled) views.btnPrimaryFilled else views.btnPrimaryTonal
            primaryButton.setText(bar.primaryLabelRes)
            if (bar.primaryIconRes != null) primaryButton.setIconResource(bar.primaryIconRes) else primaryButton.icon = null
            primaryButton.contentDescription =
                ctx.getString(R.string.card_a11y_for_target, ctx.getString(bar.primaryLabelRes), model.name)
            primaryButton.setOnClickListener { dispatchPrimary(bar.primaryTarget, model.slotId) }

            val hiddenVisibility = if (views.reserveConfigureSlot) View.INVISIBLE else View.GONE
            views.btnConfigure.visibility = if (bar.showConfigureIcon) View.VISIBLE else hiddenVisibility
            views.btnConfigure.contentDescription =
                ctx.getString(
                    R.string.card_a11y_for_target,
                    ctx.getString(R.string.binding_action_configure),
                    model.name,
                )
            views.btnConfigure.setOnClickListener(
                if (bar.showConfigureIcon) View.OnClickListener { listener.onConfigure(model.slotId) } else null,
            )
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
    ): VH = VH(inflateControllerCardViews(parent))

    override fun onBindViewHolder(
        holder: VH,
        position: Int,
    ) = holder.bind(getItem(position))
}

internal fun inflateControllerCardViews(parent: ViewGroup): ControllerCardViews {
    val inflater = LayoutInflater.from(parent.context)
    return when (cardLayoutTierFor(scaledBodyTextDp(parent.resources))) {
        CardLayoutTier.INLINE ->
            ControllerCardViews(
                root = inflater.inflate(R.layout.item_controller, parent, false),
                reserveFixSlot = false,
                reserveConfigureSlot = false,
            )

        CardLayoutTier.STACKED ->
            ControllerCardViews(
                root = inflater.inflate(R.layout.item_controller_stacked, parent, false),
                reserveFixSlot = true,
                reserveConfigureSlot = false,
            )

        CardLayoutTier.TWO_LINE ->
            ControllerCardViews(
                root = inflater.inflate(R.layout.item_controller_large, parent, false),
                reserveFixSlot = true,
                reserveConfigureSlot = true,
            )
    }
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
