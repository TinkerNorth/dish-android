// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.bestEffort
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * A satellite's HTTPS port on loopback: it presents [held], answers every request with [body] and
 * closes the connection. It keeps the request line of every request that got past the handshake, so
 * a test can tell a request the satellite received from one the phone refused to send.
 */
internal class LoopbackSatellite(
    held: HeldCertificate,
    private val body: String = OK_BODY,
    private val statusLine: String = "HTTP/1.1 200 OK",
) : Closeable {
    private val server: SSLServerSocket =
        HandshakeCertificates
            .Builder()
            .heldCertificate(held)
            .build()
            .sslContext()
            .serverSocketFactory
            .createServerSocket(0, BACKLOG, InetAddress.getByName(ADDRESS)) as SSLServerSocket

    val requestLines = CopyOnWriteArrayList<String>()

    // The same requests whole, head and body.
    val requests = CopyOnWriteArrayList<String>()

    val port: Int get() = server.localPort

    init {
        Thread {
            bestEffort {
                while (true) serve(server.accept() as SSLSocket)
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    // A handshake the phone refuses throws on the first read, before anything is kept.
    private fun serve(socket: SSLSocket) {
        socket.use {
            bestEffort {
                val input = socket.inputStream
                val head = readHead(input)
                val sent = input.readNBytes(contentLength(head))
                requestLines += head.substringBefore(CRLF)
                requests += head + sent.toString(Charsets.UTF_8)
                val payload = body.toByteArray(Charsets.UTF_8)
                val response =
                    "$statusLine\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                socket.outputStream.apply {
                    write(response.toByteArray(Charsets.ISO_8859_1))
                    write(payload)
                    flush()
                }
            }
        }
    }

    private fun readHead(input: InputStream): String {
        val head = StringBuilder()
        while (!head.endsWith("$CRLF$CRLF")) {
            val b = input.read()
            if (b < 0) break
            head.append(b.toChar())
        }
        return head.toString()
    }

    private fun contentLength(head: String): Int =
        head
            .lineSequence()
            .firstOrNull { it.startsWith(CONTENT_LENGTH, ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.toIntOrNull() ?: 0

    override fun close() {
        bestEffort { server.close() }
    }

    companion object {
        const val ADDRESS = "127.0.0.1"
        const val OK_BODY = """{"ok":true}"""
        private const val BACKLOG = 8
        private const val CRLF = "\r\n"
        private const val CONTENT_LENGTH = "Content-Length:"
    }
}

internal fun loopbackCertificate(): HeldCertificate = HeldCertificate.Builder().addSubjectAlternativeName(LoopbackSatellite.ADDRESS).build()
