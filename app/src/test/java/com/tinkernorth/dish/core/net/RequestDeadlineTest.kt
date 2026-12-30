// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.model.NoOpCoreLogSink
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException

// A host's snapshot is held against one deadline: the connect and the read draw from the same
// budget, so a report never waits the connect timeout and the read timeout one after the other.
class RequestDeadlineTest {
    private var now = 0L
    private val clock = { now }

    @Test
    fun `the read gets only what the connect left of the budget`() {
        val deadline = RequestDeadline(2_000, clock)
        assertEquals(2_000, deadline.remainingMs())
        now = 1_500
        assertEquals(500, deadline.remainingMs())
    }

    @Test
    fun `a spent budget is expired and never reads as zero or negative time`() {
        val deadline = RequestDeadline(2_000, clock)
        now = 2_000
        assertTrue(deadline.expired())
        assertEquals(1, deadline.remainingMs())
        now = 9_000
        assertEquals(1, deadline.remainingMs())
    }

    @Test
    fun `a fresh budget has not expired`() {
        assertFalse(RequestDeadline(2_000, clock).expired())
    }

    @Test
    fun `wrapped socket timeout exceptions are still classified as timed out`() {
        val direct = SocketTimeoutException("read timed out")
        val wrapped = SSLHandshakeException("handshake timed out").apply { initCause(direct) }
        val unrelated = IOException("connection reset")
        assertTrue(isTimeoutCause(direct))
        assertTrue(isTimeoutCause(wrapped))
        assertFalse(isTimeoutCause(unrelated))
    }

    @Test
    fun `a host that accepts and then stalls is given up on within one deadline`() {
        val reply = askedOf(HostOnTheClock(handshakeMs = NEVER))

        assertTrue("expected timedOut=true, got $reply", reply.timedOut)
        assertEquals(0, reply.status)
        assertEquals(DEADLINE_MS.toLong(), now)
    }

    @Test
    fun `a host that never accepts is given up on within one deadline`() {
        val reply = askedOf(HostOnTheClock(acceptMs = NEVER))

        assertTrue("expected timedOut=true, got $reply", reply.timedOut)
        assertEquals(DEADLINE_MS.toLong(), now)
    }

    @Test
    fun `the wait for an answer gets only what connecting left of the deadline`() {
        val reply = askedOf(HostOnTheClock(acceptMs = 100, handshakeMs = 300))

        assertTrue("expected timedOut=true, got $reply", reply.timedOut)
        assertEquals("connecting and waiting should share one deadline", DEADLINE_MS.toLong(), now)
    }

    @Test
    fun `a host that takes the whole deadline to connect is not asked`() {
        val host = HostOnTheClock(acceptMs = 200, handshakeMs = 400)

        val reply = askedOf(host)

        assertTrue("expected timedOut=true, got $reply", reply.timedOut)
        assertFalse("no time was left to ask in", host.wasAsked)
        assertEquals(DEADLINE_MS.toLong(), now)
    }

    @Test
    fun `a real connection stalled in its handshake ends as timed out`() {
        StallingTcpHost().use { host ->
            val reply = diagnosticsFrom(SatelliteHttpClient(noPins()), host.port)

            assertTrue("expected timedOut=true, got $reply", reply.timedOut)
            assertEquals(0, reply.status)
        }
    }

    private fun noPins() = SatellitePinRepository(mapBackedPrefs().first)

    private fun askedOf(host: HostOnTheClock): HttpReply =
        diagnosticsFrom(SatelliteHttpClient(noPins(), NoOpCoreLogSink(), clock) { host }, port = 1)

    private fun diagnosticsFrom(
        client: SatelliteHttpClient,
        port: Int,
    ): HttpReply = client.getConnectionDiagnostics("127.0.0.1", port, "conn", "device", "proof", DEADLINE_MS)

    // A connection whose waits pass on the test's clock, each no longer than the client allows it:
    // as on a real one, the handshake is part of connecting and is held to the read timeout. An
    // answer never comes.
    private inner class HostOnTheClock(
        private val acceptMs: Long = 0,
        private val handshakeMs: Long = 0,
    ) : HttpsURLConnection(URL("https://127.0.0.1")) {
        var wasAsked = false
            private set

        override fun connect() {
            spend(acceptMs, connectTimeout)
            spend(handshakeMs, readTimeout)
        }

        override fun getResponseCode(): Int {
            wasAsked = true
            spend(NEVER, readTimeout)
            error("an answer never comes")
        }

        private fun spend(
            neededMs: Long,
            allowedMs: Int,
        ) {
            now += minOf(neededMs, allowedMs.toLong())
            if (neededMs > allowedMs) throw SocketTimeoutException("nothing within $allowedMs ms")
        }

        override fun disconnect() = Unit

        override fun usingProxy() = false

        override fun getCipherSuite() = ""

        override fun getLocalCertificates(): Array<Certificate> = emptyArray()

        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    // Accepts TCP connections and holds them open without writing a TLS ServerHello, so the client
    // completes TCP connect immediately and hits the read deadline deterministically.
    private class StallingTcpHost : AutoCloseable {
        private val server = ServerSocket(0)
        private val accepted = CopyOnWriteArrayList<Socket>()
        private val worker =
            Thread(Acceptor(server, accepted), "stalling-tcp-host").apply {
                isDaemon = true
                start()
            }

        val port: Int get() = server.localPort

        override fun close() {
            bestEffort { server.close() }
            accepted.forEach { socket -> bestEffort { socket.close() } }
            bestEffort { worker.join(1_000) }
        }

        private class Acceptor(
            private val server: ServerSocket,
            private val accepted: CopyOnWriteArrayList<Socket>,
        ) : Runnable {
            override fun run() {
                while (!server.isClosed) {
                    val socket =
                        try {
                            server.accept()
                        } catch (_: IOException) {
                            break
                        }
                    accepted.add(socket)
                }
            }
        }
    }

    private companion object {
        const val DEADLINE_MS = 600
        const val NEVER = Long.MAX_VALUE
    }
}
