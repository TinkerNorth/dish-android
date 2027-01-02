// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.util.Log
import com.tinkernorth.dish.core.net.moonlight.CONTENT_LENGTH
import com.tinkernorth.dish.core.net.moonlight.MoonlightAnnounceConfig
import com.tinkernorth.dish.core.net.moonlight.Request
import com.tinkernorth.dish.core.net.moonlight.Response
import com.tinkernorth.dish.core.net.moonlight.announce
import com.tinkernorth.dish.core.net.moonlight.announceSdp
import com.tinkernorth.dish.core.net.moonlight.describe
import com.tinkernorth.dish.core.net.moonlight.options
import com.tinkernorth.dish.core.net.moonlight.parseResponseHead
import com.tinkernorth.dish.core.net.moonlight.play
import com.tinkernorth.dish.core.net.moonlight.setup
import com.tinkernorth.dish.core.net.openDirectLanSocket
import com.tinkernorth.dish.core.net.urlHost
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress

/**
 * Runs the plaintext RTSP handshake (OPTIONS -> DESCRIBE -> SETUP x3 -> ANNOUNCE
 * -> PLAY) over TCP and returns the negotiated control port plus the ENet
 * connect-data token the host handed back in the control SETUP (Wolf
 * rtsp/commands.hpp setup(): X-SS-Connect-Data). Video/audio are negotiated at
 * the lowest settings and their payloads are never decoded.
 *
 * ONE CONNECTION PER MESSAGE, and it has to be. A Moonlight host answers exactly
 * one RTSP message per TCP connection and then hangs up on its own. Measured
 * against a live Sunshine host: an idle read taken straight after the OPTIONS
 * reply, with nothing further written, returns end-of-stream, and so does the
 * same read after a DESCRIBE reply, so it is having answered that ends the
 * connection and not which command was asked. A second message written into that
 * socket is never seen at all: the host's own debug log recorded our OPTIONS and
 * nothing after it, and pipelining OPTIONS and DESCRIBE into a single write got
 * one answer and one hang-up. Reusing the socket cost us the whole stream setup,
 * which failed at DESCRIBE with the host already gone. So each request opens its
 * own socket and closes it, the same shape [MoonlightHttp11Client] gives the
 * HTTP half.
 *
 * The reply body is framed by that hang-up as much as by Content-length: the
 * host sends the DESCRIBE SDP with no length header at all and simply closes.
 *
 * Message framing is delegated to the pure [MoonlightRtsp] codec; this class
 * owns only the sockets and the CSeq counter.
 */
class MoonlightRtspClient(
    private val address: String,
    private val rtspPort: Int,
) {
    data class StreamPorts(
        val controlPort: Int,
        val videoPort: Int,
        val audioPort: Int,
        val enetConnectData: Int,
        /**
         * The host's per-session media-ping secret, 16 raw characters and NOT
         * hex however much it looks like it. It goes back to the host verbatim
         * inside a 20-byte datagram; see
         * [com.tinkernorth.dish.core.net.moonlight.MoonlightMediaPing].
         */
        val pingPayload: String,
        val videoPingPayload: String = pingPayload,
        val audioPingPayload: String = pingPayload,
    )

    private var cseq = 0

    private var stage = "connect"

    fun handshake(
        width: Int,
        height: Int,
        fps: Int,
    ): StreamPorts? = handshake(MoonlightAnnounceConfig(width = width, height = height, fps = fps))

    fun handshake(config: MoonlightAnnounceConfig): StreamPorts? {
        val target = "rtsp://${urlHost(address)}:$rtspPort"
        if (!openSession(target)) return null
        val streams = setupStreams() ?: return null
        if (!startStreams(target, announceSdp(config))) return null

        val connectData = streams.control.response.enetConnectData() ?: 0
        val audioPing =
            streams.audio.response
                .pingPayload()
                .orEmpty()
        val videoPing =
            streams.video.response
                .pingPayload()
                .orEmpty()
        val ping = audioPing.ifEmpty { videoPing }
        Log.i(
            TAG,
            "negotiated ports on $address: control ${streams.control.port}, video ${streams.video.port}, " +
                "audio ${streams.audio.port}; connect-data $connectData, ping payload ${ping.length} chars",
        )
        if (ping.isEmpty()) Log.w(TAG, "host named no ping payload; falling back to the legacy 4-byte media ping")
        return StreamPorts(
            controlPort = streams.control.port,
            videoPort = streams.video.port,
            audioPort = streams.audio.port,
            enetConnectData = connectData,
            pingPayload = ping,
            videoPingPayload = videoPing.ifEmpty { ping },
            audioPingPayload = audioPing.ifEmpty { ping },
        )
    }

    // One SETUP answer the host bound a port for.
    private class StreamSetup(
        val port: Int,
        val response: Response,
    )

    private class NegotiatedStreams(
        val audio: StreamSetup,
        val video: StreamSetup,
        val control: StreamSetup,
    )

    // OPTIONS then DESCRIBE: the host is speaking RTSP to us at all.
    private fun openSession(target: String): Boolean =
        send(options(target, nextCseq())) != null &&
            send(describe(target, nextCseq())) != null

    // The three SETUPs in the order Moonlight hosts expect them; each must name a port.
    private fun setupStreams(): NegotiatedStreams? {
        val audio = setupStream("audio") ?: return null
        val video = setupStream("video") ?: return null
        val control = setupStream("control") ?: return null
        return NegotiatedStreams(audio, video, control)
    }

    // ANNOUNCE the stream we want, then PLAY it.
    private fun startStreams(
        target: String,
        sdp: String,
    ): Boolean =
        send(announce(target, nextCseq(), sdp)) != null &&
            send(play(target, nextCseq())) != null

    private fun setupStream(streamId: String): StreamSetup? {
        val response = send(setup(streamId, nextCseq())) ?: return null
        val port = response.serverPort()
        if (port == null) {
            Log.w(TAG, "SETUP $streamId carried no server_port, options ${response.options}")
            return null
        }
        return StreamSetup(port, response)
    }

    /**
     * One request over one socket: connect, ask, read the answer, close. Says on
     * the way out how it went, so a handshake that dies somewhere in the middle
     * names the step it died on.
     */
    private fun send(request: Request): Response? {
        stage = "${request.command} (CSeq ${request.cseq})"
        return try {
            openDirectLanSocket().use { socket ->
                socket.connect(InetSocketAddress(address, rtspPort), CONNECT_TIMEOUT_MS)
                socket.soTimeout = READ_TIMEOUT_MS
                Log.d(TAG, "-> $stage")
                socket.getOutputStream().apply {
                    write(request.encode().toByteArray(Charsets.UTF_8))
                    flush()
                }
                accept(readResponse(socket.getInputStream().buffered()))
            }
        } catch (e: IOException) {
            Log.w(TAG, "$stage failed: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private fun accept(response: Response?): Response? {
        if (response == null) return null
        if (!response.ok) {
            Log.w(TAG, "<- $stage refused: ${response.statusCode} ${response.statusMessage}")
            return null
        }
        Log.d(TAG, "<- $stage ${response.statusCode}, options ${response.options.keys}")
        return response
    }

    /**
     * Read one RTSP response: status + headers until a blank line (capped at 16 KiB), then the
     * body. Content-length frames it when the host sends one; when omitted (e.g. DESCRIBE), the
     * body runs to EOF capped at 64 KiB so a hostile peer cannot trigger OOM.
     */
    private fun readResponse(input: InputStream): Response? {
        val headerLines = readHeaderLines(input) ?: return null
        val head = parseResponseHead(headerLines)
        if (head == null) {
            Log.w(TAG, "unparsable reply to $stage: ${escape(headerLines.firstOrNull().orEmpty())}")
            return null
        }
        val body = readBody(input, head.options[CONTENT_LENGTH]) ?: return null
        return head.copy(payload = body)
    }

    // Null means the host hung up before finishing headers or exceeded the 16 KiB header cap.
    private fun readHeaderLines(input: InputStream): List<String>? {
        val raw = ByteArrayOutputStream()
        var newlines = 0
        while (raw.size() < MAX_HEAD_BYTES) {
            val b = input.read()
            if (b < 0) {
                if (raw.size() == 0) {
                    Log.w(TAG, "host closed the connection during $stage, before answering")
                } else {
                    Log.w(TAG, "truncated response headers during $stage")
                }
                return null
            }
            raw.write(b)
            when (b) {
                LF -> if (++newlines == 2) return splitLines(raw.toByteArray())
                CR -> Unit
                else -> newlines = 0
            }
        }
        Log.w(TAG, "response headers exceeded $MAX_HEAD_BYTES bytes during $stage")
        return null
    }

    private fun splitLines(raw: ByteArray): List<String> =
        raw
            .toString(Charsets.UTF_8)
            .split("\r\n", "\n")
            .filter { it.isNotEmpty() }

    private fun readBody(
        input: InputStream,
        rawLength: String?,
    ): String? {
        if (rawLength != null) {
            val declared = rawLength.trim().toLongOrNull()
            if (declared == null || declared < 0L || declared > MAX_BODY_BYTES.toLong()) {
                Log.w(TAG, "invalid or oversized Content-Length '$rawLength' during $stage")
                return null
            }
            return readExactBytes(input, declared.toInt())?.toString(Charsets.UTF_8)
        }
        val bytes = readBoundedToEnd(input, MAX_UNBOUNDED_BODY_BYTES)
        if (bytes == null) {
            Log.w(TAG, "unbounded response body exceeded $MAX_UNBOUNDED_BODY_BYTES bytes during $stage")
            return null
        }
        return bytes.toString(Charsets.UTF_8)
    }

    private fun readExactBytes(
        input: InputStream,
        count: Int,
    ): ByteArray? {
        val out = ByteArrayOutputStream(minOf(count, COPY_BUFFER))
        val buf = ByteArray(COPY_BUFFER)
        var remaining = count
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size, remaining))
            if (n < 0) return null
            out.write(buf, 0, n)
            remaining -= n
        }
        return out.toByteArray()
    }

    private fun readBoundedToEnd(
        input: InputStream,
        maxBytes: Int,
    ): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(COPY_BUFFER)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return out.toByteArray()
            total += n
            if (total > maxBytes.toLong()) return null
            out.write(buf, 0, n)
        }
    }

    /** Line ends spelled out, so a framing bug is readable in a log line. */
    private fun escape(raw: String): String =
        raw
            .take(RAW_LOG_CHARS)
            .replace("\r", "\\r")
            .replace("\n", "\\n")

    private fun nextCseq(): Int = ++cseq

    private companion object {
        const val TAG = "MoonlightRtspClient"
        const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 5_000
        const val RAW_LOG_CHARS = 512
        const val MAX_HEAD_BYTES = 16 * 1024
        const val MAX_UNBOUNDED_BODY_BYTES = 64 * 1024
        const val MAX_BODY_BYTES = 256 * 1024
        const val COPY_BUFFER = 8 * 1024
        const val CR = '\r'.code
        const val LF = '\n'.code
    }
}
