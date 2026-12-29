// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import android.os.Bundle
import android.view.View
import androidx.activity.viewModels
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivityBindingInspectorBinding
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setupDishToolbar
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class BindingInspectorActivity : BaseGamepadHostActivity() {
    private val viewModel: BindingInspectorViewModel by viewModels()
    private var binding: ActivityBindingInspectorBinding? = null

    override val holdsScreenAwake: Boolean get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val views = setScaffoldContent(ActivityBindingInspectorBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)
        intent.getStringExtra(BindingInspectorViewModel.EXTRA_LABEL)?.let { views.toolbar.subtitle = it }

        views.sectionBinding.labelSection.setText(R.string.diagnostics_section_binding)
        views.sectionDeclared.labelSection.setText(R.string.diagnostics_section_declared)
        views.sectionCapabilities.labelSection.setText(R.string.diagnostics_section_capabilities)
        views.sectionStreams.labelSection.setText(R.string.diagnostics_section_streams)
        views.sectionFeedback.labelSection.setText(R.string.diagnostics_section_feedback)
        views.sectionLatency.labelSection.setText(R.string.diagnostics_section_latency)

        observeWhileStarted(viewModel.ui, ::render)
    }

    override fun onDestroy() {
        binding = null
        super.onDestroy()
    }

    private fun render(state: BindingInspectorUiState) {
        val views = binding ?: return
        val diag = state.binding
        views.tvBindingEmpty.visibility = if (state.loaded && diag == null) View.VISIBLE else View.GONE
        views.containerBound.visibility = if (diag == null) View.GONE else View.VISIBLE
        diag ?: return
        views.toolbar.subtitle = diag.controllerName
        val sections = bindingSections(diag, state.nowMs)
        views.containerBinding.renderLines(sections.binding)
        views.containerDeclared.renderLines(sections.declared, getString(R.string.diagnostics_declared_none))
        views.containerCapabilities.renderLines(sections.capabilities)
        views.containerStreams.renderLines(sections.streams)
        views.containerFeedback.renderLines(sections.feedback)
        views.containerLatency.renderLines(sections.latency)
    }
}
