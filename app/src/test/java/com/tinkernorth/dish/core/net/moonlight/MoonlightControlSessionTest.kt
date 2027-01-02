// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.architecture.testing.allocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.freshAppInstanceOf
import com.tinkernorth.dish.core.net.bytesToHex
import com.tinkernorth.dish.core.net.hexToBytes
import com.tinkernorth.dish.core.net.moonlight.enet.EnetClient
import com.tinkernorth.dish.core.net.moonlight.enet.EnetProtocol
import com.tinkernorth.dish.core.net.moonlight.enet.EnetWriter
import com.tinkernorth.dish.core.net.moonlight.enet.commandHeader
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

// The key an idle session is made with; it never seals with it.
private const val IDLE_TOUCH_KEY_BYTES = 16

// A transport that never carries anything, so a session over it never connects.
private class NeverConnectedTransport : MoonlightControlSession.Transport {
    override fun send(datagram: ByteArray) = Unit

    override fun receive(timeoutMs: Int): ByteArray? = null

    override fun close() = Unit
}

// How many touch sends one IdleSessionTouches run makes.
internal const val IDLE_TOUCHES_PER_RUN = 500

// Touch sends to a session that never connected, which drops each one. Reached through Runnable
// because the allocation test makes it in a class loader of its own (freshAppInstanceOf).
internal class IdleSessionTouches : Runnable {
    private val session = MoonlightControlSession(ByteArray(IDLE_TOUCH_KEY_BYTES), 0, NeverConnectedTransport(), { IDLE_NOW_MS })

    override fun run() {
        repeat(IDLE_TOUCHES_PER_RUN) { session.sendControllerTouch(1, TOUCH_EVENT_MOVE, 2, 0.25f, 0.5f, 1f) }
    }
}

// The idle session never reads its clock past construction.
private const val IDLE_NOW_MS = 0L

/**
 * Lifecycle tests for [MoonlightControlSession] driven by a scripted fake
 * transport: IDLE -> CONNECTING -> CONNECTED, controller sends, inbound event
 * decode, and graceful teardown.
 */
class MoonlightControlSessionTest {
    private val key = hexToBytes("edf04a215c4fbea20934120c8480d855")
    private var clock = 0L

    /** A fake transport that captures sends and replays a queued receive script. */
    private class FakeTransport : MoonlightControlSession.Transport {
        val sent = mutableListOf<ByteArray>()
        val inbound = ArrayDeque<ByteArray>()
        var closed = false

        override fun send(datagram: ByteArray) {
            sent += datagram
        }

        override fun receive(timeoutMs: Int): ByteArray? = inbound.removeFirstOrNull()

        override fun close() {
            closed = true
        }
    }

    // The host addresses our peer 0 under the session its VERIFY_CONNECT assigns, with a sent time.
    private fun hostHeader(
        w: EnetWriter,
        sentTime: Int,
    ) {
        w.u16(EnetProtocol.HEADER_FLAG_SENT_TIME or (HOST_SESSION_ID shl EnetProtocol.HEADER_SESSION_SHIFT))
        w.u16(sentTime)
    }

    private fun verifyConnectDatagram(): ByteArray {
        val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.VERIFY_CONNECT_LEN)
        hostHeader(w, sentTime = 10)
        commandHeader(
            w,
            EnetProtocol.COMMAND_VERIFY_CONNECT or EnetProtocol.FLAG_ACKNOWLEDGE,
            EnetProtocol.SYSTEM_CHANNEL,
            1,
        )
        w.u16(0x0042) // outgoingPeerID
        w.u8(HOST_SESSION_ID) // incomingSessionID
        w.u8(2) // outgoingSessionID
        w.u32(1024) // mtu
        w.u32(EnetProtocol.MINIMUM_WINDOW_SIZE) // windowSize
        w.u32(1) // channelCount
        w.u32(0) // incomingBandwidth
        w.u32(0) // outgoingBandwidth
        w.u32(EnetProtocol.PACKET_THROTTLE_INTERVAL)
        w.u32(EnetProtocol.PACKET_THROTTLE_ACCELERATION)
        w.u32(EnetProtocol.PACKET_THROTTLE_DECELERATION)
        w.u32(CONNECT_ID) // connectID: the one the session's injected random drew
        return w.toByteArray()
    }

    /** Wrap a host-sent, sealed control payload as an ENet SEND_RELIABLE datagram. */
    private fun hostReliable(
        seq: Int,
        sealed: ByteArray,
    ): ByteArray {
        val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.SEND_RELIABLE_HEADER_LEN + sealed.size)
        hostHeader(w, sentTime = 20)
        commandHeader(w, EnetProtocol.COMMAND_SEND_RELIABLE or EnetProtocol.FLAG_ACKNOWLEDGE, 0, seq)
        w.u16(sealed.size)
        w.bytes(sealed)
        return w.toByteArray()
    }

    @Test
    fun `connect handshake reaches CONNECTED`() {
        val transport = FakeTransport()
        transport.inbound.addLast(verifyConnectDatagram())
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        assertEquals(MoonlightControlSession.State.IDLE, session.state)
        assertTrue(session.connect())
        assertEquals(MoonlightControlSession.State.CONNECTED, session.state)
        // The CONNECT datagram went out first.
        assertTrue(transport.sent.isNotEmpty())
    }

    @Test
    fun `connect times out without a verify`() {
        val transport = FakeTransport()
        val session = MoonlightControlSession(key, 0x1234, transport, { clock.also { clock += 500 } })
        assertTrue(!session.connect(handshakeTimeoutMs = 300))
        assertEquals(MoonlightControlSession.State.CLOSED, session.state)
    }

    @Test
    fun `controller state is sealed and sent only when connected`() {
        val transport = FakeTransport()
        transport.inbound.addLast(verifyConnectDatagram())
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        session.connect()
        val before = transport.sent.size
        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
        assertEquals(before + 1, transport.sent.size)
    }

    @Test
    fun `inbound rumble event is decoded and dispatched`() {
        val transport = FakeTransport()
        transport.inbound.addLast(verifyConnectDatagram())
        val events = mutableListOf<MoonlightEvent>()
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, onEvent = events::add, enetRandom = { CONNECT_ID })
        session.connect()

        // The host seals a RUMBLE_DATA event with its own seq 0.
        val body = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
        body.putInt(0)
        body.putShort(0)
        body.putShort(0x0FA0)
        body.putShort(0x0BB8)
        val plaintext =
            ByteBuffer
                .allocate(4 + 10)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putShort(EVENT_RUMBLE_DATA.toShort())
                .putShort(10)
                .put(body.array())
                .array()
        val hostPacket = MoonlightHotSealer(key)
        transport.inbound.addLast(hostReliable(seq = 1, sealed = hostPacket.sealWithSeq(0, plaintext)))

        session.pump()
        assertEquals(1, events.size)
        assertEquals(MoonlightEvent.Rumble(0, 0x0FA0, 0x0BB8), events.first())
    }

    @Test
    fun `stop sends termination and closes the transport`() {
        val transport = FakeTransport()
        transport.inbound.addLast(verifyConnectDatagram())
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        session.connect()
        session.stop()
        assertEquals(MoonlightControlSession.State.CLOSED, session.state)
        assertTrue(transport.closed)
    }

    private fun connectedSession(
        transport: FakeTransport,
        onEvent: (MoonlightEvent) -> Unit = {},
    ): MoonlightControlSession {
        transport.inbound.addLast(verifyConnectDatagram())
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, { CONNECT_ID }, onEvent)
        assertTrue(session.connect())
        transport.sent.clear()
        return session
    }

    private fun hostDisconnectDatagram(): ByteArray {
        val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.DISCONNECT_LEN)
        hostHeader(w, sentTime = 30)
        commandHeader(
            w,
            EnetProtocol.COMMAND_DISCONNECT or EnetProtocol.FLAG_UNSEQUENCED,
            EnetProtocol.SYSTEM_CHANNEL,
            0,
        )
        w.u32(0)
        return w.toByteArray()
    }

    private fun sealedRumble(seq: Int): ByteArray {
        val body = ByteBuffer.allocate(RUMBLE_BODY_LEN).order(ByteOrder.LITTLE_ENDIAN)
        body.putInt(0)
        body.putShort(0)
        body.putShort(0x0FA0)
        body.putShort(0x0BB8)
        val plaintext =
            ByteBuffer
                .allocate(CONTROL_HEADER_LEN + RUMBLE_BODY_LEN)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putShort(EVENT_RUMBLE_DATA.toShort())
                .putShort(RUMBLE_BODY_LEN.toShort())
                .put(body.array())
                .array()
        return MoonlightHotSealer(key).sealWithSeq(seq, plaintext)
    }

    // Every datagram the client sends carries the sent-time header, so the command byte is the fifth.
    private fun commandOf(datagram: ByteArray): Int = datagram[EnetProtocol.FULL_HEADER_LEN].toInt() and EnetProtocol.COMMAND_MASK

    private fun channelOf(datagram: ByteArray): Int = datagram[EnetProtocol.FULL_HEADER_LEN + 1].toInt() and 0xFF

    private fun reliableSendsIn(sent: List<ByteArray>): List<ByteArray> =
        sent.filter { commandOf(it) == EnetProtocol.COMMAND_SEND_RELIABLE }

    private fun controlTypeOf(sealedReliableDatagram: ByteArray): Int {
        val payloadStart = EnetProtocol.FULL_HEADER_LEN + EnetProtocol.SEND_RELIABLE_HEADER_LEN
        val sealed = sealedReliableDatagram.copyOfRange(payloadStart, sealedReliableDatagram.size)
        val plaintext = MoonlightHotSealer(key).open(sealed)!!
        return ByteBuffer
            .wrap(plaintext)
            .order(ByteOrder.LITTLE_ENDIAN)
            .short
            .toInt() and 0xFFFF
    }

    @Test
    fun `controller state is dropped before the handshake settles`() {
        val transport = FakeTransport()
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun `controller state is dropped once the session has closed`() {
        val transport = FakeTransport()
        val session = connectedSession(transport)
        session.stop()
        transport.sent.clear()
        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun `cold-path sends are dropped while not connected`() {
        val transport = FakeTransport()
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        session.sendMouseMoveRel(1, 1)
        session.sendMouseButton(true, MOUSE_BUTTON_LEFT)
        session.sendMouseScroll(1)
        session.sendControllerArrival(0, 0, 0, 0)
        session.sendControllerTouch(0, TOUCH_EVENT_DOWN, 0, 0f, 0f, 0f)
        session.sendControllerMotion(0, 1, 0f, 0f, 0f)
        session.sendControllerBattery(0, BATTERY_FULL, 100)
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun `an arrival goes out as one sealed reliable send on the data channel`() {
        val transport = FakeTransport()
        val session = connectedSession(transport)
        session.sendControllerArrival(0, 0, 0, 0)
        val datagram = transport.sent.single()
        assertEquals(EnetProtocol.COMMAND_SEND_RELIABLE, commandOf(datagram))
        assertEquals(EnetClient.DATA_CHANNEL, channelOf(datagram))
        assertEquals(CTRL_INPUT_DATA, controlTypeOf(datagram))
    }

    @Test
    fun `the hot path and the cold path share one control seq`() {
        val transport = FakeTransport()
        val session = connectedSession(transport)
        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
        session.sendMouseMoveRel(1, 1)
        session.sendControllerState(0, 1, 0, 0, 0, 0, 0, 0, 0)
        val seqs = transport.sent.map { controlSeqOf(it) }
        assertEquals(listOf(0, 1, 2), seqs)
    }

    @Test
    fun `a silent host gets the CONNECT retransmitted before the deadline`() {
        val transport = FakeTransport()
        val session = MoonlightControlSession(key, 0x1234, transport, { clock.also { clock += HANDSHAKE_STEP_MS } })
        assertFalse(session.connect(handshakeTimeoutMs = HANDSHAKE_BUDGET_MS))
        val connects = transport.sent.count { commandOf(it) == EnetProtocol.COMMAND_CONNECT }
        assertTrue("expected a retransmit, saw $connects CONNECT sends", connects >= 2)
    }

    @Test
    fun `a peer disconnect during pump closes the session`() {
        val transport = FakeTransport()
        val session = connectedSession(transport)
        transport.inbound.addLast(hostDisconnectDatagram())
        session.pump()
        assertEquals(MoonlightControlSession.State.CLOSED, session.state)
        assertEquals("peer sent DISCONNECT", session.disconnectReason)
    }

    @Test
    fun `a forged control packet is dropped and the next one still dispatches`() {
        val transport = FakeTransport()
        val events = mutableListOf<MoonlightEvent>()
        val session = connectedSession(transport) { events += it }
        val forged = sealedRumble(seq = 0).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x01).toByte() }
        transport.inbound.addLast(hostReliable(seq = 1, sealed = forged))
        transport.inbound.addLast(hostReliable(seq = 2, sealed = sealedRumble(seq = 1)))
        session.pump()
        assertEquals(listOf<MoonlightEvent>(MoonlightEvent.Rumble(0, 0x0FA0, 0x0BB8)), events)
    }

    @Test
    fun `a payload too short to be a control packet is dropped without an event`() {
        val transport = FakeTransport()
        val events = mutableListOf<MoonlightEvent>()
        val session = connectedSession(transport) { events += it }
        transport.inbound.addLast(hostReliable(seq = 1, sealed = byteArrayOf(0x01, 0x00)))
        session.pump()
        assertTrue(events.isEmpty())
        assertEquals(MoonlightControlSession.State.CONNECTED, session.state)
    }

    @Test
    fun `pump pings every 500 ms while connected and idle`() {
        val transport = FakeTransport()
        val session = connectedSession(transport)
        clock = PING_INTERVAL_MS - 1
        session.pump()
        assertTrue(reliableSendsIn(transport.sent).isEmpty())
        clock = PING_INTERVAL_MS
        session.pump()
        val ping = reliableSendsIn(transport.sent).single()
        assertEquals(CTRL_PERIODIC_PING, controlTypeOf(ping))
        session.pump()
        assertEquals(1, reliableSendsIn(transport.sent).size)
    }

    @Test
    fun `pump does not ping a session that never connected`() {
        val transport = FakeTransport()
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        clock = PING_INTERVAL_MS * 2L
        session.pump()
        assertTrue(reliableSendsIn(transport.sent).isEmpty())
    }

    @Test
    fun `stop sends termination then disconnect`() {
        val transport = FakeTransport()
        val session = connectedSession(transport)
        session.stop()
        assertEquals(listOf(EnetProtocol.COMMAND_SEND_RELIABLE, EnetProtocol.COMMAND_DISCONNECT), transport.sent.map(::commandOf))
        assertEquals(CTRL_TERMINATION, controlTypeOf(transport.sent.first()))
    }

    @Test
    fun `stop after a failed handshake sends no termination`() {
        val transport = FakeTransport()
        val session = MoonlightControlSession(key, 0x1234, transport, { clock.also { clock += HANDSHAKE_STEP_MS } })
        assertFalse(session.connect(handshakeTimeoutMs = HANDSHAKE_STEP_MS.toInt()))
        transport.sent.clear()
        session.stop()
        assertTrue(reliableSendsIn(transport.sent).isEmpty())
        assertTrue(transport.closed)
        assertEquals(MoonlightControlSession.State.CLOSED, session.state)
    }

    @Test
    fun `linkStats and roundTripMs read the ENet layer's counters`() {
        val transport = FakeTransport()
        val session = connectedSession(transport)
        assertEquals("acks 1, retransmits 0, unknown commands 0", session.linkStats())
        assertNull(session.roundTripMs())
        assertNull(session.disconnectReason)
    }

    private fun plaintextOf(sealedReliableDatagram: ByteArray): ByteArray {
        val payloadStart = EnetProtocol.FULL_HEADER_LEN + EnetProtocol.SEND_RELIABLE_HEADER_LEN
        val sealed = sealedReliableDatagram.copyOfRange(payloadStart, sealedReliableDatagram.size)
        return MoonlightHotSealer(key).open(sealed)!!
    }

    // A controller packet goes first so a mouse packet sealed after it, in a shorter message,
    // shows any byte or length the longer one left behind.
    @Test
    fun `each mouse send goes out sealed with exactly the encoder's plaintext`() {
        val transport = FakeTransport()
        val session = connectedSession(transport)
        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
        session.sendMouseButton(true, MOUSE_BUTTON_RIGHT)
        session.sendMouseButton(false, MOUSE_BUTTON_LEFT)
        session.sendMouseScroll(-WHEEL_NOTCH)
        session.sendMouseMoveRel(MOVE_DX, MOVE_DY)
        val expected =
            listOf(
                mouseButton(true, MOUSE_BUTTON_RIGHT),
                mouseButton(false, MOUSE_BUTTON_LEFT),
                mouseScroll(-WHEEL_NOTCH),
                mouseMoveRel(MOVE_DX, MOVE_DY),
            )
        val sent = transport.sent.drop(1)
        assertEquals(expected.map(::bytesToHex), sent.map { bytesToHex(plaintextOf(it)) })
        assertEquals(listOf(1, 2, 3, 4), sent.map { controlSeqOf(it) })
    }

    private fun reliablePayloadsIn(sent: List<ByteArray>): List<ByteArray> {
        val payloads = mutableListOf<ByteArray>()
        for (datagram in sent) {
            val buf = ByteBuffer.wrap(datagram).order(ByteOrder.BIG_ENDIAN)
            if (buf.remaining() < EnetProtocol.FULL_HEADER_LEN) continue
            buf.short // peerField
            buf.short // sentTime
            while (buf.remaining() >= EnetProtocol.COMMAND_HEADER_LEN) {
                val cmd = buf.get().toInt() and EnetProtocol.COMMAND_MASK
                buf.get() // channelId
                buf.short // reliableSeq
                if (cmd != EnetProtocol.COMMAND_SEND_RELIABLE || buf.remaining() < 2) break
                val len = buf.short.toInt() and EnetProtocol.U16_MASK
                if (buf.remaining() < len) break
                val sealed = ByteArray(len)
                buf.get(sealed)
                payloads += sealed
            }
        }
        return payloads
    }

    private fun controlSeqOfSealed(sealed: ByteArray): Int =
        ByteBuffer.wrap(sealed, CONTROL_HEADER_LEN, Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).int

    // Wolf skips a CONTROLLER_ARRIVAL for a number it still holds, and drops a pad on the
    // CONTROLLER_MULTI that names its number with its bit cleared, so a replug is that unplug
    // and then the arrival, in this order on the one reliable channel (coalesced in one datagram).
    @Test
    fun `a replug sends the pad's unplug and then its arrival as the new type`() {
        val transport = FakeTransport()
        val session = connectedSession(transport)
        session.sendControllerReplug(REPLUG_NUMBER, OTHER_PADS_MASK, PLAYSTATION, REPLUG_CAPS, REPLUG_BUTTONS)
        val expected =
            listOf(
                controllerMulti(REPLUG_NUMBER, OTHER_PADS_MASK, 0, 0, 0, 0, 0, 0, 0),
                controllerArrival(REPLUG_NUMBER, PLAYSTATION, REPLUG_CAPS, REPLUG_BUTTONS),
            )
        assertEquals("replug pair should coalesce into one UDP datagram", 1, transport.sent.size)
        val sealedCommands = reliablePayloadsIn(transport.sent)
        assertEquals(expected.map(::bytesToHex), sealedCommands.map { bytesToHex(MoonlightHotSealer(key).open(it)!!) })
        assertEquals(listOf(0, 1), sealedCommands.map(::controlSeqOfSealed))
    }

    @Test
    fun `a replug is dropped while not connected and spends no seq`() {
        val transport = FakeTransport()
        transport.inbound.addLast(verifyConnectDatagram())
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        session.sendControllerReplug(REPLUG_NUMBER, OTHER_PADS_MASK, PLAYSTATION, REPLUG_CAPS, REPLUG_BUTTONS)
        assertTrue(transport.sent.isEmpty())
        assertTrue(session.connect())
        transport.sent.clear()
        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
        assertEquals(0, controlSeqOf(transport.sent.single()))
    }

    // The host derives each packet's IV from the seq, so one burnt by a send nobody saw would
    // leave the host a packet behind from the first real one.
    @Test
    fun `a mouse send dropped before the session connects spends no seq`() {
        val transport = FakeTransport()
        transport.inbound.addLast(verifyConnectDatagram())
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        session.sendMouseMoveRel(MOVE_DX, MOVE_DY)
        session.sendMouseButton(true, MOUSE_BUTTON_LEFT)
        session.sendMouseScroll(WHEEL_NOTCH)
        assertTrue(session.connect())
        transport.sent.clear()
        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
        assertEquals(0, controlSeqOf(transport.sent.single()))
    }

    // Counts datagrams without keeping them, so an allocation count sees only the session.
    private class CountingTransport : MoonlightControlSession.Transport {
        var sent = 0
            private set
        val inbound = ArrayDeque<ByteArray>()

        override fun send(datagram: ByteArray) {
            sent++
        }

        override fun receive(timeoutMs: Int): ByteArray? = inbound.removeFirstOrNull()

        override fun close() = Unit
    }

    // What one send allocates on average, on a fresh connected session so every kind of send
    // starts from the same ENet state and grows the same unacked-send table.
    private fun bytesPerSend(send: (MoonlightControlSession) -> Unit): Long {
        val transport = CountingTransport()
        transport.inbound.addLast(verifyConnectDatagram())
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        assertTrue(session.connect())
        repeat(WARMUP_SENDS) { send(session) }
        val sentBefore = transport.sent
        val allocated = allocatedBytesDuring { repeat(MEASURED_SENDS) { send(session) } }
        assertEquals(MEASURED_SENDS, transport.sent - sentBefore)
        return allocated / MEASURED_SENDS
    }

    // A reliable send cannot be allocation-free: ENet keeps each command until the host acks it
    // and the cipher re-inits for every IV. The controller path builds nothing else, and a mouse
    // packet, shorter than a controller one, must not cost more than it.
    @Test
    fun `a mouse send allocates no more than a controller state send`() {
        val controller = bytesPerSend { it.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0) }
        val move = bytesPerSend { it.sendMouseMoveRel(MOVE_DX, MOVE_DY) }
        val button = bytesPerSend { it.sendMouseButton(true, MOUSE_BUTTON_LEFT) }
        val scroll = bytesPerSend { it.sendMouseScroll(WHEEL_NOTCH) }
        val perSend = "controller $controller, move $move, button $button, scroll $scroll bytes per send"
        assertTrue(perSend, move <= controller)
        assertTrue(perSend, button <= controller)
        assertTrue(perSend, scroll <= controller)
    }

    // A controller packet goes first so a touch packet sealed after it, in a shorter message,
    // shows any byte or length the longer one left behind; a mouse button, shorter still, goes
    // between them so the touch must take the whole scratch back.
    @Test
    fun `each touch send goes out sealed with exactly the encoder's plaintext`() {
        val transport = FakeTransport()
        val session = connectedSession(transport)
        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
        session.sendMouseButton(true, MOUSE_BUTTON_LEFT)
        session.sendControllerTouch(TOUCH_NUMBER, TOUCH_EVENT_DOWN, TOUCH_POINTER, TOUCH_X, TOUCH_Y, 1f)
        session.sendControllerTouch(TOUCH_NUMBER, TOUCH_EVENT_UP, TOUCH_POINTER, TOUCH_Y, TOUCH_X, 0f)
        val expected =
            listOf(
                controllerTouch(TOUCH_NUMBER, TOUCH_EVENT_DOWN, TOUCH_POINTER, TOUCH_X, TOUCH_Y, 1f),
                controllerTouch(TOUCH_NUMBER, TOUCH_EVENT_UP, TOUCH_POINTER, TOUCH_Y, TOUCH_X, 0f),
            )
        val sent = transport.sent.drop(2)
        assertEquals(expected.map(::bytesToHex), sent.map { bytesToHex(plaintextOf(it)) })
        assertEquals(listOf(2, 3), sent.map { controlSeqOf(it) })
    }

    // The encoder's bytes as the host reads them (Wolf control.hpp CONTROLLER_TOUCH_PACKET), so a
    // change to the encoder cannot move the wire with the test that compares against it.
    @Test
    fun `a touch packet's plaintext is the wire layout`() {
        val touch = controllerTouch(TOUCH_NUMBER, TOUCH_EVENT_DOWN, TOUCH_POINTER, TOUCH_X, TOUCH_Y, 1f)
        assertEquals(TOUCH_WIRE_HEX, bytesToHex(touch))
    }

    @Test
    fun `a touch send dropped before the session connects spends no seq`() {
        val transport = FakeTransport()
        transport.inbound.addLast(verifyConnectDatagram())
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        session.sendControllerTouch(TOUCH_NUMBER, TOUCH_EVENT_DOWN, TOUCH_POINTER, TOUCH_X, TOUCH_Y, 1f)
        assertTrue(transport.sent.isEmpty())
        assertTrue(session.connect())
        transport.sent.clear()
        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
        assertEquals(0, controlSeqOf(transport.sent.single()))
    }

    @Test
    fun `a touch send allocates no more than a controller state send`() {
        val controller = bytesPerSend { it.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0) }
        val touch = bytesPerSend { it.sendControllerTouch(TOUCH_NUMBER, TOUCH_EVENT_MOVE, TOUCH_POINTER, TOUCH_X, TOUCH_Y, 1f) }
        assertTrue("controller $controller, touch $touch bytes per send", touch <= controller)
    }

    private class BlockingSendTransport : MoonlightControlSession.Transport {
        val inbound = ArrayDeque<ByteArray>()
        val blockNextSend = AtomicBoolean(false)
        val sendEntered = CountDownLatch(1)
        val releaseSend = CountDownLatch(1)

        override fun send(datagram: ByteArray) {
            if (blockNextSend.compareAndSet(true, false)) {
                sendEntered.countDown()
                releaseSend.await(LOCK_FREE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
        }

        override fun receive(timeoutMs: Int): ByteArray? = inbound.removeFirstOrNull()

        override fun close() = Unit
    }

    @Test
    fun `transport send runs outside the session lock so concurrent readers never stall`() {
        val transport = BlockingSendTransport()
        transport.inbound.addLast(verifyConnectDatagram())
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        assertTrue(session.connect())

        transport.blockNextSend.set(true)
        val sender =
            Thread(
                { session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0) },
                "test-moonlight-sender",
            ).also { it.start() }
        assertTrue("sender reached transport.send", transport.sendEntered.await(LOCK_FREE_TIMEOUT_MS, TimeUnit.MILLISECONDS))

        val readDone = AtomicBoolean(false)
        val reader =
            Thread(
                {
                    session.linkStats()
                    readDone.set(true)
                },
                "test-moonlight-reader",
            ).also { it.start() }
        reader.join(LOCK_FREE_TIMEOUT_MS)
        transport.releaseSend.countDown()
        sender.join(LOCK_FREE_TIMEOUT_MS)

        assertTrue("session lock must not be held across transport.send", readDone.get())
    }

    @Test
    fun `motion send seals cleanly and allocates no more than a controller state send`() {
        val transport = FakeTransport()
        val session = connectedSession(transport)
        session.sendControllerMotion(0, 1, 1.25f, -2.5f, 3.75f)
        val expected = controllerMotion(0, 1, 1.25f, -2.5f, 3.75f)
        assertEquals(bytesToHex(expected), bytesToHex(plaintextOf(transport.sent.single())))

        val controller = bytesPerSend { it.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0) }
        val motion = bytesPerSend { it.sendControllerMotion(0, 1, 1.25f, -2.5f, 3.75f) }
        assertTrue("controller $controller, motion $motion bytes per send", motion <= controller)
    }

    @Test
    fun `a touch send dropped while not connected allocates nothing, even once MockK has rewritten the session class`() {
        mockk<MoonlightControlSession>(relaxed = true).sendControllerTouch(0, 0, 0, 0f, 0f, 0f)
        val touches = freshAppInstanceOf(IdleSessionTouches::class.java) as Runnable
        touches.run()
        val allocated = fewestAllocatedBytesDuring(MEASURED_RUNS, touches::run)
        assertTrue("$allocated bytes over $IDLE_TOUCHES_PER_RUN sends", allocated < IDLE_TOUCHES_PER_RUN * BYTES_PER_SEND_BOUND)
    }

    private class WakeupTrackingTransport : MoonlightControlSession.Transport {
        val sent = mutableListOf<ByteArray>()
        val inbound = ArrayDeque<ByteArray>()
        var wakeups = 0

        override fun send(datagram: ByteArray) {
            sent += datagram
        }

        override fun receive(timeoutMs: Int): ByteArray? = inbound.removeFirstOrNull()

        override fun wakeup() {
            wakeups += 1
        }

        override fun close() = Unit
    }

    @Test
    fun `async pump mode sends hot input directly with zero wakeups while deferring cold sends to pump`() {
        val transport = WakeupTrackingTransport()
        transport.inbound.addLast(verifyConnectDatagram())
        val session = MoonlightControlSession(key, 0x1234, transport, { clock }, enetRandom = { CONNECT_ID })
        assertTrue(session.connect())
        transport.sent.clear()

        session.enableAsyncPump()
        val wakeupsAfterEnable = transport.wakeups

        // Hot input calls send directly on the calling thread with ZERO transport wakeups.
        session.sendControllerState(0, 1, BTN_A, 0, 0, 0, 0, 0, 0)
        session.sendTouchEvent(TOUCH_EVENT_DOWN, 1, 0.5f, 0.5f, 1.0f)
        session.sendPenEvent(TOUCH_EVENT_MOVE, 1, 0, 0.25f, 0.75f, 0.5f)
        assertEquals(3, transport.sent.size)
        assertEquals(wakeupsAfterEnable, transport.wakeups)
        assertEquals(listOf(0, 1, 2), transport.sent.map { controlSeqOf(it) })
        assertEquals(bytesToHex(touchEvent(TOUCH_EVENT_DOWN, 1, 0.5f, 0.5f, 1.0f)), bytesToHex(plaintextOf(transport.sent[1])))
        assertEquals(bytesToHex(penEvent(TOUCH_EVENT_MOVE, 1, 0, 0.25f, 0.75f, 0.5f)), bytesToHex(plaintextOf(transport.sent[2])))

        // Cold / low-priority commands defer to the pump thread and wake the transport.
        transport.sent.clear()
        session.sendControllerBattery(0, BATTERY_CHARGING, 80)
        session.sendIdrRequest()
        assertTrue(transport.sent.isEmpty())
        assertEquals(wakeupsAfterEnable + 2, transport.wakeups)

        session.pump()
        val deferredPayloads = reliablePayloadsIn(transport.sent)
        assertEquals(2, deferredPayloads.size)
        assertEquals(listOf(3, 4), deferredPayloads.map(::controlSeqOfSealed))
        assertEquals(
            bytesToHex(controllerBattery(0, BATTERY_CHARGING, 80)),
            bytesToHex(MoonlightHotSealer(key).open(deferredPayloads[0])!!),
        )
        assertEquals(
            bytesToHex(requestIdrFrame()),
            bytesToHex(MoonlightHotSealer(key).open(deferredPayloads[1])!!),
        )
    }

    @Test
    fun `idle pump ticks allocate nothing when no datagrams or pings are due`() {
        val cycle = freshAppInstanceOf(IdlePumpCycle::class.java) as Runnable
        repeat(WARMUP_SENDS) { cycle.run() }
        val allocated = fewestAllocatedBytesDuring(MEASURED_RUNS, cycle::run)
        assertEquals("expected zero bytes allocated on idle Moonlight pump ticks", 0L, allocated)
    }

    private fun controlSeqOf(sealedReliableDatagram: ByteArray): Int {
        val seqStart = EnetProtocol.FULL_HEADER_LEN + EnetProtocol.SEND_RELIABLE_HEADER_LEN + CONTROL_HEADER_LEN
        return ByteBuffer.wrap(sealedReliableDatagram, seqStart, Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).int
    }

    private companion object {
        const val CONTROL_HEADER_LEN = 4
        const val RUMBLE_BODY_LEN = 10
        const val LOCK_FREE_TIMEOUT_MS = 2_000L

        // What the session's injected ENet random draws, so the host fixture can echo it.
        const val CONNECT_ID = 0x5EED

        // The session the fixture's VERIFY_CONNECT assigns; the host's later datagrams carry it.
        const val HOST_SESSION_ID = 1
        const val PING_INTERVAL_MS = 500L
        const val HANDSHAKE_STEP_MS = 300L
        const val HANDSHAKE_BUDGET_MS = 3000
        const val WHEEL_NOTCH = 120
        const val MOVE_DX = 3
        const val MOVE_DY = -4
        const val REPLUG_NUMBER = 2
        const val OTHER_PADS_MASK = 0b0001
        const val REPLUG_CAPS = 0x3F
        const val REPLUG_BUTTONS = 0x10FFFF
        const val WARMUP_SENDS = 50
        const val MEASURED_SENDS = 500
        const val MEASURED_RUNS = 3
        const val TOUCH_NUMBER = 2
        const val TOUCH_POINTER = 0x01020304
        const val TOUCH_X = 0.25f
        const val TOUCH_Y = 0.75f

        // Half the smallest object: one allocation a send costs 16 bytes or more.
        const val BYTES_PER_SEND_BOUND = 8

        // type 0x0206 LE, length 28 LE, wrapper size 24 BE, INPUT_CONTROLLER_TOUCH LE, number,
        // event type, two reserved bytes, pointer id LE, x, y and pressure as LE floats.
        const val TOUCH_WIRE_HEX = "06021c00000000180500005502010000040302010000803e0000403f0000803f"
    }
}

internal class IdlePumpCycle : Runnable {
    private val session = MoonlightControlSession(ByteArray(IDLE_TOUCH_KEY_BYTES), 0, NeverConnectedTransport(), { IDLE_NOW_MS })

    override fun run() {
        repeat(IDLE_TOUCHES_PER_RUN) { session.pump() }
    }
}
