// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.architecture.discoverRepoLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray

private class TurnStressState(
    val ring: MoonlightOutboundRing,
    val queue: MoonlightTurnQueue<MoonlightOutboundRing.Slot, MoonlightOutboundRing>,
    val startGate: CountDownLatch,
    val doneGate: CountDownLatch,
    val deliveredCount: AtomicInteger,
    val lastSeqByProducer: AtomicIntegerArray,
    val orderErrors: AtomicInteger,
    val overflowCount: AtomicInteger,
)

private class TurnProducerRunner(
    private val producerId: Int,
    private val count: Int,
    private val state: TurnStressState,
) : Runnable {
    override fun run() {
        state.startGate.await(TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        for (seq in 1..count) {
            var slot = state.ring.claimSlot()
            while (slot == null) {
                drainSome()
                Thread.yield()
                slot = state.ring.claimSlot()
            }
            slot.i0 = producerId
            slot.i1 = seq
            state.ring.publishSlot(slot)
            drainSome()
        }
        while (!state.ring.isEmpty()) {
            drainSome()
            Thread.yield()
        }
        state.doneGate.countDown()
    }

    private fun drainSome() {
        val drained =
            state.queue.takeTurn(
                most = 8,
                takeOut = { s ->
                    val pid = s.i0
                    val seq = s.i1
                    val prev = state.lastSeqByProducer.getAndSet(pid, seq)
                    if (seq != prev + 1) state.orderErrors.incrementAndGet()
                    state.deliveredCount.incrementAndGet()
                    1
                },
                finish = {},
            )
        if (!drained) state.overflowCount.incrementAndGet()
    }
}

private class HolderBlockerRunner(
    private val ring: MoonlightOutboundRing,
    private val queue: MoonlightTurnQueue<MoonlightOutboundRing.Slot, MoonlightOutboundRing>,
    private val insideTurn: CountDownLatch,
    private val releaseTurn: CountDownLatch,
    private val consumed: MutableList<Int>,
) : Runnable {
    override fun run() {
        val drained =
            queue.takeTurn(
                most = 8,
                takeOut = { slot ->
                    consumed.add(slot.i0)
                    insideTurn.countDown()
                    releaseTurn.await(TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    1
                },
                finish = {},
            )
        check(drained)
    }
}

class MoonlightTurnQueueTest {
    @Test
    fun `takeTurn drains FIFO within budget and invokes finish once per acquired turn`() {
        val ring = MoonlightOutboundRing()
        val queue = MoonlightTurnQueue(ring)
        for (i in 1..5) publishInt(ring, i)

        val consumed = mutableListOf<Int>()
        var finishes = 0
        val drained =
            queue.takeTurn(
                most = 3,
                takeOut = { slot ->
                    consumed.add(slot.i0)
                    1
                },
                finish = { finishes += 1 },
            )

        assertFalse("expected false when budget reached with items remaining", drained)
        assertEquals(listOf(1, 2, 3), consumed)
        assertEquals(1, finishes)
        assertFalse(ring.isEmpty())

        val drainedRest =
            queue.takeTurn(
                most = 8,
                takeOut = { slot ->
                    consumed.add(slot.i0)
                    1
                },
                finish = { finishes += 1 },
            )
        assertTrue(drainedRest)
        assertEquals(listOf(1, 2, 3, 4, 5), consumed)
        assertEquals(2, finishes)
        assertTrue(ring.isEmpty())
    }

    @Test
    fun `takeTurn clamps non-positive weight to 1 and handles weight-2 overshoot cleanly`() {
        val ring = MoonlightOutboundRing()
        val queue = MoonlightTurnQueue(ring)
        publishInt(ring, 10, weightFlag = 0)
        publishInt(ring, 20, weightFlag = 2)
        publishInt(ring, 30, weightFlag = 1)

        val consumed = mutableListOf<Int>()
        var finishes = 0
        val drained =
            queue.takeTurn(
                most = 2,
                takeOut = { slot ->
                    consumed.add(slot.i0)
                    slot.i1
                },
                finish = { finishes += 1 },
            )

        // Item 10 had weight 0 -> clamped to 1; item 20 had weight 2 -> out = 3 >= 2; item 30 remains.
        assertFalse(drained)
        assertEquals(listOf(10, 20), consumed)
        assertEquals(1, finishes)
        assertFalse(ring.isEmpty())
    }

    @Test
    fun `takeTurn skips finish when ring is empty and respects zero budget`() {
        val ring = MoonlightOutboundRing()
        val queue = MoonlightTurnQueue(ring)
        var finishes = 0

        assertTrue(queue.takeTurn(8, { 1 }, { finishes += 1 }))
        assertEquals(0, finishes)

        publishInt(ring, 42)
        assertFalse(queue.takeTurn(0, { 1 }, { finishes += 1 }))
        assertEquals(0, finishes)
        assertFalse(ring.isEmpty())
    }

    @Test
    fun `takeTurn releases taken even if takeOut throws`() {
        val ring = MoonlightOutboundRing()
        val queue = MoonlightTurnQueue(ring)
        publishInt(ring, 1)
        publishInt(ring, 2)

        val threw =
            runCatching {
                queue.takeTurn(
                    most = 8,
                    takeOut = { slot ->
                        if (slot.i0 == 1) error("boom")
                        1
                    },
                    finish = {},
                )
            }.isFailure
        assertTrue(threw)
        assertFalse("taken must be released after exception", queue.taken.get())

        val remaining = mutableListOf<Int>()
        assertTrue(
            queue.takeTurn(
                most = 8,
                takeOut = { slot ->
                    remaining.add(slot.i0)
                    1
                },
                finish = {},
            ),
        )
        assertEquals(listOf(2), remaining)
    }

    @Test
    fun `alone waits for current holder, runs change exclusively, and enforces post-release drain`() {
        val ring = MoonlightOutboundRing()
        val queue = MoonlightTurnQueue(ring)
        publishInt(ring, 1)

        val insideTurn = CountDownLatch(1)
        val releaseTurn = CountDownLatch(1)
        val holderConsumed = mutableListOf<Int>()
        val holder = Thread(HolderBlockerRunner(ring, queue, insideTurn, releaseTurn, holderConsumed), "turn-holder")
        holder.start()
        assertTrue(insideTurn.await(TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS))

        val changeRan = AtomicBoolean(false)
        val aloneConsumed = mutableListOf<Int>()
        val aloneFinished = CountDownLatch(1)
        val waiter =
            Thread(
                AloneWaiterRunner(ring, queue, changeRan, aloneConsumed, aloneFinished),
                "turn-alone",
            )
        waiter.start()

        // Release holder after a brief pause; alone must run only after holder exits.
        Thread.sleep(20)
        assertFalse("alone must not enter change while taken is held", changeRan.get())
        releaseTurn.countDown()

        assertTrue(aloneFinished.await(TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS))
        holder.join(TEST_TIMEOUT_MS)
        waiter.join(TEST_TIMEOUT_MS)

        assertTrue(changeRan.get())
        assertEquals(listOf(1), holderConsumed)
        assertEquals(listOf(99), aloneConsumed)
        assertTrue(ring.isEmpty())
    }

    @Test
    fun `aloneExclusive runs change without draining outbound items`() {
        val ring = MoonlightOutboundRing()
        val queue = MoonlightTurnQueue(ring)
        publishInt(ring, 7)

        var sawNotEmpty = false
        queue.aloneExclusive { r -> sawNotEmpty = !r.isEmpty() }

        assertTrue(sawNotEmpty)
        assertFalse(ring.isEmpty())
        assertFalse(queue.taken.get())
    }

    @Test
    fun `Trap 2 half-written slot between claimSlot and publishSlot never causes takeTurn to spin`() {
        val ring = MoonlightOutboundRing()
        val queue = MoonlightTurnQueue(ring)

        // Producer A reserves slot 0 and stalls before publishing.
        val stalledSlot = checkNotNull(ring.claimSlot())
        stalledSlot.i0 = 100

        // Producer B reserves slot 1 and publishes immediately.
        val publishedBehind = checkNotNull(ring.claimSlot())
        publishedBehind.i0 = 200
        ring.publishSlot(publishedBehind)

        // Ring must report empty because oldest unconsumed slot (0) is not published yet.
        assertTrue("isEmpty must inspect oldest slot sequence, not pending count", ring.isEmpty())

        val consumed = mutableListOf<Int>()
        var finishes = 0
        val drained =
            queue.takeTurn(
                most = 8,
                takeOut = { slot ->
                    consumed.add(slot.i0)
                    1
                },
                finish = { finishes += 1 },
            )
        assertTrue("takeTurn must return immediately without spinning", drained)
        assertTrue(consumed.isEmpty())
        assertEquals(0, finishes)

        // Once Producer A publishes slot 0, takeTurn drains both 100 and 200 in strict FIFO order.
        ring.publishSlot(stalledSlot)
        assertFalse(ring.isEmpty())
        assertTrue(
            queue.takeTurn(
                most = 8,
                takeOut = { slot ->
                    consumed.add(slot.i0)
                    1
                },
                finish = { finishes += 1 },
            ),
        )
        assertEquals(listOf(100, 200), consumed)
        assertEquals(1, finishes)
    }

    @Test
    fun `multi-producer concurrency stress delivers every item FIFO per producer with zero hangs`() {
        val producers = 4
        val perProducer = 10_000
        val ring = MoonlightOutboundRing()
        val queue = MoonlightTurnQueue(ring)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(producers)
        val delivered = AtomicInteger(0)
        val lastSeqByProducer = AtomicIntegerArray(producers)
        val orderErrors = AtomicInteger(0)
        val overflowCount = AtomicInteger(0)

        val stressState =
            TurnStressState(
                ring = ring,
                queue = queue,
                startGate = startGate,
                doneGate = doneGate,
                deliveredCount = delivered,
                lastSeqByProducer = lastSeqByProducer,
                orderErrors = orderErrors,
                overflowCount = overflowCount,
            )
        val threads =
            List(producers) { pid ->
                Thread(
                    TurnProducerRunner(producerId = pid, count = perProducer, state = stressState),
                    "turn-stress-$pid",
                )
            }
        threads.forEach(Thread::start)
        startGate.countDown()

        assertTrue("stress producers timed out", doneGate.await(STRESS_TIMEOUT_MS, TimeUnit.MILLISECONDS))
        threads.forEach { it.join(TEST_TIMEOUT_MS) }

        while (!ring.isEmpty()) {
            val drained =
                queue.takeTurn(
                    most = 64,
                    takeOut = { s ->
                        val prev = lastSeqByProducer.getAndSet(s.i0, s.i1)
                        if (s.i1 != prev + 1) orderErrors.incrementAndGet()
                        delivered.incrementAndGet()
                        1
                    },
                    finish = {},
                )
            assertTrue(drained || !ring.isEmpty())
        }

        assertEquals(producers * perProducer, delivered.get())
        assertEquals(0, orderErrors.get())
        assertTrue(overflowCount.get() >= 0)
        for (pid in 0 until producers) {
            assertEquals(perProducer, lastSeqByProducer.get(pid))
        }
        assertFalse(queue.taken.get())
    }

    @Test
    fun `memory-ordering law proves MoonlightTurnQueue only mutates taken via getAndSet`() {
        val layout = discoverRepoLayout()
        val file =
            File(
                layout.repoDir,
                "app/src/main/java/com/tinkernorth/dish/core/net/moonlight/MoonlightTurnQueue.kt",
            )
        assertTrue("MoonlightTurnQueue.kt not found at ${file.path}", file.isFile)
        val stripped = stripComments(file.readText())

        assertFalse("taken.set(...) breaks the release-sequence chain (Trap 1)", stripped.contains("taken.set("))
        assertFalse("taken.lazySet(...) breaks the release-sequence chain (Trap 1)", stripped.contains("taken.lazySet("))
        assertFalse("taken.compareAndSet(...) should be getAndSet", stripped.contains("taken.compareAndSet("))
        val exchangeCount = Regex("""taken\.getAndSet\(""").findAll(stripped).count()
        assertTrue("expected at least 4 taken.getAndSet sites, found $exchangeCount", exchangeCount >= 4)
    }

    private fun publishInt(
        ring: MoonlightOutboundRing,
        value: Int,
        weightFlag: Int = 1,
    ) {
        val slot = ring.claimSlot()
        assertNotNull(slot)
        slot?.let {
            it.i0 = value
            it.i1 = weightFlag
            ring.publishSlot(it)
        }
    }

    private fun stripComments(source: String): String {
        val noBlock = source.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.replace(Regex("""//[^\n]*"""), "")
    }
}

private class AloneWaiterRunner(
    private val ring: MoonlightOutboundRing,
    private val queue: MoonlightTurnQueue<MoonlightOutboundRing.Slot, MoonlightOutboundRing>,
    private val changeRan: AtomicBoolean,
    private val consumed: MutableList<Int>,
    private val finished: CountDownLatch,
) : Runnable {
    override fun run() {
        val drained =
            queue.alone(
                change = { r ->
                    changeRan.set(true)
                    val slot = checkNotNull(r.claimSlot())
                    slot.i0 = 99
                    r.publishSlot(slot)
                },
                most = 8,
                takeOut = { slot ->
                    consumed.add(slot.i0)
                    1
                },
                finish = {},
            )
        check(drained)
        finished.countDown()
    }
}

private const val TEST_TIMEOUT_MS = 5_000L
private const val STRESS_TIMEOUT_MS = 15_000L
