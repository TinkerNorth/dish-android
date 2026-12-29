// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.ui.connections.HostPortProblem
import com.tinkernorth.dish.ui.connections.HostPortResult
import com.tinkernorth.dish.ui.connections.parseHostPort
import com.tinkernorth.dish.ui.main.MainActivity
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * #266 & D-68 on a device: a Moonlight host typed in the unified `host[:port]` sheet is asked on
 * that port, over a real socket, and is listed under the name it answers with. An invalid port is
 * rejected before dialing anything.
 */
@RunWith(AndroidJUnit4::class)
class MoonlightPortIntegrationTest {
    private lateinit var host: SunshineOnAnotherPort
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var moonlight: MoonlightConnectionManager

    @Before
    fun setUp() {
        AppSingletons.grab()
        host = SunshineOnAnotherPort()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent =
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("dish://connections"))
        scenario = ActivityScenario.launch(intent)
        scenario.onActivity { moonlight = it.eventDeps.moonlight }
    }

    @After
    fun tearDown() {
        moonlight.forget(hostId())
        scenario.close()
        host.close()
    }

    private fun hostId(): String = "moonlight:$LOOPBACK:${host.port}"

    @Test
    fun aHostTypedWithItsPortIsAskedThereAndListedUnderItsName() {
        val parsed = parseHostPort("$LOOPBACK:${host.port}", MoonlightHost.DEFAULT_HTTP_PORT)
        assertTrue(parsed is HostPortResult.Accepted)
        val value = (parsed as HostPortResult.Accepted).value
        scenario.onActivity { activity ->
            activity.lifecycleScope.launch { moonlight.probeAndAddManualHost(value.host, value.port) }
        }

        val listed = await { moonlight.discovered.value.any { it.id == hostId() } }
        val added = moonlight.discovered.value.firstOrNull { it.id == hostId() }
        assertTrue("never listed; the host was asked ${host.requests}", listed)
        assertEquals(HOST_NAME, added?.name)
        assertEquals(host.port, added?.httpPort)
        assertEquals(HTTPS_PORT, added?.httpsPort)
        assertTrue(host.requests.toString(), host.requests.any { it.startsWith("GET /serverinfo?") })
    }

    @Test
    fun aPortZeroAddressIsRejectedAndAsksNothing() {
        val parsed = parseHostPort("$LOOPBACK:0", MoonlightHost.DEFAULT_HTTP_PORT)
        assertEquals(HostPortResult.Rejected(HostPortProblem.PORT_INVALID), parsed)
        assertEquals(emptyList<String>(), host.requests.toList())
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val HOST_NAME = "Den"
        const val HTTPS_PORT = 47995
    }
}

private class SunshineOnAnotherPort : Closeable {
    private val server = ServerSocket(0, BACKLOG, InetAddress.getByName(LOOPBACK_V4))
    private val thread = Thread(::serve, "sunshine-on-another-port").also { it.start() }

    val port: Int = server.localPort
    val requests = CopyOnWriteArrayList<String>()

    private fun serve() {
        while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: return
            socket.use(::answer)
        }
    }

    private fun answer(socket: Socket) {
        val reader = socket.getInputStream().bufferedReader()
        val requestLine = reader.readLine() ?: return
        requests += requestLine
        skipHeaders(reader)
        val body = SERVER_INFO.toByteArray()
        val head =
            "HTTP/1.1 200 OK\r\nContent-Type: application/xml\r\nContent-Length: ${body.size}\r\n" +
                "Connection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(head.toByteArray())
            write(body)
            flush()
        }
    }

    private fun skipHeaders(reader: BufferedReader) {
        var line = reader.readLine()
        while (!line.isNullOrEmpty()) line = reader.readLine()
    }

    override fun close() {
        server.close()
        thread.join(JOIN_MS)
    }

    private companion object {
        const val LOOPBACK_V4 = "127.0.0.1"
        const val BACKLOG = 8
        const val JOIN_MS = 2_000L
        const val SERVER_INFO =
            """<?xml version="1.0" encoding="utf-8"?><root status_code="200"><hostname>Den</hostname>""" +
                """<uniqueid>den-uid</uniqueid><HttpsPort>47995</HttpsPort><ExternalPort>47989</ExternalPort>""" +
                """<PairStatus>0</PairStatus><currentgame>0</currentgame><state>SUNSHINE_SERVER_FREE</state></root>"""
    }
}
