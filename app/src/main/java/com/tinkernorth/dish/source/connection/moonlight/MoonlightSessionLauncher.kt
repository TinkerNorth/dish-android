// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.util.Log
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamHdrProfile
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.net.bytesToHex
import com.tinkernorth.dish.core.net.moonlight.MoonlightAnnounceConfig
import com.tinkernorth.dish.core.net.moonlight.MoonlightControlSession
import com.tinkernorth.dish.core.net.moonlight.MoonlightEvent
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightLaunchOptions
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import com.tinkernorth.dish.core.net.moonlight.SS_ENC_AUDIO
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

internal data class MoonlightPlayStreamRequest(
    val appId: String,
    val appName: String,
    val announce: MoonlightAnnounceConfig,
    val decoderName: String,
    val soundBurstFrames: Int,
    val allowHdr10: Boolean,
    val useVirtualDisplay: Boolean? = null,
    val pacingCode: Int = StreamFramePacing.BALANCED.nativeCode,
)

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

    suspend fun openPlayStream(
        conn: MoonlightConnection,
        host: MoonlightHost,
        request: MoonlightPlayStreamRequest,
    ): Boolean {
        conn.markLaunching()
        callbacks.publishSessionHosts()
        if (!verifyPairedForPlay(conn, host)) return false
        val rikey = randomBytes(RIKEY_LEN)
        val rikeyId = randomRiKeyId()
        val rtsp = negotiatePlayRtsp(conn, host, request, rikey, rikeyId) ?: return false
        attachPlayMedia(conn, host, request, rtsp, rikey, rikeyId)
        val session = connectPlayControl(conn, host, request.announce, rtsp, rikey) ?: return false
        val resolvedName = request.appName.ifEmpty { runCatching { appTitleFor(host, request.appId) }.getOrNull().orEmpty() }
        conn.markLive(session, request.appId, resolvedName)
        callbacks.rememberLiveSession(host, request.appId, resolvedName)
        callbacks.publishSessionHosts()
        return true
    }

    private suspend fun verifyPairedForPlay(
        conn: MoonlightConnection,
        host: MoonlightHost,
    ): Boolean {
        val probe = pairing.probe(host)
        if (probe.trust == MoonlightTrustState.PAIRED) return true
        conn.markDisconnected()
        if (probe.trust == MoonlightTrustState.REPLACED) {
            events.emit(MoonlightConnectionEvent.HostReplaced(host))
        }
        return false
    }

    suspend fun reconfigurePlayStream(
        conn: MoonlightConnection,
        host: MoonlightHost,
        request: MoonlightPlayStreamRequest,
    ): Boolean {
        val rikey = randomBytes(RIKEY_LEN)
        val rikeyId = randomRiKeyId()
        val announce = request.announce
        val mode = "${announce.width}x${announce.height}x${announce.fps}"
        val options = launchOptionsFor(host, request)
        val reply =
            gateway.getHttps(
                resume(
                    address = host.address,
                    httpsPort = host.httpsPort,
                    uniqueId = deviceId,
                    rikeyHex = bytesToHex(rikey),
                    rikeyId = rikeyId,
                    mode = mode,
                    options = options,
                ),
                host.id,
            )
        val status = parseStatus(reply.body)
        val resumedPort = parseRtspPort(reply.body)?.takeIf { reply.ok && status?.ok != false }
        val rtspPort =
            resumedPort ?: openSession(conn, host, request.appId, bytesToHex(rikey), rikeyId, mode, options)
                ?: return false
        val rtsp = MoonlightRtspClient(host.address, rtspPort).handshake(announce) ?: return false
        attachPlayMedia(conn, host, request, rtsp, rikey, rikeyId)
        val session = connectPlayControl(conn, host, announce, rtsp, rikey, cancelHostOnFailure = false) ?: return false
        val resolvedName = request.appName.ifEmpty { conn.sessionAppName.orEmpty() }
        conn.markLive(session, request.appId, resolvedName)
        callbacks.rememberLiveSession(host, request.appId, resolvedName)
        callbacks.publishSessionHosts()
        return true
    }

    private fun launchOptionsFor(
        host: MoonlightHost,
        request: MoonlightPlayStreamRequest,
    ): MoonlightLaunchOptions {
        val announce = request.announce
        val defaultVirtual = host.vendor == MoonlightVendor.APOLLO || host.vendor == MoonlightVendor.VIBEPOLLO
        val useVirtualDisplay = request.useVirtualDisplay ?: defaultVirtual
        val rateX100 = announce.fps * 100 * if (announce.doubleRefresh) 2 else 1
        return MoonlightLaunchOptions(
            audioChannels = announce.audioChannels,
            localAudioPlayMode = 0,
            hdr = announce.hdr10,
            virtualDisplay = useVirtualDisplay,
            refreshRateX100 = rateX100,
        )
    }

    private suspend fun negotiatePlayRtsp(
        conn: MoonlightConnection,
        host: MoonlightHost,
        request: MoonlightPlayStreamRequest,
        rikey: ByteArray,
        rikeyId: Int,
    ): MoonlightRtspClient.StreamPorts? {
        val announce = request.announce
        val rtspPort =
            openSession(
                conn = conn,
                host = host,
                appId = request.appId,
                rikeyHex = bytesToHex(rikey),
                rikeyId = rikeyId,
                mode = "${announce.width}x${announce.height}x${announce.fps}",
                options = launchOptionsFor(host, request),
            ) ?: return null
        val rtsp = MoonlightRtspClient(host.address, rtspPort).handshake(announce)
        if (rtsp == null) giveUp(conn, host)
        return rtsp
    }

    private fun attachPlayMedia(
        conn: MoonlightConnection,
        host: MoonlightHost,
        request: MoonlightPlayStreamRequest,
        rtsp: MoonlightRtspClient.StreamPorts,
        rikey: ByteArray,
        rikeyId: Int,
    ) {
        val announce = request.announce
        val codec =
            when (announce.bitStreamFormat) {
                2 -> VideoCodec.AV1
                1 -> VideoCodec.HEVC
                else -> VideoCodec.H264
            }
        val nativeViewer =
            openNativeMoonlightViewer(
                MoonlightViewerLaunchParams(
                    hostIp = host.address,
                    videoPort = rtsp.videoPort,
                    audioPort = rtsp.audioPort,
                    codec = codec,
                    decoderName = request.decoderName,
                    width = announce.width,
                    height = announce.height,
                    fps = announce.fps,
                    audioChannels = announce.audioChannels,
                    soundBurstFrames = request.soundBurstFrames,
                    hdr10 = announce.hdr10,
                    allowHdr10 = request.allowHdr10,
                    encryptAudio = (announce.encryptionFlags and SS_ENC_AUDIO) != 0,
                    aesKey = rikey,
                    riKeyId = rikeyId,
                    videoPing = rtsp.videoPingPayload.toByteArray(Charsets.ISO_8859_1).takeIf { it.size == RIKEY_LEN },
                    audioPing = rtsp.audioPingPayload.toByteArray(Charsets.ISO_8859_1).takeIf { it.size == RIKEY_LEN },
                ),
            )
        if (nativeViewer != null) {
            nativeViewer.setPicturePacing(request.pacingCode)
            val streamVideo =
                StreamVideo(
                    codec = codec,
                    width = announce.width,
                    height = announce.height,
                    fps = announce.fps,
                    hdr = if (announce.hdr10) StreamHdrProfile.HDR10 else StreamHdrProfile.SDR,
                )
            conn.attachMediaViewer(nativeViewer, streamVideo, announce.audioChannels)
        } else {
            runCatching { UdpMediaPinger(host.address, rtsp.videoPort, rtsp.audioPort, rtsp.pingPayload) }
                .onSuccess(conn::startMediaPings)
        }
    }

    private suspend fun connectPlayControl(
        conn: MoonlightConnection,
        host: MoonlightHost,
        announce: MoonlightAnnounceConfig,
        rtsp: MoonlightRtspClient.StreamPorts,
        rikey: ByteArray,
        cancelHostOnFailure: Boolean = true,
    ): MoonlightControlSession? {
        val transport = runCatching { UdpControlTransport(host.address, rtsp.controlPort) }.getOrNull()
        if (transport == null) {
            if (cancelHostOnFailure) giveUp(conn, host) else failReconfigure(conn, host)
            return null
        }
        val adapter = MoonlightControlEventAdapter(this, conn, host)
        val session =
            MoonlightControlSession(
                rikey = rikey,
                enetConnectData = rtsp.enetConnectData,
                transport = transport,
                clock = System::currentTimeMillis,
                onEvent = adapter::onEvent,
                useV2Iv = (announce.encryptionFlags and 0x01) != 0,
            )
        if (!session.connect()) {
            bestEffort { session.stop() }
            if (cancelHostOnFailure) giveUp(conn, host) else failReconfigure(conn, host)
            return null
        }
        return session
    }

    private fun randomRiKeyId(): Int =
        randomBytes(4).let {
            (it[0].toInt() and 0xFF) or ((it[1].toInt() and 0xFF) shl 8) or
                ((it[2].toInt() and 0xFF) shl 16) or ((it[3].toInt() and 0xFF) shl 24)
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
        val adapter = MoonlightControlEventAdapter(this, conn, host)
        val session =
            MoonlightControlSession(
                rikey = rikey,
                enetConnectData = rtsp.enetConnectData,
                transport = transport,
                clock = System::currentTimeMillis,
                onEvent = adapter::onEvent,
            )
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
        mode: String = LAUNCH_MODE,
        options: MoonlightLaunchOptions = MoonlightLaunchOptions(localAudioPlayMode = 1),
    ): Int? {
        val url =
            launch(
                address = host.address,
                httpsPort = host.httpsPort,
                uniqueId = deviceId,
                appId = appId,
                rikeyHex = rikeyHex,
                rikeyId = rikeyId,
                mode = mode,
                options = options,
            )
        val reply = gateway.getHttps(url, host.id)
        val status = parseStatus(reply.body)
        val rtspPort = parseRtspPort(reply.body)
        Log.i(
            TAG,
            "launch $appId on ${host.address}: HTTP ${reply.status}, " +
                "host ${status?.code ?: "?"} ${status?.message.orEmpty()}, RTSP port $rtspPort",
        )
        if (reply.ok && status?.ok != false && rtspPort != null) return rtspPort
        if (status?.appAlreadyRunning == true) return resumeSession(conn, host, status, rikeyHex, rikeyId, mode, options)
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
        mode: String? = null,
        options: MoonlightLaunchOptions? = null,
    ): Int? {
        if (!launchStatus.resume) {
            Log.i(TAG, "${host.address} has an app running and will not resume it")
            conn.markDisconnected()
            events.emit(MoonlightConnectionEvent.AppAlreadyRunning(host, resumable = false))
            return null
        }
        val reply =
            gateway.getHttps(
                resume(host.address, host.httpsPort, deviceId, rikeyHex, rikeyId, mode, options),
                host.id,
            )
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

    // Live reconfigure failure must never cancel the user's running PC game: mark dropped so the
    // game stays alive on the host and the user can reconnect cleanly.
    private suspend fun failReconfigure(
        conn: MoonlightConnection,
        host: MoonlightHost,
    ) {
        conn.markDropped()
        events.emit(MoonlightConnectionEvent.SetupFailed(host))
    }

    // A termination is the host's goodbye; everything else is feedback for the pad it names.
    internal fun onControlEvent(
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

private class MoonlightControlEventAdapter(
    private val launcher: MoonlightSessionLauncher,
    private val conn: MoonlightConnection,
    private val host: MoonlightHost,
) {
    fun onEvent(event: MoonlightEvent) = launcher.onControlEvent(conn, host, event)
}
