// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import com.tinkernorth.dish.core.net.bytesToHex
import com.tinkernorth.dish.core.net.hexToBytes
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-process Protocol 6 `/api/screen` state and media sender layered onto [FakeSatellite] so
 * instrumented UI tests can exercise the real Home Play card -> PlaySurfaceActivity -> SurfaceView
 * -> ending and background-sound notification flows end to end.
 */
class FakeScreenSession(
    private val satellite: FakeSatellite,
) : Closeable {
    private val streamIds = AtomicInteger(100)
    private val epoch = AtomicInteger(1)
    private val silentOpus = byteArrayOf(0xF8.toByte(), 0xFF.toByte(), 0xFE.toByte())

    @Volatile private var currentApp: String? = null

    @Volatile private var videoOn: String = "none"

    @Volatile private var audioOn: String = "none"

    @Volatile private var audioRoute: String = "picture"

    @Volatile private var endedJson: JSONObject? = null

    @Volatile private var activeStreamJson: JSONObject? = null

    @Volatile private var mediaHost: FakeScreenHost? = null

    @Volatile private var mediaThread: Thread? = null

    @Volatile private var streamingMedia: Boolean = false

    @Volatile var holdCloseUntilForce: Boolean = false

    @Volatile private var stillRunningAppId: String? = null

    data class CloseRequest(
        val appId: String,
        val force: Boolean,
    )

    val screenWrites = CopyOnWriteArrayList<JSONObject>()
    val closeRequests = CopyOnWriteArrayList<CloseRequest>()

    val runningAppId: String? get() = currentApp

    init {
        satellite.screenGranted = true
        satellite.screenHandler = ::handle
    }

    @Synchronized
    fun endPictureWithAppExited() {
        stopMedia(endReason = END_APP_EXITED)
        val ep = epoch.incrementAndGet()
        val appId = currentApp ?: "steam"
        currentApp = null
        stillRunningAppId = null
        videoOn = "none"
        audioOn = "none"
        audioRoute = "picture"
        activeStreamJson = null
        endedJson =
            JSONObject()
                .put("reason", "appExited")
                .put("what", "picture")
                .put("app", appId)
                .put("epoch", ep)
    }

    @Synchronized
    private fun handle(
        method: String,
        path: String,
        body: String,
    ): Pair<String, String> {
        val plainPath = path.substringBefore('?')
        val query = path.substringAfter('?', missingDelimiterValue = "")
        return when {
            method == "GET" && plainPath == "/api/screen" -> "200 OK" to stateJson()
            method == "POST" && plainPath == "/api/screen" -> handleWrite(JSONObject(body))
            method == "GET" && plainPath == "/api/screen/cast-targets" ->
                "200 OK" to """{"targets":[{"id":"tv-1","name":"Living Room TV"}]}"""
            method == "DELETE" && plainPath.startsWith("/api/screen/apps/") ->
                handleCloseApp(plainPath.removePrefix("/api/screen/apps/"), query)
            method == "POST" && plainPath.startsWith("/api/screen/apps/") && plainPath.endsWith("/close") -> {
                val appId = plainPath.removePrefix("/api/screen/apps/").removeSuffix("/close")
                handleCloseApp(appId, query)
            }
            else -> "404 Not Found" to """{"error":"unknown screen route"}"""
        }
    }

    private fun handleCloseApp(
        appId: String,
        query: String,
    ): Pair<String, String> {
        val force = query.split('&').any { it == "force=true" }
        closeRequests += CloseRequest(appId = appId, force = force)
        if (appId == "desktop") {
            return "400 Bad Request" to """{"error":"not closable"}"""
        }
        if (!force && holdCloseUntilForce) {
            stillRunningAppId = appId
            epoch.incrementAndGet()
            return "200 OK" to stateJson()
        }
        stillRunningAppId = null
        endPictureWithAppExited()
        return "200 OK" to stateJson()
    }

    private fun handleWrite(req: JSONObject): Pair<String, String> {
        screenWrites += req
        endedJson = null
        if (req.has("app")) currentApp = req.optString("app")
        applyVideoWrite(req)
        applyAudioWrite(req)
        reconcileMediaStream(req.optJSONObject("viewer"))
        epoch.incrementAndGet()
        return "200 OK" to stateJson()
    }

    private fun applyVideoWrite(req: JSONObject) {
        val v = req.optString("video", "")
        if (v.isEmpty()) return
        videoOn = v
        if (v == "none" && audioRoute == "picture") {
            audioOn = "none"
        } else if (v == "self" && audioRoute == "picture") {
            audioOn = "self"
        }
    }

    private fun applyAudioWrite(req: JSONObject) {
        val a = req.optString("audio", "")
        if (a.isEmpty()) return
        when (a) {
            "self" -> {
                audioRoute = "device"
                audioOn = "self"
            }
            "none" -> {
                audioRoute = "none"
                audioOn = "none"
            }
            "picture" -> {
                audioRoute = "picture"
                audioOn = videoOn
            }
        }
    }

    private fun reconcileMediaStream(viewer: JSONObject?) {
        val wantsVideoHere = videoOn == "self"
        val wantsAudioHere = audioOn == "self"
        if (!wantsVideoHere && !wantsAudioHere) {
            stopMedia()
            activeStreamJson = null
            return
        }
        val viewerObj = viewer ?: return
        val viewerPort = viewerObj.optInt("port", 0)
        val viewerSaltHex = viewerObj.optString("salt", "")
        if (viewerPort <= 0 || viewerSaltHex.isEmpty()) return
        startMedia(viewerPort, viewerSaltHex, wantsVideoHere, wantsAudioHere)
    }

    private fun startMedia(
        viewerPort: Int,
        viewerSaltHex: String,
        withVideo: Boolean,
        withAudio: Boolean,
    ) {
        stopMedia()
        val keyHex = satellite.pairingKeyHex ?: return
        val streamId = streamIds.incrementAndGet()
        val viewerSalt = hexToBytes(viewerSaltHex)
        val hostSalt = ByteArray(16) { ((streamId * 31 + it * 13 + 5) and 0xFF).toByte() }
        val salts = StreamSalts(hostSalt, viewerSalt)
        val host =
            FakeScreenHost(
                pairingKey = hexToBytes(keyHex),
                salts = salts,
                streamId = streamId,
                aes = false,
                viewerPort = viewerPort,
                loss = 0.0,
            )
        mediaHost = host
        streamingMedia = true
        activeStreamJson = buildStreamJson(streamId, host.port, salts, withVideo, withAudio)
        val worker =
            Thread(
                { runMediaLoop(host, withVideo, withAudio) },
                "fake-screen-media-$streamId",
            ).apply { isDaemon = true }
        mediaThread = worker
        worker.start()
    }

    private fun viewerTagHexOf(viewerSalt: ByteArray): String {
        val prefix = VIEWER_TAG_INFO.toByteArray(Charsets.US_ASCII)
        val digest = MessageDigest.getInstance("SHA-256").digest(prefix + viewerSalt)
        return bytesToHex(digest.copyOf(VIEWER_TAG_BYTES))
    }

    private fun runMediaLoop(
        host: FakeScreenHost,
        withVideo: Boolean,
        withAudio: Boolean,
    ) {
        try {
            if (!host.waitForViewer()) return
            if (withVideo) {
                runVideoLoop(host, withAudio)
            } else {
                runAudioLoop(host)
            }
        } catch (_: IOException) {
            // Expected when stopMedia() closes the loopback socket to unblock receive().
        }
    }

    private fun runVideoLoop(
        host: FakeScreenHost,
        withAudio: Boolean,
    ) {
        var seq = 0
        movingPicture(VIDEO_WIDTH, VIDEO_HEIGHT).use { picture ->
            while (streamingMedia) {
                if (host.isKeyframeAsked) picture.startAgain()
                for (encoded in picture.next(changes = true)) {
                    host.frame(encoded.bytes, encoded.isKeyframe)
                }
                if (withAudio) host.sound(++seq, silentOpus)
                host.listenFor(FRAME_INTERVAL_MS)
            }
        }
    }

    private fun runAudioLoop(host: FakeScreenHost) {
        var seq = 0
        while (streamingMedia) {
            host.sound(++seq, silentOpus)
            host.listenFor(AUDIO_INTERVAL_MS)
        }
    }

    private fun stopMedia(endReason: Int? = null) {
        streamingMedia = false
        val host = mediaHost
        mediaHost = null
        if (endReason != null) {
            try {
                host?.end(endReason)
            } catch (_: IOException) {
                // Socket may already be closing during teardown.
            }
        }
        host?.close()
        val worker = mediaThread
        mediaThread = null
        worker?.join(1_500)
    }

    private fun buildStreamJson(
        streamId: Int,
        hostPort: Int,
        salts: StreamSalts,
        withVideo: Boolean,
        withAudio: Boolean,
    ): JSONObject =
        JSONObject().apply {
            put("id", streamId)
            put("port", hostPort)
            put("salt", bytesToHex(salts.host))
            put("aead", "chacha20poly1305")
            put("viewerTag", viewerTagHexOf(salts.viewer))
            put("reportEveryFrames", 1)
            put("maxFrameBytes", MAX_FRAME_BYTES)
            put("captureStrategy", "virtual")
            if (withVideo) {
                put(
                    "video",
                    JSONObject()
                        .put("codec", "h264")
                        .put("width", VIDEO_WIDTH)
                        .put("height", VIDEO_HEIGHT)
                        .put("fps", MovingPicture.FPS),
                )
            }
            if (withAudio) {
                put(
                    "audio",
                    JSONObject()
                        .put("codec", "opus")
                        .put("sampleRate", 48_000)
                        .put("channels", 2)
                        .put("frameUs", 5_000),
                )
            }
        }

    private fun stateJson(): String {
        val steamRow =
            JSONObject()
                .put("id", "steam")
                .put("kind", "steamBigPicture")
                .put("name", "Steam Big Picture")
                .put("running", currentApp == "steam")
        if (stillRunningAppId == "steam") {
            steamRow.put("closeState", "stillRunning")
        }
        val apps =
            JSONArray()
                .put(
                    JSONObject()
                        .put("id", "desktop")
                        .put("kind", "desktop")
                        .put("name", "Desktop")
                        .put("running", currentApp == "desktop"),
                ).put(steamRow)
        val root =
            JSONObject()
                .put("epoch", epoch.get())
                .put("apps", apps)
                .put("video", JSONObject().put("on", videoOn))
                .put("audio", JSONObject().put("on", audioOn).put("route", audioRoute))
        currentApp?.let { id ->
            root.put("app", JSONObject().put("id", id).put("state", "running"))
        }
        activeStreamJson?.let { root.put("stream", it) }
        endedJson?.let { root.put("ended", it) }
        return root.toString()
    }

    override fun close() {
        stopMedia()
        satellite.screenHandler = null
    }

    private companion object {
        const val VIDEO_WIDTH = 320
        const val VIDEO_HEIGHT = 240
        const val FRAME_INTERVAL_MS = 33L
        const val AUDIO_INTERVAL_MS = 20L
        const val END_APP_EXITED = 1
        const val MAX_FRAME_BYTES = 1_048_576
        const val VIEWER_TAG_BYTES = 8
        const val VIEWER_TAG_INFO = "satellite-viewer-tag"
    }
}
