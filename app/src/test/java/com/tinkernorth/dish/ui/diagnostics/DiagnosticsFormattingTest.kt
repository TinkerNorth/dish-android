// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import android.content.Context
import android.content.res.Resources
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.HostBackendStatus
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ServerBackendDto
import com.tinkernorth.dish.core.model.ServerCapabilitiesDto
import com.tinkernorth.dish.core.model.hostFeaturesFromServerCapabilities
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.audio.PadAudioFacts
import com.tinkernorth.dish.source.audio.PadAudioReason
import com.tinkernorth.dish.source.audio.PadAudioRoute
import io.mockk.MockKAnswerScope
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The overview cards take a Context only for getString, so a mock that echoes the resource id
// and joins the key-value pair pins which lines each card shows.
class DiagnosticsFormattingTest {
    private val resources =
        mockk<Resources> {
            every { getQuantityString(R.plurals.diagnostics_last_pings, any<Int>(), any<Int>()) } answers { "${secondArg<Int>()} pings" }
            every { getQuantityString(R.plurals.diagnostics_pad_audio_channels, any<Int>(), any<Int>()) } answers {
                "${secondArg<Int>()} ch"
            }
        }

    // getString's format arguments arrive as one array, so the answers index into it.
    private val context =
        mockk<Context> {
            every { resources } returns this@DiagnosticsFormattingTest.resources
            every { getString(any()) } answers { "s${firstArg<Int>()}" }
            every { getString(R.string.diagnostics_kv, *anyVararg()) } answers { "${formatArg(0)}=${formatArg(1)}" }
            every { getString(R.string.diagnostics_joined, *anyVararg()) } answers { "${formatArg(0)} · ${formatArg(1)}" }
            every { getString(R.string.diagnostics_hz, *anyVararg()) } answers { "${formatArg(0)} Hz" }
            every { getString(R.string.diagnostics_ms_whole, *anyVararg()) } answers { "${formatArg(0)} ms" }
            every { getString(R.string.diagnostics_pad_audio_no_endpoint, *anyVararg()) } answers { "none named; seen ${formatArg(0)}" }
            every { getString(R.string.diagnostics_ms_approx_window, *anyVararg()) } answers {
                "~${formatArg(0)} ms over ${formatArg(1)}"
            }
            every { getString(R.string.diagnostics_hardware_id_value, *anyVararg()) } answers {
                "%04x:%04x".format(formatArg(0), formatArg(1))
            }
            every { getString(R.string.diagnostics_source_mask_value, *anyVararg()) } answers { "0x%08x".format(formatArg(0)) }
            every { getString(R.string.diagnostics_protocol_value, *anyVararg()) } answers { "v${formatArg(0)}" }
        }

    private fun MockKAnswerScope<*, *>.formatArg(index: Int): Any? = secondArg<Array<Any?>>()[index]

    private fun pad(
        isVirtual: Boolean,
        hasGyro: Boolean = false,
        gyroHz: Int = 0,
    ) = ControllerDiag(
        slotId = "3",
        name = "Pad",
        isVirtual = isVirtual,
        transport = Transport.Usb,
        isUsbSynthetic = false,
        hasGyro = hasGyro,
        pollRateHz = 250,
        gyroHz = gyroHz,
        state = ControllerDiagState.CONNECTED,
        battery = null,
        host = null,
        functions = emptyList(),
    )

    private fun host(kind: ConnectionKind) =
        HostDiag(
            id = "h",
            label = "Host",
            detail = "",
            kind = kind,
            live = LinkState.Connected,
            btProfile = null,
            telemetry = null,
            features = null,
            serverVersion = null,
            slots = emptyList(),
        )

    private fun ignored(
        inputs: List<InputSourceKind>,
        keyboard: KeyboardKind,
    ) = IgnoredInputDiag(
        id = 20,
        name = "Keyboard",
        vendorId = 0x046D,
        productId = 0xB34B,
        sources = 0x101,
        inputs = inputs,
        keyboard = keyboard,
    )

    @Test
    fun `an ignored device reads its status, inputs, keyboard, hardware id and source bits`() {
        val lines = context.ignoredInputCardLines(ignored(listOf(InputSourceKind.KEYBOARD, InputSourceKind.MOUSE), KeyboardKind.FULL))
        assertEquals(
            listOf(
                "s${R.string.diagnostics_state}=s${R.string.diagnostics_state_ignored}",
                "s${R.string.diagnostics_inputs}=s${R.string.diagnostics_input_keyboard} · s${R.string.diagnostics_input_mouse}",
                "s${R.string.diagnostics_keyboard_type}=s${R.string.diagnostics_keyboard_full}",
                "s${R.string.diagnostics_hardware_id}=046d:b34b",
                "s${R.string.diagnostics_source_mask}=0x00000101",
            ),
            lines,
        )
    }

    @Test
    fun `an ignored device without a keyboard has no keyboard line, and no known inputs read none`() {
        val lines = context.ignoredInputCardLines(ignored(emptyList(), KeyboardKind.NONE))
        assertEquals(
            listOf(
                "s${R.string.diagnostics_state}=s${R.string.diagnostics_state_ignored}",
                "s${R.string.diagnostics_inputs}=s${R.string.diagnostics_none}",
                "s${R.string.diagnostics_hardware_id}=046d:b34b",
                "s${R.string.diagnostics_source_mask}=0x00000101",
            ),
            lines,
        )
    }

    @Test
    fun `a buttons-only keyboard is named as such`() {
        val lines = context.ignoredInputCardLines(ignored(listOf(InputSourceKind.KEYBOARD), KeyboardKind.BUTTONS_ONLY))
        assertTrue(lines.contains("s${R.string.diagnostics_keyboard_type}=s${R.string.diagnostics_keyboard_buttons}"))
    }

    @Test
    fun `every input kind has a label of its own`() {
        val labels = InputSourceKind.entries.map { context.inputKindList(listOf(it)) }
        assertEquals(InputSourceKind.entries.size, labels.toSet().size)
        assertTrue(labels.none { it == "s${R.string.diagnostics_none}" })
    }

    @Test
    fun `a virtual pad has no transport, poll or state line`() {
        val lines = context.controllerCardLines(pad(isVirtual = true))
        assertEquals(listOf("s${R.string.diagnostics_host}=s${R.string.binding_card_not_bound}"), lines)
    }

    @Test
    fun `a physical pad leads with its transport and poll rate and ends with its state and host`() {
        val lines = context.controllerCardLines(pad(isVirtual = false))
        assertEquals(
            listOf(
                "s${R.string.diagnostics_transport}=s${R.string.diagnostics_transport_usb_standard}",
                "s${R.string.diagnostics_poll_rate}=250 Hz",
                "s${R.string.diagnostics_state}=s${R.string.diagnostics_state_connected}",
                "s${R.string.diagnostics_host}=s${R.string.binding_card_not_bound}",
            ),
            lines,
        )
    }

    @Test
    fun `a gyro reads its rate when measured and present otherwise`() {
        assertTrue(
            context
                .controllerCardLines(
                    pad(isVirtual = true, hasGyro = true),
                ).contains("s${R.string.diagnostics_gyro}=s${R.string.diagnostics_present}"),
        )
        assertTrue(context.controllerCardLines(pad(isVirtual = true, gyroHz = 100)).contains("s${R.string.diagnostics_gyro}=100 Hz"))
    }

    @Test
    fun `a pad with functions lists them last`() {
        val lines = context.controllerCardLines(pad(isVirtual = true).copy(functions = listOf(Feature.MOTION)))
        assertEquals("s${R.string.binding_label_functions}=s${R.string.setup_cap_motion}", lines.last())
    }

    @Test
    fun `a host card leads with transport and link and a satellite adds its own facts`() {
        val bluetooth = context.hostCardLines(host(ConnectionKind.BLUETOOTH))
        assertEquals(2, bluetooth.size)
        assertEquals("s${R.string.diagnostics_transport}=s${R.string.overlay_connection_kind_bluetooth}", bluetooth[0])
        val satellite = context.hostCardLines(host(ConnectionKind.SATELLITE))
        assertTrue(satellite.size > 2)
        assertEquals("s${R.string.diagnostics_host}=s${R.string.diagnostics_offline}", satellite[2])
    }

    @Test
    fun `a Moonlight latency row shows the control round trip`() {
        val row = HostLatencyRow(label = "PC", kind = ConnectionKind.MOONLIGHT, oneWayMs = null, samples = 0, controlRttMs = 9L)
        assertEquals("PC · 9 ms", context.hostLatencyValue(row))
    }

    @Test
    fun `a satellite latency row shows the one-way figure over its pings`() {
        val row = HostLatencyRow(label = "PC", kind = ConnectionKind.SATELLITE, oneWayMs = 3.5, samples = 4, controlRttMs = null)
        assertEquals("PC · ~3.5 ms over 4 pings", context.hostLatencyValue(row))
    }

    @Test
    fun `a latency row with nothing measured reads unknown`() {
        val row = HostLatencyRow(label = "PC", kind = ConnectionKind.SATELLITE, oneWayMs = null, samples = 0, controlRttMs = null)
        assertEquals("PC · s${R.string.diagnostics_unknown}", context.hostLatencyValue(row))
    }

    @Test
    fun `a routed pad lists what it got, an unrouted one says why`() {
        val routed =
            PadAudioRoute(
                microphone = true,
                speaker = true,
                captureDeviceId = 12,
                playbackDeviceId = 11,
                haptics = true,
                playbackChannels = 4,
            )
        val parts = listOf(R.string.setup_cap_mic, R.string.setup_cap_speaker, R.string.setup_cap_haptics)
        assertEquals(
            parts.joinToString(" · ") { "s$it" } + " · 4 ch",
            context.padAudioValue(PadAudioFacts(PadAudioReason.ROUTED, routed, emptyList())),
        )
        assertEquals(
            "none named; seen USB Audio Dongle, Headset",
            context.padAudioValue(PadAudioFacts(PadAudioReason.NO_ENDPOINT, PadAudioRoute.NONE, listOf("USB Audio Dongle", "Headset"))),
        )
        assertEquals(
            "none named; seen s${R.string.diagnostics_none}",
            context.padAudioValue(PadAudioFacts(PadAudioReason.NO_ENDPOINT, PadAudioRoute.NONE, emptyList())),
        )
        assertEquals(
            "s${R.string.diagnostics_pad_audio_name_shared}",
            context.padAudioValue(PadAudioFacts(PadAudioReason.PAD_NAME_SHARED, PadAudioRoute.NONE, emptyList())),
        )
    }

    @Test
    fun `a live satellite shows no negative controller count or epoch before its first enriched ack`() {
        val initial = SatelliteTelemetry(vigemAvailable = false, activeControllers = -1, epoch = -1, activeBitmap = -1)
        val satellite = host(ConnectionKind.SATELLITE).copy(telemetry = initial)
        val unknown = "s${R.string.diagnostics_unknown}"
        val waiting = context.satelliteHostLines(satellite)
        assertTrue("s${R.string.diagnostics_active_controllers}=$unknown" in waiting)
        assertTrue("s${R.string.diagnostics_server_epoch}=$unknown" in waiting)

        val idle = initial.copy(activeControllers = 0, epoch = 0, activeBitmap = 0)
        val seen = context.satelliteHostLines(satellite.copy(telemetry = idle))
        assertTrue("s${R.string.diagnostics_active_controllers}=0" in seen)
        assertTrue("s${R.string.diagnostics_server_epoch}=0" in seen)
    }

    private fun satelliteVigemLine(
        features: HostFeatureSet?,
        telemetry: SatelliteTelemetry,
    ): String {
        val diag = host(ConnectionKind.SATELLITE).copy(features = features, telemetry = telemetry)
        return context.satelliteHostLines(diag).first { it.startsWith("s${R.string.diagnostics_vigem}=") }
    }

    @Test
    fun `satelliteHostLines distinguishes Available, Idle, Unavailable, and Unknown across every backend state`() {
        val healthy = HostFeatureSet.SATELLITE_DEFAULT.copy(backendStatus = HostBackendStatus.HEALTHY)
        val missingDriver = HostFeatureSet.SATELLITE_DEFAULT.copy(backendStatus = HostBackendStatus(probedUnavailable = true))
        val macOsStub =
            hostFeaturesFromServerCapabilities(
                ServerCapabilitiesDto(backend = ServerBackendDto(id = "none", supported = false, available = false)),
            )
        val idleTelemetry = SatelliteTelemetry(vigemAvailable = false, activeControllers = 0, epoch = 2, activeBitmap = 0)
        val activeTelemetry = SatelliteTelemetry(vigemAvailable = true, activeControllers = 1, epoch = 2, activeBitmap = 1)
        val busCrashTelemetry = SatelliteTelemetry(vigemAvailable = false, activeControllers = 1, epoch = 2, activeBitmap = 1)
        val preAckTelemetry = SatelliteTelemetry(vigemAvailable = false, activeControllers = -1, epoch = -1, activeBitmap = -1)

        assertEquals("s${R.string.diagnostics_vigem}=s${R.string.diagnostics_idle}", satelliteVigemLine(healthy, idleTelemetry))
        assertEquals("s${R.string.diagnostics_vigem}=s${R.string.diagnostics_available}", satelliteVigemLine(healthy, activeTelemetry))
        assertEquals(
            "s${R.string.diagnostics_vigem}=s${R.string.diagnostics_unavailable}",
            satelliteVigemLine(missingDriver, idleTelemetry),
        )
        assertEquals("s${R.string.diagnostics_vigem}=s${R.string.diagnostics_unavailable}", satelliteVigemLine(macOsStub, idleTelemetry))
        assertEquals(
            "s${R.string.diagnostics_vigem}=s${R.string.diagnostics_unavailable}",
            satelliteVigemLine(healthy, busCrashTelemetry),
        )
        assertEquals("s${R.string.diagnostics_vigem}=s${R.string.diagnostics_idle}", satelliteVigemLine(null, idleTelemetry))
        assertEquals("s${R.string.diagnostics_vigem}=s${R.string.diagnostics_unknown}", satelliteVigemLine(healthy, preAckTelemetry))
        assertEquals(
            "s${R.string.diagnostics_vigem}=s${R.string.diagnostics_unavailable}",
            satelliteVigemLine(missingDriver, preAckTelemetry),
        )
    }
}
