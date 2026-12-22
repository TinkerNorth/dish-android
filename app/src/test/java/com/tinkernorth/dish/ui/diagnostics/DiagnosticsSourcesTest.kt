// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.BundleDevice
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ReportCategory
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.packHeartbeatAck
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.controllerdb.ControllerDbUpdater
import com.tinkernorth.dish.source.inputrate.FrameworkInputTimingStore
import com.tinkernorth.dish.source.store.ControllerCaptureStore
import com.tinkernorth.dish.source.store.DiagnosticsLogStore
import com.tinkernorth.dish.source.system.LogcatReader
import com.tinkernorth.dish.source.usb.ControllerCapturer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsSourcesTest {
    @Test
    fun `shared world and ticker pulse in lockstep and arm timing once across multiple subscribers`() =
        runTest {
            val appScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            val timing = mockTiming()
            val satTicks = AtomicInteger(0)
            val extraTicks = AtomicInteger(0)
            val sources = buildSources(appScope, timing, satTicks, extraTicks)

            val firstCollector = launch { sources.world.collect {} }
            val secondCollector = launch { sources.world.collect {} }
            testScheduler.runCurrent()

            verify(exactly = 1) { timing.arm() }
            assertEquals(1, satTicks.get())
            assertEquals(1, extraTicks.get())

            advanceTimeBy(1_000L)
            testScheduler.runCurrent()
            assertEquals(2, satTicks.get())
            assertEquals(2, extraTicks.get())

            firstCollector.cancel()
            secondCollector.cancel()
            advanceTimeBy(1_100L)
            testScheduler.runCurrent()

            verify(exactly = 1) { timing.disarm() }
            appScope.cancel()
        }

    @Test
    fun `prepare runs report extras inside the io dispatcher`() =
        runTest {
            val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "diag-io-test") }
            val ioDispatcher = executor.asCoroutineDispatcher()
            try {
                var extrasThreadName = ""
                val report = mockReportSources { extrasThreadName = Thread.currentThread().name }
                val support = buildSupport(report, ioDispatcher)
                val draft = ReportDraft(category = ReportCategory.OTHER, text = "test", slotId = null)

                val prepared = support.prepare(emptyWorld(), DiagnosticsViewModel.Overview.EMPTY, draft)

                assertEquals("diag-io-test", extrasThreadName)
                assertTrue(prepared.text.isNotBlank())
            } finally {
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `SatelliteSnapshotSources decodes pre-ack zero and packed heartbeat ack atomically`() =
        runTest {
            val conn =
                mockk<SatelliteConnection>(relaxed = true) {
                    every { handle } returns 7
                    every { state } returns MutableStateFlow(SatelliteSessionState.Live)
                    every { slots } returns MutableStateFlow(emptyMap())
                    every { sessionFacts } returns MutableStateFlow(null)
                }
            val satellite =
                mockk<SatelliteConnectionManager> {
                    every { connections } returns MutableStateFlow(mapOf("sat:1" to conn))
                }
            val controllerRepo =
                mockk<ControllerRepository>(relaxed = true) {
                    every { getPackedHeartbeatAck(7) } returns 0L
                    every { getSessionCloseReason(7) } returns -1
                }
            val snapshots = SatelliteSnapshotSources(satellite, controllerRepo, Json { ignoreUnknownKeys = true })
            val snapshotFlow = snapshots.flow(flowOf(Unit))

            val preAck = snapshotFlow.first().getValue("sat:1").telemetry
            assertEquals(SatelliteTelemetry(vigemAvailable = false, activeControllers = -1, epoch = -1, activeBitmap = -1), preAck)

            every { controllerRepo.getPackedHeartbeatAck(7) } returns
                packHeartbeatAck(backendAvailable = false, activeControllers = 0, epoch = 4, activeBitmap = 0)
            val idle = snapshotFlow.first().getValue("sat:1").telemetry
            assertEquals(SatelliteTelemetry(vigemAvailable = false, activeControllers = 0, epoch = 4, activeBitmap = 0), idle)

            every { controllerRepo.getPackedHeartbeatAck(7) } returns
                packHeartbeatAck(backendAvailable = true, activeControllers = 2, epoch = 5, activeBitmap = 0b11)
            val active = snapshotFlow.first().getValue("sat:1").telemetry
            assertEquals(SatelliteTelemetry(vigemAvailable = true, activeControllers = 2, epoch = 5, activeBitmap = 0b11), active)
        }

    private fun mockTiming(): FrameworkInputTimingStore =
        mockk {
            justRun { arm() }
            justRun { disarm() }
        }

    private fun buildSources(
        appScope: CoroutineScope,
        timing: FrameworkInputTimingStore,
        satTicks: AtomicInteger,
        extraTicks: AtomicInteger,
    ): DiagnosticsSources {
        val context = mockk<Context> { every { getString(R.string.default_virtual_controller_name) } returns "Virtual Controller" }
        val registry =
            mockk<PhysicalGamepadRegistry> {
                every { devices } returns MutableStateFlow(emptyMap())
                every { ignoredInputDevices } returns MutableStateFlow(emptyMap())
            }
        val hub =
            mockk<ConnectionCoordinator> {
                every { bindings } returns MutableStateFlow(emptyMap())
                every { connections } returns MutableStateFlow(emptyList())
            }
        val satelliteSnapshots =
            mockk<SatelliteSnapshotSources> {
                every { flow(any()) } answers {
                    firstArg<Flow<Unit>>().map {
                        satTicks.incrementAndGet()
                        emptyMap()
                    }
                }
            }
        val facts =
            mockk<FactSources> {
                every { flow } returns MutableStateFlow(FactInputs(emptyMap(), emptyMap(), emptyMap(), emptyMap()))
                every { cachedServerVersion(any()) } returns null
            }
        val extras =
            mockk<ExtraSources> {
                every { flow(any()) } answers {
                    firstArg<Flow<Unit>>().map {
                        extraTicks.incrementAndGet()
                        ExtraInputs(RadioFacts.NONE, PadWorld(), LinkWorld(), AudioWorld(), DbWorld())
                    }
                }
            }
        return DiagnosticsSources(context, registry, hub, satelliteSnapshots, facts, timing, extras, appScope)
    }

    private fun mockReportSources(onExtrasCalled: () -> Unit): ReportSources =
        mockk {
            coEvery { extras(any(), any()) } coAnswers {
                onExtrasCalled()
                BundleExtras()
            }
            every { device(any()) } returns BundleDevice(model = "Pixel", os = "Android 15", arch = "arm64-v8a")
        }

    private fun buildSupport(
        report: ReportSources,
        io: CoroutineDispatcher,
    ): DiagnosticsSupport =
        DiagnosticsSupport(
            context = mockk(relaxed = true),
            controllerDb = mockk<ControllerDbUpdater>(relaxed = true),
            logcat = mockk<LogcatReader> { coEvery { ownLines() } returns "" },
            captures = mockk<ControllerCaptureStore> { every { snapshot() } returns emptyMap() },
            capturer = mockk<ControllerCapturer>(relaxed = true),
            log = mockk<DiagnosticsLogStore> { every { state } returns MutableStateFlow(emptyList()) },
            report = report,
            io = io,
        )

    private fun emptyWorld(): DiagnosticsWorld =
        DiagnosticsWorld(
            devices = emptyMap(),
            virtualName = "Virtual Controller",
            bindings = emptyMap(),
            summaries = emptyList(),
            satellites = emptyMap(),
            rates = emptyMap(),
            batteries = emptyMap(),
            caps = emptyMap(),
            hostFeatures = emptyMap(),
            serverVersions = emptyMap(),
        )
}
