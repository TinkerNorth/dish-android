// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.onboarding

import android.os.Bundle
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivityHelpBinding
import com.tinkernorth.dish.databinding.HelpFaqRowBinding
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.animationsDisabled
import com.tinkernorth.dish.ui.common.setupDishToolbar
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class HelpActivity : BaseGamepadHostActivity() {
    private lateinit var binding: ActivityHelpBinding
    private val nav by lazy { DishNavigator(this) }
    private val expandedFaqIds = LinkedHashSet<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getIntArray(KEY_EXPANDED_FAQS)?.forEach { expandedFaqIds += it }
        binding = setScaffoldContent(ActivityHelpBinding::inflate)
        setupDishToolbar(binding.toolbar)

        bindRunSetupCard()
        bindSectionLabels()
        bindFaqRows()
        bindLinkCards()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putIntArray(KEY_EXPANDED_FAQS, expandedFaqIds.toIntArray())
    }

    private fun bindRunSetupCard() {
        if (isTelevision()) {
            binding.cardRunSetup.isVisible = false
            return
        }
        binding.cardRowRunSetup.cardRowIcon.setImageResource(R.drawable.ic_route)
        binding.cardRowRunSetup.cardRowTitle.setText(R.string.help_run_setup_title)
        binding.cardRowRunSetup.cardRowSubtitle.setText(R.string.help_run_setup_body)
        binding.cardRunSetup.setOnClickListener { nav.toSetupInput(fromSettings = true) }
    }

    private fun bindSectionLabels() {
        binding.sectionConcepts.labelSection.setText(R.string.help_section_concepts)
        binding.sectionPerformance.labelSection.setText(R.string.help_section_performance)
        binding.sectionTrouble.labelSection.setText(R.string.help_section_troubleshooting)
        binding.sectionAbout.labelSection.setText(R.string.help_section_about)
    }

    private fun bindFaqRows() {
        bindFaq(binding.faqWhatIsDish, R.string.help_q_what_is_dish, R.string.help_a_what_is_dish)
        bindFaq(binding.faqWhatIsSatellite, R.string.help_q_what_is_satellite, R.string.help_a_what_is_satellite)
        bindFaq(binding.faqLanVsBluetooth, R.string.help_q_lan_vs_bluetooth, R.string.help_a_lan_vs_bluetooth)
        bindFaq(binding.faqControllerModes, R.string.help_q_controller_modes, R.string.help_a_controller_modes)
        bindFaq(binding.faqMotionTouchpad, R.string.help_q_motion_touchpad, R.string.help_a_motion_touchpad)

        bindFaq(binding.faqBestSetup, R.string.help_q_best_setup, R.string.help_a_best_setup)
        bindFaq(binding.faqWhyLanLower, R.string.help_q_why_lan_lower, R.string.help_a_why_lan_lower)
        bindFaq(binding.faqWiredBetter, R.string.help_q_wired_better, R.string.help_a_wired_better)

        bindFaq(binding.faqNoSatellites, R.string.help_q_no_satellites, R.string.help_a_no_satellites)
        bindFaq(binding.faqPinRejected, R.string.help_q_pin_rejected, R.string.help_a_pin_rejected)
        bindFaq(binding.faqDisconnects, R.string.help_q_disconnects, R.string.help_a_disconnects)
        bindFaq(binding.faqNoMotion, R.string.help_q_no_motion, R.string.help_a_no_motion)
        bindFaq(binding.faqBatteryDrain, R.string.help_q_battery_drain, R.string.help_a_battery_drain)

        bindFaq(binding.faqOpenSource, R.string.help_q_open_source, R.string.help_a_open_source)
        bindFaq(binding.faqPrivacy, R.string.help_q_privacy, R.string.help_a_privacy)
    }

    private fun bindFaq(
        row: HelpFaqRowBinding,
        @StringRes question: Int,
        @StringRes answer: Int,
    ) {
        row.faqQuestion.setText(question)
        row.faqAnswer.setText(answer)
        val expanded = question in expandedFaqIds
        row.faqAnswer.isVisible = expanded
        row.faqChevron.rotation = if (expanded) CHEVRON_EXPANDED_DEG else 0f
        row.faqRowRoot.setOnClickListener { toggleFaq(row, question) }
    }

    private fun toggleFaq(
        row: HelpFaqRowBinding,
        @StringRes question: Int,
    ) {
        val expanding = !row.faqAnswer.isVisible
        if (expanding) expandedFaqIds += question else expandedFaqIds -= question
        row.faqAnswer.isVisible = expanding
        val rotation = if (expanding) CHEVRON_EXPANDED_DEG else 0f
        row.faqChevron.animate().cancel()
        if (animationsDisabled()) {
            row.faqChevron.rotation = rotation
        } else {
            val duration = resources.getInteger(R.integer.motion_duration_medium).toLong() / 2L
            row.faqChevron
                .animate()
                .rotation(rotation)
                .setDuration(duration)
                .start()
        }
    }

    private fun bindLinkCards() {
        binding.cardRowHelpPrivacy.cardRowIcon.setImageResource(R.drawable.ic_shield)
        binding.cardRowHelpPrivacy.cardRowTitle.setText(R.string.help_view_privacy_policy)
        binding.cardRowHelpPrivacy.cardRowSubtitle.text = hostLabel(getString(R.string.url_privacy_policy))
        binding.cardHelpPrivacy.setOnClickListener {
            openExternalUrl(getString(R.string.url_privacy_policy), getString(R.string.help_view_privacy_policy))
        }

        binding.cardRowHelpGithub.cardRowIcon.setImageResource(R.drawable.ic_open_in_new)
        binding.cardRowHelpGithub.cardRowTitle.setText(R.string.help_view_github)
        binding.cardRowHelpGithub.cardRowSubtitle.text = hostLabel(getString(R.string.url_github))
        binding.cardHelpGithub.setOnClickListener {
            openExternalUrl(getString(R.string.url_github), getString(R.string.help_view_github))
        }
    }

    private companion object {
        const val KEY_EXPANDED_FAQS = "help_expanded_faqs"
        const val CHEVRON_EXPANDED_DEG = 180f
    }
}
