// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InputInspectorCaptureControllerTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun sampleJson(
        lx: Int = 0,
        ly: Int = 0,
    ): String = """{"lx":$lx,"ly":$ly,"rx":0,"ry":0,"lt":0,"rt":0,"buttons":0,"dpad":0}"""

    @Test
    fun `pollOnce deduplicates identical raw JSON and completes drift capture when deadline passes`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var now = 1_000L
            var raw = sampleJson(lx = 1000, ly = -500)
            val controller =
                InputInspectorCaptureController(
                    readDeviceStateJson = { raw },
                    json = json,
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
            raw = sampleJson(lx = 1200, ly = -500)
            val done = controller.pollOnce(deviceId = 7)
            assertNotNull(done.updatedSnapshot)
            assertTrue(done.captureOutput is InspectorCaptureOutput.DriftDone)
            val result = done.captureOutput as InspectorCaptureOutput.DriftDone
            assertTrue(result.leftDrift > 0f)
            assertEquals(0f, result.rightDrift, 0.0001f)
            assertTrue(result.suggestedDeadzone >= result.leftDrift)
        }
}
