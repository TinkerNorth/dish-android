// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.util.Log
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.net.bytesToHex
import com.tinkernorth.dish.core.net.moonlight.MoonlightControlSession
import com.tinkernorth.dish.core.net.moonlight.MoonlightEvent
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.Status
import com.tinkernorth.dish.core.net.moonlight.cancel
import com.tinkernorth.dish.core.net.moonlight.launch
import com.tinkernorth.dish.core.net.moonlight.parseStatus
import com.tinkernorth.dish.core.net.moonlight.randomBytes
import com.tinkernorth.dish.core.net.moonlight.resume
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

internal interface MoonlightSessionCallbacks {
    fun publishSessionHosts()

    fun rememberLiveSession(
        host: MoonlightHost,
        appId: String,
        appName: String,
    )
}

// Handles launching/resuming a Moonlight app, completing the RTSP/UDP/ENet setup,
// cancelling a host app, and routing live control-stream events.
internal class MoonlightSessionLauncher(
    private val scope: CoroutineScope,
    private val gateway: MoonlightHttpGateway,
    private val deviceIdentity: MoonlightDeviceIdentity,
    private val store: RememberedMoonlightRepository,
    private val pairing: MoonlightPairingCoordinator,
    private val events: MutableSharedFlow<MoonlightConnectionEvent>,
    private val callbacks: MoonlightSessionCallbacks,
) {
    private val deviceId: String get() = deviceIdentity.deviceId

    // Re-probe immediately before starting a session: the pairing is remembered trust
    // and the host may have dropped it, or come back as a different machine entirely,
    // since the last time anything asked.
    suspend fun openStream(
        conn: MoonlightConnection,
        host: MoonlightHost,
    ) {
        conn.markLaunching()
        callbacks.publishSessionHosts()
        val probe = pairing.probe(host)
        if (probe.trust != MoonlightTrustState.PAIRED) {
            Log.w(TAG, "not opening a session on ${host.address}: trust is ${probe.trust}")
            conn.markDisconnected()
            if (probe.trust == MoonlightTrustState.REPLACED) {
                events.emit(MoonlightConnectionEvent.HostReplaced(host))
            }
            return
        }
        val remembered = store.get(host.id)
        val pick = remembered?.lastAppId?.takeIf { it.isNotEmpty() }
        val pickRemoved = pick != null && probe.appsFetched && probe.apps.none { it.id == pick }
        if (pickRemoved) {
            Log.w(TAG, "not launching $pick on ${host.address}: the host no longer lists it")
            conn.markDisconnected()
            val appName = remembered.lastAppName.ifEmpty { pick }
            events.emit(MoonlightConnectionEvent.Error(MoonlightError.AppRemoved(host.name, appName)))
            return
        }
        val appId = pick ?: probe.apps.firstOrNull()?.id
        if (appId == null) {
            conn.markDisconnected()
            events.emit(MoonlightConnectionEvent.Error(MoonlightError.NoAppsAvailable(host.name)))
            return
        }
        val appName =
            remembered
                ?.lastAppName
                .orEmpty()
                .ifEmpty {
                    probe.apps
                        .firstOrNull { it.id == appId }
                        ?.title
                        .orEmpty()
                }
        launchAndStream(conn, host, appId, appName)
    }

    fun cancelHostApp(host: MoonlightHost): Boolean {
        val reply = gateway.getHttps(cancel(host.address, host.httpsPort, deviceId), host.id)
        val status = parseStatus(reply.body)
        Log.i(TAG, "cancel on ${host.address}: HTTP ${reply.status}, host ${status?.code ?: "?"}")
        return reply.ok && status?.ok != false
    }

    private suspend fun launchAndStream(
        conn: MoonlightConnection,
        host: MoonlightHost,
        appId: String,
        appName: String,
    ) {
        val rikey = randomBytes(RIKEY_LEN)
        val rikeyId =
            randomBytes(4).let {
                (it[0].toInt() and 0xFF) or ((it[1].toInt() and 0xFF) shl 8) or
                    ((it[2].toInt() and 0xFF) shl 16) or ((it[3].toInt() and 0xFF) shl 24)
            }
        val rtspPort = openSession(conn, host, appId, bytesToHex(rikey), rikeyId) ?: return
        val rtsp = MoonlightRtspClient(host.address, rtspPort).handshake(LAUNCH_WIDTH, LAUNCH_HEIGHT, LAUNCH_FPS)
        if (rtsp == null) {
            Log.w(TAG, "RTSP setup failed on ${host.address}:$rtspPort")
            giveUp(conn, host)
            return
        }
        // Before the control channel, not after: the host counts its initial
        // ping deadline from its own session start, so the media ports get
        // their first datagram at the earliest moment we know their numbers.
        runCatching { UdpMediaPinger(host.address, rtsp.videoPort, rtsp.audioPort, rtsp.pingPayload) }
            .onSuccess(conn::startMediaPings)
            .onFailure { Log.w(TAG, "no media ping sockets for ${host.address}: ${it.message}") }
        val transport =
            runCatching { UdpControlTransport(host.address, rtsp.controlPort) }
                .onFailure { Log.w(TAG, "no control socket to ${host.address}:${rtsp.controlPort}: ${it.message}") }
                .getOrNull()
        if (transport == null) {
            giveUp(conn, host)
            return
        }
        val session =
            MoonlightControlSession(rikey, rtsp.enetConnectData, transport, System::currentTimeMillis) { event ->
                onControlEvent(conn, host, event)
            }
        if (!session.connect()) {
            Log.w(TAG, "control channel refused on ${host.address}:${rtsp.controlPort}")
            giveUp(conn, host)
            return
        }
        val resolvedName = appName.ifEmpty { runCatching { appTitleFor(host, appId) }.getOrNull().orEmpty() }
        Log.i(TAG, "live on ${host.address}, control ${rtsp.controlPort}, ${conn.padCount} pad(s)")
        conn.markLive(session, appId, resolvedName)
        callbacks.rememberLiveSession(host, appId, resolvedName)
        callbacks.publishSessionHosts()
    }

    private fun appTitleFor(
        host: MoonlightHost,
        appId: String,
    ): String? = pairing.fetchAppList(host).firstOrNull { it.id == appId }?.title

    private fun onHostTerminated(
        conn: MoonlightConnection,
        host: MoonlightHost,
    ) {
        conn.markEnded()
        callbacks.publishSessionHosts()
        scope.launch { events.emit(MoonlightConnectionEvent.EndedByHost(host)) }
    }

    private suspend fun openSession(
        conn: MoonlightConnection,
        host: MoonlightHost,
        appId: String,
        rikeyHex: String,
        rikeyId: Int,
    ): Int? {
        val url = launch(host.address, host.httpsPort, deviceId, appId, rikeyHex, rikeyId, LAUNCH_MODE)
        val reply = gateway.getHttps(url, host.id)
        val status = parseStatus(reply.body)
        val rtspPort = parseRtspPort(reply.body)
        Log.i(
            TAG,
            "launch $appId on ${host.address}: HTTP ${reply.status}, " +
                "host ${status?.code ?: "?"} ${status?.message.orEmpty()}, RTSP port $rtspPort",
        )
        if (reply.ok && status?.ok != false && rtspPort != null) return rtspPort
        if (status?.appAlreadyRunning == true) return resumeSession(conn, host, status, rikeyHex, rikeyId)
        Log.w(TAG, "launch refused by ${host.address}: ${reply.body.take(BODY_LOG_CHARS)}")
        conn.markDisconnected()
        events.emit(MoonlightConnectionEvent.LaunchRefused(host, status?.message.orEmpty()))
        return null
    }

    private suspend fun resumeSession(
        conn: MoonlightConnection,
        host: MoonlightHost,
        launchStatus: Status,
        rikeyHex: String,
        rikeyId: Int,
    ): Int? {
        if (!launchStatus.resume) {
            Log.i(TAG, "${host.address} has an app running and will not resume it")
            conn.markDisconnected()
            events.emit(MoonlightConnectionEvent.AppAlreadyRunning(host, resumable = false))
            return null
        }
        val reply =
            gateway.getHttps(resume(host.address, host.httpsPort, deviceId, rikeyHex, rikeyId), host.id)
        val status = parseStatus(reply.body)
        val rtspPort = parseRtspPort(reply.body)
        Log.i(
            TAG,
            "resume on ${host.address}: HTTP ${reply.status}, " +
                "host ${status?.code ?: "?"} ${status?.message.orEmpty()}, RTSP port $rtspPort",
        )
        if (reply.ok && status?.ok != false && rtspPort != null) return rtspPort
        Log.w(TAG, "resume refused by ${host.address}: ${reply.body.take(BODY_LOG_CHARS)}")
        conn.markDisconnected()
        events.emit(MoonlightConnectionEvent.RejoinRefused(host))
        return null
    }

    private suspend fun giveUp(
        conn: MoonlightConnection,
        host: MoonlightHost,
    ) {
        conn.markDisconnected()
        bestEffort { cancelHostApp(host) }
        events.emit(MoonlightConnectionEvent.SetupFailed(host))
    }

    // A termination is the host's goodbye; everything else is feedback for the pad it names.
    private fun onControlEvent(
        conn: MoonlightConnection,
        host: MoonlightHost,
        event: MoonlightEvent,
    ) {
        if (event is MoonlightEvent.Termination) onHostTerminated(conn, host)
        conn.dispatchFeedback(event)
    }

    private companion object {
        const val TAG = "MoonlightConnectionMgr"
        const val RIKEY_LEN = 16
        const val LAUNCH_MODE = "1280x720x30"
        const val LAUNCH_WIDTH = 1280
        const val LAUNCH_HEIGHT = 720
        const val LAUNCH_FPS = 30
        const val BODY_LOG_CHARS = 256
    }
}
