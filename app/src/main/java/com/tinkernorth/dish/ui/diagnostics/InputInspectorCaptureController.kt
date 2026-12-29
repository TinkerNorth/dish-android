// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal sealed interface InspectorCaptureOutput {
    data class Counting(
        val secondsLeft: Int,
    ) : InspectorCaptureOutput

    data class DriftDone(
        val leftDrift: Float,
        val rightDrift: Float,
        val suggestedDeadzone: Float,
    ) : InspectorCaptureOutput

    data class RangeDone(
        val leftReach: Float,
        val rightReach: Float,
        val leftCircularityError: Float?,
        val rightCircularityError: Float?,
    ) : InspectorCaptureOutput
}

internal data class InspectorPollStep(
    val updatedSnapshot: InputSnapshot? = null,
    val captureOutput: InspectorCaptureOutput? = null,
)

/**
 * Pure JVM-testable polling deduplicator and drift/range stick-capture state machine extracted
 * from [InputInspectorActivity].
 */
internal class InputInspectorCaptureController(
    private val readDeviceState: (Int, IntArray) -> Boolean,
    private val computeDispatcher: CoroutineDispatcher,
    private val elapsedMs: () -> Long,
) {
    private var capture: CaptureKind? = null
    private var captureEndsAtMs = 0L
    private val leftSamples = mutableListOf<StickSample>()
    private val rightSamples = mutableListOf<StickSample>()
    private val scratch = IntArray(INPUT_SNAPSHOT_FIELDS)
    private var lastFields: IntArray? = null
    private var lastSnapshot: InputSnapshot? = null

    fun resetLiveCache() {
        lastFields = null
        lastSnapshot = null
    }

    fun startCapture(
        kind: CaptureKind,
        durationMs: Long,
    ) {
        capture = kind
        captureEndsAtMs = elapsedMs() + durationMs
        leftSamples.clear()
        rightSamples.clear()
    }

    suspend fun pollOnce(deviceId: Int): InspectorPollStep {
        val ok = withContext(computeDispatcher) { readDeviceState(deviceId, scratch) }
        if (!ok) return InspectorPollStep()
        if (lastFields?.contentEquals(scratch) == true) {
            val cached = lastSnapshot
            val output = if (cached != null) tickCapture(cached) else null
            return InspectorPollStep(updatedSnapshot = null, captureOutput = output)
        }
        val parsed = inputSnapshotFromNative(scratch) ?: return InspectorPollStep()
        val prev = lastFields
        if (prev == null) {
            lastFields = scratch.copyOf()
        } else {
            scratch.copyInto(prev)
        }
        lastSnapshot = parsed
        return InspectorPollStep(updatedSnapshot = parsed, captureOutput = tickCapture(parsed))
    }

    private fun tickCapture(snapshot: InputSnapshot): InspectorCaptureOutput? {
        val kind = capture ?: return null
        leftSamples += snapshot.leftSample()
        rightSamples += snapshot.rightSample()
        return when (val tick = captureTick(kind, captureEndsAtMs - elapsedMs())) {
            is CaptureTick.Counting -> InspectorCaptureOutput.Counting(tick.secondsLeft)
            is CaptureTick.Finished -> finishCapture(tick.kind)
        }
    }

    private fun finishCapture(kind: CaptureKind): InspectorCaptureOutput {
        capture = null
        return when (kind) {
            CaptureKind.DRIFT -> {
                val leftDrift = drift(leftSamples)
                val rightDrift = drift(rightSamples)
                InspectorCaptureOutput.DriftDone(
                    leftDrift = leftDrift,
                    rightDrift = rightDrift,
                    suggestedDeadzone = suggestedDeadzone(maxOf(leftDrift, rightDrift)),
                )
            }
            CaptureKind.RANGE -> {
                val left = envelope(leftSamples)
                val right = envelope(rightSamples)
                InspectorCaptureOutput.RangeDone(
                    leftReach = worstReach(left),
                    rightReach = worstReach(right),
                    leftCircularityError = left.circularityError,
                    rightCircularityError = right.circularityError,
                )
            }
        }
    }
}

internal fun wireGyroToDps(raw: Int): Float = raw * GYRO_DPS_MAX / InputSnapshot.AXIS_SCALE

internal fun wireAccelToG(raw: Int): Float = raw * ACCEL_G_MAX / InputSnapshot.AXIS_SCALE

private const val GYRO_DPS_MAX = 2000f
private const val ACCEL_G_MAX = 4f
