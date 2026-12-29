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
    private var binding: ActivityHelpBinding? = null
    private val nav by lazy { DishNavigator(this) }
    private val expandedFaqIds = LinkedHashSet<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getIntArray(KEY_EXPANDED_FAQS)?.forEach { expandedFaqIds += it }
        val views = setScaffoldContent(ActivityHelpBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)

        bindRunSetupCard(views)
        bindSectionLabels(views)
        bindFaqRows(views)
        bindLinkCards(views)
    }

    override fun onDestroy() {
        binding = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putIntArray(KEY_EXPANDED_FAQS, expandedFaqIds.toIntArray())
    }

    private fun bindRunSetupCard(views: ActivityHelpBinding) {
        if (isTelevision()) {
            views.cardRunSetup.isVisible = false
            return
        }
        views.cardRowRunSetup.cardRowIcon.setImageResource(R.drawable.ic_route)
        views.cardRowRunSetup.cardRowTitle.setText(R.string.help_run_setup_title)
        views.cardRowRunSetup.cardRowSubtitle.setText(R.string.help_run_setup_body)
        views.cardRunSetup.setOnClickListener { nav.toSetupInput(fromSettings = true) }
    }

    private fun bindSectionLabels(views: ActivityHelpBinding) {
        views.sectionConcepts.labelSection.setText(R.string.help_section_concepts)
        views.sectionPerformance.labelSection.setText(R.string.help_section_performance)
        views.sectionTrouble.labelSection.setText(R.string.help_section_troubleshooting)
        views.sectionAbout.labelSection.setText(R.string.help_section_about)
    }

    private fun bindFaqRows(views: ActivityHelpBinding) {
        bindFaq(views.faqWhatIsDish, R.string.help_q_what_is_dish, R.string.help_a_what_is_dish)
        bindFaq(views.faqWhatIsSatellite, R.string.help_q_what_is_satellite, R.string.help_a_what_is_satellite)
        bindFaq(views.faqLanVsBluetooth, R.string.help_q_lan_vs_bluetooth, R.string.help_a_lan_vs_bluetooth)
        bindFaq(views.faqControllerModes, R.string.help_q_controller_modes, R.string.help_a_controller_modes)
        bindFaq(views.faqMotionTouchpad, R.string.help_q_motion_touchpad, R.string.help_a_motion_touchpad)

        bindFaq(views.faqBestSetup, R.string.help_q_best_setup, R.string.help_a_best_setup)
        bindFaq(views.faqWhyLanLower, R.string.help_q_why_lan_lower, R.string.help_a_why_lan_lower)
        bindFaq(views.faqWiredBetter, R.string.help_q_wired_better, R.string.help_a_wired_better)

        bindFaq(views.faqNoSatellites, R.string.help_q_no_satellites, R.string.help_a_no_satellites)
        bindFaq(views.faqPinRejected, R.string.help_q_pin_rejected, R.string.help_a_pin_rejected)
        bindFaq(views.faqDisconnects, R.string.help_q_disconnects, R.string.help_a_disconnects)
        bindFaq(views.faqNoMotion, R.string.help_q_no_motion, R.string.help_a_no_motion)
        bindFaq(views.faqBatteryDrain, R.string.help_q_battery_drain, R.string.help_a_battery_drain)

        bindFaq(views.faqOpenSource, R.string.help_q_open_source, R.string.help_a_open_source)
        bindFaq(views.faqPrivacy, R.string.help_q_privacy, R.string.help_a_privacy)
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

    private fun bindLinkCards(views: ActivityHelpBinding) {
        views.cardRowHelpPrivacy.cardRowIcon.setImageResource(R.drawable.ic_shield)
        views.cardRowHelpPrivacy.cardRowTitle.setText(R.string.help_view_privacy_policy)
        views.cardRowHelpPrivacy.cardRowSubtitle.text = hostLabel(getString(R.string.url_privacy_policy))
        views.cardHelpPrivacy.setOnClickListener {
            openExternalUrl(getString(R.string.url_privacy_policy), getString(R.string.help_view_privacy_policy))
        }

        views.cardRowHelpGithub.cardRowIcon.setImageResource(R.drawable.ic_open_in_new)
        views.cardRowHelpGithub.cardRowTitle.setText(R.string.help_view_github)
        views.cardRowHelpGithub.cardRowSubtitle.text = hostLabel(getString(R.string.url_github))
        views.cardHelpGithub.setOnClickListener {
            openExternalUrl(getString(R.string.url_github), getString(R.string.help_view_github))
        }
    }

    private companion object {
        const val KEY_EXPANDED_FAQS = "help_expanded_faqs"
        const val CHEVRON_EXPANDED_DEG = 180f
    }
}
