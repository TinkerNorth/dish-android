// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.ui.connections.ConnectionsActivity
import com.tinkernorth.dish.ui.connections.showAddMoonlightDialog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * #266 on a device: a Moonlight host typed with a port in the Add Moonlight host dialog is asked on
 * that port, over a real socket, and is listed there under the name it answers with. A port the
 * dialog cannot use keeps the dialog open with the field marked, and asks nothing.
 */
@RunWith(AndroidJUnit4::class)
class MoonlightPortIntegrationTest {
    private lateinit var host: SunshineOnAnotherPort
    private lateinit var scenario: ActivityScenario<ConnectionsActivity>
    private lateinit var moonlight: MoonlightConnectionManager

    @Before
    fun setUp() {
        AppSingletons.grab()
        host = SunshineOnAnotherPort()
        scenario = ActivityScenario.launch(ConnectionsActivity::class.java)
        scenario.onActivity { moonlight = it.moonlight }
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
        val dialog = openTheDialog()

        typeAndAdd(dialog, "$LOOPBACK:${host.port}")

        val listed = await { moonlight.discovered.value.any { it.id == hostId() } }
        val added = moonlight.discovered.value.firstOrNull { it.id == hostId() }
        assertTrue("never listed; the host was asked ${host.requests}", listed)
        assertEquals(HOST_NAME, added?.name)
        assertEquals(host.port, added?.httpPort)
        assertEquals(HTTPS_PORT, added?.httpsPort)
        assertTrue(host.requests.toString(), host.requests.any { it.startsWith("GET /serverinfo?") })
        assertFalse(isShowing(dialog))
    }

    @Test
    fun aPortTheDialogCannotUseKeepsItOpenWithTheFieldMarked() {
        val dialog = openTheDialog()

        typeAndAdd(dialog, "$LOOPBACK:0")

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(context.getString(R.string.add_moonlight_error_port), errorOf(dialog))
        assertTrue(isShowing(dialog))
        assertEquals(emptyList<String>(), host.requests.toList())
        dismiss(dialog)
    }

    private fun openTheDialog(): AlertDialog {
        lateinit var dialog: AlertDialog
        scenario.onActivity { dialog = it.showAddMoonlightDialog() }
        return dialog
    }

    private fun typeAndAdd(
        dialog: AlertDialog,
        address: String,
    ) {
        scenario.onActivity { submitHostAddress(dialog, address) }
    }

    private fun submitHostAddress(
        dialog: AlertDialog,
        address: String,
    ) {
        dialog.findViewById<TextInputEditText>(R.id.etMoonlightHost)?.setText(address)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
    }

    private fun errorOf(dialog: AlertDialog): String {
        var error = ""
        scenario.onActivity { error = dialog.findViewById<TextInputLayout>(R.id.tilMoonlightHost)?.error.toString() }
        return error
    }

    private fun isShowing(dialog: AlertDialog): Boolean {
        var showing = false
        scenario.onActivity { showing = dialog.isShowing }
        return showing
    }

    private fun dismiss(dialog: AlertDialog) {
        scenario.onActivity { dialog.dismiss() }
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val HOST_NAME = "Den"
        const val HTTPS_PORT = 47995
    }
}

/**
 * The plain-HTTP half of a Sunshine whose port setting moved: it answers /serverinfo, on a port of
 * its own, with the name and the HTTPS port a moved Sunshine names.
 */
private class SunshineOnAnotherPort : Closeable {
    // Android's loopback address is ::1, and a host typed as 127.0.0.1 is asked over IPv4.
    private val server = ServerSocket(0, BACKLOG, InetAddress.getByName(LOOPBACK_V4))
    private val thread = Thread(::serve, "sunshine-on-another-port").also { it.start() }

    val port: Int = server.localPort

    // The request lines, in the order they came.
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
