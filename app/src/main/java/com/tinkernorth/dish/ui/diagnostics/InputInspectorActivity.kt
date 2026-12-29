// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.databinding.ActivityInputInspectorBinding
import com.tinkernorth.dish.databinding.InspectorAudioRowBinding
import com.tinkernorth.dish.databinding.InspectorTestRowBinding
import com.tinkernorth.dish.di.DefaultDispatcher
import com.tinkernorth.dish.source.store.BenchTest
import com.tinkernorth.dish.source.store.EndedTest
import com.tinkernorth.dish.source.store.MIC_LED_ON
import com.tinkernorth.dish.source.store.MIC_LED_PULSE
import com.tinkernorth.dish.source.store.TestOutcome
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.diagnostics.InputInspectorViewModel.Companion.TEST_MAGNITUDE
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import javax.inject.Inject
import kotlin.math.roundToInt

@AndroidEntryPoint
class InputInspectorActivity : BaseGamepadHostActivity() {
    @Inject lateinit var physicalInputNative: PhysicalInputNative

    @Inject lateinit var json: Json

    @Inject
    @DefaultDispatcher
    lateinit var defaultDispatcher: CoroutineDispatcher

    private val viewModel: InputInspectorViewModel by viewModels()
    private var binding: ActivityInputInspectorBinding? = null
    private val nav by lazy { DishNavigator(this) }
    private val captureController by lazy {
        InputInspectorCaptureController(
            readDeviceStateJson = physicalInputNative::deviceStateJson,
            json = json,
            computeDispatcher = defaultDispatcher,
            elapsedMs = SystemClock::elapsedRealtime,
        )
    }

    override val holdsScreenAwake: Boolean get() = true

    private val deviceId: Int? get() = viewModel.deviceId
    private var activeDialog: AlertDialog? = null

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onMicPermissionResult)

    private fun onMicPermissionResult(granted: Boolean) {
        viewModel.refreshMicPermission()
        when {
            granted -> viewModel.startMicTest()
            !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) -> showMicPermissionBlocked()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val views = setScaffoldContent(ActivityInputInspectorBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)
        intent.getStringExtra(EXTRA_DEVICE_NAME)?.let { views.toolbar.subtitle = it }

        bindChromeAndButtons(views)
        wireBenchRows(views)
        observeViewModel()
        startLiveInputIfAttached(views)
    }

    override fun onStart() {
        super.onStart()
        if (deviceId != null) physicalInputNative.setInputInspection(true)
    }

    override fun onStop() {
        captureController.resetLiveCache()
        if (deviceId != null) physicalInputNative.setInputInspection(false)
        super.onStop()
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        binding = null
        super.onDestroy()
    }

    private fun bindChromeAndButtons(views: ActivityInputInspectorBinding) {
        views.sectionHost.labelSection.setText(R.string.inspector_section_host)
        views.sectionDevice.labelSection.setText(R.string.diagnostics_section_device)
        views.sectionInput.labelSection.setText(R.string.inspector_section_input)
        views.sectionMotion.labelSection.setText(R.string.inspector_section_motion)
        views.sectionTouch.labelSection.setText(R.string.inspector_section_touch)
        views.sectionTests.labelSection.setText(R.string.inspector_section_tests)
        views.sectionFeedback.labelSection.setText(R.string.inspector_section_feedback)
        views.sectionAudio.labelSection.setText(R.string.inspector_section_audio)
        views.btnOpenBinding.setOnClickListener {
            nav.toBindingInspector(
                viewModel.slotId,
                views.toolbar.subtitle
                    ?.toString()
                    .orEmpty(),
            )
        }
        views.btnDriftTest.setOnClickListener { startCapture(views, CaptureKind.DRIFT, DRIFT_CAPTURE_MS) }
        views.btnRangeTest.setOnClickListener { startCapture(views, CaptureKind.RANGE, RANGE_CAPTURE_MS) }
        views.rowOutcome.btnOutcomeYes.setOnClickListener { viewModel.answer(worked = true) }
        views.rowOutcome.btnOutcomeNo.setOnClickListener { viewModel.answer(worked = false) }
    }

    private fun observeViewModel() {
        observeWhileStarted(viewModel.ui, ::renderUi)
        observeWhileStarted(viewModel.micTest, ::renderMicTest)
        observeWhileStarted(viewModel.speakerTest) { ui -> binding?.rowSpeaker?.let { renderToneTest(it, ui) } }
        observeWhileStarted(viewModel.hapticsTest) { ui -> binding?.rowHaptics?.let { renderToneTest(it, ui) } }
        observeWhileStarted(viewModel.micPermissionRequests) { requestMicPermission() }
        observeWhileStarted(viewModel.question, ::renderQuestion)
        observeWhileStarted(viewModel.lastOutcome, ::renderLastOutcome)
    }

    private fun renderQuestion(question: EndedTest?) {
        val row = binding?.rowOutcome ?: return
        setVisible(row.groupOutcomeQuestion, question != null)
        question ?: return
        row.tvOutcomeQuestion.text = getString(R.string.inspector_outcome_question, getString(benchTestLabel(question.test)))
    }

    private fun renderLastOutcome(outcome: TestOutcome?) {
        val row = binding?.rowOutcome ?: return
        val text = outcome?.let { lastOutcomeText(it, System.currentTimeMillis()) }
        row.tvLastOutcome.text = text.orEmpty()
        setVisible(row.tvLastOutcome, text != null)
    }

    private fun startLiveInputIfAttached(views: ActivityInputInspectorBinding) {
        if (deviceId == null) {
            views.containerLiveInput.visibility = View.GONE
            return
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val id = deviceId ?: break
                    renderPollStep(captureController.pollOnce(id))
                    delay(POLL_INTERVAL_MS)
                }
            }
        }
    }

    private fun renderUi(state: InspectorUiState) {
        val views = binding ?: return
        val controller = state.controller
        controller?.let { views.toolbar.subtitle = it.name }
        views.tvHostLine.text = diagKv(R.string.diagnostics_host, hostValue(controller?.host))
        setLines(views.tvSlotLine, controller?.host?.let { boundSlotLines(it) }.orEmpty())
        setLines(views.tvBatteryLine, listOfNotNull(controller?.battery?.let { diagKv(R.string.setup_cap_battery, batteryValue(it)) }))
        setVisible(views.tvHostHint, controller?.host == null)
        setVisible(views.btnOpenBinding, controller?.host != null)
        val deviceLines = controller?.let { padDeviceLines(it, state.nowMs) }.orEmpty()
        views.containerDevice.renderLines(deviceLines)
        setVisible(views.sectionDevice.root, deviceLines.isNotEmpty())

        val bench = state.bench
        setVisible(views.rowRumble.root, bench.rumble)
        setVisible(views.rowTriggerRumble.root, bench.triggerRumble)
        setVisible(views.rowLightbar.root, bench.lightbar)
        setVisible(views.rowPlayerLeds.root, bench.playerLeds)
        setVisible(views.rowTriggerEffects.root, bench.triggerEffects)
        setVisible(views.rowMicLed.root, bench.micLed)
        setVisible(views.tvFeedbackEmpty, !bench.anyFeedback)
        setVisible(views.rowSpeaker.root, bench.speaker)
        setVisible(views.rowHaptics.root, bench.haptics)
        setVisible(views.rowMic.root, bench.mic)
        setVisible(views.tvAudioEmpty, !bench.anyAudio)
    }

    private fun wireBenchRows(views: ActivityInputInspectorBinding) {
        bindTestRow(
            views.rowRumble,
            R.string.setup_cap_rumble,
            FeedbackButton(R.string.inspector_rumble_weak, FeedbackAction.RUMBLE_WEAK),
            FeedbackButton(R.string.inspector_rumble_strong, FeedbackAction.RUMBLE_STRONG),
            FeedbackButton(R.string.inspector_rumble_both, FeedbackAction.RUMBLE_BOTH),
        )
        bindTestRow(
            views.rowTriggerRumble,
            R.string.setup_cap_trigger_rumble,
            FeedbackButton(R.string.inspector_trigger_left, FeedbackAction.TRIGGER_RUMBLE_LEFT),
            FeedbackButton(R.string.inspector_trigger_right, FeedbackAction.TRIGGER_RUMBLE_RIGHT),
            FeedbackButton(R.string.inspector_rumble_both, FeedbackAction.TRIGGER_RUMBLE_BOTH),
        )
        bindTestRow(views.rowLightbar, R.string.setup_cap_lightbar, FeedbackButton(R.string.inspector_cycle, FeedbackAction.CYCLE_LIGHTBAR))
        bindTestRow(
            views.rowPlayerLeds,
            R.string.setup_cap_player_leds,
            FeedbackButton(R.string.inspector_cycle, FeedbackAction.CYCLE_PLAYER_LEDS),
        )
        bindTestRow(
            views.rowTriggerEffects,
            R.string.setup_cap_trigger_effects,
            FeedbackButton(R.string.inspector_pulse_triggers, FeedbackAction.PULSE_TRIGGERS),
        )
        bindTestRow(
            views.rowMicLed,
            R.string.inspector_mic_lamp,
            FeedbackButton(R.string.inspector_lamp_on, FeedbackAction.MIC_LED_ON),
            FeedbackButton(R.string.inspector_lamp_pulse, FeedbackAction.MIC_LED_PULSE),
        )
        views.rowSpeaker.tvAudioLabel.setText(R.string.setup_cap_speaker)
        views.rowSpeaker.btnAudioAction.setText(R.string.inspector_play_tone)
        views.rowSpeaker.btnAudioAction.setOnClickListener { viewModel.playTestTone() }
        views.rowHaptics.tvAudioLabel.setText(R.string.setup_cap_haptics)
        views.rowHaptics.btnAudioAction.setText(R.string.inspector_play_tone)
        views.rowHaptics.btnAudioAction.setOnClickListener { viewModel.playHapticsTone() }
        views.rowMic.tvAudioLabel.setText(R.string.setup_cap_mic)
        views.rowMic.btnAudioAction.setText(R.string.inspector_mic_test)
        views.rowMic.btnAudioAction.setOnClickListener { viewModel.toggleMicTest() }
    }

    private fun bindTestRow(
        row: InspectorTestRowBinding,
        @StringRes label: Int,
        vararg actions: FeedbackButton,
    ) {
        row.tvTestLabel.setText(label)
        listOf(row.btnTestA, row.btnTestB, row.btnTestC).forEachIndexed { index, button ->
            val spec = actions.getOrNull(index)
            setVisible(button, spec != null)
            spec?.let { (text, action) ->
                button.setText(text)
                button.setOnClickListener { dispatchFeedbackAction(action) }
            }
        }
    }

    private fun dispatchFeedbackAction(action: FeedbackAction) {
        when (action) {
            FeedbackAction.RUMBLE_WEAK -> viewModel.buzz(strong = 0, weak = TEST_MAGNITUDE, asking = BenchTest.RUMBLE_WEAK)
            FeedbackAction.RUMBLE_STRONG -> viewModel.buzz(strong = TEST_MAGNITUDE, weak = 0, asking = BenchTest.RUMBLE_STRONG)
            FeedbackAction.RUMBLE_BOTH -> viewModel.buzz(strong = TEST_MAGNITUDE, weak = TEST_MAGNITUDE, asking = BenchTest.RUMBLE_BOTH)
            FeedbackAction.TRIGGER_RUMBLE_LEFT ->
                viewModel.triggerRumble(left = TEST_MAGNITUDE, right = 0, asking = BenchTest.TRIGGER_RUMBLE_LEFT)
            FeedbackAction.TRIGGER_RUMBLE_RIGHT ->
                viewModel.triggerRumble(left = 0, right = TEST_MAGNITUDE, asking = BenchTest.TRIGGER_RUMBLE_RIGHT)
            FeedbackAction.TRIGGER_RUMBLE_BOTH ->
                viewModel.triggerRumble(left = TEST_MAGNITUDE, right = TEST_MAGNITUDE, asking = BenchTest.TRIGGER_RUMBLE_BOTH)
            FeedbackAction.CYCLE_LIGHTBAR -> viewModel.cycleLightbar()
            FeedbackAction.CYCLE_PLAYER_LEDS -> viewModel.cyclePlayerLeds()
            FeedbackAction.PULSE_TRIGGERS -> viewModel.pulseTriggerEffects()
            FeedbackAction.MIC_LED_ON -> viewModel.micLed(MIC_LED_ON)
            FeedbackAction.MIC_LED_PULSE -> viewModel.micLed(MIC_LED_PULSE)
        }
    }

    private fun renderMicTest(ui: MicTestUi) {
        val row = binding?.rowMic ?: return
        when (ui) {
            MicTestUi.Idle -> {
                row.btnAudioAction.setText(R.string.inspector_mic_test)
                row.barAudioLevel.visibility = View.GONE
                row.tvAudioStatus.text = ""
            }
            is MicTestUi.Running -> {
                row.btnAudioAction.setText(R.string.inspector_mic_stop)
                row.barAudioLevel.visibility = View.VISIBLE
                row.barAudioLevel.progress = ui.meterPercent
                row.tvAudioStatus.text =
                    if (ui.peakPercent == 0) {
                        getString(R.string.inspector_mic_listening)
                    } else {
                        getString(R.string.inspector_mic_level, ui.meterPercent, ui.peakPercent)
                    }
            }
            MicTestUi.Unavailable -> {
                row.btnAudioAction.setText(R.string.inspector_mic_test)
                row.barAudioLevel.visibility = View.GONE
                row.tvAudioStatus.setText(R.string.inspector_mic_unavailable)
            }
        }
    }

    private fun renderToneTest(
        row: InspectorAudioRowBinding,
        ui: ToneTestUi,
    ) {
        row.btnAudioAction.isEnabled = ui != ToneTestUi.Playing
        row.tvAudioStatus.text =
            when (ui) {
                ToneTestUi.Idle -> ""
                ToneTestUi.Playing -> getString(R.string.inspector_tone_playing)
                ToneTestUi.Unavailable -> getString(R.string.inspector_tone_unavailable)
            }
    }

    private fun requestMicPermission() {
        if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        activeDialog?.dismiss()
        activeDialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.binding_mic_permission_title)
                .setMessage(R.string.binding_mic_permission_rationale)
                .setPositiveButton(R.string.action_grant) { _, _ -> micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                .setNegativeButton(R.string.action_cancel, null)
                .setOnDismissListener { activeDialog = null }
                .show()
    }

    private fun showMicPermissionBlocked() {
        activeDialog?.dismiss()
        activeDialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.binding_mic_permission_title)
                .setMessage(R.string.binding_mic_permission_blocked)
                .setPositiveButton(R.string.action_open_settings) { _, _ ->
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
                }.setNegativeButton(R.string.action_close, null)
                .setOnDismissListener { activeDialog = null }
                .show()
    }

    private fun renderPollStep(step: InspectorPollStep) {
        val views = binding ?: return
        step.updatedSnapshot?.let { renderLive(views, it) }
        step.captureOutput?.let { renderCaptureOutput(views, it) }
    }

    private fun renderLive(
        views: ActivityInputInspectorBinding,
        s: InputSnapshot,
    ) {
        views.plotLeftStick.update(s.leftSample())
        views.plotRightStick.update(s.rightSample())
        views.tvRawValues.setTextIfChanged(getString(R.string.inspector_values, s.lx, s.ly, s.rx, s.ry, s.lt, s.rt))
        views.barLeftTrigger.progress = s.lt
        views.barRightTrigger.progress = s.rt
        views.tvButtons.setTextIfChanged(pressedText(s))
        if (!s.motionValid) {
            views.tvGyro.setTextIfChanged(getString(R.string.inspector_motion_missing))
            views.tvAccel.setTextIfChanged("")
        } else {
            views.tvGyro.setTextIfChanged(
                getString(R.string.inspector_gyro_value, wireGyroToDps(s.gx), wireGyroToDps(s.gy), wireGyroToDps(s.gz)),
            )
            views.tvAccel.setTextIfChanged(
                getString(R.string.inspector_accel_value, wireAccelToG(s.ax), wireAccelToG(s.ay), wireAccelToG(s.az)),
            )
        }
        views.tvTouchHint.setTextIfChanged(touchHintText(s))
        if (s.touchValid) views.plotTouch.update(s)
    }

    private fun startCapture(
        views: ActivityInputInspectorBinding,
        kind: CaptureKind,
        durationMs: Long,
    ) {
        captureController.startCapture(kind, durationMs)
        views.tvTestResult.setTextIfChanged("")
        if (kind == CaptureKind.RANGE) {
            views.plotLeftStick.startTrail()
            views.plotRightStick.startTrail()
        }
    }

    private fun renderCaptureOutput(
        views: ActivityInputInspectorBinding,
        output: InspectorCaptureOutput,
    ) {
        when (output) {
            is InspectorCaptureOutput.Counting ->
                views.tvTestResult.setTextIfChanged(getString(R.string.inspector_capturing, output.secondsLeft))
            is InspectorCaptureOutput.DriftDone -> {
                views.plotLeftStick.stopTrail()
                views.plotRightStick.stopTrail()
                viewModel.noteDrift(output.leftDrift, output.rightDrift, output.suggestedDeadzone)
                views.tvTestResult.setTextIfChanged(
                    getString(
                        R.string.inspector_drift_result,
                        percent(output.leftDrift),
                        percent(output.rightDrift),
                        percent(output.suggestedDeadzone),
                    ),
                )
            }
            is InspectorCaptureOutput.RangeDone -> {
                views.plotLeftStick.stopTrail()
                views.plotRightStick.stopTrail()
                views.plotLeftStick.clearTrail()
                views.plotRightStick.clearTrail()
                viewModel.noteRange(output.leftReach, output.rightReach, output.leftCircularityError, output.rightCircularityError)
                views.tvTestResult.setTextIfChanged(
                    getString(
                        R.string.inspector_range_result,
                        percent(output.leftReach),
                        percent(output.rightReach),
                        output.leftCircularityError?.let(::percent) ?: getString(R.string.inspector_na),
                        output.rightCircularityError?.let(::percent) ?: getString(R.string.inspector_na),
                    ),
                )
            }
        }
    }

    private fun percent(fraction: Float): String = getString(R.string.inspector_percent, (fraction * 100).roundToInt())

    private fun setLines(
        view: TextView,
        lines: List<String>,
    ) {
        view.text = lines.joinToString("\n")
        setVisible(view, lines.isNotEmpty())
    }

    private fun setVisible(
        view: View,
        visible: Boolean,
    ) {
        view.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private enum class FeedbackAction {
        RUMBLE_WEAK,
        RUMBLE_STRONG,
        RUMBLE_BOTH,
        TRIGGER_RUMBLE_LEFT,
        TRIGGER_RUMBLE_RIGHT,
        TRIGGER_RUMBLE_BOTH,
        CYCLE_LIGHTBAR,
        CYCLE_PLAYER_LEDS,
        PULSE_TRIGGERS,
        MIC_LED_ON,
        MIC_LED_PULSE,
    }

    private data class FeedbackButton(
        @param:StringRes val labelRes: Int,
        val action: FeedbackAction,
    )

    companion object {
        const val EXTRA_DEVICE_NAME = "extra_device_name"

        private const val POLL_INTERVAL_MS = 33L
        private const val DRIFT_CAPTURE_MS = 3000L
        private const val RANGE_CAPTURE_MS = 8000L
    }
}
