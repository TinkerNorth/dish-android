// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import java.util.Locale

// Plaintext RTSP request formatting and response parsing for the Moonlight
// stream setup handshake (Wolf protocols/rtsp.adoc, cross-checked against Wolf
// src/moonlight-protocol/rtsp/parser.hpp). Requests are
// `<CMD> <target> RTSP/1.0` + option lines (CSeq always) + blank line +
// optional payload, CRLF-terminated. Responses start with `RTSP/1.0 <code>
// <msg>`.
//
// Pure string work so it unit-tests without a socket. The transport writes the
// bytes and reads the reply; this file owns the wire text only. Video config
// is kept minimal on purpose: the dish negotiates the streams then discards
// their payloads (no decoding).

internal const val CRLF = "\r\n"

internal data class Request(
    val command: String,
    val target: String,
    val cseq: Int,
    val options: List<Pair<String, String>> = emptyList(),
    val payload: String? = null,
) {
    fun encode(): String =
        buildString {
            append(command)
                .append(' ')
                .append(target)
                .append(" RTSP/1.0")
                .append(CRLF)
            append("CSeq: ").append(cseq).append(CRLF)
            for ((k, v) in options) append(k).append(": ").append(v).append(CRLF)
            append(CRLF)
            if (payload != null) append(payload)
        }
}

internal data class Response(
    val statusCode: Int,
    val statusMessage: String,
    val cseq: Int,
    val options: Map<String, String>,
    val payload: String,
) {
    val ok: Boolean get() = statusCode in 200..299

    /**
     * The SETUP reply carries the negotiated port in `server_port=<n>` of
     * the Transport option (rtsp.adoc setup). Ports are dynamic: read them
     * here, never hardcode.
     */
    fun serverPort(): Int? {
        val transport = options[TRANSPORT] ?: return null
        val marker = "server_port="
        val start = transport.indexOf(marker, ignoreCase = true)
        if (start < 0) return null
        val digits = transport.substring(start + marker.length).takeWhile { it.isDigit() }
        return digits.toIntOrNull()
    }

    /**
     * The ENet connect token from the control SETUP reply (rtsp.adoc setup:
     * X-SS-Connect-Data), as the 32 bits [enet.EnetClient] puts on the wire.
     *
     * READ WIDE, THEN NARROW. The token is unsigned 32-bit and a real host's
     * routinely sits above Int.MAX_VALUE: 4270471497 came off a live Sunshine
     * host. Parsing it straight into an Int fails for exactly those values
     * and, defaulted, handed the control stream a token of 0.
     */
    fun enetConnectData(): Int? =
        options[CONNECT_DATA]
            ?.trim()
            ?.toLongOrNull()
            ?.toInt()

    /**
     * The media-stream ping payload from an audio or video SETUP reply
     * (rtsp.adoc setup: X-SS-Ping-Payload), hex.
     *
     * The host will not wait for media it has not heard from: unless these
     * bytes reach the ports those replies named, it logs "Initial Ping
     * Timeout" and ends the session seconds after PLAY, taking the control
     * channel with it. It is minted per session, so it cannot be carried
     * over from an earlier launch.
     */
    fun pingPayload(): String? =
        options[PING_PAYLOAD]
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
}

internal fun options(
    target: String,
    cseq: Int,
): Request = Request("OPTIONS", target, cseq, listOf("X-GS-ClientVersion" to CLIENT_VERSION))

internal fun describe(
    target: String,
    cseq: Int,
): Request =
    Request(
        "DESCRIBE",
        target,
        cseq,
        listOf(
            "X-GS-ClientVersion" to CLIENT_VERSION,
            "Accept" to "application/sdp",
        ),
    )

/**
 * streamId is one of audio / video / control (rtsp.adoc SETUP). The target
 * is the streamid form, so no URI is needed here.
 */
internal fun setup(
    streamId: String,
    cseq: Int,
): Request =
    Request(
        "SETUP",
        "streamid=$streamId",
        cseq,
        listOf("Transport" to "unicast;X-GS-ClientPort=$streamId", "X-GS-ClientVersion" to CLIENT_VERSION),
    )

internal fun announce(
    target: String,
    cseq: Int,
    sdpPayload: String,
): Request =
    Request(
        "ANNOUNCE",
        target,
        cseq,
        listOf(
            "Content-type" to "application/sdp",
            "Content-length" to sdpPayload.toByteArray(Charsets.UTF_8).size.toString(),
            "Session" to "DEADBEEFCAFE",
        ),
        payload = sdpPayload,
    )

internal fun play(
    target: String,
    cseq: Int,
): Request = Request("PLAY", target, cseq, listOf("Session" to "DEADBEEFCAFE"))

private class RawResponse(
    val headerLines: List<String>,
    val payload: String,
)

// RTSP is a CRLF protocol, but a host that sends bare LF still has to parse; the blank line
// separates the headers from the payload.
private fun splitHeadersAndPayload(raw: String): RawResponse {
    val normalized = raw.replace("\r\n", "\n")
    val headerEnd = normalized.indexOf("\n\n")
    val headerBlock = if (headerEnd >= 0) normalized.substring(0, headerEnd) else normalized
    val payload = if (headerEnd >= 0) normalized.substring(headerEnd + 2) else ""
    return RawResponse(headerBlock.split('\n').filter { it.isNotEmpty() }, payload)
}

private class StatusLine(
    val code: Int,
    val message: String,
)

// "RTSP/1.0 200 OK". Null for anything that is not one, which is how a body arriving without
// a status line is rejected rather than half-parsed.
private fun parseStatusLine(line: String): StatusLine? {
    val parts = line.trim().split(' ', limit = 3)
    if (parts.size < 2 || !parts[0].startsWith("RTSP/")) return null
    val code = parts[1].toIntOrNull() ?: return null
    return StatusLine(code, parts.getOrElse(2) { "" })
}

private class ParsedHeaders(
    val cseq: Int,
    val options: Map<String, String>,
)

// CSeq is lifted out of the option map because callers match it against the request they
// sent; everything else stays an option, keyed lowercase per RFC 2326 §4.2.
private fun parseHeaders(lines: List<String>): ParsedHeaders {
    val options = LinkedHashMap<String, String>()
    var cseq = 0
    for (line in lines) {
        val idx = line.indexOf(':')
        if (idx <= 0) continue
        val key = line.substring(0, idx).trim().lowercase(Locale.ROOT)
        val value = line.substring(idx + 1).trim()
        if (key == CSEQ) {
            cseq = value.toIntOrNull() ?: cseq
        } else {
            options[key] = value
        }
    }
    return ParsedHeaders(cseq, options)
}

internal fun parseResponseHead(
    headerLines: List<String>,
    payload: String = "",
): Response? {
    val first = headerLines.firstOrNull() ?: return null
    val status = parseStatusLine(first) ?: return null
    val headers = parseHeaders(headerLines.drop(1))
    return Response(status.code, status.message, headers.cseq, headers.options, payload)
}

/**
 * Parse an RTSP response. Returns null when the first line is not an
 * `RTSP/1.0`-style status line, so a truncated or non-RTSP reply is
 * rejected rather than misparsed.
 */
internal fun parseResponse(raw: String): Response? {
    val split = splitHeadersAndPayload(raw)
    return parseResponseHead(split.headerLines, split.payload)
}

internal const val CONNECT_DATA = "x-ss-connect-data"
internal const val PING_PAYLOAD = "x-ss-ping-payload"
internal const val CONTENT_LENGTH = "content-length"

private const val CSEQ = "cseq"
private const val TRANSPORT = "transport"
private const val CLIENT_VERSION = "14"
