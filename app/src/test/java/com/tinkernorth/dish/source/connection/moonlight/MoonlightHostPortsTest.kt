// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.content.Context
import android.content.SharedPreferences
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightIdentity
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A Moonlight host is the port it listens on as much as its address (#266). Sunshine moves every
 * port it serves when its own port setting moves, so a host typed with a port is asked there, a
 * scanned one is asked on the port it advertises, and the HTTPS port is the one the host names in
 * its own /serverinfo. Two hosts at one address on different ports stay two hosts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MoonlightHostPortsTest {
    private val dispatcher = StandardTestDispatcher()
    private val gateway = mockk<MoonlightHttpGateway>(relaxed = true)
    private val discovery = mockk<MdnsMoonlightDiscovery>(relaxed = true)
    private val store = mockk<RememberedMoonlightRepository>(relaxed = true)
    private val rows = linkedMapOf<String, RememberedMoonlight>()
    private val entries = MutableStateFlow<List<RememberedMoonlight>>(emptyList())
    private lateinit var manager: MoonlightConnectionManager

    // What Sunshine answers with its port setting at 48000: every port it serves moves with that one.
    private val movedInfo =
        """<root status_code="200"><hostname>Den</hostname><uniqueid>den-1</uniqueid>
           <HttpsPort>$MOVED_HTTPS_PORT</HttpsPort><ExternalPort>$ROUTER_PORT</ExternalPort>
           <PairStatus>1</PairStatus><currentgame>0</currentgame></root>"""

    private val defaultInfo =
        """<root status_code="200"><hostname>Office</hostname><uniqueid>office-1</uniqueid>
           <HttpsPort>${MoonlightHost.DEFAULT_HTTPS_PORT}</HttpsPort>
           <ExternalPort>${MoonlightHost.DEFAULT_HTTP_PORT}</ExternalPort>
           <PairStatus>1</PairStatus><currentgame>0</currentgame></root>"""

    private fun reply(body: String) = MoonlightHttpGateway.Reply(status = HTTP_OK, body = body)

    private fun unreachable() = MoonlightHttpGateway.Reply(status = 0, body = "")

    @Before
    fun setUp() {
        answerEveryLineAlike(gateway)
        every { gateway.getHttp(any(), any()) } returns unreachable()
        every { gateway.getHttp(match { it.startsWith("http://$ADDRESS:$MOVED_HTTP_PORT/serverinfo") }, any()) } returns
            reply(movedInfo)
        every {
            gateway.getHttp(match { it.startsWith("http://$ADDRESS:${MoonlightHost.DEFAULT_HTTP_PORT}/serverinfo") }, any())
        } returns reply(defaultInfo)
        every { gateway.getHttps(any(), any()) } returns reply(movedInfo)

        every { store.get(any()) } answers { rows[firstArg<String>()] }
        every { store.all() } answers { rows.values.toList() }
        every { store.entries } returns entries
        every { store.put(any<RememberedMoonlight>()) } answers { keep(firstArg()) }
        every { store.remove(any<String>()) } answers { drop(firstArg()) }

        manager = newManager()
    }

    private fun keep(row: RememberedMoonlight) {
        rows[row.id] = row
        entries.value = rows.values.toList()
    }

    private fun drop(id: String) {
        rows.remove(id)
        entries.value = rows.values.toList()
    }

    private fun newManager(): MoonlightConnectionManager {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.getString("uniqueid", null) } returns "7b5d0738cbb54d3e"
        val context = mockk<Context>(relaxed = true)
        every { context.getSharedPreferences(any(), any()) } returns prefs
        return MoonlightConnectionManager(
            context = context,
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
            discovery = discovery,
            gateway = gateway,
            identity = mockk<MoonlightIdentity>(relaxed = true),
            store = store,
            bindings = mockk(relaxed = true),
            hostFacts = MoonlightHostFactsStore(),
        )
    }

    @Test
    fun `a host typed with a port is asked for its serverinfo on that port`() =
        runTest(dispatcher) {
            manager.addManualHost(ADDRESS, MOVED_HTTP_PORT)
            dispatcher.scheduler.advanceUntilIdle()

            verify { gateway.getHttp(match { it.startsWith("http://$ADDRESS:$MOVED_HTTP_PORT/serverinfo") }, any()) }
        }

    // ExternalPort is the port a router forwards from outside, which says nothing about the one
    // that answered on this network.
    @Test
    fun `a host typed with a port keeps the port that answered, not the one it calls external`() =
        runTest(dispatcher) {
            manager.addManualHost(ADDRESS, MOVED_HTTP_PORT)
            dispatcher.scheduler.advanceUntilIdle()

            val added = manager.discovered.value.single()
            assertEquals(MOVED_HTTP_PORT, added.httpPort)
            assertEquals(MOVED_HTTP_PORT, rows.values.single().httpPort)
        }

    @Test
    fun `a host typed with a port takes the HTTPS port its serverinfo names`() =
        runTest(dispatcher) {
            manager.addManualHost(ADDRESS, MOVED_HTTP_PORT)
            dispatcher.scheduler.advanceUntilIdle()

            val added = manager.discovered.value.single()
            assertEquals(MOVED_HTTPS_PORT, added.httpsPort)
            assertEquals(MOVED_HTTPS_PORT, rows.values.single().httpsPort)
        }

    @Test
    fun `a host on the default port is filed under its address alone, as it always was`() =
        runTest(dispatcher) {
            manager.addManualHost(ADDRESS, MoonlightHost.DEFAULT_HTTP_PORT)
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals(listOf("moonlight:$ADDRESS"), rows.keys.toList())
        }

    @Test
    fun `two hosts at one address on different ports are two hosts`() =
        runTest(dispatcher) {
            manager.addManualHost(ADDRESS, MoonlightHost.DEFAULT_HTTP_PORT)
            manager.addManualHost(ADDRESS, MOVED_HTTP_PORT)
            dispatcher.scheduler.advanceUntilIdle()

            val expected = setOf("moonlight:$ADDRESS", "moonlight:$ADDRESS:$MOVED_HTTP_PORT")
            val added = manager.discovered.value
            assertEquals(expected, added.map { it.id }.toSet())
            assertEquals(expected, rows.keys)
            assertEquals(setOf("Office", "Den"), added.map { it.name }.toSet())
        }

    @Test
    fun `a port nothing answers on is reported with the port`() =
        runTest(dispatcher) {
            val seen = mutableListOf<MoonlightConnectionEvent>()
            val collector = launch { manager.events.toList(seen) }
            dispatcher.scheduler.runCurrent()

            manager.addManualHost(ADDRESS, SILENT_PORT)
            dispatcher.scheduler.advanceUntilIdle()

            val expected = MoonlightConnectionEvent.Error(MoonlightError.NoHostAnswered(ADDRESS, SILENT_PORT))
            assertTrue("saw $seen", expected in seen)
            assertTrue(rows.isEmpty())
            collector.cancel()
        }

    // A scan knows the HTTP port from the service it found and nothing more, so the HTTPS port the
    // pairing checks is the one the host names when asked over HTTP.
    @Test
    fun `a scanned host on another port pairs over the HTTPS port its serverinfo names`() =
        runTest(dispatcher) {
            val scanned = MoonlightHost(name = "Den", address = ADDRESS, httpPort = MOVED_HTTP_PORT)

            assertTrue(manager.pairHost(scanned))
            dispatcher.scheduler.advanceUntilIdle()

            verify { gateway.getHttps(match { it.startsWith("https://$ADDRESS:$MOVED_HTTPS_PORT/serverinfo") }, any()) }
            verify(exactly = 0) {
                gateway.getHttps(match { it.contains(":${MoonlightHost.DEFAULT_HTTPS_PORT}/") }, any())
            }
            assertEquals(MOVED_HTTPS_PORT, rows.getValue(scanned.id).httpsPort)
        }

    @Test
    fun `a probe of a scanned host on another port asks over the HTTPS port its serverinfo names`() =
        runTest(dispatcher) {
            val scanned = MoonlightHost(name = "Den", address = ADDRESS, httpPort = MOVED_HTTP_PORT)

            manager.probe(scanned)

            verify { gateway.getHttps(match { it.startsWith("https://$ADDRESS:$MOVED_HTTPS_PORT/serverinfo") }, any()) }
            verify(exactly = 0) {
                gateway.getHttps(match { it.contains(":${MoonlightHost.DEFAULT_HTTPS_PORT}/") }, any())
            }
        }

    @Test
    fun `parseRtspPort extracts IPv4 and bracketed IPv6 RTSP ports via DOM and URI`() {
        assertEquals(48010, parseRtspPort("<root><sessionUrl0>rtsp://10.0.0.5:48010</sessionUrl0></root>"))
        assertEquals(48010, parseRtspPort("<root><sessionUrl0>rtsp://[fe80::1]:48010</sessionUrl0></root>"))
        assertEquals(null, parseRtspPort("<root><sessionUrl0>http://10.0.0.5:80</sessionUrl0></root>"))
        assertEquals(null, parseRtspPort("<root><other>rtsp://10.0.0.5:48010</other></root>"))
    }

    private companion object {
        const val ADDRESS = "192.168.1.100"
        const val MOVED_HTTP_PORT = 48000
        const val MOVED_HTTPS_PORT = 47995
        const val ROUTER_PORT = 50000
        const val SILENT_PORT = 48100
        const val HTTP_OK = 200
    }
}
