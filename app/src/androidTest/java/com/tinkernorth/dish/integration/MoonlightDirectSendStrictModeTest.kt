// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.os.StrictMode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.net.moonlight.BTN_A
import com.tinkernorth.dish.core.net.moonlight.MOTION_TYPE_GYRO
import com.tinkernorth.dish.core.net.moonlight.MOUSE_BUTTON_LEFT
import com.tinkernorth.dish.core.net.moonlight.MoonlightControlSession
import com.tinkernorth.dish.core.net.moonlight.MoonlightHotSealer
import com.tinkernorth.dish.core.net.moonlight.TOUCH_EVENT_DOWN
import com.tinkernorth.dish.core.net.moonlight.enet.EnetProtocol
import com.tinkernorth.dish.core.net.moonlight.enet.EnetWriter
import com.tinkernorth.dish.core.net.moonlight.enet.commandHeader
import com.tinkernorth.dish.source.connection.moonlight.UdpControlTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Regression pin for `B1`: Android release builds leave `StrictMode` `DETECT_THREAD_NETWORK |
 * PENALTY_DEATH_ON_NETWORK` active on the Main (UI) Thread. Calling Java `DatagramChannel.write()`
 * directly on the UI thread crashes deterministically with `NetworkOnMainThreadException`.
 *
 * This instrumentation test installs exact release `penaltyDeathOnNetwork()` on the Main Thread
 * and executes live [MoonlightControlSession] direct sends over [UdpControlTransport] to a real
 * loopback ENet peer, proving direct UI-thread sends route through the native POSIX UDP socket
 * with zero `NetworkOnMainThreadException`, zero wakeups, and 100% delivery.
 */
@RunWith(AndroidJUnit4::class)
class MoonlightDirectSendStrictModeTest {
    private val key = ByteArray(16) { (it * 13 + 7).toByte() }

    @Test
    fun mainThreadDirectSendsPassUnderStrictModePenaltyDeathOnNetwork() {
        val peer = AndroidLoopbackEnetPeer(key)
        val transport = UdpControlTransport("127.0.0.1", peer.port)
        val session = MoonlightControlSession(key, 0x1234, transport, System::currentTimeMillis)
        val pumpRunning = AtomicBoolean(true)
        var pumpThread: Thread? = null
        try {
            assertTrue("Android must use native POSIX control socket", transport.isUsingNativeSocket)
            assertTrue("ENet loopback handshake failed", session.connect(handshakeTimeoutMs = 2_000))
            session.enableAsyncPump()
            pumpThread = Thread(AndroidPumpRunner(session, pumpRunning), "strictmode-moonlight-pump").also { it.start() }

            val failure = AtomicReference<Throwable?>(null)
            val mainRunner = MainThreadStrictModeSendRunner(session, failure)
            InstrumentationRegistry.getInstrumentation().runOnMainSync(mainRunner)

            assertNull("UI-thread direct send threw under StrictMode penaltyDeathOnNetwork", failure.get())
            assertTrue("expected direct flushes on main thread, saw ${session.directFlushCount}", session.directFlushCount >= 6L)
            assertEquals("uncontended UI-thread sends must not wake pump", 0L, session.overflowWakeupCount)

            val deadline = System.currentTimeMillis() + 2_000L
            while (peer.receivedReliable.get() < 6 && System.currentTimeMillis() < deadline) {
                Thread.sleep(5)
            }
            val received = peer.receivedReliable.get()
            assertTrue("expected >= 6 control packets at loopback peer, saw $received", received >= 6)
            assertEquals("sequence errors at loopback peer", 0, peer.seqErrors.get())
            assertEquals("decrypt errors at loopback peer", 0, peer.decryptErrors.get())
        } finally {
            pumpRunning.set(false)
            session.requestStop()
            pumpThread?.join(2_000)
            session.stop()
            peer.close()
        }
    }

    @Test
    fun nativeControlTransportSuppressesPortUnreachableWithoutThrowing() {
        val closed = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val closedPort = closed.localPort
        closed.close()

        val transport = UdpControlTransport("127.0.0.1", closedPort)
        try {
            assertTrue("Android must use native POSIX control socket", transport.isUsingNativeSocket)
            val payload = ByteArray(32) { 0x42 }
            val rx = ByteArray(128)
            repeat(4) {
                transport.send(payload, payload.size)
                assertEquals(0, transport.receiveInto(rx, 10))
            }
        } finally {
            transport.close()
        }
    }
}

private class MainThreadStrictModeSendRunner(
    private val session: MoonlightControlSession,
    private val failure: AtomicReference<Throwable?>,
) : Runnable {
    override fun run() {
        val previous = StrictMode.getThreadPolicy()
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy
                .Builder()
                .detectNetwork()
                .penaltyDeathOnNetwork()
                .build(),
        )
        try {
            session.sendControllerState(0, 1, BTN_A, 128, 0, 1000, -1000, 0, 0)
            session.sendMouseMoveRel(12, -8)
            session.sendMouseButton(true, MOUSE_BUTTON_LEFT)
            session.sendTouchEvent(TOUCH_EVENT_DOWN, 1, 0.5f, 0.5f, 1.0f)
            session.sendKeyEvent(true, 0x41, 0)
            session.sendControllerMotion(0, MOTION_TYPE_GYRO, 1.0f, -2.0f, 0.5f)
        } catch (t: Throwable) {
            failure.set(t)
        } finally {
            StrictMode.setThreadPolicy(previous)
        }
    }
}

private class AndroidPumpRunner(
    private val session: MoonlightControlSession,
    private val running: AtomicBoolean,
) : Runnable {
    override fun run() {
        while (running.get() && session.state == MoonlightControlSession.State.CONNECTED) {
            session.pump()
        }
    }
}

private class AndroidLoopbackEnetPeer(
    rikey: ByteArray,
) : AutoCloseable {
    private val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
    private val sealer = MoonlightHotSealer(rikey)
    private val running = AtomicBoolean(true)
    private val thread = Thread(::serveLoop, "android-enet-peer")

    val port: Int = socket.localPort
    val receivedReliable = AtomicInteger(0)
    val seqErrors = AtomicInteger(0)
    val decryptErrors = AtomicInteger(0)

    private var clientPeerId = 0
    private var expectedEnetSeq = 1
    private var expectedControlSeq = 0

    init {
        socket.soTimeout = 5
        thread.isDaemon = true
        thread.start()
    }

    private fun serveLoop() {
        val buf = ByteArray(4096)
        val packet = DatagramPacket(buf, buf.size)
        while (running.get()) {
            packet.setData(buf, 0, buf.size)
            val got =
                try {
                    socket.receive(packet)
                    true
                } catch (_: SocketTimeoutException) {
                    false
                } catch (_: Exception) {
                    return
                }
            if (got) handleDatagram(InetSocketAddress(packet.address, packet.port), buf, packet.length)
        }
    }

    private fun handleDatagram(
        sender: InetSocketAddress,
        data: ByteArray,
        length: Int,
    ) {
        if (length < EnetProtocol.NO_SENT_TIME_HEADER_LEN) return
        val buf = ByteBuffer.wrap(data, 0, length).order(ByteOrder.BIG_ENDIAN)
        val peerField = buf.short.toInt() and EnetProtocol.U16_MASK
        val hasSentTime = (peerField and EnetProtocol.HEADER_FLAG_SENT_TIME) != 0
        val sentTime = if (hasSentTime && buf.remaining() >= 2) buf.short.toInt() and EnetProtocol.U16_MASK else 0
        var keep = true
        while (keep && buf.remaining() >= EnetProtocol.COMMAND_HEADER_LEN) {
            keep = handleCommand(sender, hasSentTime, sentTime, buf)
        }
    }

    private fun handleCommand(
        sender: InetSocketAddress,
        hasSentTime: Boolean,
        sentTime: Int,
        buf: ByteBuffer,
    ): Boolean {
        val command = buf.get().toInt() and EnetProtocol.U8_MASK
        val channelId = buf.get().toInt() and EnetProtocol.U8_MASK
        val reliableSeq = buf.short.toInt() and EnetProtocol.U16_MASK
        val cmdNum = command and EnetProtocol.COMMAND_MASK
        val wantsAck = (command and EnetProtocol.FLAG_ACKNOWLEDGE) != 0
        return when (cmdNum) {
            EnetProtocol.COMMAND_CONNECT -> handleConnect(sender, buf)
            EnetProtocol.COMMAND_SEND_RELIABLE -> handleReliable(sender, channelId, reliableSeq, wantsAck, hasSentTime, sentTime, buf)
            EnetProtocol.COMMAND_ACKNOWLEDGE -> skipBytes(buf, EnetProtocol.ACKNOWLEDGE_LEN - EnetProtocol.COMMAND_HEADER_LEN)
            EnetProtocol.COMMAND_DISCONNECT -> skipBytes(buf, 4)
            else -> false
        }
    }

    private fun handleConnect(
        sender: InetSocketAddress,
        buf: ByteBuffer,
    ): Boolean {
        if (buf.remaining() < EnetProtocol.CONNECT_LEN - EnetProtocol.COMMAND_HEADER_LEN) return false
        clientPeerId = buf.short.toInt() and EnetProtocol.U16_MASK
        buf.get()
        buf.get()
        val mtu = buf.int
        val window = buf.int
        val channels = buf.int
        buf.int
        buf.int
        val tInt = buf.int
        val tAcc = buf.int
        val tDec = buf.int
        val connectId = buf.int
        buf.int
        expectedEnetSeq = 1
        expectedControlSeq = 0
        val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.VERIFY_CONNECT_LEN)
        writeHeader(w)
        commandHeader(w, EnetProtocol.COMMAND_VERIFY_CONNECT or EnetProtocol.FLAG_ACKNOWLEDGE, EnetProtocol.SYSTEM_CHANNEL, 1)
        w.u16(HOST_PEER_ID)
        w.u8(HOST_SESSION_ID)
        w.u8(CLIENT_SESSION_ID)
        w.u32(mtu)
        w.u32(window)
        w.u32(channels)
        w.u32(0)
        w.u32(0)
        w.u32(tInt)
        w.u32(tAcc)
        w.u32(tDec)
        w.u32(connectId)
        val out = w.toByteArray()
        bestEffort { socket.send(DatagramPacket(out, out.size, sender)) }
        return true
    }

    private fun handleReliable(
        sender: InetSocketAddress,
        channelId: Int,
        reliableSeq: Int,
        wantsAck: Boolean,
        hasSentTime: Boolean,
        sentTime: Int,
        buf: ByteBuffer,
    ): Boolean {
        if (buf.remaining() < 2) return false
        val len = buf.short.toInt() and EnetProtocol.U16_MASK
        if (buf.remaining() < len) return false
        val sealed = ByteArray(len)
        buf.get(sealed)
        if (wantsAck && hasSentTime) sendAck(sender, channelId, reliableSeq, sentTime)
        if (reliableSeq == expectedEnetSeq) {
            expectedEnetSeq = (expectedEnetSeq + 1) and EnetProtocol.U16_MASK
            verifySealed(sealed)
        }
        return true
    }

    private fun verifySealed(sealed: ByteArray) {
        if (sealed.size < 24) {
            decryptErrors.incrementAndGet()
            return
        }
        val ctrlSeq = ByteBuffer.wrap(sealed, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (ctrlSeq != expectedControlSeq) seqErrors.incrementAndGet()
        expectedControlSeq = ctrlSeq + 1
        val plain = runCatching { sealer.open(sealed) }.getOrNull()
        if (plain == null) {
            decryptErrors.incrementAndGet()
        } else {
            receivedReliable.incrementAndGet()
        }
    }

    private fun sendAck(
        sender: InetSocketAddress,
        channelId: Int,
        reliableSeq: Int,
        sentTime: Int,
    ) {
        val w = EnetWriter(EnetProtocol.FULL_HEADER_LEN + EnetProtocol.ACKNOWLEDGE_LEN)
        writeHeader(w)
        commandHeader(w, EnetProtocol.COMMAND_ACKNOWLEDGE, channelId, reliableSeq)
        w.u16(reliableSeq)
        w.u16(sentTime)
        val out = w.toByteArray()
        bestEffort { socket.send(DatagramPacket(out, out.size, sender)) }
    }

    private fun writeHeader(w: EnetWriter) {
        val field =
            EnetProtocol.HEADER_FLAG_SENT_TIME or
                (HOST_SESSION_ID shl EnetProtocol.HEADER_SESSION_SHIFT) or
                (clientPeerId and EnetProtocol.MAXIMUM_PEER_ID)
        w.u16(field)
        w.u16((System.currentTimeMillis() and 0xFFFF).toInt())
    }

    private fun skipBytes(
        buf: ByteBuffer,
        count: Int,
    ): Boolean {
        if (buf.remaining() < count) return false
        buf.position(buf.position() + count)
        return true
    }

    override fun close() {
        running.set(false)
        bestEffort { socket.close() }
        thread.join(2_000)
        bestEffort(sealer::close)
    }

    private companion object {
        const val HOST_PEER_ID = 0x0042
        const val HOST_SESSION_ID = 1
        const val CLIENT_SESSION_ID = 2
    }
}
