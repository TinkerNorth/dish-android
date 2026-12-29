// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.OverlayLinkGuardBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Pure `Context` + ViewBinding binder for the link-guard scrim shared by all input overlays.
 * Zero Activity parameter coupling (passes Rule N4).
 */
internal class OverlayLinkGuardBinder(
    private val context: Context,
    private val scope: CoroutineScope,
    private val binding: OverlayLinkGuardBinding,
    private val reconnectAction: () -> Unit,
    private val closeAction: () -> Unit,
) {
    private var closeJob: Job? = null

    suspend fun renderAfterGrace(ui: OverlayGuardUi) {
        if (guardWaitsOutBlip(ui.kind)) delay(BaseInputOverlayActivity.LINK_GUARD_GRACE_MS)
        render(ui)
    }

    private fun render(ui: OverlayGuardUi) {
        if (!ui.autoClose) {
            closeJob?.cancel()
            closeJob = null
        }
        binding.root.visibility = if (ui.kind == GuardKind.NONE) View.GONE else View.VISIBLE
        if (ui.kind == GuardKind.NONE) return
        paintHeader(ui)
        paintActions(ui)
        binding.pbGuardSpinner.visibility = if (ui.kind == GuardKind.RECONNECTING) View.VISIBLE else View.GONE
        val graceSec = ui.countdownSec
        if (graceSec != null) {
            binding.guardCountdownRow.visibility = View.VISIBLE
            binding.tvGuardCountdown.text = String.format(Locale.getDefault(), "%d", graceSec)
        } else if (!ui.autoClose) {
            binding.guardCountdownRow.visibility = View.GONE
        }
        if (ui.autoClose && closeJob == null) {
            closeJob = scope.launch { countDownAndClose() }
        }
    }

    private suspend fun countDownAndClose() {
        var left = BaseInputOverlayActivity.GUARD_AUTO_CLOSE_SEC
        binding.guardCountdownRow.visibility = View.VISIBLE
        while (left > 0) {
            binding.tvGuardCountdown.text = String.format(Locale.getDefault(), "%d", left)
            delay(GUARD_TICK_MS)
            left--
        }
        closeAction()
    }

    private fun paintHeader(ui: OverlayGuardUi) {
        val copy = guardCopy(ui)
        binding.ivGuardIcon.setImageResource(copy.iconRes)
        binding.ivGuardIcon.imageTintList = ColorStateList.valueOf(context.getColor(copy.colorRes))
        binding.tvGuardTitle.setText(copy.titleRes)
        val arg = copy.detailArg
        binding.tvGuardDetail.text = if (arg == null) context.getString(copy.detailRes) else context.getString(copy.detailRes, arg)
    }

    private fun paintActions(ui: OverlayGuardUi) {
        if (ui.showReconnect) {
            binding.btnGuardPrimary.visibility = View.VISIBLE
            binding.btnGuardPrimary.setIconResource(R.drawable.ic_refresh)
            binding.btnGuardPrimary.setText(R.string.binding_edge_action_reconnect)
            binding.btnGuardPrimary.setOnClickListener { reconnectAction() }
        } else if (ui.autoClose) {
            binding.btnGuardPrimary.visibility = View.VISIBLE
            binding.btnGuardPrimary.setIconResource(R.drawable.ic_link_off)
            binding.btnGuardPrimary.setText(R.string.action_close)
            binding.btnGuardPrimary.setOnClickListener { closeAction() }
        } else {
            binding.btnGuardPrimary.visibility = View.GONE
        }
        binding.btnGuardSecondary.visibility = if (ui.autoClose) View.GONE else View.VISIBLE
        binding.btnGuardSecondary.setText(R.string.action_close)
        binding.btnGuardSecondary.setOnClickListener { closeAction() }
    }

    private companion object {
        const val GUARD_TICK_MS = 1000L
    }
}

internal fun formatOverlayRateReadout(
    context: Context,
    readout: RateReadout,
): String {
    val touchPart = context.getString(R.string.overlay_rate_touch, rateValueText(context, readout.touch))
    val motion = readout.motion ?: return touchPart
    return context.getString(
        R.string.binding_func_value,
        touchPart,
        context.getString(R.string.overlay_rate_motion, rateValueText(context, motion)),
    )
}

private fun rateValueText(
    context: Context,
    reading: RateReading,
): String =
    when (reading) {
        RateReading.Off -> context.getString(R.string.binding_state_off)
        RateReading.Pending -> context.getString(R.string.binding_rate_pending)
        is RateReading.LiveHz -> context.getString(R.string.binding_rate_hz, reading.hz)
        is RateReading.PeakHz -> context.getString(R.string.binding_rate_hz_peak, reading.hz)
    }
