// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import android.os.Bundle
import android.view.View
import androidx.activity.viewModels
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivityHostInspectorBinding
import com.tinkernorth.dish.databinding.DiagnosticsCardActionsBinding
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setupDishToolbar
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class HostInspectorActivity : BaseGamepadHostActivity() {
    private val viewModel: HostInspectorViewModel by viewModels()
    private lateinit var binding: ActivityHostInspectorBinding
    private val nav by lazy { DishNavigator(this) }

    override val holdsScreenAwake: Boolean get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = setScaffoldContent(ActivityHostInspectorBinding::inflate)
        setupDishToolbar(binding.toolbar)
        intent.getStringExtra(HostInspectorViewModel.EXTRA_LABEL)?.let { binding.toolbar.subtitle = it }

        binding.sectionLink.labelSection.setText(R.string.diagnostics_section_link)
        binding.sectionHostInfo.labelSection.setText(R.string.diagnostics_section_host_info)
        binding.sectionNetwork.labelSection.setText(R.string.diagnostics_section_network)
        binding.sectionBindings.labelSection.setText(R.string.diagnostics_section_bindings)

        observeWhileStarted(viewModel.ui) { render(it) }
    }

    private fun render(state: HostInspectorUiState) {
        val host = state.host
        if (host == null) {
            binding.containerLink.renderLines(emptyList(), getString(R.string.diagnostics_host_gone))
            binding.containerHost.renderLines(emptyList())
            binding.containerNetwork.renderLines(emptyList())
            binding.containerBindings.renderLines(emptyList())
            return
        }
        binding.toolbar.subtitle = host.label
        val sections = hostSections(host, state.nowMs)
        binding.containerLink.renderLines(sections.link)
        binding.containerHost.renderLines(sections.host, getString(R.string.diagnostics_unknown))
        renderNetwork(host, sections.network)
        renderBindings(host)
    }

    private fun renderNetwork(
        host: HostDiag,
        lines: List<String>,
    ) {
        val history =
            host.satellite
                ?.stats
                ?.rttRecentMs
                .orEmpty()
        binding.containerNetwork.renderLinesWithSparkline(
            lines = lines,
            hasSparkline = history.isNotEmpty(),
            createSparkline = { parent -> layoutInflater.inflate(R.layout.diagnostics_rtt_sparkline, parent, false) },
            updateSparkline = { view -> (view as SparklineView).update(history.toFloatArray()) },
        )
    }

    private fun renderBindings(host: HostDiag) {
        val specs =
            host.slots.map { slot ->
                DiagCardSpec(
                    key = slot.slotId,
                    title = slot.controllerName,
                    lines = hostSlotLines(host.kind, slot, host.btProfile),
                    hasActions = true,
                )
            }
        binding.containerBindings.renderKeyedCards(
            specs = specs,
            emptyText = getString(R.string.diagnostics_no_bindings),
        ) { actions, slotKey ->
            val slot = host.slots.firstOrNull { it.slotId == slotKey }
            bindSlotActions(actions, slot)
        }
    }

    private fun bindSlotActions(
        actions: DiagnosticsCardActionsBinding,
        slot: HostSlotDiag?,
    ) {
        actions.btnPrimary.setText(R.string.diagnostics_binding_button)
        actions.btnPrimary.visibility = if (slot == null) View.GONE else View.VISIBLE
        if (slot != null) {
            actions.btnPrimary.setOnClickListener { nav.toBindingInspector(slot.slotId, slot.controllerName) }
        }
    }
}
