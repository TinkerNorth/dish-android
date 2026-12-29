// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.hotpath.input.FeedbackRouter
import com.tinkernorth.dish.hotpath.input.RumbleRouter
import com.tinkernorth.dish.hotpath.input.TRIGGER_EFFECTS_BYTES
import com.tinkernorth.dish.hotpath.input.TRIGGER_EFFECT_BLOCK_BYTES
import com.tinkernorth.dish.source.audio.MicLevelProbe
import com.tinkernorth.dish.source.audio.PlayoutLane
import com.tinkernorth.dish.source.audio.SpeakerTestTone
import com.tinkernorth.dish.source.store.BenchTest
import com.tinkernorth.dish.source.store.EndedTest
import com.tinkernorth.dish.source.store.MIC_LED_ON
import com.tinkernorth.dish.source.store.MIC_LED_PULSE
import com.tinkernorth.dish.source.store.StickTestHistoryStore
import com.tinkernorth.dish.source.store.TestOutcome
import com.tinkernorth.dish.source.store.TestOutcomeStore
import com.tinkernorth.dish.source.store.stickHistoryKeyFor
import com.tinkernorth.dish.source.system.MicPermissionGate
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val TRIGGER_MODE_RIGID = 0x01
private const val TRIGGER_FORCE_MAX = 0xFF

data class FeatureBench(
    val rumble: Boolean,
    val triggerRumble: Boolean,
    val lightbar: Boolean,
    val playerLeds: Boolean,
    val triggerEffects: Boolean,
    val micLed: Boolean,
    val speaker: Boolean,
    val haptics: Boolean,
    val mic: Boolean,
) {
    val anyFeedback: Boolean get() = listOf(rumble, triggerRumble, lightbar, playerLeds, triggerEffects, micLed).any { it }
    val anyAudio: Boolean get() = speaker || haptics || mic

    companion object {
        val NONE =
            FeatureBench(
                rumble = false,
                triggerRumble = false,
                lightbar = false,
                playerLeds = false,
                triggerEffects = false,
                micLed = false,
                speaker = false,
                haptics = false,
                mic = false,
            )

        // The phone's vibrator, speaker and microphone stand in for the on-screen pad; its light
        // surfaces only exist on the skin, so they are not bench-testable from here.
        val VIRTUAL = NONE.copy(rumble = true, speaker = true, mic = true)
    }
}

fun featureBenchFor(
    caps: SlotCapabilities?,
    virtual: Boolean,
    lampReachable: Boolean,
): FeatureBench {
    if (virtual) return FeatureBench.VIRTUAL
    caps ?: return FeatureBench.NONE
    return FeatureBench(
        rumble = caps.inputOk(Feature.RUMBLE),
        triggerRumble = caps.inputOk(Feature.TRIGGER_RUMBLE),
        lightbar = caps.inputOk(Feature.LIGHTBAR),
        playerLeds = caps.inputOk(Feature.PLAYER_LEDS),
        triggerEffects = caps.inputOk(Feature.TRIGGER_EFFECTS),
        micLed = lampReachable,
        speaker = caps.inputOk(Feature.SPEAKER),
        haptics = caps.inputOk(Feature.HAPTIC_AUDIO),
        mic = caps.inputOk(Feature.MIC),
    )
}

// The lamp's on and pulse are worth asking about; turning it off is not a test.
internal fun lampTestFor(state: Int): BenchTest? =
    when (state) {
        MIC_LED_ON -> BenchTest.LAMP_ON
        MIC_LED_PULSE -> BenchTest.LAMP_PULSE
        else -> null
    }

// Left block (0..10) then right (11..21); byte 0 is the DualSense mode, byte 1 the start
// position, byte 2 the force.
internal fun rigidTriggerBlocks(): ByteArray =
    ByteArray(TRIGGER_EFFECTS_BYTES).also { blocks ->
        for (offset in listOf(0, TRIGGER_EFFECT_BLOCK_BYTES)) {
            blocks[offset] = TRIGGER_MODE_RIGID.toByte()
            blocks[offset + 2] = TRIGGER_FORCE_MAX.toByte()
        }
    }

data class InspectorUiState(
    val controller: ControllerDiag?,
    val bench: FeatureBench,
    val micPermissionGranted: Boolean,
    val nowMs: Long = 0L,
)

sealed interface MicTestUi {
    data object Idle : MicTestUi

    data class Running(
        val meterPercent: Int,
        val peakPercent: Int,
    ) : MicTestUi

    data object Unavailable : MicTestUi
}

// The test tone on one lane: the speaker's, or the haptics'.
sealed interface ToneTestUi {
    data object Idle : ToneTestUi

    data object Playing : ToneTestUi

    data object Unavailable : ToneTestUi
}

// What a bench test drives. A lane runs one test at a time.
private enum class BenchLane { RUMBLE, TRIGGER_RUMBLE, LIGHTBAR, PLAYER_LEDS, TRIGGER_EFFECTS, MIC_LAMP, SPEAKER, HAPTICS }

@HiltViewModel
class InputInspectorViewModel
    @Inject
    constructor(
        savedState: SavedStateHandle,
        private val sources: DiagnosticsSources,
        private val micPermission: MicPermissionGate,
        private val rumble: RumbleRouter,
        private val feedback: FeedbackRouter,
        private val micProbe: MicLevelProbe,
        private val testTone: SpeakerTestTone,
        private val stickHistory: StickTestHistoryStore,
        private val outcomes: TestOutcomeStore,
    ) : ViewModel() {
        val slotId: String = savedState.get<String>(EXTRA_SLOT_ID) ?: VIRTUAL_SLOT_ID
        val deviceId: Int? = slotId.toIntOrNull()
        private val isVirtual = slotId == VIRTUAL_SLOT_ID
        private val computeDispatcher = diagnosticsComputeDispatcher(viewModelScope, sources.defaultDispatcher)

        private val world: Flow<DiagnosticsWorld> =
            sources.world.shareIn(viewModelScope, SharingStarted.WhileSubscribed(WORLD_STOP_TIMEOUT_MS), replay = 1)

        private var lastPadPresent: Boolean? = null

        val ui: StateFlow<InspectorUiState> =
            combine(world, micPermission.state, ::buildUiState)
                .flowOn(computeDispatcher)
                .onEach(::syncPresenceFromUi)
                .stateIn(
                    viewModelScope,
                    SharingStarted.WhileSubscribed(),
                    InspectorUiState(controller = null, bench = FeatureBench.NONE, micPermissionGranted = micPermission.granted),
                )

        private val _micTest = MutableStateFlow<MicTestUi>(MicTestUi.Idle)
        val micTest: StateFlow<MicTestUi> = _micTest.asStateFlow()

        private val _speakerTest = MutableStateFlow<ToneTestUi>(ToneTestUi.Idle)
        val speakerTest: StateFlow<ToneTestUi> = _speakerTest.asStateFlow()

        private val _hapticsTest = MutableStateFlow<ToneTestUi>(ToneTestUi.Idle)
        val hapticsTest: StateFlow<ToneTestUi> = _hapticsTest.asStateFlow()

        private val _micPermissionRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val micPermissionRequests: SharedFlow<Unit> = _micPermissionRequests.asSharedFlow()

        // The test whose "Did it work?" is waiting for an answer, if any, and the ones that ended
        // after it on other lanes, each asked in turn. Main thread only.
        private val _question = MutableStateFlow<EndedTest?>(null)
        val question: StateFlow<EndedTest?> = _question.asStateFlow()
        private val waiting = ArrayDeque<EndedTest>()

        val lastOutcome: StateFlow<TestOutcome?> =
            outcomes.state
                .map { it[slotId]?.lastOrNull() }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), outcomes.lastOutcomeFor(slotId))

        // Each lane's running test. Touched on the main thread only, by the presses and by the tests.
        private val runs = HashMap<BenchLane, Job>()
        private var micJob: Job? = null

        private val benchRunner =
            InputInspectorBenchRunner(
                slotId = slotId,
                rumble = rumble,
                feedback = feedback,
                micProbe = micProbe,
                testTone = testTone,
                askCallback = ::ask,
            )

        fun answer(worked: Boolean) {
            val asked = _question.value ?: return
            outcomes.note(slotId, asked.test, worked, asked.endedAtMs)
            _question.value = waiting.removeFirstOrNull()
        }

        fun buzz(
            strong: Int,
            weak: Int,
            asking: BenchTest,
        ) {
            runOnce(BenchLane.RUMBLE) { benchRunner.buzzThenAsk(strong, weak, asking) }
        }

        fun triggerRumble(
            left: Int,
            right: Int,
            asking: BenchTest,
        ) {
            runOnce(BenchLane.TRIGGER_RUMBLE) { benchRunner.triggerRumbleThenAsk(left, right, asking) }
        }

        fun cycleLightbar() {
            runOnce(BenchLane.LIGHTBAR, benchRunner::lightbarCycle)
        }

        fun cyclePlayerLeds() {
            runOnce(BenchLane.PLAYER_LEDS, benchRunner::playerLedCycle)
        }

        fun pulseTriggerEffects() {
            runOnce(BenchLane.TRIGGER_EFFECTS, benchRunner::triggerPulse)
        }

        fun micLed(state: Int) {
            val asking = lampTestFor(state) ?: return
            runOnce(BenchLane.MIC_LAMP) { benchRunner.lampTest(state, asking) }
        }

        fun playTestTone() {
            runOnce(BenchLane.SPEAKER) { benchRunner.playTone(PlayoutLane.SPEAKER, _speakerTest, BenchTest.TONE) }
        }

        fun playHapticsTone() {
            runOnce(BenchLane.HAPTICS) { benchRunner.playTone(PlayoutLane.HAPTICS, _hapticsTest, BenchTest.HAPTICS) }
        }

        fun toggleMicTest() {
            if (micJob?.isActive == true) stopMicTest() else startMicTest()
        }

        fun startMicTest() {
            if (!micPermission.granted) {
                _micPermissionRequests.tryEmit(Unit)
                return
            }
            micJob?.cancel()
            micJob = viewModelScope.launch { benchRunner.listenThenAsk(_micTest) }
        }

        fun stopMicTest() {
            val wasListening = _micTest.value is MicTestUi.Running
            micJob?.cancel()
            micJob = null
            _micTest.value = MicTestUi.Idle
            if (wasListening) ask(BenchTest.MIC)
        }

        fun refreshMicPermission() {
            micPermission.refresh()
        }

        fun noteDrift(
            left: Float,
            right: Float,
            suggestedDeadzone: Float,
        ) {
            historyKey()?.let { stickHistory.noteDrift(it, left, right, suggestedDeadzone) }
            ask(BenchTest.STICK_DRIFT)
        }

        fun noteRange(
            reachLeft: Float,
            reachRight: Float,
            circularityLeft: Float?,
            circularityRight: Float?,
        ) {
            historyKey()?.let { stickHistory.noteRange(it, reachLeft, reachRight, circularityLeft, circularityRight) }
            ask(BenchTest.STICK_RANGE)
        }

        // A press while its lane's test still runs is ignored: two runs never share a surface or its
        // give-back, and each run is asked about once.
        private fun runOnce(
            lane: BenchLane,
            test: suspend () -> Unit,
        ) {
            val isRunning = runs[lane]?.isActive == true
            if (isRunning) return
            runs[lane] = viewModelScope.launch { test() }
        }

        private fun ask(test: BenchTest) {
            val ended = outcomes.ended(test)
            val oneIsWaiting = _question.value != null
            if (oneIsWaiting) waiting.addLast(ended) else _question.value = ended
        }

        private fun buildUiState(
            world: DiagnosticsWorld,
            granted: Boolean,
        ): InspectorUiState =
            InspectorUiState(
                controller = controllerDiags(world, sources::touchpadMode).firstOrNull { it.slotId == slotId },
                bench = featureBenchFor(world.caps[slotId], isVirtual, deviceId in world.pads.micLamps),
                micPermissionGranted = granted,
                nowMs = world.nowMs,
            )

        private fun syncPresenceFromUi(state: InspectorUiState) {
            val present = state.controller != null
            if (present == lastPadPresent) return
            lastPadPresent = present
            onPresence(present)
        }

        // A pad that detaches takes its unanswered questions with it: an answer would be kept against
        // a slot no pad holds.
        private fun onPresence(present: Boolean) {
            if (present) return
            waiting.clear()
            _question.value = null
        }

        private fun historyKey(): String? {
            val controller = ui.value.controller ?: return null
            val facts = controller.facts ?: return null
            return stickHistoryKeyFor(facts.vendorId, facts.productId, controller.name)
        }

        companion object {
            const val EXTRA_SLOT_ID = "extra_slot_id"
            const val TEST_MAGNITUDE = 48000

            private const val WORLD_STOP_TIMEOUT_MS = 5000L
        }
    }
