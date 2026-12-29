// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.activity.viewModels
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivityHostInspectorBinding
import com.tinkernorth.dish.databinding.DiagnosticsCardActionsBinding
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setupDishToolbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@AndroidEntryPoint
class HostInspectorActivity : BaseGamepadHostActivity() {
    private val viewModel: HostInspectorViewModel by viewModels()
    private var binding: ActivityHostInspectorBinding? = null
    private val nav by lazy { DishNavigator(this) }

    private var sparklineView: SparklineView? = null
    private var latestRttHistory: FloatArray = FloatArray(0)

    override val holdsScreenAwake: Boolean get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val views = setScaffoldContent(ActivityHostInspectorBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)
        intent.getStringExtra(HostInspectorViewModel.EXTRA_LABEL)?.let { views.toolbar.subtitle = it }

        views.sectionLink.labelSection.setText(R.string.diagnostics_section_link)
        views.sectionHostInfo.labelSection.setText(R.string.diagnostics_section_host_info)
        views.sectionNetwork.labelSection.setText(R.string.diagnostics_section_network)
        views.sectionBindings.labelSection.setText(R.string.diagnostics_section_bindings)

        observeWhileStarted(viewModel.ui, ::render)
        observeWhileStarted(viewModel.ui.map(::rttHistoryOf).distinctUntilChanged(), ::onRttHistoryChanged)
    }

    override fun onDestroy() {
        sparklineView = null
        binding = null
        super.onDestroy()
    }

    private fun rttHistoryOf(state: HostInspectorUiState): List<Float> =
        state.host
            ?.satellite
            ?.stats
            ?.rttRecentMs
            .orEmpty()

    private fun onRttHistoryChanged(history: List<Float>) {
        latestRttHistory = history.toFloatArray()
        sparklineView?.update(latestRttHistory)
    }

    private fun render(state: HostInspectorUiState) {
        val views = binding ?: return
        val host = state.host
        if (host == null) {
            sparklineView = null
            views.containerLink.renderLines(emptyList(), getString(R.string.diagnostics_host_gone))
            views.containerHost.renderLines(emptyList())
            views.containerNetwork.renderLines(emptyList())
            views.containerBindings.renderLines(emptyList())
            return
        }
        views.toolbar.subtitle = host.label
        val sections = hostSections(host, state.nowMs)
        views.containerLink.renderLines(sections.link)
        views.containerHost.renderLines(sections.host, getString(R.string.diagnostics_unknown))
        renderNetwork(views, host, sections.network)
        renderBindings(views, host)
    }

    private fun renderNetwork(
        views: ActivityHostInspectorBinding,
        host: HostDiag,
        lines: List<String>,
    ) {
        val history =
            host.satellite
                ?.stats
                ?.rttRecentMs
                .orEmpty()
        val hasSparkline = history.isNotEmpty()
        if (!hasSparkline) sparklineView = null
        views.containerNetwork.renderLinesWithSparkline(
            lines = lines,
            hasSparkline = hasSparkline,
            createSparkline = { parent -> inflateSparkline(parent, history) },
            updateSparkline = ::trackSparkline,
        )
    }

    private fun inflateSparkline(
        parent: ViewGroup,
        history: List<Float>,
    ): View {
        val spark = layoutInflater.inflate(R.layout.diagnostics_rtt_sparkline, parent, false) as SparklineView
        sparklineView = spark
        val initial = if (latestRttHistory.isNotEmpty()) latestRttHistory else history.toFloatArray()
        spark.update(initial)
        return spark
    }

    private fun trackSparkline(view: View) {
        sparklineView = view as? SparklineView
    }

    private fun renderBindings(
        views: ActivityHostInspectorBinding,
        host: HostDiag,
    ) {
        val specs =
            host.slots.map { slot ->
                DiagCardSpec(
                    key = slot.slotId,
                    title = slot.controllerName,
                    lines = hostSlotLines(host.kind, slot, host.btProfile),
                    hasActions = true,
                )
            }
        views.containerBindings.renderKeyedCards(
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
