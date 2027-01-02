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
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException

// A host's snapshot is held against one deadline: connecting, the handshake and every part of the
// answer draw from the same budget, so a report never waits for a slow host step by step.
class RequestDeadlineTest {
    private var now = 0L
    private var watched: RequestDeadline? = null
    private var dueAt = NEVER

    // Stands in for the thread that waits a deadline out.
    private fun watch(deadline: RequestDeadline) {
        watched = deadline
        dueAt = now + deadline.totalMs
    }

    @Test
    fun `a deadline closes the connection once its time is up`() {
        val host = HostOnTheClock()
        val deadline = RequestDeadline(totalMs = 1, host)

        deadline.run()

        assertTrue(deadline.passed)
        assertTrue(host.isClosed)
    }

    @Test
    fun `a deadline whose request is over closes nothing`() {
        val host = HostOnTheClock()
        val deadline = RequestDeadline(totalMs = Int.MAX_VALUE, host)
        deadline.close()

        deadline.run()

        assertFalse(deadline.passed)
        assertFalse(host.isClosed)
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
    fun `the handshake gets only what accepting left of the deadline`() {
        val reply = askedOf(HostOnTheClock(acceptMs = 500, handshakeMs = NEVER))

        assertTrue("expected timedOut=true, got $reply", reply.timedOut)
        assertEquals("accepting and shaking hands should share one deadline", DEADLINE_MS.toLong(), now)
    }

    @Test
    fun `the wait for an answer gets only what connecting left of the deadline`() {
        val reply = askedOf(HostOnTheClock(acceptMs = 100, handshakeMs = 300))

        assertTrue("expected timedOut=true, got $reply", reply.timedOut)
        assertEquals("connecting and waiting should share one deadline", DEADLINE_MS.toLong(), now)
    }

    @Test
    fun `an answer that comes piece by piece is given up on at the deadline`() {
        val reply = askedOf(HostOnTheClock(answerMs = List(10) { 200L }))

        assertTrue("expected timedOut=true, got $reply", reply.timedOut)
        assertEquals("every piece should draw from one deadline", DEADLINE_MS.toLong(), now)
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
    fun `a host that answers in time is heard out and its deadline is over`() {
        val reply = askedOf(HostOnTheClock(acceptMs = 100, handshakeMs = 100, answerMs = listOf(100, 100, 100)))

        assertEquals(200, reply.status)
        assertEquals("xx", reply.body)
        assertFalse(reply.timedOut)
        val deadline = checkNotNull(watched)
        deadline.run()
        assertFalse("nothing is left to close", deadline.passed)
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
        diagnosticsFrom(SatelliteHttpClient(noPins(), NoOpCoreLogSink(), ::watch) { host }, port = 1)

    private fun diagnosticsFrom(
        client: SatelliteHttpClient,
        port: Int,
    ): HttpReply = client.getConnectionDiagnostics("127.0.0.1", port, "conn", "device", "proof", DEADLINE_MS)

    // A connection whose waits pass on the test's clock. Each ends at the timeout it has to itself, or as
    // the connection is closed under it. Android's works like that: the handshake is part of connecting,
    // every read has the whole read timeout, and one set after connecting changes nothing.
    private inner class HostOnTheClock(
        private val acceptMs: Long = 0,
        private val handshakeMs: Long = 0,
        answerMs: List<Long> = listOf(NEVER),
    ) : HttpsURLConnection(URL("https://127.0.0.1")) {
        private val pieces = answerMs.iterator()
        private var readTimeoutAsConnected = 0
        var wasAsked = false
            private set
        var isClosed = false
            private set

        override fun connect() {
            readTimeoutAsConnected = readTimeout
            spend(acceptMs, connectTimeout)
            spend(handshakeMs, readTimeoutAsConnected)
            connected = true
        }

        override fun getResponseCode(): Int {
            if (!connected) connect()
            wasAsked = true
            spend(pieces.next(), readTimeoutAsConnected)
            return HTTP_OK
        }

        override fun getInputStream(): InputStream = Body()

        private inner class Body : InputStream() {
            override fun read(): Int {
                if (!pieces.hasNext()) return -1
                spend(pieces.next(), readTimeoutAsConnected)
                return 'x'.code
            }
        }

        private fun spend(
            neededMs: Long,
            allowedMs: Int,
        ) {
            val waited = minOf(neededMs, allowedMs.toLong())
            if (now + waited >= dueAt) {
                now = dueAt
                watched?.hangUp()
            }
            if (isClosed) throw SocketException("Socket closed")
            now += waited
            if (neededMs > allowedMs) throw SocketTimeoutException("nothing within $allowedMs ms")
        }

        override fun disconnect() {
            isClosed = true
        }

        override fun usingProxy() = false

        override fun getCipherSuite() = ""

        override fun getLocalCertificates(): Array<Certificate> = emptyArray()

        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    // Accepts TCP connections and holds them open without writing a TLS ServerHello, so the client
    // completes TCP connect immediately and hits the read deadline deterministically.
    private class StallingTcpHost : AutoCloseable {
        private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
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
