// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.freshAppInstanceOf
import com.tinkernorth.dish.core.net.moonlight.enet.EnetProtocol
import com.tinkernorth.dish.core.net.moonlight.enet.EnetWriter
import com.tinkernorth.dish.core.net.moonlight.enet.commandHeader
import com.tinkernorth.dish.source.connection.moonlight.UdpControlTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import java.util.function.LongSupplier
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val DS_CONNECT_ID = 0x5EED
private const val DS_HOST_SESSION = 1
private const val DS_CLIENT_SESSION = 2
private const val DS_TIMEOUT_MS = 5_000L

private fun dsSyntheticAesKey(): ByteArray = ByteArray(16) { (it * 13 + 7).toByte() }

private fun ignoreMoonlightEvent(event: MoonlightEvent) {
    check(event.toString().isNotEmpty())
}

private fun dsVerifyConnect(): ByteArray {
    val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.VERIFY_CONNECT_LEN)
    w.u16(EnetProtocol.HEADER_FLAG_SENT_TIME or (DS_HOST_SESSION shl EnetProtocol.HEADER_SESSION_SHIFT))
    w.u16(10)
    commandHeader(w, EnetProtocol.COMMAND_VERIFY_CONNECT or EnetProtocol.FLAG_ACKNOWLEDGE, EnetProtocol.SYSTEM_CHANNEL, 1)
    w.u16(0x0042)
    w.u8(DS_HOST_SESSION)
    w.u8(DS_CLIENT_SESSION)
    w.u32(EnetProtocol.DEFAULT_MTU)
    w.u32(EnetProtocol.MINIMUM_WINDOW_SIZE)
    w.u32(1)
    w.u32(0)
    w.u32(0)
    w.u32(EnetProtocol.PACKET_THROTTLE_INTERVAL)
    w.u32(EnetProtocol.PACKET_THROTTLE_ACCELERATION)
    w.u32(EnetProtocol.PACKET_THROTTLE_DECELERATION)
    w.u32(DS_CONNECT_ID)
    return w.toByteArray()
}

private fun dsHostReliable(
    seq: Int,
    sealed: ByteArray,
): ByteArray {
    val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.SEND_RELIABLE_HEADER_LEN + sealed.size)
    w.u16(EnetProtocol.HEADER_FLAG_SENT_TIME or (DS_HOST_SESSION shl EnetProtocol.HEADER_SESSION_SHIFT))
    w.u16(20)
    commandHeader(w, EnetProtocol.COMMAND_SEND_RELIABLE or EnetProtocol.FLAG_ACKNOWLEDGE, 0, seq)
    w.u16(sealed.size)
    w.bytes(sealed)
    return w.toByteArray()
}

private fun dsSealedRumble(
    key: ByteArray,
    seq: Int,
): ByteArray {
    val plaintext =
        ByteBuffer
            .allocate(14)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putShort(EVENT_RUMBLE_DATA.toShort())
            .putShort(10)
            .putInt(0)
            .putShort(0)
            .putShort(0x1111)
            .putShort(0x2222)
            .array()
    return MoonlightHotSealer(key).sealWithSeq(seq, plaintext)
}

private fun dsExtractSealedPayloads(datagrams: List<ByteArray>): List<ByteArray> {
    val out = mutableListOf<ByteArray>()
    for (datagram in datagrams) {
        val buf = ByteBuffer.wrap(datagram).order(ByteOrder.BIG_ENDIAN)
        if (buf.remaining() < EnetProtocol.FULL_HEADER_LEN) continue
        buf.short
        buf.short
        while (buf.remaining() >= EnetProtocol.COMMAND_HEADER_LEN) {
            val cmd = buf.get().toInt() and EnetProtocol.COMMAND_MASK
            buf.get()
            buf.short
            if (cmd != EnetProtocol.COMMAND_SEND_RELIABLE || buf.remaining() < 2) break
            val len = buf.short.toInt() and EnetProtocol.U16_MASK
            if (buf.remaining() < len) break
            val sealed = ByteArray(len)
            buf.get(sealed)
            out += sealed
        }
    }
    return out
}

private fun dsControlSeqOf(sealed: ByteArray): Int = ByteBuffer.wrap(sealed, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int

private class DirectTestTransport : MoonlightControlSession.Transport {
    val sent = CopyOnWriteArrayList<ByteArray>()
    val inbound = java.util.concurrent.ConcurrentLinkedQueue<ByteArray>()
    val wakeups = AtomicInteger(0)
    val closed = AtomicBoolean(false)
    val lastSenderThread = AtomicReference<Thread?>(null)

    override fun send(datagram: ByteArray) {
        send(datagram, datagram.size)
    }

    override fun send(
        datagram: ByteArray,
        length: Int,
    ) {
        lastSenderThread.set(Thread.currentThread())
        sent.add(datagram.copyOf(length))
    }

    override fun receive(timeoutMs: Int): ByteArray? = inbound.poll()

    override fun wakeup() {
        wakeups.incrementAndGet()
    }

    override fun close() {
        closed.set(true)
    }
}

private class FlushGate(
    private val armFirst: AtomicBoolean = AtomicBoolean(true),
) {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)

    fun beforeFlush() {
        if (armFirst.compareAndSet(true, false)) {
            entered.countDown()
            release.await(DS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
    }
}

private class ReentrantEventHandler(
    private val callStop: Boolean,
) {
    var session: MoonlightControlSession? = null
    val received = AtomicInteger(0)

    fun onEvent(event: MoonlightEvent) {
        if (event !is MoonlightEvent.Rumble) return
        received.incrementAndGet()
        val live = session ?: return
        if (callStop) {
            live.stop()
        } else {
            live.sendControllerState(0, 1, BTN_A, 0, 0, 10, 20, 0, 0)
        }
    }
}

private class MultiBurstProducer(
    private val session: MoonlightControlSession,
    private val controllerNumber: Int,
    private val count: Int,
    private val startGate: CountDownLatch,
    private val doneGate: CountDownLatch,
    private val paceUs: Long = 0L,
) : Runnable {
    override fun run() {
        startGate.await(DS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        for (i in 1..count) {
            session.sendControllerState(controllerNumber, 0b111, BTN_A, i and 0xFF, 0, i, 0, 0, 0)
            if (paceUs > 0L) LockSupport.parkNanos(paceUs * 1_000L)
        }
        doneGate.countDown()
    }
}

private class StopRaceRunner(
    private val session: MoonlightControlSession,
    private val delayUs: Long,
    private val startGate: CountDownLatch,
    private val doneGate: CountDownLatch,
) : Runnable {
    override fun run() {
        startGate.await(DS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        if (delayUs > 0L) LockSupport.parkNanos(delayUs * 1_000L)
        session.stop()
        doneGate.countDown()
    }
}

private class BackgroundPumpRunner(
    private val session: MoonlightControlSession,
    private val running: AtomicBoolean,
) : Runnable {
    override fun run() {
        while (running.get() && session.state == MoonlightControlSession.State.CONNECTED) {
            session.pump()
        }
    }
}

private class ZeroAllocSliceTransport : MoonlightControlSession.Transport {
    var sends = 0
        private set
    private var handshakeReply: ByteArray? = dsVerifyConnect()

    override fun send(datagram: ByteArray) {
        sends += 1
    }

    override fun send(
        datagram: ByteArray,
        length: Int,
    ) {
        sends += 1
    }

    override fun receive(timeoutMs: Int): ByteArray? {
        val reply = handshakeReply
        handshakeReply = null
        return reply
    }

    override fun receiveInto(
        dst: ByteArray,
        timeoutMs: Int,
    ): Int {
        val reply = handshakeReply ?: return 0
        handshakeReply = null
        reply.copyInto(dst, 0, 0, reply.size)
        return reply.size
    }

    override fun close() = Unit
}

private class ZeroAllocStubAead : MoonlightHotSealer.ControlAead {
    override fun sealGcm(
        seq: Int,
        v2Iv: Boolean,
        plain: ByteArray,
        plainLen: Int,
        outBuf: ByteArray,
    ): Int {
        System.arraycopy(plain, 0, outBuf, 0, plainLen)
        return plainLen + GCM_TAG_LEN
    }
}

internal class DirectHotZeroAllocWorkload : Runnable {
    private val transport = ZeroAllocSliceTransport()
    private val session =
        MoonlightControlSession(
            rikey = dsSyntheticAesKey(),
            enetConnectData = 0x1234,
            transport = transport,
            clock = { 1_000L },
            enetRandom = { DS_CONNECT_ID },
            onEvent = ::ignoreMoonlightEvent,
            useV2Iv = false,
            aeadOverride = ZeroAllocStubAead(),
            beforeFlushForTesting = null,
        )

    init {
        check(session.connect())
        session.enableAsyncPump()
    }

    override fun run() {
        // 15 sends fit inside the 256-slot slab across warmup + measured runs without acking.
        // We send controller state, motion, and touch to prove all hot kinds allocate 0 bytes.
        session.sendControllerState(0, 1, BTN_A, 10, 20, 100, -100, 0, 0)
        session.sendControllerMotion(0, MOTION_TYPE_GYRO, 1.5f, -2.5f, 0.5f)
        session.sendControllerTouch(0, TOUCH_EVENT_MOVE, 1, 0.5f, 0.5f, 1.0f)
        check(session.slabFallbackCount == 0)
    }
}

internal class DirectJcaOverheadWorkload : LongSupplier {
    private val key = dsSyntheticAesKey()
    private val transport = ZeroAllocSliceTransport()
    private val session = MoonlightControlSession(key, 0x1234, transport, { 1_000L }, { DS_CONNECT_ID })
    private val rawCipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val rawSpec = SecretKeySpec(key, "AES")
    private val rawIv = ByteArray(16)
    private val rawPlain = controllerMulti(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
    private val rawOut = ByteArray(rawPlain.size + GCM_TAG_LEN)
    private var rawSeq = 0

    init {
        check(session.connect())
        session.enableAsyncPump()
        repeat(10) {
            session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
            rawSealOnce()
        }
    }

    private fun rawSealOnce() {
        rawIv.fill(0)
        rawIv[0] = (rawSeq++ and 0xFF).toByte()
        rawCipher.init(Cipher.ENCRYPT_MODE, rawSpec, GCMParameterSpec(128, rawIv))
        rawCipher.doFinal(rawPlain, 0, rawPlain.size, rawOut, 0)
    }

    override fun getAsLong(): Long {
        val rawBytes = fewestAllocatedBytesDuring(5) { repeat(20) { rawSealOnce() } }
        val sessionBytes =
            fewestAllocatedBytesDuring(5) {
                repeat(20) { session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0) }
            }
        check(session.slabFallbackCount == 0)
        return sessionBytes - rawBytes
    }
}

internal class ContendedProducerZeroAllocWorkload : Runnable {
    private val gate = FlushGate()
    private val transport = ZeroAllocSliceTransport()
    private val session =
        MoonlightControlSession(
            rikey = dsSyntheticAesKey(),
            enetConnectData = 0x1234,
            transport = transport,
            clock = { 1_000L },
            enetRandom = { DS_CONNECT_ID },
            onEvent = ::ignoreMoonlightEvent,
            useV2Iv = false,
            aeadOverride = null,
            beforeFlushForTesting = gate::beforeFlush,
        )

    init {
        check(session.connect())
        session.enableAsyncPump()
        val holder = Thread(::holdTurn, "contended-alloc-holder")
        holder.start()
        check(gate.entered.await(DS_TIMEOUT_MS, TimeUnit.MILLISECONDS))
    }

    private fun holdTurn() {
        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
    }

    override fun run() {
        // Turn is held by holder thread; calling thread enqueues wait-free with real JCA configured.
        session.sendControllerState(0, 1, BTN_B, 0, 0, 0, 0, 0, 0)
    }

    fun release() {
        gate.release.countDown()
    }
}

internal class ConnectedIdlePumpZeroAllocWorkload : Runnable {
    private val transport = ZeroAllocSliceTransport()
    private var now = 1_000L
    private val session = MoonlightControlSession(dsSyntheticAesKey(), 0x1234, transport, { now }, { DS_CONNECT_ID })

    init {
        check(session.connect())
        session.enableAsyncPump()
    }

    override fun run() {
        repeat(50) {
            now += 1L
            session.pump()
        }
    }
}

internal class UdpTransportSliceZeroAllocWorkload : Runnable {
    private val sinkSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
    private val transport = UdpControlTransport("127.0.0.1", sinkSocket.localPort, preferNative = false)
    private val payloadA = ByteArray(64) { 0x33 }
    private val payloadB = ByteArray(12) { 0x44 }

    override fun run() {
        repeat(50) {
            transport.send(payloadA, payloadA.size)
            transport.send(payloadB, payloadB.size)
        }
    }

    fun close() {
        transport.close()
        sinkSocket.close()
    }
}

class MoonlightDirectSendTest {
    private val key = dsSyntheticAesKey()

    @Test
    fun `uncontended hot sends execute directly on caller thread with zero wakeups`() {
        val transport = DirectTestTransport()
        transport.inbound.add(dsVerifyConnect())
        val session = MoonlightControlSession(key, 0x1234, transport, { 1_000L }, { DS_CONNECT_ID })
        assertTrue(session.connect())
        transport.sent.clear()
        session.enableAsyncPump()
        val wakeupsBefore = transport.wakeups.get()

        session.sendControllerState(0, 1, BTN_A, 0, 0, 10, 20, 0, 0)
        session.sendControllerMotion(0, MOTION_TYPE_GYRO, 1f, 2f, 3f)
        session.sendControllerTouch(0, TOUCH_EVENT_DOWN, 1, 0.5f, 0.5f, 1f)

        assertEquals(3, transport.sent.size)
        assertEquals(Thread.currentThread(), transport.lastSenderThread.get())
        assertEquals(wakeupsBefore, transport.wakeups.get())
        assertEquals(0L, session.overflowWakeupCount)
        assertEquals(3L, session.directFlushCount)
    }

    @Test
    fun `contended producer returns wait-free with zero wakeups and holder drains queued items`() {
        val gate = FlushGate()
        val transport = DirectTestTransport()
        transport.inbound.add(dsVerifyConnect())
        val session =
            MoonlightControlSession(
                rikey = key,
                enetConnectData = 0x1234,
                transport = transport,
                clock = { 1_000L },
                enetRandom = { DS_CONNECT_ID },
                onEvent = ::ignoreMoonlightEvent,
                useV2Iv = false,
                aeadOverride = null,
                beforeFlushForTesting = gate::beforeFlush,
            )
        assertTrue(session.connect())
        transport.sent.clear()
        session.enableAsyncPump()
        val wakeupsBefore = transport.wakeups.get()

        val holder = Thread({ session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0) }, "ds-holder")
        holder.start()
        assertTrue(gate.entered.await(DS_TIMEOUT_MS, TimeUnit.MILLISECONDS))

        // Contended callers return immediately without waiting or waking transport.
        repeat(4) { i -> session.sendControllerState(1, 0b11, BTN_B, i, 0, 0, 0, 0, 0) }
        assertEquals(wakeupsBefore, transport.wakeups.get())

        gate.release.countDown()
        holder.join(DS_TIMEOUT_MS)

        // Holder flushed item 0 in turn 1, then re-checked ring and coalesced items 1..4 into 1 datagram.
        assertEquals(2, transport.sent.size)
        val payloads = dsExtractSealedPayloads(transport.sent)
        assertEquals(listOf(0, 1, 2, 3, 4), payloads.map(::dsControlSeqOf))
        assertEquals(wakeupsBefore, transport.wakeups.get())
    }

    @Test
    fun `overflow past MOST_PER_CALL caps holder work at 8, wakes pump once, and delivers 100 percent in order`() {
        val gate = FlushGate()
        val transport = DirectTestTransport()
        transport.inbound.add(dsVerifyConnect())
        val session =
            MoonlightControlSession(
                rikey = key,
                enetConnectData = 0x1234,
                transport = transport,
                clock = { 1_000L },
                enetRandom = { DS_CONNECT_ID },
                onEvent = ::ignoreMoonlightEvent,
                useV2Iv = false,
                aeadOverride = null,
                beforeFlushForTesting = gate::beforeFlush,
            )
        assertTrue(session.connect())
        transport.sent.clear()
        session.enableAsyncPump()
        val wakeupsBefore = transport.wakeups.get()

        val holder = Thread({ session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0) }, "ds-overflow-holder")
        holder.start()
        assertTrue(gate.entered.await(DS_TIMEOUT_MS, TimeUnit.MILLISECONDS))

        // Enqueue 12 more items while holder is parked (total 13 > MOST_PER_CALL=8).
        repeat(12) { i -> session.sendControllerState(0, 1, BTN_B, i, 0, 0, 0, 0, 0) }
        gate.release.countDown()
        holder.join(DS_TIMEOUT_MS)

        val afterHolder = dsExtractSealedPayloads(transport.sent)
        assertEquals("holder must cap work at MOST_PER_CALL (8)", 8, afterHolder.size)
        assertEquals(1L, session.overflowWakeupCount)
        assertEquals(wakeupsBefore + 1, transport.wakeups.get())

        // Pump drains remaining 5 items in strict FIFO order.
        session.pump()
        val all = dsExtractSealedPayloads(transport.sent)
        assertEquals((0..12).toList(), all.map(::dsControlSeqOf))
    }

    @Test
    fun `cold commands defer to pump when async pump is enabled and execute in order`() {
        val transport = DirectTestTransport()
        transport.inbound.add(dsVerifyConnect())
        val session = MoonlightControlSession(key, 0x1234, transport, { 1_000L }, { DS_CONNECT_ID })
        assertTrue(session.connect())
        transport.sent.clear()
        session.enableAsyncPump()
        val wakeupsBefore = transport.wakeups.get()

        session.sendControllerArrival(0, XBOX, 0x3F, 0xFFFF)
        session.sendControllerBattery(0, BATTERY_FULL, 100)
        session.sendRfi(10L, 12L)
        session.sendIdrRequest()
        session.sendControllerReplug(0, 0, PLAYSTATION, 0x3F, 0xFFFF)

        assertTrue("cold commands must defer to pump", transport.sent.isEmpty())
        assertEquals(wakeupsBefore + 5, transport.wakeups.get())

        session.pump()
        val payloads = dsExtractSealedPayloads(transport.sent)
        // Arrival(1) + Battery(1) + RFI(1) + IDR(1) + Replug(2) = 6 reliable commands.
        assertEquals((0..5).toList(), payloads.map(::dsControlSeqOf))
    }

    @Test
    fun `atomic replug stays consecutive in one datagram under concurrent controller multi crossfire`() {
        val transport = DirectTestTransport()
        transport.inbound.add(dsVerifyConnect())
        val session = MoonlightControlSession(key, 0x1234, transport, { 1_000L }, { DS_CONNECT_ID })
        assertTrue(session.connect())
        transport.sent.clear()
        session.enableAsyncPump()

        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(2)
        val p1 = Thread(MultiBurstProducer(session, 0, 100, startGate, doneGate), "replug-prod-0")
        val p2 = Thread(MultiBurstProducer(session, 1, 100, startGate, doneGate), "replug-prod-1")
        p1.start()
        p2.start()
        startGate.countDown()
        session.sendControllerReplug(2, 0b011, PLAYSTATION, 0x3F, 0xFFFF)
        assertTrue(doneGate.await(DS_TIMEOUT_MS, TimeUnit.MILLISECONDS))
        p1.join(DS_TIMEOUT_MS)
        p2.join(DS_TIMEOUT_MS)
        session.pump()

        val sealer = MoonlightHotSealer(key)
        val expectedUnplug = controllerMulti(2, 0b011, 0, 0, 0, 0, 0, 0, 0)
        val expectedArrival = controllerArrival(2, PLAYSTATION, 0x3F, 0xFFFF)
        var foundPairInSameDatagram = false
        for (datagram in transport.sent) {
            val cmds = dsExtractSealedPayloads(listOf(datagram))
            for (i in 0 until cmds.size - 1) {
                val pA = sealer.open(cmds[i])
                val pB = sealer.open(cmds[i + 1])
                val matchesUnplug = pA != null && pA.contentEquals(expectedUnplug)
                val matchesArrival = pB != null && pB.contentEquals(expectedArrival)
                if (matchesUnplug && matchesArrival) {
                    assertEquals(dsControlSeqOf(cmds[i]) + 1, dsControlSeqOf(cmds[i + 1]))
                    foundPairInSameDatagram = true
                }
            }
        }
        assertTrue("replug unplug+arrival must appear consecutively in one datagram", foundPairInSameDatagram)
    }

    @Test
    fun `re-entrant direct send inside onEvent and re-entrant stop inside onEvent never deadlock`() {
        val sendTransport = DirectTestTransport()
        sendTransport.inbound.add(dsVerifyConnect())
        val sendHandler = ReentrantEventHandler(callStop = false)
        val sendSession =
            MoonlightControlSession(key, 0x1234, sendTransport, { 1_000L }, { DS_CONNECT_ID }, sendHandler::onEvent)
        sendHandler.session = sendSession
        assertTrue(sendSession.connect())
        sendTransport.sent.clear()
        sendTransport.inbound.add(dsHostReliable(1, dsSealedRumble(key, 0)))

        sendSession.pump()
        assertEquals(1, sendHandler.received.get())
        assertEquals(1, dsExtractSealedPayloads(sendTransport.sent).size)
        sendSession.stop()

        val stopTransport = DirectTestTransport()
        stopTransport.inbound.add(dsVerifyConnect())
        val stopHandler = ReentrantEventHandler(callStop = true)
        val stopSession =
            MoonlightControlSession(key, 0x1234, stopTransport, { 1_000L }, { DS_CONNECT_ID }, stopHandler::onEvent)
        stopHandler.session = stopSession
        assertTrue(stopSession.connect())
        stopTransport.inbound.add(dsHostReliable(1, dsSealedRumble(key, 0)))

        stopSession.pump()
        assertEquals(1, stopHandler.received.get())
        assertEquals(MoonlightControlSession.State.CLOSED, stopSession.state)
        assertTrue(stopTransport.closed.get())
    }

    @Test
    fun `unkeyed or failed connect auto-closes transport and leaves CLOSED without caller stop`() {
        val badKeyTransport = DirectTestTransport()
        badKeyTransport.inbound.add(dsVerifyConnect())
        val badKeySession = MoonlightControlSession(ByteArray(0), 0x1234, badKeyTransport, { 1_000L }, { DS_CONNECT_ID })
        assertFalse(badKeySession.connect())
        assertEquals(MoonlightControlSession.State.CLOSED, badKeySession.state)
        assertTrue(badKeyTransport.closed.get())
        assertTrue(badKeyTransport.sent.isEmpty())

        var now = 0L
        val timeoutTransport = DirectTestTransport()
        val timeoutSession = MoonlightControlSession(key, 0x1234, timeoutTransport, { now.also { now += 250L } })
        assertFalse(timeoutSession.connect(handshakeTimeoutMs = 200))
        assertEquals(MoonlightControlSession.State.CLOSED, timeoutSession.state)
        assertTrue("failed connect must auto-close transport (Review 55 B1)", timeoutTransport.closed.get())
    }

    @Test
    fun `rapid stop vs connect handshake race never leaves CONNECTED or fires post-stop callbacks`() {
        val peer = MoonlightLoopbackPeer(key)
        try {
            val postStopEvents = AtomicInteger(0)
            for (i in 0 until 40) {
                val stopped = AtomicBoolean(false)
                val callbackCheck = PostStopCallbackCounter(stopped, postStopEvents)
                val session =
                    MoonlightControlSession(
                        rikey = key,
                        enetConnectData = 0x1234,
                        transport = UdpControlTransport("127.0.0.1", peer.port),
                        clock = System::currentTimeMillis,
                        onEvent = callbackCheck::onEvent,
                    )
                val startGate = CountDownLatch(1)
                val stopDone = CountDownLatch(1)
                val stopper =
                    Thread(
                        StopRaceRunner(session, delayUs = (i % 10) * 50L, startGate, stopDone),
                        "race-stop-$i",
                    )
                stopper.start()
                startGate.countDown()
                val connected = session.connect(handshakeTimeoutMs = 500)
                assertTrue(stopDone.await(DS_TIMEOUT_MS, TimeUnit.MILLISECONDS))
                stopper.join(DS_TIMEOUT_MS)
                stopped.set(true)
                assertEquals(
                    "iteration $i (connected=$connected) must end CLOSED after stop()",
                    MoonlightControlSession.State.CLOSED,
                    session.state,
                )
            }
            assertEquals(0, postStopEvents.get())
        } finally {
            peer.close()
        }
    }

    @Test
    fun `concurrent stop during active multi-producer sends and pump is clean and sends zero post-stop packets`() {
        val peer = MoonlightLoopbackPeer(key)
        val transport = UdpControlTransport("127.0.0.1", peer.port)
        val session = MoonlightControlSession(key, 0x1234, transport, System::currentTimeMillis)
        val pumpRunning = AtomicBoolean(true)
        var pumpThread: Thread? = null
        try {
            assertTrue(session.connect(handshakeTimeoutMs = 2_000))
            session.enableAsyncPump()
            pumpThread = Thread(BackgroundPumpRunner(session, pumpRunning), "ds-stop-pump").also { it.start() }

            val startGate = CountDownLatch(1)
            val doneGate = CountDownLatch(3)
            val producers = List(3) { idx -> Thread(MultiBurstProducer(session, idx, 500, startGate, doneGate), "ds-sp-$idx") }
            producers.forEach(Thread::start)
            startGate.countDown()
            Thread.sleep(5)

            // Fire two concurrent stop() calls while producers and pump are active.
            val s1 = Thread(session::stop, "ds-stop-1")
            val s2 = Thread(session::stop, "ds-stop-2")
            s1.start()
            s2.start()
            s1.join(DS_TIMEOUT_MS)
            s2.join(DS_TIMEOUT_MS)
            pumpRunning.set(false)
            pumpThread.join(DS_TIMEOUT_MS)
            assertTrue(doneGate.await(DS_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            producers.forEach { it.join(DS_TIMEOUT_MS) }

            assertEquals(MoonlightControlSession.State.CLOSED, session.state)
            // Wait for the loopback peer thread to drain any pre-stop datagrams still buffered in the kernel socket.
            val datagramsAfterStop = awaitQuiescentCount(peer.receivedDatagrams)
            session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
            Thread.sleep(30)
            assertEquals("zero packets may be sent after stop()", datagramsAfterStop, peer.receivedDatagrams.get())
        } finally {
            pumpRunning.set(false)
            pumpThread?.join(DS_TIMEOUT_MS)
            session.stop()
            peer.close()
        }
    }

    @Test
    fun `3-producer plus 100 Hz host rumble crossfire over real loopback UDP has zero errors`() {
        val rumblesReceived = AtomicInteger(0)
        val multiReceived = AtomicInteger(0)
        val rumbleCounter = RumbleEventCounter(rumblesReceived)
        val multiCounter = MultiCountSink(multiReceived)
        val peer = MoonlightLoopbackPeer(key, rumbleIntervalMs = 10L, onControllerMulti = multiCounter::onMulti)
        val transport = UdpControlTransport("127.0.0.1", peer.port)
        val session = MoonlightControlSession(key, 0x1234, transport, System::currentTimeMillis, onEvent = rumbleCounter::onEvent)
        val pumpRunning = AtomicBoolean(true)
        var pumpThread: Thread? = null
        try {
            assertTrue(session.connect(handshakeTimeoutMs = 2_000))
            session.enableAsyncPump()
            pumpThread = Thread(BackgroundPumpRunner(session, pumpRunning), "ds-xfire-pump").also { it.start() }

            val startGate = CountDownLatch(1)
            val doneGate = CountDownLatch(3)
            val producers =
                List(3) { idx ->
                    Thread(MultiBurstProducer(session, idx, 100, startGate, doneGate, paceUs = 500L), "ds-xf-$idx")
                }
            producers.forEach(Thread::start)
            startGate.countDown()
            assertTrue(doneGate.await(DS_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            producers.forEach { it.join(DS_TIMEOUT_MS) }

            val deadline = System.currentTimeMillis() + 3_000L
            while (multiReceived.get() < 300 && System.currentTimeMillis() < deadline) {
                Thread.sleep(5)
            }
            assertEquals(300, multiReceived.get())
            assertEquals(0, peer.seqErrors.get())
            assertEquals(0, peer.decryptErrors.get())
            assertEquals(0, session.slabFallbackCount)
            assertTrue("expected host rumbles to arrive during crossfire", rumblesReceived.get() > 0)
        } finally {
            pumpRunning.set(false)
            session.requestStop()
            pumpThread?.join(DS_TIMEOUT_MS)
            session.stop()
            peer.close()
        }
    }

    @Test
    fun `Ruling 9A Law 1 - direct uncontended hot sends allocate 0 bytes with zero-alloc AEAD`() {
        val workload = freshAppInstanceOf(DirectHotZeroAllocWorkload::class.java) as Runnable
        repeat(5) { workload.run() }
        val allocated = fewestAllocatedBytesDuring(5, workload::run)
        assertEquals("expected 0 bytes allocated on direct uncontended hot sends", 0L, allocated)
    }

    @Test
    fun `Ruling 9A Law 2 - direct uncontended send with JCA adds 0 Dish bytes over raw JCA seal`() {
        val overhead = (freshAppInstanceOf(DirectJcaOverheadWorkload::class.java) as LongSupplier).asLong
        assertTrue("expected <= 0 Dish-added bytes over raw JCA seal, got $overhead", overhead <= 0L)
    }

    @Test
    fun `Ruling 9A Law 3 - contended producer allocates 0 bytes even with real JCA AES-GCM`() {
        val workload = freshAppInstanceOf(ContendedProducerZeroAllocWorkload::class.java) as Runnable
        try {
            repeat(5) { workload.run() }
            val allocated = fewestAllocatedBytesDuring(5, workload::run)
            assertEquals("contended producer must allocate 0 bytes", 0L, allocated)
        } finally {
            workload.javaClass.getMethod("release").invoke(workload)
        }
    }

    @Test
    fun `Ruling 9A Law 4 - connected idle pump cycle allocates 0 bytes`() {
        val workload = freshAppInstanceOf(ConnectedIdlePumpZeroAllocWorkload::class.java) as Runnable
        repeat(5) { workload.run() }
        val allocated = fewestAllocatedBytesDuring(5, workload::run)
        assertEquals("connected idle pump cycle must allocate 0 bytes", 0L, allocated)
    }

    @Test
    fun `UdpControlTransport supports zero-alloc slice send, non-blocking receive, wakeup, and idempotent close`() {
        val peerSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val transport = UdpControlTransport("127.0.0.1", peerSocket.localPort)
        try {
            val recvBuf = ByteArray(128)
            assertEquals("non-blocking empty receive returns 0 immediately", 0, transport.receiveInto(recvBuf, 0))

            // Wakeup unblocks a timed receive promptly.
            val wakeDone = AtomicLong(0L)
            val waker =
                Thread(
                    DelayedWakeupRunner(transport, delayMs = 20L),
                    "udp-waker",
                )
            waker.start()
            val t0 = System.nanoTime()
            val n = transport.receiveInto(recvBuf, 2_000)
            wakeDone.set((System.nanoTime() - t0) / 1_000_000L)
            waker.join(DS_TIMEOUT_MS)
            assertEquals(0, n)
            assertTrue("wakeup should unblock far before 2000ms (took ${wakeDone.get()}ms)", wakeDone.get() < 500L)

            // Slice send delivers exact bytes and echoes back via receiveInto.
            val msg = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
            transport.send(msg, 5)
            val pktBuf = ByteArray(64)
            val pkt = DatagramPacket(pktBuf, pktBuf.size)
            peerSocket.soTimeout = 1_000
            peerSocket.receive(pkt)
            assertEquals(5, pkt.length)
            peerSocket.send(DatagramPacket(pktBuf, 5, pkt.socketAddress))
            assertEquals(5, transport.receiveInto(recvBuf, 1_000))
            assertEquals(5.toByte(), recvBuf[4])
        } finally {
            transport.close()
            transport.close() // idempotent
            peerSocket.close()
        }

        // Zero-alloc steady-state slice send on UdpControlTransport across 2 alternating buffers (N2).
        val sliceWorkload = freshAppInstanceOf(UdpTransportSliceZeroAllocWorkload::class.java) as Runnable
        try {
            repeat(5) { sliceWorkload.run() }
            val allocated = fewestAllocatedBytesDuring(5, sliceWorkload::run)
            assertEquals("UdpControlTransport 2-buffer alternating send must allocate 0 bytes", 0L, allocated)
        } finally {
            sliceWorkload.javaClass.getMethod("close").invoke(sliceWorkload)
        }
    }

    @Test
    fun `B2 UdpControlTransport suppresses PortUnreachableException on send and receiveInto`() {
        val closedSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val closedPort = closedSocket.localPort
        closedSocket.close()

        val transport = UdpControlTransport("127.0.0.1", closedPort, preferNative = false)
        try {
            val payload = ByteArray(32) { 0x5A }
            val recvBuf = ByteArray(128)
            repeat(6) {
                transport.send(payload, payload.size)
                assertEquals(0, transport.receiveInto(recvBuf, 10))
            }
        } finally {
            transport.close()
        }
    }

    @Test
    fun `B2 UdpControlTransport concurrent close racing active receiveInto never throws ClosedSelectorException`() {
        val peerSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        try {
            val failures = AtomicInteger(0)
            repeat(30) { iter ->
                val transport = UdpControlTransport("127.0.0.1", peerSocket.localPort, preferNative = false)
                val ready = CountDownLatch(1)
                val receiver = Thread(ReceiveRaceRunner(transport, ready, failures), "udp-close-rx-$iter")
                receiver.start()
                assertTrue(ready.await(DS_TIMEOUT_MS, TimeUnit.MILLISECONDS))
                Thread.yield()
                transport.close()
                receiver.join(DS_TIMEOUT_MS)
                assertFalse("receiver hung on iteration $iter", receiver.isAlive)
            }
            assertEquals("concurrent close racing receiveInto must never throw", 0, failures.get())
        } finally {
            peerSocket.close()
        }
    }

    @Test
    fun `N4 duplicate connect on an already connected session returns false without closing it`() {
        val transport = DirectTestTransport()
        transport.inbound.add(dsVerifyConnect())
        val session = MoonlightControlSession(key, 0x1234, transport, { 1_000L }, { DS_CONNECT_ID })
        assertTrue(session.connect())
        transport.sent.clear()

        assertFalse("duplicate connect must return false", session.connect())
        assertEquals("live session must remain CONNECTED", MoonlightControlSession.State.CONNECTED, session.state)
        assertFalse("transport must remain open", transport.closed.get())

        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
        assertEquals("live session must still send normally after duplicate connect", 1, transport.sent.size)
        session.stop()
    }
}

private class ReceiveRaceRunner(
    private val transport: UdpControlTransport,
    private val ready: CountDownLatch,
    private val failures: AtomicInteger,
) : Runnable {
    override fun run() {
        val buf = ByteArray(128)
        ready.countDown()
        val ok =
            runCatching {
                repeat(4) { transport.receiveInto(buf, 25) }
            }.isSuccess
        if (!ok) failures.incrementAndGet()
    }
}

private class PostStopCallbackCounter(
    private val stopped: AtomicBoolean,
    private val postStopEvents: AtomicInteger,
) {
    fun onEvent(event: MoonlightEvent) {
        if (stopped.get() && event is MoonlightEvent.Rumble) {
            postStopEvents.incrementAndGet()
        }
    }
}

private class RumbleEventCounter(
    private val count: AtomicInteger,
) {
    fun onEvent(event: MoonlightEvent) {
        if (event is MoonlightEvent.Rumble) count.incrementAndGet()
    }
}

private class MultiCountSink(
    private val count: AtomicInteger,
) {
    fun onMulti(
        ctrl: Int,
        seqTag: Int,
        recvNs: Long,
    ) {
        if (ctrl >= 0 && seqTag >= 0 && recvNs > 0L) count.incrementAndGet()
    }
}

private fun awaitQuiescentCount(counter: AtomicInteger): Int {
    val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500L)
    var last = counter.get()
    while (System.nanoTime() < deadlineNs) {
        Thread.sleep(25)
        val now = counter.get()
        if (now == last) return now
        last = now
    }
    return counter.get()
}

private class DelayedWakeupRunner(
    private val transport: UdpControlTransport,
    private val delayMs: Long,
) : Runnable {
    override fun run() {
        Thread.sleep(delayMs)
        transport.wakeup()
    }
}
