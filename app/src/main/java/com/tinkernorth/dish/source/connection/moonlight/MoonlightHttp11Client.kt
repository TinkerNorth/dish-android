// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.util.Log
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.net.openDirectLanSocket
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Locale

/**
 * A minimal blocking HTTP/1.1 GET spoken over a raw [Socket], one socket per
 * request. Carries both Moonlight halves: the plaintext pairing phases on port
 * 47989 and, once [upgrade] wraps the socket in TLS, the mutual-TLS calls on
 * 47984.
 *
 * WHY NOT HttpURLConnection. Two independent reasons, one per half.
 *
 * Plaintext: res/xml/network_security_config.xml denies cleartext app-wide and
 * that denial is deliberate. It is the signal Play's pre-launch security checks
 * and Android's PlatformVal validator read, and every URL-stack request the app
 * makes really must be TLS. Relaxing it (or carving out a per-domain exception,
 * which cannot be done anyway for a user-typed LAN address) would trade a real
 * app-wide guarantee for one protocol's needs. Raw sockets are not gated by
 * that config, the same way the encrypted UDP gamepad wire and the LAN
 * discovery beacons already are not, so the exception stays scoped to exactly
 * the four requests that need it.
 *
 * TLS: the URL stack pools connections and decides reuse from an Address that
 * includes the SSLSocketFactory and HostnameVerifier instances. The gateway
 * necessarily supplies a per-host verifier, so no two calls ever shared a
 * pooled connection; every call dialled a new TLS connection and `disconnect()`
 * parked the old one in the pool instead of closing it, leaving the host a
 * growing pile of open sessions (see [MoonlightHttpGateway.getHttps]). A socket
 * this class opens is a socket it closes, and the `Connection: close` below
 * makes the host drop its half as soon as it has answered.
 *
 * WHY CLEARTEXT IS SAFE HERE. Pairing phases 1-4 are plaintext by protocol
 * (Wolf http-pairing.adoc): NVIDIA's GameStream protocol fixes them on the
 * plaintext port because there is no shared secret to build a TLS session on
 * yet. What crosses the wire is a random salt, the public client certificate,
 * AES challenges and signatures over them. The PIN itself is never sent: it is
 * shown on the dish and typed into the host's own UI, and both ends only prove
 * knowledge of it through the challenge exchange. Everything from phase 5 on
 * (pairchallenge, /applist, /launch) runs over the pinned mutual TLS channel
 * [MoonlightHttpGateway] builds with [upgrade]. A LAN eavesdropper learns
 * nothing it can replay, and an active attacker cannot complete the exchange
 * without the PIN.
 *
 * Blocking; call from Dispatchers.IO. Never throws: transport failures, TLS
 * handshake failures and a refused certificate pin all come back as
 * `Reply(0, "")`.
 */
internal class MoonlightHttp11Client(
    private val connectTimeoutMs: Int,
    private val defaultReadTimeoutMs: Int,
    /**
     * Wraps the connected socket before the request goes out, and returns the
     * socket to speak HTTP over. Null leaves the request in cleartext. The
     * gateway passes the mutual-TLS handshake plus its certificate pin check,
     * which rejects by throwing, so a refused host never sees a request.
     */
    private val upgrade: ((socket: Socket, host: String, port: Int) -> Socket)? = null,
) {
    internal val defaultPort: Int = if (upgrade != null) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT

    /**
     * GETs [urlString], or `Reply(0, "")` if the host never answered.
     *
     * [readTimeoutMs] overrides the default for requests the host deliberately
     * holds open, such as the pairing phase that blocks on a human typing the
     * PIN. The connect timeout is unaffected: an unreachable host still fails
     * fast. Hanging up [line] ends the request unanswered, whatever it is
     * waiting on.
     */
    fun get(
        urlString: String,
        readTimeoutMs: Int = defaultReadTimeoutMs,
        line: CallLine = CallLine(),
    ): MoonlightHttpGateway.Reply {
        val uri = runCatching { URI(urlString) }.getOrNull()
        val host = uri?.host
        val port = if (uri != null && uri.port > 0) uri.port else defaultPort
        if (uri == null || host == null || port > MAX_PORT) {
            Log.w(TAG, "not a usable http url: $urlString")
            return UNREACHABLE
        }
        return try {
            exchange(uri, host, port, readTimeoutMs, line)
        } catch (e: IOException) {
            // Connect refused, DNS failure, both timeouts (SocketTimeoutException
            // is an IOException), and every TLS failure including the pin
            // mismatch [MoonlightHttpGateway] throws, all land here.
            Log.w(TAG, "GET failed for ${uri.path}: ${e.message}")
            UNREACHABLE
        }
    }

    fun getBytes(
        urlString: String,
        readTimeoutMs: Int = defaultReadTimeoutMs,
        line: CallLine = CallLine(),
        maxBodyBytes: Int = MAX_BINARY_BODY_BYTES,
    ): MoonlightHttpGateway.BinaryReply {
        val uri = runCatching { URI(urlString) }.getOrNull()
        val host = uri?.host
        val port = if (uri != null && uri.port > 0) uri.port else defaultPort
        if (uri == null || host == null || port > MAX_PORT) {
            Log.w(TAG, "not a usable http url: $urlString")
            return UNREACHABLE_BINARY
        }
        return try {
            exchangeBytes(uri, host, port, readTimeoutMs, line, maxBodyBytes)
        } catch (e: IOException) {
            Log.w(TAG, "GET binary failed for ${uri.path}: ${e.message}")
            UNREACHABLE_BINARY
        }
    }

    /**
     * One request over one socket: connect, hand it to [upgrade], ask, read the
     * answer, close. Nested `use` on purpose, so the close that reaches the host
     * first is the TLS one and it gets a close_notify before the socket under it
     * goes away. The raw socket is what goes on the [line]: closing it ends a
     * TLS read as well, without writing anything to a host that is not reading.
     */
    private fun exchange(
        uri: URI,
        host: String,
        port: Int,
        readTimeoutMs: Int,
        line: CallLine,
    ): MoonlightHttpGateway.Reply =
        openDirectLanSocket().use { raw ->
            line.attach(raw)
            raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
            raw.soTimeout = readTimeoutMs
            (upgrade?.invoke(raw, host, port) ?: raw).use { socket ->
                socket.soTimeout = readTimeoutMs
                socket.getOutputStream().apply {
                    write(head(uri, host, port).toByteArray(Charsets.ISO_8859_1))
                    flush()
                }
                readReply(socket.getInputStream().buffered())
            }
        }

    private fun exchangeBytes(
        uri: URI,
        host: String,
        port: Int,
        readTimeoutMs: Int,
        line: CallLine,
        maxBodyBytes: Int,
    ): MoonlightHttpGateway.BinaryReply =
        openDirectLanSocket().use { raw ->
            line.attach(raw)
            raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
            raw.soTimeout = readTimeoutMs
            (upgrade?.invoke(raw, host, port) ?: raw).use { socket ->
                socket.soTimeout = readTimeoutMs
                socket.getOutputStream().apply {
                    write(head(uri, host, port).toByteArray(Charsets.ISO_8859_1))
                    flush()
                }
                readBinaryReply(socket.getInputStream().buffered(), maxBodyBytes)
            }
        }

    /** The request line and headers, CRLF-terminated per RFC 9112. */
    internal fun head(
        uri: URI,
        host: String,
        port: Int,
    ): String {
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        val target = uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { "$path?$it" } ?: path
        // Host carries the port whenever it is not the scheme default. URI.getHost
        // already returns an IPv6 literal in its bracketed form, which is what the
        // header wants too.
        val authority = if (port == defaultPort) host else "$host:$port"
        return "GET $target HTTP/1.1\r\n" +
            "Host: $authority\r\n" +
            "User-Agent: $USER_AGENT\r\n" +
            "Accept: */*\r\n" +
            // Ask the host to close once it has answered: it keeps the socket from
            // idling in a keep-alive pool and makes the read-to-EOF body path below
            // well defined for a response that carries no Content-Length.
            "Connection: close\r\n" +
            "\r\n"
    }

    internal fun readReply(input: InputStream): MoonlightHttpGateway.Reply {
        val lines = readHead(input)
        if (lines == null) {
            Log.w(TAG, "host closed before finishing a response head")
            return UNREACHABLE
        }
        val status = parseStatus(lines.firstOrNull())
        if (status == null) {
            Log.w(TAG, "host answered but not with HTTP: ${lines.firstOrNull()?.take(STATUS_LOG_LEN)}")
            return UNREACHABLE
        }
        val body = readBodyBytes(input, parseHeaders(lines), MAX_BODY_BYTES) ?: return UNREACHABLE
        return MoonlightHttpGateway.Reply(status, body.toString(Charsets.UTF_8))
    }

    private fun readBinaryReply(
        input: InputStream,
        maxBodyBytes: Int,
    ): MoonlightHttpGateway.BinaryReply {
        val lines = readHead(input) ?: return UNREACHABLE_BINARY
        val status = parseStatus(lines.firstOrNull()) ?: return UNREACHABLE_BINARY
        val headers = parseHeaders(lines)
        val bytes = readBodyBytes(input, headers, maxBodyBytes) ?: return UNREACHABLE_BINARY
        return MoonlightHttpGateway.BinaryReply(
            status = status,
            bytes = bytes,
            etag = headers[ETAG_HEADER]?.lastOrNull(),
            contentType = headers[CONTENT_TYPE_HEADER]?.lastOrNull(),
        )
    }

    /**
     * Reads up to and including the blank line that ends the head, and splits it.
     * Returns null if the peer hung up first or the head never ended, both of
     * which mean there is no reply to report.
     */
    private fun readHead(input: InputStream): List<String>? {
        val raw = ByteArrayOutputStream()
        var newlines = 0
        while (raw.size() < MAX_HEAD_BYTES) {
            val b = input.read()
            if (b < 0) return null
            raw.write(b)
            when (b) {
                LF -> if (++newlines == 2) return splitHead(raw.toByteArray())
                CR -> Unit // half of a CRLF; does not reset the run
                else -> newlines = 0
            }
        }
        return null
    }

    // Tolerates bare-LF line ends as well as CRLF. Header text is ISO-8859-1 by
    // spec; only the body is decoded as UTF-8.
    private fun splitHead(raw: ByteArray): List<String> =
        raw
            .toString(Charsets.ISO_8859_1)
            .split("\r\n", "\n")
            .filter { it.isNotEmpty() }

    /** "HTTP/1.1 200 OK" -> 200; anything that is not a status line -> null. */
    private fun parseStatus(line: String?): Int? {
        if (line == null || !line.startsWith("HTTP/")) return null
        return line
            .split(' ')
            .getOrNull(1)
            ?.toIntOrNull()
            ?.takeIf { it in MIN_STATUS..MAX_STATUS }
    }

    private fun parseHeaders(lines: List<String>): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
            val value = line.substring(colon + 1).trim()
            out.getOrPut(key) { mutableListOf() }.add(value)
        }
        return out
    }

    /**
     * Body framing, in the precedence RFC 9112 gives it: Transfer-Encoding wins over
     * Content-Length (and must be exclusively `chunked` — compound or unknown transfer codings
     * are rejected), duplicate conflicting or non-digit Content-Length values are rejected, and
     * with neither the body runs to the close we asked for.
     */
    private fun readBodyBytes(
        input: InputStream,
        headers: Map<String, List<String>>,
        maxBytes: Int,
    ): ByteArray? {
        val rawTransferEncodings = headers[TRANSFER_ENCODING].orEmpty()
        val rawContentLengths = headers[CONTENT_LENGTH].orEmpty()
        return when {
            rawTransferEncodings.isNotEmpty() -> readTransferEncodedBody(input, rawTransferEncodings, maxBytes)
            rawContentLengths.isNotEmpty() -> readContentLengthBody(input, rawContentLengths, maxBytes)
            else -> readToEnd(input, maxBytes)
        }
    }

    private fun readTransferEncodedBody(
        input: InputStream,
        rawValues: List<String>,
        maxBytes: Int,
    ): ByteArray? {
        val codings =
            rawValues
                .flatMap { it.split(',') }
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }
        if (codings != listOf(CHUNKED)) return null
        return readChunked(input, maxBytes)
    }

    private fun readContentLengthBody(
        input: InputStream,
        rawLengths: List<String>,
        maxBytes: Int,
    ): ByteArray? {
        val parsed = parseStrictContentLength(rawLengths, maxBytes) ?: return null
        return readBoundedExactly(input, parsed)
    }

    private fun parseStrictContentLength(
        rawLengths: List<String>,
        maxBytes: Int,
    ): Int? {
        val tokens =
            rawLengths
                .flatMap { it.split(',') }
                .map(String::trim)
        if (tokens.isEmpty() || tokens.any { it.isEmpty() || !it.all { c -> c in '0'..'9' } }) return null
        val values = tokens.mapNotNull(String::toLongOrNull)
        if (values.size != tokens.size) return null
        val unique = values.distinct()
        if (unique.size != 1) return null
        val declared = unique.single()
        return declared.takeIf { it in 0L..maxBytes.toLong() }?.toInt()
    }

    /** Sunshine sends Content-Length today; this keeps a chunked host working. */
    private fun readChunked(
        input: InputStream,
        maxBytes: Int,
    ): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(COPY_BUFFER)
        while (true) {
            val size = parseChunkSize(readLine(input)) ?: return null
            if (size == 0L) return if (drainChunkTrailers(input)) out.toByteArray() else null
            val room = maxBytes.toLong() - out.size().toLong()
            val ok = size <= room && copyBounded(input, out, buf, size.toInt()) && readLine(input)?.isEmpty() == true
            if (!ok) return null
        }
    }

    private fun parseChunkSize(sizeLine: String?): Long? =
        sizeLine
            ?.substringBefore(';')
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } }
            ?.toLongOrNull(HEX)

    private fun drainChunkTrailers(input: InputStream): Boolean {
        var totalBytes = 0
        repeat(MAX_TRAILER_LINES + 1) {
            val trailer = readLine(input) ?: return false
            if (trailer.isEmpty()) return true
            totalBytes += trailer.length + 2
            if (totalBytes > MAX_HEAD_BYTES) return false
        }
        return false
    }

    private fun readLine(input: InputStream): String? {
        val raw = ByteArrayOutputStream()
        while (raw.size() < MAX_LINE_BYTES) {
            val b = input.read()
            if (b < 0) return null
            if (b == LF) return raw.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
            raw.write(b)
        }
        return null
    }

    private fun readBoundedExactly(
        input: InputStream,
        count: Int,
    ): ByteArray? {
        val out = ByteArrayOutputStream(minOf(count, COPY_BUFFER))
        val buf = ByteArray(COPY_BUFFER)
        return if (copyBounded(input, out, buf, count)) out.toByteArray() else null
    }

    private fun copyBounded(
        input: InputStream,
        out: ByteArrayOutputStream,
        buf: ByteArray,
        count: Int,
    ): Boolean {
        var remaining = count
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size, remaining))
            if (n < 0) return false
            out.write(buf, 0, n)
            remaining -= n
        }
        return true
    }

    private fun readToEnd(
        input: InputStream,
        maxBytes: Int,
    ): ByteArray? {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(COPY_BUFFER)
        var total = 0L
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            total += n
            if (total > maxBytes.toLong()) return null
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }

    private companion object {
        const val TAG = "MoonlightHttp11"
        const val USER_AGENT = "Dish/1.0"
        const val DEFAULT_HTTP_PORT = 80
        const val DEFAULT_HTTPS_PORT = 443
        const val MAX_PORT = 65535
        const val CR = '\r'.code
        const val LF = '\n'.code
        const val HEX = 16
        const val MIN_STATUS = 100
        const val MAX_STATUS = 599
        const val STATUS_LOG_LEN = 64
        const val MAX_HEAD_BYTES = 16 * 1024
        const val MAX_LINE_BYTES = 1024
        const val MAX_TRAILER_LINES = 64
        const val MAX_BODY_BYTES = 1024 * 1024
        const val MAX_BINARY_BODY_BYTES = 4 * 1024 * 1024
        const val COPY_BUFFER = 16 * 1024
        const val CONTENT_LENGTH = "content-length"
        const val TRANSFER_ENCODING = "transfer-encoding"
        const val ETAG_HEADER = "etag"
        const val CONTENT_TYPE_HEADER = "content-type"
        const val CHUNKED = "chunked"

        val UNREACHABLE = MoonlightHttpGateway.Reply(0, "")
        val UNREACHABLE_BINARY = MoonlightHttpGateway.BinaryReply(0, ByteArray(0))
    }
}

/**
 * The line a call to the host is on, which another thread can hang up. A socket read blocked on a
 * host that is holding its answer ends only when the socket closes: a thread interrupt does not
 * reach it. Hanging up closes the socket of the call on the line, and the socket of every call
 * that comes onto the line afterwards before it can dial.
 */
internal class CallLine {
    private val lock = Any()
    private var socket: Closeable? = null
    private var hungUp = false

    fun attach(socket: Closeable) {
        synchronized(lock) {
            if (hungUp) closeQuietly(socket) else this.socket = socket
        }
    }

    fun hangUp() {
        synchronized(lock) {
            hungUp = true
            socket?.let(::closeQuietly)
        }
    }

    // A completion handler: a cause is the caller's cancellation, and there is none when the call finished first.
    fun hangUpIfCancelled(cause: Throwable?) {
        if (cause != null) hangUp()
    }
}

// Runs inside a completion handler, which must not throw.
private fun closeQuietly(socket: Closeable) {
    bestEffort { socket.close() }
}

/**
 * Runs the blocking [request] on a line that cancelling the caller hangs up, so a request the host
 * is holding open ends when the caller is cancelled rather than when the host answers. A cancelled
 * caller gets its CancellationException, never the reply or the failure the hung-up line left behind.
 */
internal suspend fun <T> hangingUpOnCancel(request: (CallLine) -> T): T {
    val line = CallLine()
    // A child of the caller ends the moment the caller is cancelled, on the cancelling thread, while
    // the caller itself cannot end until the blocked request returns.
    val callerWatch = Job(currentCoroutineContext().job)
    callerWatch.invokeOnCompletion(line::hangUpIfCancelled)
    val outcome = runCatching { request(line) }
    callerWatch.complete()
    currentCoroutineContext().ensureActive()
    return outcome.getOrThrow()
}
