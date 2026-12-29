// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.View
import android.widget.CompoundButton
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.DishPlatformPolicy
import com.tinkernorth.dish.databinding.ActivityDiagnosticsBinding
import com.tinkernorth.dish.databinding.DiagnosticsCardActionsBinding
import com.tinkernorth.dish.source.controllerdb.ControllerDbStatus
import com.tinkernorth.dish.source.store.DiagnosticsLogEntry
import com.tinkernorth.dish.source.store.LatencyProfilingStore
import com.tinkernorth.dish.source.system.WifiLink
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.source.system.wifiBandForFrequency
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.controllerDbCheckNowEnabled
import com.tinkernorth.dish.ui.common.controllerDbSourceLabel
import com.tinkernorth.dish.ui.common.controllerDbStatusResultLabel
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.diagnostics.DiagnosticsViewModel.LatencyPanelUi
import com.tinkernorth.dish.ui.diagnostics.DiagnosticsViewModel.LatencyUi
import com.tinkernorth.dish.ui.diagnostics.DiagnosticsViewModel.Overview
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

@AndroidEntryPoint
class DiagnosticsActivity : BaseGamepadHostActivity() {
    @Inject lateinit var physicalInputNative: PhysicalInputNative

    @Inject lateinit var latencyProfilingStore: LatencyProfilingStore

    private val viewModel: DiagnosticsViewModel by viewModels()
    private var binding: ActivityDiagnosticsBinding? = null
    private val nav by lazy { DishNavigator(this) }
    private var activeDialog: AlertDialog? = null

    override val holdsScreenAwake: Boolean get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val views = setScaffoldContent(ActivityDiagnosticsBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)

        views.sectionSupport.labelSection.setText(R.string.diagnostics_section_support)
        views.sectionControllerDb.labelSection.setText(R.string.settings_section_controller_db)
        views.btnReportProblem.setOnClickListener { nav.toSupportReport(question = false) }
        views.btnAskQuestion.setOnClickListener { nav.toSupportReport(question = true) }
        views.btnControllerDbCheckNow.setOnClickListener { viewModel.checkControllerDbNow() }
        views.sectionRadios.labelSection.setText(R.string.diagnostics_section_radios)
        views.sectionControllers.labelSection.setText(R.string.section_controllers)
        views.sectionConnections.labelSection.setText(R.string.section_connections)
        views.sectionLatency.labelSection.setText(R.string.diagnostics_section_latency)
        views.sectionEvents.labelSection.setText(R.string.diagnostics_section_events)
        views.btnCopyEvents.setOnClickListener { copyEventsToClipboard() }
        if (!DishPlatformPolicy(isTelevision = isTelevision()).showsDiagnosticsControllersAndBench) {
            applyDiagnosticsControllerOmissions(views)
        }

        // Seed the switch synchronously BEFORE the listener exists: the collector below runs
        // async (onStart), so with profiling already on, its first emission would flip a live
        // listener and pop the confirmation on every screen open.
        views.switchLatencyProfiling.isChecked = latencyProfilingStore.state.value

        observe(viewModel.overview, ::renderOverview)
        observe(viewModel.wifi, ::renderWifi)
        observe(viewModel.latencyPanel, ::renderLatency)
        observe(viewModel.events, ::renderEvents)
        observe(latencyProfilingStore.state, ::syncLatencySwitch)
        observe(viewModel.controllerDb, ::renderControllerDb)
        observe(viewModel.supportEvents, ::onSupportEvent)
        wireLatencySwitch(views)
    }

    private fun <T> observe(
        flow: Flow<T>,
        render: (T) -> Unit,
    ) {
        observeWhileStarted(flow) { render(it) }
    }

    private fun renderOverview(overview: Overview) {
        renderRadios(overview)
        renderControllers(overview.controllers, overview.ignoredInputs)
        renderHosts(overview.hosts)
    }

    // ── Radios ──────────────────────────────────────────────────────────────

    private fun applyDiagnosticsControllerOmissions(views: ActivityDiagnosticsBinding) {
        views.sectionControllerDb.root.visibility = View.GONE
        views.containerControllerDb.visibility = View.GONE
        views.btnControllerDbCheckNow.visibility = View.GONE
        views.sectionControllers.root.visibility = View.GONE
        views.containerControllers.visibility = View.GONE
        views.sectionLatency.root.visibility = View.GONE
        views.cardLatency.visibility = View.GONE
    }

    private fun renderRadios(overview: Overview) {
        val views = binding ?: return
        val showAllRadios = DishPlatformPolicy(isTelevision = isTelevision()).showsDiagnosticsControllersAndBench
        val specs =
            if (!showAllRadios) {
                listOf(
                    DiagCardSpec(key = "wifi", title = getString(R.string.diagnostics_wifi), lines = wifiLines(overview.radios)),
                )
            } else {
                listOf(
                    DiagCardSpec(key = "wifi", title = getString(R.string.diagnostics_wifi), lines = wifiLines(overview.radios)),
                    DiagCardSpec(
                        key = "bluetooth",
                        title = getString(R.string.overlay_connection_kind_bluetooth),
                        lines = bluetoothLines(overview.radios, overview.controllers, overview.hosts),
                    ),
                    DiagCardSpec(key = "usb", title = getString(R.string.diagnostics_radio_usb), lines = usbLines(overview.controllers)),
                )
            }
        views.containerRadios.renderKeyedCards(specs)
    }

    // ── Controllers ─────────────────────────────────────────────────────────

    private fun renderControllers(
        items: List<ControllerDiag>,
        ignored: List<IgnoredInputDiag>,
    ) {
        val views = binding ?: return
        val controllerSpecs =
            items.map { diag ->
                DiagCardSpec(
                    key = diag.slotId,
                    title = diag.name,
                    lines = controllerCardLines(diag),
                    hasActions = true,
                    actionSignature = "${diag.host != null}:${diag.isUsbSynthetic}",
                )
            }
        val ignoredSpecs =
            if (ignored.isEmpty()) {
                emptyList()
            } else {
                listOf(DiagCardSpec(key = "ignored_hdr", title = getString(R.string.diagnostics_ignored_inputs_header), isHeader = true)) +
                    ignored.map { device ->
                        DiagCardSpec(
                            key = "ignored:${device.id}",
                            title = device.name.ifBlank { getString(R.string.diagnostics_unknown) },
                            lines = ignoredInputCardLines(device),
                        )
                    }
            }
        views.containerControllers.renderKeyedCards(specs = controllerSpecs + ignoredSpecs) { actions, slotKey ->
            val diag = items.firstOrNull { it.slotId == slotKey }
            bindControllerActions(actions, diag)
        }
    }

    private fun bindControllerActions(
        actions: DiagnosticsCardActionsBinding,
        diag: ControllerDiag?,
    ) {
        if (diag == null) return
        actions.btnPrimary.setText(R.string.diagnostics_inspect_button)
        actions.btnPrimary.setOnClickListener { nav.toInputInspector(diag.slotId, diag.name) }
        actions.btnSecondary.visibility = if (diag.host == null) View.GONE else View.VISIBLE
        actions.btnSecondary.setText(R.string.diagnostics_binding_button)
        actions.btnSecondary.setOnClickListener { nav.toBindingInspector(diag.slotId, diag.name) }
        actions.btnTertiary.visibility = if (diag.isUsbSynthetic) View.VISIBLE else View.GONE
        actions.btnTertiary.setText(R.string.diagnostics_capture_button)
        actions.btnTertiary.setOnClickListener { onCaptureTapped(diag) }
    }

    private fun onCaptureTapped(diag: ControllerDiag) {
        Toast.makeText(this, getString(R.string.diagnostics_capture_started, diag.name), Toast.LENGTH_SHORT).show()
        viewModel.capture(diag)
    }

    // ── Controller database ─────────────────────────────────────────────────

    private fun renderControllerDb(status: ControllerDbStatus) {
        val views = binding ?: return
        val spec =
            DiagCardSpec(
                key = "controller_db",
                title = getString(R.string.diagnostics_controller_db_title),
                lines = controllerDbLines(status),
            )
        views.containerControllerDb.renderKeyedCards(listOf(spec))
        views.btnControllerDbCheckNow.isEnabled = controllerDbCheckNowEnabled(status)
    }

    private fun controllerDbLines(status: ControllerDbStatus): List<String> {
        val active = getString(R.string.controller_db_version, status.activeVersion, getString(controllerDbSourceLabel(status.source)))
        val result = getString(controllerDbStatusResultLabel(status))
        val lastCheck =
            if (status.lastCheckAtMs > 0L) {
                getString(R.string.diagnostics_joined, result, agoLabel(System.currentTimeMillis(), status.lastCheckAtMs))
            } else {
                result
            }
        return listOf(
            diagKv(R.string.diagnostics_controller_db_bundled, status.bundledVersion.toString()),
            diagKv(R.string.diagnostics_controller_db_active, active),
            diagKv(R.string.diagnostics_controller_db_last_check, lastCheck),
        )
    }

    // ── Support ─────────────────────────────────────────────────────────────

    private fun onSupportEvent(event: DiagnosticsViewModel.SupportEvent) {
        when (event) {
            is DiagnosticsViewModel.SupportEvent.Captured -> captured(event)
        }
    }

    private fun captured(event: DiagnosticsViewModel.SupportEvent.Captured) {
        val text = if (event.ok) R.string.diagnostics_capture_done else R.string.diagnostics_capture_failed
        Toast.makeText(this, getString(text, event.name), Toast.LENGTH_LONG).show()
    }

    // ── Hosts ───────────────────────────────────────────────────────────────

    private fun renderHosts(hosts: List<HostDiag>) {
        val views = binding ?: return
        val specs =
            hosts.map { host ->
                DiagCardSpec(
                    key = host.id,
                    title = host.label,
                    lines = hostCardLines(host),
                    hasActions = true,
                )
            }
        views.containerConnections.renderKeyedCards(
            specs = specs,
            emptyText = getString(R.string.diagnostics_no_connections),
        ) { actions, hostKey ->
            val host = hosts.firstOrNull { it.id == hostKey }
            bindHostActions(actions, host)
        }
    }

    private fun bindHostActions(
        actions: DiagnosticsCardActionsBinding,
        host: HostDiag?,
    ) {
        if (host == null) return
        actions.btnPrimary.setText(R.string.diagnostics_host_details)
        actions.btnPrimary.setOnClickListener { nav.toHostInspector(host.id, host.label) }
    }

    // ── Latency profiling toggle + warning ──────────────────────────────────

    private fun syncLatencySwitch(enabled: Boolean) {
        val views = binding ?: return
        if (views.switchLatencyProfiling.isChecked != enabled) {
            views.switchLatencyProfiling.isChecked = enabled
        }
    }

    private fun wireLatencySwitch(views: ActivityDiagnosticsBinding) {
        views.switchLatencyProfiling.setOnCheckedChangeListener { switch, isChecked -> onLatencySwitchChanged(switch, isChecked) }
    }

    // Programmatic syncs (collector echo, dialog-cancel revert) land here too; only a change
    // relative to the store is a user action worth confirming or persisting.
    private fun onLatencySwitchChanged(
        switch: CompoundButton,
        checked: Boolean,
    ) {
        if (checked == latencyProfilingStore.state.value) return
        if (checked) {
            confirmEnableLatency(switch as MaterialSwitch)
        } else {
            disableLatency()
        }
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        binding = null
        super.onDestroy()
    }

    private fun confirmEnableLatency(switch: MaterialSwitch) {
        activeDialog?.dismiss()
        activeDialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.diagnostics_latency_warn_title)
                .setMessage(R.string.diagnostics_latency_warn_message)
                .setPositiveButton(R.string.diagnostics_latency_warn_positive) { _, _ -> enableLatency() }
                .setNegativeButton(R.string.action_cancel) { _, _ -> revertSwitch(switch) }
                .setOnCancelListener { revertSwitch(switch) }
                .setOnDismissListener { activeDialog = null }
                .show()
    }

    private fun enableLatency() {
        latencyProfilingStore.setEnabled(true)
        physicalInputNative.setHotPathBench(true)
    }

    private fun disableLatency() {
        latencyProfilingStore.setEnabled(false)
        physicalInputNative.setHotPathBench(false)
    }

    // Revert the switch WITHOUT arming the native bench. The listener re-fires on this
    // programmatic flip, but the no-op guard sees isChecked == store (both false) and ignores it.
    private fun revertSwitch(switch: MaterialSwitch) {
        if (switch.isChecked) switch.isChecked = false
    }

    // ── Latency rows ────────────────────────────────────────────────────────

    private fun renderLatency(panel: LatencyPanelUi) {
        val container = binding?.containerLatencyStats ?: return
        when (panel.ui) {
            LatencyUi.Off -> {
                container.renderLines(emptyList(), getString(R.string.diagnostics_latency_off_hint))
                return
            }
            LatencyUi.Waiting -> {
                val lines =
                    if (panel.rows.hosts.isEmpty() && panel.rows.pads.isEmpty()) {
                        container.renderLines(emptyList(), getString(R.string.diagnostics_latency_waiting))
                        return
                    } else {
                        buildLatencyLines(panel)
                    }
                container.renderLines(lines)
            }
            is LatencyUi.Stats -> container.renderLines(buildLatencyLines(panel))
        }
    }

    private fun buildLatencyLines(panel: LatencyPanelUi): List<String> =
        buildList {
            panel.rows.hosts.forEach { add(diagKv(R.string.diagnostics_host, hostLatencyValue(it))) }
            panel.rows.pads.forEach { row ->
                padTimingLines(row.facts).forEach { line ->
                    add(getString(R.string.diagnostics_joined, row.name, line))
                }
            }
        }

    // ── Events (flight recorder) ────────────────────────────────────────────

    private fun renderEvents(entries: List<DiagnosticsLogEntry>) {
        val views = binding ?: return
        val lines =
            entries
                .takeLast(SHOWN_EVENTS)
                .asReversed()
                .map(::formatEvent)
        views.containerEvents.renderLines(lines, getString(R.string.diagnostics_events_empty))
    }

    private fun copyEventsToClipboard() {
        val text = viewModel.events.value.joinToString("\n") { formatEvent(it) }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.diagnostics_section_events), text))
    }

    // ── Wi-Fi link ──────────────────────────────────────────────────────────

    private fun renderWifi(link: WifiLink?) {
        val views = binding ?: return
        val value =
            when {
                link == null -> getString(R.string.diagnostics_wifi_none)
                else ->
                    getString(
                        R.string.diagnostics_wifi_value,
                        link.rssiDbm,
                        wifiBandLabel(wifiBandForFrequency(link.frequencyMhz)),
                        link.linkSpeedMbps,
                    )
            }
        views.tvWifiLink.setTextIfChanged(getString(R.string.diagnostics_kv, getString(R.string.diagnostics_wifi), value))
    }

    private companion object {
        const val SHOWN_EVENTS = 20
    }
}
