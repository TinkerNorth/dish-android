// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.os.Build
import android.util.Log
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.ClosedSelectorException
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.security.SecureRandom
import java.security.spec.AlgorithmParameterSpec
import java.util.Random
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val HEADER_BYTES = 12
private const val TAG_BITS = 128
private const val SHARD_BYTES = 1140
private const val SHARDS_PER_BLOCK = 128
private const val PARITY_SHARDS = 1
private const val KEYFRAME = 1
private const val REPAIR = 2
private const val FRAMES_KEPT = 64
private const val LARGEST_DATAGRAM = 1472
private const val LARGEST_PROBE = 1472
private const val LOSS_SEED = 7L
private const val NS_PER_MS = 1_000_000L
private const val SOCKET_BUFFER_BYTES = 1_048_576
private const val SEND_TIMEOUT_NS = 5_000_000_000L
private const val PROBE_BYTES = 12
private const val PROBE_ACK = 0x83

/** The two ends' shares of a stream's salt. */
class StreamSalts(
    val host: ByteArray,
    val viewer: ByteArray,
)

/** One completed frame's timing entry from a REPORT. */
class ReportTiming(
    val frame: Int,
    val firstArrivalUs: Int,
    val spanUs: Int,
    val packets: Int,
)

/** What a report said, as far as these tests ask. */
class ScreenReport(
    inner: ByteBuffer,
) {
    val hasGap = inner[1].toInt() and 1 != 0
    val needsKeyframe = inner[1].toInt() and 2 != 0
    val isBehind = inner[1].toInt() and 4 != 0
    val ackFrame = inner.getInt(4)
    val highestFrame = inner.getInt(12)
    val highestPacket = inner.getInt(16)
    val receivedPackets = inner.getInt(20)
    val echoSendTimeUs = inner.getInt(24)
    val echoArrivalUs = inner.getInt(28)
    val holdUs = inner.getShort(32).toInt() and 0xFFFF
    val maxLossRun = inner.getShort(34).toInt() and 0xFFFF
    val pipelineUs = inner.getShort(36).toInt() and 0xFFFF
    val decode10us = inner.getShort(38).toInt() and 0xFFFF
    val timings: List<ReportTiming>
    val gapFrame: Int
    val needed: List<Int>

    val hasEcho: Boolean
        get() = !(holdUs == 0xFFFF && echoArrivalUs == 0)

    init {
        val timingCount = inner[2].toInt() and 0xFF
        timings =
            List(timingCount) { i ->
                val at = 40 + i * 12
                ReportTiming(
                    frame = inner.getInt(at),
                    firstArrivalUs = inner.getInt(at + 4),
                    spanUs = inner.getShort(at + 8).toInt() and 0xFFFF,
                    packets = inner.getShort(at + 10).toInt() and 0xFFFF,
                )
            }
        val gapAt = 40 + timingCount * 12
        gapFrame = if (hasGap) inner.getInt(gapAt) else 0
        needed = if (hasGap) List(inner[3].toInt() and 0xFF) { inner[gapAt + 4 + it].toInt() and 0xFF } else emptyList()
    }
}

/**
 * The PC's end of the media lane on loopback, written from the contract with the platform's own
 * ciphers, so it shares nothing with the viewer it serves. It loses [loss] of the picture's
 * datagrams, and answers a reported gap once with fresh parity. A gap that is still there in a report
 * that heard of the repair needs a keyframe, which [isChainBroken] says.
 */
class FakeScreenHost(
    pairingKey: ByteArray,
    salts: StreamSalts,
    private val streamId: Int,
    private val aes: Boolean,
    private val viewerPort: Int,
    private val loss: Double,
) : AutoCloseable {
    private class Sent(
        val bytes: ByteArray,
        val refFrame: Int,
    ) {
        val dataShards = (bytes.size + SHARD_BYTES - 1) / SHARD_BYTES
        val shardBytes = (bytes.size + dataShards - 1) / dataShards
        val blocks = (dataShards + SHARDS_PER_BLOCK - 1) / SHARDS_PER_BLOCK
        var repairedBefore: Long? = null
        var lostItsRepair = false

        fun data(shard: Int): ByteArray = bytes.copyOfRange(shard * shardBytes, minOf((shard + 1) * shardBytes, bytes.size))
    }

    private class QueuedDatagram(
        val deliverAtUs: Long,
        val bytes: ByteArray,
    )

    private val loopback = InetAddress.getByName("127.0.0.1")
    private val viewerAddress = InetSocketAddress(loopback, viewerPort)
    private val channel =
        DatagramChannel.open().apply {
            configureBlocking(false)
            socket().sendBufferSize = SOCKET_BUFFER_BYTES
            socket().receiveBufferSize = SOCKET_BUFFER_BYTES
            socket().bind(InetSocketAddress(loopback, 0))
        }
    private val selector =
        Selector.open().also { sel ->
            channel.register(sel, SelectionKey.OP_READ)
        }
    private val receiveBuffer = ByteBuffer.allocate(LARGEST_DATAGRAM)
    private val up = mediaKey(pairingKey, salts.host + salts.viewer, 0)
    private val down = mediaKey(pairingKey, salts.host + salts.viewer, 1)
    private val transformation = if (aes) "AES/GCM/NoPadding" else "ChaCha20/Poly1305/NoPadding"
    private val keyAlgorithm = if (aes) "AES" else "ChaCha20"
    private val upKeySpec = SecretKeySpec(up, keyAlgorithm)
    private val downKeySpec = SecretKeySpec(down, keyAlgorithm)
    private val encryptCipher =
        if (aes || Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Cipher.getInstance(transformation) else null
    private val decryptCipher =
        if (aes || Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Cipher.getInstance(transformation) else null
    private val began = System.nanoTime()
    private val chance = Random(LOSS_SEED)
    private val kept = HashMap<Int, Sent>()
    private val inFlight = ArrayDeque<QueuedDatagram>()
    private var wireFreeAtUs = 0L
    private var packets = 0L
    private var newestKeyframe = 0
    private var frameThatNeverArrives = 0
    private val tokens = SecureRandom()
    private val probes = HashMap<Long, Int>()

    val port: Int get() = channel.socket().localPort
    val reports = mutableListOf<ScreenReport>()
    var pace: HostPace? = null
    var bitsPerSecond: Long = 0L
    var probesAnswered = 0
        private set
    var newestFrame = 0
        private set
    var datagramsLost = 0
        private set
    var isHeard = false
        private set

    /** Whether the viewer has seen the newest keyframe and still needs one. */
    val isKeyframeAsked: Boolean
        get() = reports.lastOrNull()?.let { newestKeyframe != 0 && it.needsKeyframe && it.highestFrame >= newestKeyframe } == true

    val isChainBroken: Boolean
        get() {
            val report = reports.lastOrNull() ?: return false
            if (!report.hasGap || report.gapFrame <= newestKeyframe) return false
            val sent = kept[report.gapFrame] ?: return true
            return sent.repairedBefore?.let { report.highestPacket >= it } == true
        }

    /** Whether a datagram of the repair of the gap named last was lost, too. */
    val isTheRepairLost: Boolean
        get() = reports.lastOrNull()?.let { kept[it.gapFrame]?.lostItsRepair } == true

    /** Neither the next frame nor its repair gets through. */
    fun loseTheNextFrame() {
        frameThatNeverArrives = newestFrame + 1
    }

    fun nowUs(): Long = (System.nanoTime() - began) / 1000

    fun waitForViewer(): Boolean {
        repeat(100) {
            // The first probe may be refused while the viewer's own first datagram gets through.
            if (isHeard && probesAnswered > 0) return true
            probeIfTheNetworkLets(if (it % 2 == 0) HEADER_BYTES + PROBE_BYTES + TAG_BITS / 8 else LARGEST_PROBE)
            listenFor(20)
        }
        return isHeard
    }

    // Android may shut a process's network again just after it opened it. The next probe is as good.
    private fun probeIfTheNetworkLets(datagramBytes: Int) {
        try {
            probe(datagramBytes)
        } catch (e: IOException) {
            Log.i("ScreenViewerTest", "a probe was refused", e)
        }
    }

    // A datagram of that many bytes, with a token of its own.
    private fun probe(datagramBytes: Int) {
        val token = tokens.nextLong()
        probes[token] = datagramBytes
        val inner = ByteBuffer.allocate(datagramBytes - HEADER_BYTES - TAG_BITS / 8)
        say(inner.put(0, 0x03).putLong(4, token))
    }

    private fun hearProbeAck(ack: ByteBuffer) {
        val sent = checkNotNull(probes.remove(ack.getLong(6))) { "an answer to no probe" }
        check(sent == ack.getShort(4).toInt()) { "a probe of $sent bytes arrived as ${ack.getShort(4)}" }
        probesAnswered++
    }

    fun frame(
        bytes: ByteArray,
        isKeyframe: Boolean,
    ) {
        val startsADecoder = isKeyframe && (newestKeyframe == 0 || isKeyframeAsked)
        val frame = ++newestFrame
        val sent = Sent(bytes, if (isKeyframe) 0 else frame - 1)
        val totalShards = sent.dataShards + PARITY_SHARDS * sent.blocks
        pace?.ordered(frame, startsADecoder, nowUs(), totalShards)
        if (isKeyframe) newestKeyframe = frame
        kept[frame] = sent
        kept.remove(frame - FRAMES_KEPT)
        for (shard in 0 until sent.dataShards) sayShard(frame, sent, shard, sent.data(shard), 0)
        for (parity in 0 until PARITY_SHARDS * sent.blocks) sayParity(frame, sent, parity, 0)
        pace?.sentThrough((packets - 1).toInt())
        drainIncoming()
        drainInFlight()
    }

    fun idle() =
        say(
            ByteBuffer
                .allocate(12)
                .put(0x05)
                .putInt(4, newestFrame)
                .putInt(8, nowUs().toInt()),
        )

    fun sound(
        seq: Int,
        packet: ByteArray,
    ) {
        val inner = ByteBuffer.allocate(16 + packet.size)
        inner.put(0x02).put(0).putShort(packet.size.toShort())
        inner
            .putInt(seq)
            .putInt(nowUs().toInt())
            .putInt(0)
            .put(packet)
        say(inner)
    }

    fun end(reason: Int) = repeat(3) { say(ByteBuffer.allocate(4).put(0x06).put(reason.toByte())) }

    /** Reads and handles every datagram already waiting on the socket without blocking. */
    fun drainIncoming() {
        val drained = drainIncomingCount()
        if (drained > 0) drainInFlight()
    }

    /** Answers the viewer for that long, and whatever already waits even when there is no time left. */
    fun listenFor(ms: Long) {
        val until = System.nanoTime() + ms * NS_PER_MS
        do {
            drainInFlight()
            var heard = drainIncomingCount() > 0
            drainInFlight()
            val remainingNs = until - System.nanoTime()
            if (!heard && remainingNs > 0L) {
                val remainingMs = (remainingNs + NS_PER_MS - 1L) / NS_PER_MS
                val nextSendMs = inFlight.firstOrNull()?.let { maxOf((it.deliverAtUs - nowUs() + 999L) / 1000L, 1L) }
                val waitMs = maxOf(minOf(remainingMs, nextSendMs ?: remainingMs), 1L)
                heard = waitForIncoming(waitMs)
                drainInFlight()
            }
        } while (heard || System.nanoTime() < until)
    }

    fun drainInFlight() {
        val now = nowUs()
        while (inFlight.isNotEmpty() && inFlight.first().deliverAtUs <= now) {
            sendDatagram(inFlight.removeFirst().bytes)
        }
    }

    private fun drainIncomingCount(): Int {
        var count = 0
        while (true) {
            receiveBuffer.clear()
            if (channel.receive(receiveBuffer) == null) return count
            receiveBuffer.flip()
            val data = ByteArray(receiveBuffer.remaining())
            receiveBuffer.get(data)
            hear(data)
            count++
        }
    }

    private fun requireOpen() {
        if (!channel.isOpen) throw ClosedChannelException()
    }

    private fun waitForIncoming(waitMs: Long): Boolean {
        requireOpen()
        val ready =
            try {
                selector.select(waitMs)
            } catch (_: ClosedSelectorException) {
                throw ClosedChannelException()
            }
        requireOpen()
        if (ready == 0) return false
        selector.selectedKeys().clear()
        return drainIncomingCount() > 0
    }

    private fun sendDatagram(bytes: ByteArray) {
        val buffer = ByteBuffer.wrap(bytes)
        val deadline = System.nanoTime() + SEND_TIMEOUT_NS
        while (buffer.hasRemaining()) {
            val sent = channel.send(buffer, viewerAddress)
            if (sent > 0) break
            check(System.nanoTime() < deadline) { "timed out sending datagram" }
            Thread.yield()
        }
        check(!buffer.hasRemaining()) { "failed to send datagram" }
    }

    override fun close() {
        channel.close()
        selector.wakeup()
        selector.close()
    }

    private fun hear(data: ByteArray) {
        val header = ByteBuffer.wrap(data, 0, HEADER_BYTES)
        check(header.getInt(0) == streamId) { "a datagram of stream ${header.getInt(0)}" }
        val sealed = data.copyOfRange(HEADER_BYTES, data.size)
        val inner = ByteBuffer.wrap(crypt(Cipher.DECRYPT_MODE, header.getLong(4), data.copyOf(HEADER_BYTES), sealed))
        isHeard = true
        when (inner[0].toInt() and 0xFF) {
            0x81 -> answerPing(inner)
            0x82 -> hearReport(ScreenReport(inner))
            PROBE_ACK -> hearProbeAck(inner)
        }
    }

    private fun answerPing(ping: ByteBuffer) {
        val now = nowUs()
        val pong = ByteBuffer.allocate(32).put(0, 0x04).putInt(4, ping.getInt(4))
        say(pong.putLong(8, ping.getLong(8)).putLong(16, now).putLong(24, now))
    }

    private fun hearReport(report: ScreenReport) {
        reports += report
        pace?.hear(report, nowUs())
        val sent = kept[report.gapFrame] ?: return
        if (sent.repairedBefore != null) return
        val lostBefore = datagramsLost
        for (block in 0 until sent.blocks) {
            val held = (sent.dataShards + sent.blocks - 1 - block) / sent.blocks
            val wanted = report.needed.getOrElse(block) { held }
            for (row in PARITY_SHARDS until PARITY_SHARDS + wanted) sayParity(report.gapFrame, sent, block + row * sent.blocks, REPAIR)
        }
        sent.lostItsRepair = datagramsLost != lostBefore
        // Told the viewer by the next datagram, whichever that is.
        sent.repairedBefore = packets
    }

    private fun sayParity(
        frame: Int,
        sent: Sent,
        parity: Int,
        flags: Int,
    ) {
        val out = ByteArray(sent.shardBytes)
        val row = parity / sent.blocks
        for ((position, shard) in (parity % sent.blocks until sent.dataShards step sent.blocks).withIndex()) {
            val weight = inverse((255 - row) xor position)
            sent.data(shard).forEachIndexed { x, byte -> out[x] = (out[x].toInt() xor times(byte.toInt() and 0xFF, weight)).toByte() }
        }
        sayShard(frame, sent, sent.dataShards + parity, out, flags)
    }

    private fun sayShard(
        frame: Int,
        sent: Sent,
        shard: Int,
        body: ByteArray,
        flags: Int,
    ) {
        val isKeyframe = if (sent.refFrame == 0) KEYFRAME else 0
        val inner = ByteBuffer.allocate(32 + body.size)
        inner.put(0x01).put((flags or isKeyframe).toByte()).putShort(0)
        inner.putInt(frame).putInt(sent.refFrame).putInt(sent.bytes.size)
        inner.putShort(sent.dataShards.toShort()).putShort((PARITY_SHARDS * sent.blocks).toShort())
        inner.putShort(shard.toShort()).putShort(0)
        inner.putInt(nowUs().toInt()).putInt(0).put(body)
        if (frame == frameThatNeverArrives) datagramsLost++ else say(inner, mayBeLost = true)
    }

    private fun say(
        inner: ByteBuffer,
        mayBeLost: Boolean = false,
    ) {
        val number = packets++
        val header =
            ByteBuffer
                .allocate(HEADER_BYTES)
                .putInt(streamId)
                .putLong(number)
                .array()
        val datagram = header + crypt(Cipher.ENCRYPT_MODE, number, header, inner.array())
        if (mayBeLost && chance.nextDouble() < loss) {
            datagramsLost++
            return
        }
        val bps = bitsPerSecond
        drainInFlight()
        if (bps <= 0L && inFlight.isEmpty()) {
            sendDatagram(datagram)
            return
        }
        val now = nowUs()
        val wireUs = if (bps > 0L) (datagram.size.toLong() * 8_000_000L + bps - 1L) / bps else 0L
        val deliverAt = maxOf(now, wireFreeAtUs) + wireUs
        wireFreeAtUs = deliverAt
        inFlight.addLast(QueuedDatagram(deliverAt, datagram))
        drainInFlight()
    }

    private fun crypt(
        mode: Int,
        number: Long,
        header: ByteArray,
        text: ByteArray,
    ): ByteArray {
        val nonce = ByteBuffer.allocate(12).putLong(4, number).array()
        val key = if (mode == Cipher.ENCRYPT_MODE) down else up
        if (!aes && Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            val chaCha = ChaChaPoly(key, nonce)
            return if (mode == Cipher.ENCRYPT_MODE) chaCha.seal(header, text) else chaCha.open(header, text)
        }
        val cipher = checkNotNull(if (mode == Cipher.ENCRYPT_MODE) encryptCipher else decryptCipher)
        val keySpec = if (mode == Cipher.ENCRYPT_MODE) downKeySpec else upKeySpec
        val spec: AlgorithmParameterSpec = if (aes) GCMParameterSpec(TAG_BITS, nonce) else IvParameterSpec(nonce)
        return synchronized(cipher) {
            cipher.init(mode, keySpec, spec)
            cipher.updateAAD(header)
            cipher.doFinal(text)
        }
    }

    private fun mediaKey(
        pairingKey: ByteArray,
        salt: ByteArray,
        direction: Int,
    ): ByteArray {
        val id = ByteBuffer.allocate(4).putInt(streamId).array()
        return hmac(hmac(salt, pairingKey), "satellite-media-v1".toByteArray() + direction.toByte() + id + 1)
    }

    private fun hmac(
        key: ByteArray,
        message: ByteArray,
    ): ByteArray = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(message)

    // GF(2^8) over 0x11D, the slow way.
    private fun times(
        a: Int,
        b: Int,
    ): Int {
        var product = 0
        for (bit in 7 downTo 0) {
            product = product shl 1
            if (product and 0x100 != 0) product = product xor 0x11D
            if (b shr bit and 1 != 0) product = product xor a
        }
        return product
    }

    private fun inverse(a: Int): Int = (1..255).first { times(a, it) == 1 }
}
