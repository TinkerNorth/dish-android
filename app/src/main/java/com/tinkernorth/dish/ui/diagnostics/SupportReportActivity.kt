// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import android.content.ActivityNotFoundException
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ReportCategory
import com.tinkernorth.dish.databinding.ActivitySupportReportBinding
import com.tinkernorth.dish.databinding.DialogReportPreviewBinding
import com.tinkernorth.dish.databinding.ReportControllerChipBinding
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setupDishToolbar
import dagger.hilt.android.AndroidEntryPoint

// Report a problem / Ask a question. The person's choices live in the views; the view model
// prepares the file from them on Preview and on Continue.
@AndroidEntryPoint
class SupportReportActivity : BaseGamepadHostActivity() {
    private val viewModel: SupportReportViewModel by viewModels()
    private var binding: ActivitySupportReportBinding? = null

    private var renderedSlots: List<String> = emptyList()
    private val controllerChips = mutableListOf<Chip>()
    private var defaultApplied = false
    private var previewDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val views = setScaffoldContent(ActivitySupportReportBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)
        val start = viewModel.uiState.value.startCategory
        views.toolbar.setTitle(if (start == ReportCategory.QUESTION) R.string.report_question else R.string.report_problem)
        views.sectionCategory.labelSection.setText(R.string.report_category_heading)
        views.sectionController.labelSection.setText(R.string.report_controller_heading)
        views.sectionHolds.labelSection.setText(R.string.report_holds_heading)
        views.tvReportHolds.text = holdsText()
        if (savedInstanceState == null) start?.let { views.chipGroupCategory.check(chipFor(views, it)) }
        views.btnReportPreview.setOnClickListener { viewModel.preview(draft(views)) }
        views.btnReportContinue.setOnClickListener { viewModel.send(draft(views)) }
        observeWhileStarted(viewModel.uiState, ::render)
        observeWhileStarted(viewModel.events, ::onEvent)
    }

    private fun render(state: SupportReportViewModel.UiState) {
        val views = binding ?: return
        renderControllers(views, state)
        views.tvReportPreparing.visibility = if (state.preparing) View.VISIBLE else View.GONE
        views.btnReportPreview.isEnabled = !state.preparing
        views.btnReportContinue.isEnabled = !state.preparing
    }

    private fun renderControllers(
        views: ActivitySupportReportBinding,
        state: SupportReportViewModel.UiState,
    ) {
        val slots = state.controllers.map { it.slotId }
        if (slots != renderedSlots) {
            val picked = pickedSlot(views)
            val group = views.chipGroupControllers
            controllerChips.forEach(group::removeView)
            controllerChips.clear()
            state.controllers.forEach { choice ->
                val chip = controllerChip(views, choice)
                controllerChips += chip
                group.addView(chip)
            }
            renderedSlots = slots
            picked?.let { checkSlot(views, it) }
        }
        val first = state.defaultSlotId
        if (!defaultApplied && first != null) {
            checkSlot(views, first)
            defaultApplied = true
        }
    }

    private fun controllerChip(
        views: ActivitySupportReportBinding,
        choice: ReportControllerChoice,
    ): Chip {
        val chip = ReportControllerChipBinding.inflate(layoutInflater, views.chipGroupControllers, false).root
        chip.id = View.generateViewId()
        chip.tag = choice.slotId
        chip.text = choice.name
        return chip
    }

    private fun checkSlot(
        views: ActivitySupportReportBinding,
        slotId: String,
    ) {
        val chip = views.chipGroupControllers.findViewWithTag<Chip>(slotId) ?: return
        views.chipGroupControllers.check(chip.id)
    }

    private fun pickedSlot(views: ActivitySupportReportBinding): String? {
        val checked = views.chipGroupControllers.checkedChipId
        return views.chipGroupControllers.findViewById<Chip>(checked)?.tag as? String
    }

    private fun draft(views: ActivitySupportReportBinding): ReportDraft =
        ReportDraft(
            category = reportCategoryOrOther(pickedCategory(views)),
            text =
                views.etReportText.text
                    ?.toString()
                    .orEmpty(),
            slotId = pickedSlot(views),
        )

    private fun pickedCategory(views: ActivitySupportReportBinding): ReportCategory? {
        val checked = views.chipGroupCategory.checkedChipId
        return categoryChips(views).firstOrNull { (chip, _) -> chip == checked }?.second
    }

    private fun chipFor(
        views: ActivitySupportReportBinding,
        category: ReportCategory,
    ): Int = categoryChips(views).first { it.second == category }.first

    private fun categoryChips(views: ActivitySupportReportBinding): List<Pair<Int, ReportCategory>> =
        listOf(
            views.chipNotRecognised.id to ReportCategory.NOT_RECOGNISED,
            views.chipNoFeedback.id to ReportCategory.NO_FEEDBACK,
            views.chipConnection.id to ReportCategory.CONNECTION,
            views.chipAudio.id to ReportCategory.AUDIO,
            views.chipOther.id to ReportCategory.OTHER,
            views.chipQuestion.id to ReportCategory.QUESTION,
        )

    private fun holdsText(): String = HOLDS.joinToString("\n") { item -> getString(R.string.report_bullet, getString(item)) }

    private fun onEvent(event: SupportReportViewModel.Event) {
        when (event) {
            is SupportReportViewModel.Event.Preview -> showPreview(event.text)
            is SupportReportViewModel.Event.MailReady -> sendMail(event)
            SupportReportViewModel.Event.Failed -> Toast.makeText(this, R.string.diagnostics_email_failed, Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        previewDialog?.dismiss()
        previewDialog = null
        controllerChips.clear()
        binding = null
        super.onDestroy()
    }

    private fun showPreview(text: String) {
        val preview = DialogReportPreviewBinding.inflate(layoutInflater)
        preview.tvReportPreview.text = text
        previewDialog?.dismiss()
        previewDialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.report_preview)
                .setView(preview.root)
                .setPositiveButton(R.string.action_close, null)
                .setOnDismissListener { previewDialog = null }
                .show()
    }

    private fun sendMail(ready: SupportReportViewModel.Event.MailReady) {
        val report = ready.report
        val uri = FileProvider.getUriForFile(this, "$packageName$DIAGNOSTICS_AUTHORITY_SUFFIX", ready.file)
        val app = appFacts()
        val device = deviceFacts()
        val appLine = getString(R.string.diagnostics_summary_app, app.version, app.flavor, device.model, Build.VERSION.RELEASE.orEmpty())
        val body = reportMailBody(report.draft.text, mailSummary(report.overview, report.world, appLine))
        val subject = reportSubject(report.draft.category, app.version, device.model)
        val send = diagnosticsMailIntent(uri, subject, body)
        val mailPackages = packageManager.queryIntentActivities(mailAppQuery(), 0).map { it.activityInfo.packageName }.toSet()
        val sendHandlers = packageManager.queryIntentActivities(send, 0).map(::sendHandlerOf)
        val launch = mailLaunchFor(sendHandlers, mailPackages)
        try {
            startActivity(diagnosticsChooser(send, getString(R.string.diagnostics_email_chooser), launch))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "no app takes the diagnostics mail", e)
            Toast.makeText(this, R.string.diagnostics_email_no_app, Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        const val TAG = "SupportReportActivity"

        // AndroidManifest.xml's FileProvider authority, after the application id.
        const val DIAGNOSTICS_AUTHORITY_SUFFIX = ".diagnostics"

        val HOLDS =
            listOf(
                R.string.report_holds_words,
                R.string.report_holds_phone,
                R.string.report_holds_controllers,
                R.string.report_holds_capture,
                R.string.report_holds_hosts,
                R.string.report_holds_log,
            )
    }
}
