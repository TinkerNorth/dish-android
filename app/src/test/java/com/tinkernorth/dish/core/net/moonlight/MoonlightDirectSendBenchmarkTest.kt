// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.source.connection.moonlight.UdpControlTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

private data class BenchStats(
    val p50Us: Double,
    val p95Us: Double,
    val p99Us: Double,
    val maxUs: Double,
    val count: Int,
)

private class S9LatencyRecorder(
    private val warmup: Int,
    private val reports: Int,
    private val sendNs: LongArray,
    private val latencyNs: LongArray,
    private val receivedMeasured: AtomicInteger,
    private val allReceived: CountDownLatch,
) {
    fun onMulti(
        ctrl: Int,
        seqTag: Int,
        recvNs: Long,
    ) {
        if (ctrl != 0) return
        val idx = seqTag - 1 - warmup
        if (idx in 0 until reports) {
            val sent = sendNs[idx]
            if (sent > 0L) {
                latencyNs[idx] = (recvNs - sent).coerceAtLeast(1L)
            }
            if (receivedMeasured.incrementAndGet() >= reports) {
                allReceived.countDown()
            }
        }
    }
}

private class PadSamples(
    val reports: Int,
) {
    val sendNs = LongArray(reports)
    val latencyNs = LongArray(reports)
    val received = AtomicInteger(0)

    fun record(
        idx: Int,
        recvNs: Long,
        allReceived: CountDownLatch,
    ) {
        val sent = sendNs[idx]
        if (sent > 0L) latencyNs[idx] = (recvNs - sent).coerceAtLeast(1L)
        if (received.incrementAndGet() == reports) allReceived.countDown()
    }
}

private class S10LatencyRecorder(
    private val warmup: Int,
    private val reports: Int,
    private val padA: PadSamples,
    private val padB: PadSamples,
    private val allReceived: CountDownLatch,
    private val rumblesReceived: AtomicInteger,
) {
    fun onMulti(
        ctrl: Int,
        seqTag: Int,
        recvNs: Long,
    ) {
        val idx = seqTag - 1 - warmup
        if (idx !in 0 until reports) return
        if (ctrl == 0) {
            padA.record(idx, recvNs, allReceived)
        } else if (ctrl == 1) {
            padB.record(idx, recvNs, allReceived)
        }
    }

    fun onEvent(event: MoonlightEvent) {
        if (event is MoonlightEvent.Rumble) rumblesReceived.incrementAndGet()
    }
}

private class PumpThreadRunner(
    private val session: MoonlightControlSession,
    private val running: AtomicBoolean,
) : Runnable {
    override fun run() {
        while (running.get() && session.state == MoonlightControlSession.State.CONNECTED) {
            session.pump()
        }
    }
}

private class PacedProducerRunner(
    private val session: MoonlightControlSession,
    private val controllerNumber: Int,
    private val activeMask: Int,
    private val startNs: Long,
    private val periodNs: Long,
    private val warmupCount: Int,
    private val measureCount: Int,
    private val sendTimestampsNs: LongArray,
    private val done: CountDownLatch,
) : Runnable {
    override fun run() {
        val total = warmupCount + measureCount
        for (i in 0 until total) {
            val targetNs = startNs + i.toLong() * periodNs
            parkUntil(targetNs)
            val seqTag = i + 1
            if (i >= warmupCount) {
                sendTimestampsNs[i - warmupCount] = System.nanoTime()
            }
            val lo = (seqTag and 0xFFFF).toShort().toInt()
            val hi = ((seqTag ushr 16) and 0xFFFF).toShort().toInt()
            session.sendControllerState(
                controllerNumber = controllerNumber,
                activeMask = activeMask,
                buttons = BTN_A,
                leftTrigger = 0,
                rightTrigger = 0,
                leftStickX = lo,
                leftStickY = hi,
                rightStickX = 0,
                rightStickY = 0,
            )
        }
        done.countDown()
    }
}

private fun parkUntil(targetNs: Long) {
    while (true) {
        val remaining = targetNs - System.nanoTime()
        if (remaining <= 0L) return
        if (remaining > SPIN_THRESHOLD_NS) {
            LockSupport.parkNanos(remaining - SPIN_THRESHOLD_NS)
        } else {
            Thread.onSpinWait()
        }
    }
}

private fun statsOf(latenciesNs: LongArray): BenchStats {
    val valid = latenciesNs.filter { it > 0L }.sorted()
    check(valid.isNotEmpty()) { "no latency samples recorded" }

    fun pct(p: Double): Double {
        val idx = ((valid.size - 1) * p).toInt().coerceIn(0, valid.size - 1)
        return valid[idx] / 1_000.0
    }

    return BenchStats(
        p50Us = pct(0.50),
        p95Us = pct(0.95),
        p99Us = pct(0.99),
        maxUs = valid.last() / 1_000.0,
        count = valid.size,
    )
}

private fun medianDouble(values: List<Double>): Double {
    val sorted = values.sorted()
    return sorted[sorted.size / 2]
}

private const val SPIN_THRESHOLD_NS = 200_000L

/**
 * Deterministic loopback UDP latency benchmark matching the fleet's `S9` (idle single-controller
 * 1000 Hz Moonlight input send) and `S10` (contended 2-controller 1000 Hz Moonlight input send +
 * 100 Hz host rumble) scenarios over real loopback `UdpControlTransport` <-> `MoonlightLoopbackPeer`.
 *
 * By default runs a fast smoke pass so CI unit tests stay quick; pass `-Ddish.moonlightBenchRounds=10`
 * (and optionally `-Ddish.moonlightBenchReports=1000`) for multi-round empirical measurements.
 */
class MoonlightDirectSendBenchmarkTest {
    private val rikey = ByteArray(16) { (it * 13 + 7).toByte() }

    @Test
    fun `S9 and S10 loopback Moonlight input latency benchmark`() {
        val rounds = envInt("DISH_MOONLIGHT_BENCH_ROUNDS", DEFAULT_SMOKE_ROUNDS).coerceAtLeast(1)
        val warmup = envInt("DISH_MOONLIGHT_BENCH_WARMUP", DEFAULT_SMOKE_WARMUP).coerceAtLeast(10)
        val reports = envInt("DISH_MOONLIGHT_BENCH_REPORTS", DEFAULT_SMOKE_REPORTS).coerceAtLeast(50)

        val s9Rounds = ArrayList<BenchStats>(rounds)
        val s10ARounds = ArrayList<BenchStats>(rounds)
        val s10BRounds = ArrayList<BenchStats>(rounds)
        var lastRumblesSent = 0
        var lastRumblesReceived = 0
        var lastS9MaxCoalesced = 0
        var lastS10MaxCoalesced = 0

        for (r in 0 until rounds) {
            val s9 = runS9(warmup, reports)
            val s10 = runS10(warmup, reports)
            s9Rounds.add(s9.stats)
            s10ARounds.add(s10.a)
            s10BRounds.add(s10.b)
            lastRumblesSent = s10.rumblesSent
            lastRumblesReceived = s10.rumblesReceived
            lastS9MaxCoalesced = maxOf(lastS9MaxCoalesced, s9.maxCoalesced)
            lastS10MaxCoalesced = maxOf(lastS10MaxCoalesced, s10.maxCoalesced)
            if (rounds > 1) printRound(r + 1, s9, s10)
        }

        if (rounds > 1) {
            printSummary(
                BenchSummaryInput(
                    config = BenchConfig(rounds, warmup, reports),
                    s9Rounds = s9Rounds,
                    s10ARounds = s10ARounds,
                    s10BRounds = s10BRounds,
                    rumblesReceived = lastRumblesReceived,
                    rumblesSent = lastRumblesSent,
                    s9MaxCoalesced = lastS9MaxCoalesced,
                    s10MaxCoalesced = lastS10MaxCoalesced,
                ),
            )
        }
    }

    private class BenchConfig(
        val rounds: Int,
        val warmup: Int,
        val reports: Int,
    )

    private class BenchSummaryInput(
        val config: BenchConfig,
        val s9Rounds: List<BenchStats>,
        val s10ARounds: List<BenchStats>,
        val s10BRounds: List<BenchStats>,
        val rumblesReceived: Int,
        val rumblesSent: Int,
        val s9MaxCoalesced: Int,
        val s10MaxCoalesced: Int,
    )

    private fun printRound(
        roundNumber: Int,
        s9: S9Result,
        s10: S10Result,
    ) {
        println(
            String.format(
                Locale.US,
                "  round %2d: S9 p50=%.1f p95=%.1f p99=%.1f | " +
                    "S10A p50=%.1f p95=%.1f p99=%.1f | S10B p50=%.1f p95=%.1f p99=%.1f (rumbles %d/%d, maxCoal %d)",
                roundNumber,
                s9.stats.p50Us,
                s9.stats.p95Us,
                s9.stats.p99Us,
                s10.a.p50Us,
                s10.a.p95Us,
                s10.a.p99Us,
                s10.b.p50Us,
                s10.b.p95Us,
                s10.b.p99Us,
                s10.rumblesReceived,
                s10.rumblesSent,
                s10.maxCoalesced,
            ),
        )
    }

    private fun printSummary(summary: BenchSummaryInput) {
        println(
            String.format(
                Locale.US,
                "MOONLIGHT_BENCH_SUMMARY rounds=%d warmup=%d reports=%d%n" +
                    "  S9  MoonA: p50=%.1f us  p95=%.1f us  p99=%.1f us  max=%.1f us  maxCoal=%d%n" +
                    "  S10 MoonA: p50=%.1f us  p95=%.1f us  p99=%.1f us  max=%.1f us%n" +
                    "  S10 MoonB: p50=%.1f us  p95=%.1f us  p99=%.1f us  max=%.1f us  rumbles=%d/%d  maxCoal=%d",
                summary.config.rounds,
                summary.config.warmup,
                summary.config.reports,
                medianDouble(summary.s9Rounds.map(BenchStats::p50Us)),
                medianDouble(summary.s9Rounds.map(BenchStats::p95Us)),
                medianDouble(summary.s9Rounds.map(BenchStats::p99Us)),
                medianDouble(summary.s9Rounds.map(BenchStats::maxUs)),
                summary.s9MaxCoalesced,
                medianDouble(summary.s10ARounds.map(BenchStats::p50Us)),
                medianDouble(summary.s10ARounds.map(BenchStats::p95Us)),
                medianDouble(summary.s10ARounds.map(BenchStats::p99Us)),
                medianDouble(summary.s10ARounds.map(BenchStats::maxUs)),
                medianDouble(summary.s10BRounds.map(BenchStats::p50Us)),
                medianDouble(summary.s10BRounds.map(BenchStats::p95Us)),
                medianDouble(summary.s10BRounds.map(BenchStats::p99Us)),
                medianDouble(summary.s10BRounds.map(BenchStats::maxUs)),
                summary.rumblesReceived,
                summary.rumblesSent,
                summary.s10MaxCoalesced,
            ),
        )
    }

    private fun envInt(
        name: String,
        fallback: Int,
    ): Int = System.getenv(name)?.toIntOrNull() ?: fallback

    private data class S9Result(
        val stats: BenchStats,
        val maxCoalesced: Int,
    )

    private fun runS9(
        warmup: Int,
        reports: Int,
    ): S9Result {
        val sendNs = LongArray(reports)
        val latencyNs = LongArray(reports)
        val receivedMeasured = AtomicInteger(0)
        val allReceived = CountDownLatch(1)

        val recorder = S9LatencyRecorder(warmup, reports, sendNs, latencyNs, receivedMeasured, allReceived)
        val peer =
            MoonlightLoopbackPeer(
                rikey = rikey,
                onControllerMulti = recorder::onMulti,
            )
        val transport = UdpControlTransport("127.0.0.1", peer.port)
        val session =
            MoonlightControlSession(
                rikey = rikey,
                enetConnectData = 0x1234,
                transport = transport,
                clock = System::currentTimeMillis,
            )
        val pumpRunning = AtomicBoolean(true)
        var pumpThread: Thread? = null
        try {
            assertTrue("S9 handshake failed", session.connect(handshakeTimeoutMs = 2000))
            session.enableAsyncPump()
            pumpThread = Thread(PumpThreadRunner(session, pumpRunning), "bench-s9-pump").also { it.start() }

            val done = CountDownLatch(1)
            val startNs = System.nanoTime() + 5_000_000L
            val prod =
                Thread(
                    PacedProducerRunner(session, 0, 0b01, startNs, PERIOD_1KHZ_NS, warmup, reports, sendNs, done),
                    "bench-s9-prod-a",
                )
            prod.start()
            assertTrue("S9 producer timed out", done.await(15, TimeUnit.SECONDS))
            assertTrue("S9 host receive timed out (got ${receivedMeasured.get()}/$reports)", allReceived.await(5, TimeUnit.SECONDS))
            assertEquals("S9 sequence errors", 0, peer.seqErrors.get())
            assertEquals("S9 decrypt errors", 0, peer.decryptErrors.get())
            return S9Result(statsOf(latencyNs), peer.maxCommandsInOneDatagram.get())
        } finally {
            pumpRunning.set(false)
            session.requestStop()
            pumpThread?.join(2000)
            session.stop()
            peer.close()
        }
    }

    private data class S10Result(
        val a: BenchStats,
        val b: BenchStats,
        val rumblesSent: Int,
        val rumblesReceived: Int,
        val maxCoalesced: Int,
    )

    private fun runS10(
        warmup: Int,
        reports: Int,
    ): S10Result {
        val padA = PadSamples(reports)
        val padB = PadSamples(reports)
        val rumblesReceived = AtomicInteger(0)
        val allReceived = CountDownLatch(2)
        val recorder = S10LatencyRecorder(warmup, reports, padA, padB, allReceived, rumblesReceived)
        val peer = MoonlightLoopbackPeer(rikey, rumbleIntervalMs = RUMBLE_INTERVAL_MS, onControllerMulti = recorder::onMulti)
        val session =
            MoonlightControlSession(
                rikey = rikey,
                enetConnectData = 0x1234,
                transport = UdpControlTransport("127.0.0.1", peer.port),
                clock = System::currentTimeMillis,
                onEvent = recorder::onEvent,
            )
        val pumpRunning = AtomicBoolean(true)
        var pumpThread: Thread? = null
        try {
            assertTrue("S10 handshake failed", session.connect(handshakeTimeoutMs = 2000))
            session.enableAsyncPump()
            pumpThread = Thread(PumpThreadRunner(session, pumpRunning), "bench-s10-pump").also { it.start() }
            runTwoProducers(session, warmup, reports, padA, padB)
            assertTrue(
                "S10 host receive timed out (A=${padA.received.get()}/$reports, B=${padB.received.get()}/$reports)",
                allReceived.await(5, TimeUnit.SECONDS),
            )
            assertEquals("S10 sequence errors", 0, peer.seqErrors.get())
            assertEquals("S10 decrypt errors", 0, peer.decryptErrors.get())
            val sentRumbles = peer.rumblesSent.get()
            assertTrue("S10 expected host rumbles (got ${rumblesReceived.get()}/$sentRumbles)", rumblesReceived.get() > 0)
            return S10Result(
                statsOf(padA.latencyNs),
                statsOf(padB.latencyNs),
                sentRumbles,
                rumblesReceived.get(),
                peer.maxCommandsInOneDatagram.get(),
            )
        } finally {
            pumpRunning.set(false)
            session.requestStop()
            pumpThread?.join(2000)
            session.stop()
            peer.close()
        }
    }

    private fun runTwoProducers(
        session: MoonlightControlSession,
        warmup: Int,
        reports: Int,
        padA: PadSamples,
        padB: PadSamples,
    ) {
        val done = CountDownLatch(2)
        val startNs = System.nanoTime() + 5_000_000L
        Thread(PacedProducerRunner(session, 0, 0b11, startNs, PERIOD_1KHZ_NS, warmup, reports, padA.sendNs, done), "bench-s10-a").start()
        Thread(PacedProducerRunner(session, 1, 0b11, startNs, PERIOD_1KHZ_NS, warmup, reports, padB.sendNs, done), "bench-s10-b").start()
        assertTrue("S10 producers timed out", done.await(15, TimeUnit.SECONDS))
    }

    private companion object {
        const val PERIOD_1KHZ_NS = 1_000_000L
        const val RUMBLE_INTERVAL_MS = 10L
        const val DEFAULT_SMOKE_ROUNDS = 1
        const val DEFAULT_SMOKE_WARMUP = 50
        const val DEFAULT_SMOKE_REPORTS = 200
    }
}
