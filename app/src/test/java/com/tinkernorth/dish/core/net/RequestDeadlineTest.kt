// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.bestEffort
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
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

    // The first request also pays the client's one-time TLS and class setup, which no deadline covers
    // and which a slow CI runner stretches past a second; the measured request is the second.
    @Test
    fun `a host that accepts and then stalls is given up on within one deadline`() {
        StallingTcpHost().use { host ->
            val client = SatelliteHttpClient(SatellitePinRepository(mapBackedPrefs().first))
            stalledRequest(client, host.port)
            val started = System.nanoTime()
            val reply = stalledRequest(client, host.port)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("expected timedOut=true, got $reply", reply.timedOut)
            assertEquals(0, reply.status)
            assertTrue("took ${elapsedMs}ms for a ${STALL_DEADLINE_MS}ms deadline", elapsedMs < 2 * STALL_DEADLINE_MS)
        }
    }

    private fun stalledRequest(
        client: SatelliteHttpClient,
        port: Int,
    ) = client.getConnectionDiagnostics("127.0.0.1", port, "conn", "device", "proof", STALL_DEADLINE_MS)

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
        const val STALL_DEADLINE_MS = 600
    }
}
