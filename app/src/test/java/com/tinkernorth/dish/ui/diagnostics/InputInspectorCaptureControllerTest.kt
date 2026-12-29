// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InputInspectorCaptureControllerTest {
    private fun sampleFields(
        lx: Int = 0,
        ly: Int = 0,
    ): IntArray =
        IntArray(INPUT_SNAPSHOT_FIELDS).also {
            it[3] = lx
            it[4] = ly
        }

    @Test
    fun `pollOnce deduplicates identical state arrays and completes drift capture when deadline passes`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var now = 1_000L
            var fields = sampleFields(lx = 1000, ly = -500)
            val controller =
                InputInspectorCaptureController(
                    readDeviceState = { _, out ->
                        fields.copyInto(out)
                        true
                    },
                    computeDispatcher = dispatcher,
                    elapsedMs = { now },
                )

            val first = controller.pollOnce(deviceId = 7)
            assertNotNull(first.updatedSnapshot)
            assertNull(first.captureOutput)

            val dup = controller.pollOnce(deviceId = 7)
            assertNull(dup.updatedSnapshot)

            controller.startCapture(CaptureKind.DRIFT, durationMs = 2_000L)
            now = 2_000L
            val counting = controller.pollOnce(deviceId = 7)
            assertNull(counting.updatedSnapshot)
            assertTrue(counting.captureOutput is InspectorCaptureOutput.Counting)

            now = 3_100L
            fields = sampleFields(lx = 1200, ly = -500)
            val done = controller.pollOnce(deviceId = 7)
            assertNotNull(done.updatedSnapshot)
            assertTrue(done.captureOutput is InspectorCaptureOutput.DriftDone)
            val result = done.captureOutput as InspectorCaptureOutput.DriftDone
            assertTrue(result.leftDrift > 0f)
            assertEquals(0f, result.rightDrift, 0.0001f)
            assertTrue(result.suggestedDeadzone >= result.leftDrift)
        }
}
