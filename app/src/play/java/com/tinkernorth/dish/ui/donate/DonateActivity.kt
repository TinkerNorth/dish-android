// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.donate

import android.os.Bundle
import androidx.activity.viewModels
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.ChipGroup
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivityDonateBinding
import com.tinkernorth.dish.databinding.DonateTierButtonBinding
import com.tinkernorth.dish.databinding.DonateTierButtonCurrentBinding
import com.tinkernorth.dish.source.billing.BillingAvailability
import com.tinkernorth.dish.source.billing.SUBSCRIPTION_PRODUCT_ID
import com.tinkernorth.dish.source.billing.Tier
import com.tinkernorth.dish.source.billing.TipJarNotice
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.setupDishToolbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class DonateActivity : BaseGamepadHostActivity() {
    private val viewModel: DonateViewModel by viewModels()
    private var binding: ActivityDonateBinding? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val views = setScaffoldContent(ActivityDonateBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)
        bindWhy(views)
        views.supporterCard.manageSubscription.setOnClickListener {
            openExternalUrl(getString(R.string.url_play_subscriptions, SUBSCRIPTION_PRODUCT_ID, packageName))
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.ui.collect(::render)
            }
        }
    }

    override fun onDestroy() {
        binding = null
        super.onDestroy()
    }

    private fun render(ui: DonateUiState) {
        val views = binding ?: return
        views.donateStatus.isVisible = ui.availability != BillingAvailability.READY
        views.donateStatus.setText(
            if (ui.availability == BillingAvailability.UNAVAILABLE) R.string.donate_unavailable else R.string.donate_loading,
        )
        renderTiers(views.tipTiers, ui.tips, null, Tier::formattedPrice)
        renderTiers(views.planTiers, ui.plans, ui.supporterPlan?.basePlanId, ::monthly)
        views.monthlyBody.setText(if (ui.supporterActive) R.string.donate_monthly_switch else R.string.donate_monthly_body)
        views.supporterCard.root.isVisible = ui.supporterActive
        views.supporterCard.supporterPlan.text =
            ui.supporterPlan?.let { getString(R.string.donate_supporter_plan, monthly(it)) }
                ?: getString(R.string.donate_supporter_plan_unknown)
        ui.notice?.let(::showNotice)
    }

    private fun monthly(tier: Tier): String = getString(R.string.donate_per_month, tier.formattedPrice)

    private fun renderTiers(
        group: ChipGroup,
        tiers: List<Tier>,
        currentPlanId: String?,
        label: (Tier) -> String,
    ) {
        val key = tiers to currentPlanId
        if (group.tag == key) return
        group.tag = key
        while (group.childCount > tiers.size) {
            group.removeViewAt(group.childCount - 1)
        }
        tiers.forEachIndexed { index, tier ->
            val isCurrent = currentPlanId != null && tier.basePlanId == currentPlanId
            val desiredKind = if (isCurrent) TIER_KIND_CURRENT else TIER_KIND_ACTION
            val existing = if (index < group.childCount) group.getChildAt(index) else null
            val button =
                if (existing != null && existing.tag == desiredKind) {
                    existing as com.google.android.material.button.MaterialButton
                } else {
                    val inflated =
                        if (isCurrent) {
                            DonateTierButtonCurrentBinding.inflate(layoutInflater, group, false).root
                        } else {
                            DonateTierButtonBinding.inflate(layoutInflater, group, false).root
                        }
                    inflated.tag = desiredKind
                    if (existing != null) group.removeViewAt(index)
                    group.addView(inflated, index)
                    inflated
                }
            if (isCurrent) {
                button.text = getString(R.string.donate_plan_current, label(tier))
                button.setOnClickListener(null)
            } else {
                button.text = label(tier)
                button.setOnClickListener { buy(tier) }
            }
        }
    }

    private fun buy(tier: Tier) {
        if (!viewModel.buy(this, tier)) notifications.warn(getString(R.string.donate_error))
    }

    private fun showNotice(notice: TipJarNotice) {
        when (notice) {
            TipJarNotice.PaymentPending -> notifications.info(getString(R.string.donate_pending))
            TipJarNotice.ThankedForTip -> notifications.success(getString(R.string.donate_thanks_tip))
            TipJarNotice.ThankedForMonthly -> notifications.success(getString(R.string.donate_thanks_monthly))
            is TipJarNotice.Failed ->
                notifications.warn(getString(R.string.donate_error), getString(R.string.donate_error_code, notice.responseCode))
        }
        viewModel.noticeShown()
    }

    private fun bindWhy(views: ActivityDonateBinding) {
        views.whyHosting.donateWhyText.setText(R.string.donate_why_hosting)
        views.whySigning.donateWhyText.setText(R.string.donate_why_signing)
        views.whyPlay.donateWhyText.setText(R.string.donate_why_play)
        views.whyTime.donateWhyText.setText(R.string.donate_why_time)
    }

    private companion object {
        const val TIER_KIND_CURRENT = "current"
        const val TIER_KIND_ACTION = "action"
    }
}
