// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.integration

import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_MIN
import com.tinkernorth.dish.core.net.SESSION_SALT_BYTES
import com.tinkernorth.dish.core.net.SESSION_SALT_BYTES_V7
import com.tinkernorth.dish.core.net.bytesToHex
import com.tinkernorth.dish.core.net.deriveSessionKey
import com.tinkernorth.dish.core.net.hexToBytes
import com.tinkernorth.dish.core.net.hmacProof
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.net.SocketException
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * In-process satellite implementing the contract surface the client
 * exercises (satellite docs/contract.md): PIN pairing, hmacProof
 * validation, the declarative session PUT/GET, self-unpair, catalog and
 * capabilities probes, and the encrypted UDP data plane with heartbeat
 * acks. Mirrors the real satellite's version negotiation: accepts the
 * whole [PROTOCOL_VERSION_MIN, PROTOCOL_VERSION] range (absent counts
 * as 1), settles the session on the offer and echoes it; only an
 * out-of-range offer gets 409 + the `supported` echo. Each instance
 * mints its own self-signed cert at runtime (no committed keys), so two
 * instances present different certs: pin one, then connect the other on
 * the same identity to exercise TOFU rejection.
 */
class FakeSatellite(
    private val operatorPin: String = "1234",
) : Closeable {
    private val instanceId = INSTANCES.incrementAndGet()

    // Explicit IPv4 loopback: on Android, InetAddress.getLoopbackAddress() returns IPv6 ::1.
    private val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val https: SSLServerSocket
    private val udp = DatagramSocket(0, loopback)
    private val threads = mutableListOf<Thread>()

    @Volatile private var running = true

    private val closing = CountDownLatch(1)

    @Volatile var pairingKeyHex: String? = null

    @Volatile var force401Code: String? = null

    @Volatile var screenGranted: Boolean = false

    @Volatile var screenHandler: ((method: String, path: String, body: String) -> Pair<String, String>)? = null

    @Volatile var ackEpochOverride: Int? = null

    @Volatile private var epoch = 1

    @Volatile private var tokenCounter = 7

    @Volatile private var lastTokenHex: String? = null

    @Volatile private var sessionKey: ByteArray? = null

    private var downCounter = 0

    @Volatile private var lastClientAddress: SocketAddress? = null

    @Volatile private var lastControllers = JSONArray()

    @Volatile private var lastMouseControlGranted = false

    val sessionPuts = CopyOnWriteArrayList<JSONObject>()
    val reconcileGets = CopyOnWriteArrayList<String>()
    val unpairCalls = CopyOnWriteArrayList<String>()

    /** The connection id of every DELETE /api/connections/{id} the client sent, oldest first. */
    val connectionReleases = CopyOnWriteArrayList<String>()
    val udpOpcodes = CopyOnWriteArrayList<Int>()
    val touchpadPayloads = CopyOnWriteArrayList<ByteArray>()

    /** The buttons word of every MSG_GAMEPAD_DATA report the client sent, oldest first. */
    val gamepadButtons = CopyOnWriteArrayList<Int>()

    /**
     * One MSG_MIC_AUDIO frame the client sent, split at the wire's 3-byte header
     * (contract §Controller audio). A frame whose layout does not hold never
     * lands here: it goes to [micAudioViolations] instead, so a test asserting
     * on frames also asserts the layout.
     */
    class MicAudioFrame(
        val ctrlIdx: Int,
        val seq: Int,
        val opus: ByteArray,
    )

    val micAudioFrames = CopyOnWriteArrayList<MicAudioFrame>()
    val micAudioViolations = CopyOnWriteArrayList<String>()

    @Volatile var heartbeatCount = 0
        private set

    @Volatile var catalogRequests = 0
        private set

    @Volatile var lastClientPin: String? = null
        private set

    @Volatile private var stagedApprovalKey: String? = null

    /** Path B: operator approves the pending client PIN; the poll then hands the key back once. */
    fun approveClientPin() {
        stagedApprovalKey = randomHex(32)
    }

    val httpsPort: Int get() = https.localPort
    val udpPort: Int get() = udp.localPort

    init {
        // Fresh self-signed cert per instance: no keys committed to the repo,
        // and two instances differ, which is exactly what the TOFU test needs.
        val held =
            HeldCertificate
                .Builder()
                .addSubjectAlternativeName("127.0.0.1")
                .build()
        val keyStore =
            KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("fake", held.keyPair.private, CharArray(0), arrayOf(held.certificate))
            }
        val kmf =
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore, CharArray(0))
            }
        val ssl = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
        https = ssl.serverSocketFactory.createServerSocket(0, HTTPS_BACKLOG, loopback) as SSLServerSocket
        thread("fake-sat-https") { acceptLoop() }
        thread("fake-sat-udp") { udpLoop() }
    }

    fun server(
        name: String = "Fake Satellite",
        machineId: String = "fake-sat-$instanceId",
    ): DiscoveredServer =
        DiscoveredServer(
            name = name,
            ip = "127.0.0.1",
            udpPort = udpPort,
            pairPort = httpsPort,
            httpPort = httpsPort,
            machineId = machineId,
        )

    /**
     * Has the client's own LAN scan find this satellite as [name], the way it finds a real one: by
     * the discovery beacon (satellite docs/contract.md §Ports), sent every two seconds until this
     * fake closes. Every scan replaces the list of found PCs with what it heard, so a PC that does
     * not keep announcing itself is gone from the screen at the end of the next one.
     */
    fun announce(name: String): DiscoveredServer {
        val server = server(name = name)
        val beacon = beaconOf(server)
        thread("fake-sat-beacon") { beaconLoop(beacon) }
        return server
    }

    fun awaitUdpOpcode(
        opcode: Int,
        timeoutMs: Long = 8_000,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (udpOpcodes.contains(opcode)) return true
            Thread.sleep(100)
        }
        return false
    }

    fun sendSessionClose(reason: Int) {
        sendDown(0x000F, byteArrayOf(reason.toByte()))
    }

    /** MSG_SPEAKER_AUDIO: ctrlIdx(1) + seq(u16 BE) + one Opus packet. */
    fun sendSpeakerAudio(
        ctrlIdx: Int,
        seq: Int,
        opus: ByteArray,
    ) {
        sendDown(
            OP_SPEAKER_AUDIO,
            ByteBuffer
                .allocate(AUDIO_HEADER_BYTES + opus.size)
                .put(ctrlIdx.toByte())
                .putShort(seq.toShort())
                .put(opus)
                .array(),
        )
    }

    /** MSG_MIC_LED: ctrlIdx(1) + state(1), 0 off / 1 on / 2 pulse. */
    fun sendMicLed(
        ctrlIdx: Int,
        state: Int,
    ) {
        sendDown(OP_MIC_LED, byteArrayOf(ctrlIdx.toByte(), state.toByte()))
    }

    fun awaitMicAudioFrames(
        count: Int,
        timeoutMs: Long = 8_000,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (micAudioFrames.size >= count) return true
            Thread.sleep(50)
        }
        return false
    }

    override fun close() {
        running = false
        closing.countDown()
        bestEffort { https.close() }
        bestEffort { udp.close() }
        // Snapshot under the lock: the accept loop can register one last handler thread while
        // close() runs, and joining a live-mutating list throws ConcurrentModificationException.
        // A thread registered after the snapshot is a daemon whose sockets just closed, so
        // skipping its join keeps the same best-effort semantics the 2 s timeout already has.
        val toJoin = synchronized(threads) { threads.toList() }
        toJoin.forEach { bestEffort { it.join(2_000) } }
    }

    private fun thread(
        name: String,
        block: () -> Unit,
    ) {
        val worker =
            Thread(block, name).apply {
                isDaemon = true
            }
        synchronized(threads) { threads += worker }
        worker.start()
    }

    private fun acceptLoop() {
        while (running) {
            val socket =
                try {
                    https.accept() as SSLSocket
                } catch (_: Exception) {
                    return
                }
            thread("fake-sat-conn") { runCatching { handle(socket) }.also { socket.close() } }
        }
    }

    private fun handle(socket: SSLSocket) {
        // HTTP/1.1 keep-alive: the production client pools the TLS socket and
        // reuses it across requests, so serve every request on the connection
        // until the client closes it or goes idle. Closing after one (the old
        // behaviour) left the client reusing a dead socket, forcing a
        // transparent retry per call whose latency accumulated across the run.
        socket.soTimeout = 3_000
        val reader = BufferedReader(InputStreamReader(socket.inputStream))
        val out = socket.outputStream
        while (running) {
            val requestLine = reader.readLine() ?: return
            if (requestLine.isEmpty()) continue
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: return
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            val body = CharArray(length).also { if (length > 0) reader.read(it, 0, length) }.concatToString()
            val parts = requestLine.split(' ')
            val plainPath = parts.getOrElse(1) { "/" }.substringBefore('?')
            val resp = route(parts[0], parts.getOrElse(1) { "/" }, headers, body)
            val payload = resp.body.toByteArray(Charsets.UTF_8)
            val etagLine = if (plainPath == "/api/catalog") "ETag: $CATALOG_ETAG\r\n" else ""
            out.write(
                (
                    "HTTP/1.1 ${resp.status}\r\n" +
                        "Content-Type: application/json\r\n" +
                        etagLine +
                        "Content-Length: ${payload.size}\r\n\r\n"
                ).toByteArray(Charsets.UTF_8),
            )
            out.write(payload)
            out.flush()
        }
    }

    private data class Resp(
        val status: String,
        val body: String,
    )

    private fun route(
        method: String,
        path: String,
        headers: Map<String, String>,
        body: String,
    ): Resp {
        val plainPath = path.substringBefore('?')
        val (status, responseBody) =
            routePair(method, path, plainPath, headers, body)
        return Resp(status, responseBody)
    }

    private fun routePair(
        method: String,
        fullPath: String,
        plainPath: String,
        headers: Map<String, String>,
        body: String,
    ): Pair<String, String> =
        when {
            plainPath == PAIR_PATH || plainPath.startsWith("$PAIR_PATH/") -> routePairing(method, plainPath, headers, body)
            plainPath == CONNECTIONS_PATH -> routeConnections(method, headers, body)
            plainPath.startsWith(CONNECTION_PREFIX) -> routeConnection(method, plainPath, headers, body)
            method == "GET" && plainPath == "/api/catalog" -> catalog(headers)
            method == "GET" && plainPath == "/api/server/capabilities" -> "200 OK" to capabilitiesJson()
            plainPath == "/api/screen" || plainPath.startsWith("/api/screen/") ->
                if (!authorized(headers)) {
                    UNAUTHORIZED
                } else {
                    screenHandler?.invoke(method, fullPath, body) ?: NOT_FOUND
                }
            else -> NOT_FOUND
        }

    private fun routePairing(
        method: String,
        plainPath: String,
        headers: Map<String, String>,
        body: String,
    ): Pair<String, String> =
        when {
            method == "POST" && plainPath == PAIR_PATH -> pair(body)
            method == "DELETE" && plainPath == PAIR_PATH -> unpair(headers)
            method == "GET" && plainPath.startsWith(PAIR_STATUS_PATH) -> pairStatus()
            else -> NOT_FOUND
        }

    private fun routeConnections(
        method: String,
        headers: Map<String, String>,
        body: String,
    ): Pair<String, String> = if (method == "PUT") putSession(headers, body) else NOT_FOUND

    private fun routeConnection(
        method: String,
        plainPath: String,
        headers: Map<String, String>,
        body: String,
    ): Pair<String, String> {
        val isAController = plainPath.contains("/controllers/")
        return when {
            method == "GET" -> reconcile(headers, plainPath.removePrefix(CONNECTION_PREFIX))
            method == "PUT" && isAController -> putController(headers, plainPath, body)
            method == "DELETE" && isAController -> deleteController(headers, plainPath)
            method == "DELETE" -> releaseConnection(plainPath)
            else -> NOT_FOUND
        }
    }

    private fun releaseConnection(plainPath: String): Pair<String, String> {
        connectionReleases += plainPath.removePrefix(CONNECTION_PREFIX)
        return "200 OK" to """{"ok":true}"""
    }

    private fun catalog(headers: Map<String, String>): Pair<String, String> {
        catalogRequests += 1
        // Contract §Caching: If-None-Match hit -> 304, the client keeps its cache.
        if (headers["if-none-match"] == CATALOG_ETAG) return "304 Not Modified" to ""
        return "200 OK" to CATALOG_JSON
    }

    private fun pairStatus(): Pair<String, String> {
        // Path B poll: pending until approveClientPin() stages the key, then it
        // is handed back exactly once (single-use, per contract).
        val key = stagedApprovalKey
        return if (key != null) {
            stagedApprovalKey = null
            pairingKeyHex = key
            "200 OK" to """{"ok":true,"status":"approved","sharedKey":"$key"}"""
        } else {
            "200 OK" to """{"ok":false,"status":"pending"}"""
        }
    }

    private fun pair(body: String): Pair<String, String> {
        val json = JSONObject(body)
        protocolReject(json)?.let { return it }
        val negotiated = json.optInt("protocolVersion", 1)
        val pin = json.optString("pin")
        val clientPin = json.optString("clientPin")
        return when {
            pin.isNotEmpty() && pin == operatorPin -> {
                pairingKeyHex = randomHex(32)
                "200 OK" to
                    """{"ok":true,"message":"paired","sharedKey":"$pairingKeyHex","protocolVersion":$negotiated}"""
            }
            pin.isNotEmpty() -> "200 OK" to """{"ok":false,"error":"invalid pin"}"""
            clientPin.isNotEmpty() -> {
                lastClientPin = clientPin
                "200 OK" to """{"ok":false,"pending":true,"message":"awaiting approval"}"""
            }
            else -> "200 OK" to """{"ok":false,"error":"pairing required"}"""
        }
    }

    private fun protocolReject(json: JSONObject): Pair<String, String>? {
        val offered = json.optInt("protocolVersion", 1)
        if (offered in PROTOCOL_VERSION_MIN..PROTOCOL_VERSION) return null
        return "409 Conflict" to
            """{"error":"protocol version unsupported","supported":$PROTOCOL_VERSION,""" +
            """"supportedMin":$PROTOCOL_VERSION_MIN}"""
    }

    private fun authorized(headers: Map<String, String>): Boolean {
        val key = pairingKeyHex ?: return false
        val deviceId = headers["x-device-id"] ?: return false
        val proof = headers["x-hmac-proof"] ?: return false
        return proof == hmacProof(hexToBytes(key), deviceId)
    }

    private fun unpair(headers: Map<String, String>): Pair<String, String> {
        if (!authorized(headers)) return UNAUTHORIZED
        unpairCalls += headers["x-device-id"].orEmpty()
        pairingKeyHex = null
        return "200 OK" to """{"ok":true}"""
    }

    @Synchronized
    private fun putSession(
        headers: Map<String, String>,
        body: String,
    ): Pair<String, String> {
        force401Code?.let { return "401 Unauthorized" to """{"error":"unauthorized","code":"$it"}""" }
        if (!authorized(headers)) return UNAUTHORIZED
        val json = JSONObject(body)
        protocolReject(json)?.let { return it }
        sessionPuts += json
        lastControllers = json.optJSONArray("controllers") ?: JSONArray()
        tokenCounter += 1
        val tokenHex = "%08x".format(tokenCounter)
        val negotiatedVersion = json.optInt("protocolVersion", 1)
        val saltLen = if (negotiatedVersion >= DISH_PROTOCOL_CURRENT) SESSION_SALT_BYTES_V7 else SESSION_SALT_BYTES
        val saltHex = randomHex(saltLen)
        lastTokenHex = tokenHex
        downCounter = 0
        sessionKey =
            deriveSessionKey(
                hexToBytes(pairingKeyHex!!),
                hexToBytes(saltHex),
                hexToBytes(tokenHex),
            )
        val applied = JSONArray()
        val declared = lastControllers
        for (i in 0 until declared.length()) {
            val ctrl = declared.getJSONObject(i)
            applied.put(
                JSONObject()
                    .put("ctrlIdx", ctrl.optInt("ctrlIdx"))
                    .put("result", "ok")
                    .put("appliedType", ctrl.optInt("type"))
                    .put("motion", JSONObject().put("sinkSupportedForType", true).put("backendOk", true)),
            )
        }
        val wantsMouse = json.optJSONObject("hostFeatures")?.optBoolean("mouseControl") ?: false
        lastMouseControlGranted = wantsMouse
        val hostFeatures = JSONObject().put("mouseControl", JSONObject().put("granted", wantsMouse))
        if (screenGranted) {
            hostFeatures.put("screen", JSONObject().put("granted", true))
        }
        val response =
            JSONObject()
                .put("connectionId", "conn_fake01")
                .put("token", tokenHex)
                .put("sessionSalt", saltHex)
                .put("epoch", epoch)
                .put("maxControllers", 16)
                .put("protocolVersion", json.optInt("protocolVersion", 1))
                .put("controllers", applied)
                .put("hostFeatures", hostFeatures)
        return "200 OK" to response.toString()
    }

    private fun capabilitiesJson(): String = if (screenGranted) CAPABILITIES_WITH_SCREEN_JSON else CAPABILITIES_JSON

    private fun reconcile(
        headers: Map<String, String>,
        connectionId: String,
    ): Pair<String, String> {
        if (!authorized(headers)) return UNAUTHORIZED
        reconcileGets += connectionId
        val controllers = JSONArray()
        val applied = lastControllers
        for (i in 0 until applied.length()) {
            val ctrl = applied.getJSONObject(i)
            controllers.put(
                JSONObject()
                    .put("ctrlIdx", ctrl.optInt("ctrlIdx"))
                    .put("active", true)
                    .put("appliedType", ctrl.optInt("type"))
                    .put("touchpadMode", ctrl.optString("touchpadMode", "off")),
            )
        }
        val hostFeatures = JSONObject().put("mouseControl", JSONObject().put("granted", lastMouseControlGranted))
        if (screenGranted) {
            hostFeatures.put("screen", JSONObject().put("granted", true))
        }
        val view =
            JSONObject()
                .put("connectionId", connectionId)
                .put("epoch", ackEpochOverride ?: epoch)
                .put("controllers", controllers)
                .put("hostFeatures", hostFeatures)
        return "200 OK" to view.toString()
    }

    private fun putController(
        headers: Map<String, String>,
        path: String,
        body: String,
    ): Pair<String, String> {
        if (!authorized(headers)) return UNAUTHORIZED
        val ctrlIdx = controllerIndexOf(path)
        val ctrl = JSONObject(body).put("ctrlIdx", ctrlIdx)
        // Applied state, kept the way a real satellite keeps it: a slot
        // registered on its own joins the session's controller list, so the
        // heartbeat ack's active bitmap and the reconcile view both carry it.
        // Without this the first ack after a registration shows the client a
        // bitmap missing the slot it just registered, which by contract means
        // the satellite lost topology, and the client re-declares the whole
        // session with a fresh token in the middle of whatever a test is doing.
        lastControllers = withController(lastControllers, ctrl)
        val response =
            JSONObject()
                .put("epoch", epoch)
                .put(
                    "controller",
                    JSONObject()
                        .put("ctrlIdx", ctrlIdx)
                        .put("result", "ok")
                        .put("appliedType", ctrl.optInt("type"))
                        .put("motion", JSONObject().put("sinkSupportedForType", true).put("backendOk", true)),
                )
        return "200 OK" to response.toString()
    }

    private fun deleteController(
        headers: Map<String, String>,
        path: String,
    ): Pair<String, String> {
        if (!authorized(headers)) return UNAUTHORIZED
        lastControllers = withoutController(lastControllers, controllerIndexOf(path))
        return "200 OK" to """{"ok":true}"""
    }

    // .../controllers/{ctrlIdx}: the slot is in the path, as the client sends it.
    private fun controllerIndexOf(path: String): Int = path.substringAfterLast("/controllers/").toInt()

    private fun withController(
        controllers: JSONArray,
        ctrl: JSONObject,
    ): JSONArray = withoutController(controllers, ctrl.optInt("ctrlIdx")).put(ctrl)

    private fun withoutController(
        controllers: JSONArray,
        ctrlIdx: Int,
    ): JSONArray {
        val kept = JSONArray()
        for (i in 0 until controllers.length()) {
            val existing = controllers.getJSONObject(i)
            if (existing.optInt("ctrlIdx") != ctrlIdx) kept.put(existing)
        }
        return kept
    }

    private fun beaconOf(server: DiscoveredServer): ByteArray =
        JSONObject()
            .put("service", "satellite")
            .put("name", server.name)
            .put("udpPort", server.udpPort)
            .put("pairPort", server.pairPort)
            .put("httpPort", server.httpPort)
            .put("machineId", server.machineId)
            .toString()
            .toByteArray(Charsets.UTF_8)

    // A real satellite broadcasts its beacon. This one lives on loopback and announces itself
    // there, so a test run on a phone shows its PC to nobody else on the network.
    private fun beaconLoop(beacon: ByteArray) {
        val listeners = InetSocketAddress("127.0.0.1", DISCOVERY_PORT)
        do {
            bestEffort { udp.send(DatagramPacket(beacon, beacon.size, listeners)) }
        } while (!closing.await(BEACON_INTERVAL_MS, TimeUnit.MILLISECONDS))
    }

    private fun udpLoop() {
        val buffer = ByteArray(2048)
        while (running) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                udp.receive(packet)
            } catch (_: SocketException) {
                return
            }
            bestEffort { onDatagram(packet) }
        }
    }

    private fun onDatagram(packet: DatagramPacket) {
        val key = sessionKey ?: return
        val data = packet.data.copyOf(packet.length)
        if (data.size < 9) return
        val token = data.copyOfRange(0, 4)
        if (bytesToHex(token) != lastTokenHex) return
        val counter = data.copyOfRange(4, 8)
        val nonce = ByteArray(12).also { counter.copyInto(it, 8) }
        val cipher = chaCha()
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
        cipher.updateAAD(token)
        val inner = cipher.doFinal(data, 8, data.size - 8)
        if (inner.size < 4) return
        val opcode = ((inner[0].toInt() and 0xFF) shl 8) or (inner[1].toInt() and 0xFF)
        if (opcode == OP_TOUCHPAD && inner.size > 4) touchpadPayloads += inner.copyOfRange(4, inner.size)
        if (opcode == OP_GAMEPAD && inner.size >= GAMEPAD_BUTTONS_END) gamepadButtons += buttonsOf(inner)
        if (opcode == OP_MIC_AUDIO) acceptMicAudio(inner)
        lastClientAddress = packet.socketAddress
        if (opcode == OP_HEARTBEAT) {
            heartbeatCount += 1
            sendHeartbeatAck()
        }
        // A test can reply as soon as it sees the opcode. Publish it after the address and ack.
        udpOpcodes += opcode
    }

    // MSG_GAMEPAD_DATA inner: the 4-byte header, ctrlIdx, then the XUSB report, which opens with
    // wButtons (u16 little-endian).
    private fun buttonsOf(inner: ByteArray): Int {
        val low = inner[GAMEPAD_BUTTONS_END - 2].toInt() and 0xFF
        val high = inner[GAMEPAD_BUTTONS_END - 1].toInt() and 0xFF
        return low or (high shl 8)
    }

    /**
     * The real satellite's inner-dispatch guard for MSG_MIC_AUDIO, byte for
     * byte: msgLen must cover the 3-byte header plus at least one Opus byte (a
     * 1-byte DTX packet is legal, an empty one is not), the declared length must
     * match what actually arrived, and seq is big-endian.
     */
    private fun acceptMicAudio(inner: ByteArray) {
        val declared = ((inner[2].toInt() and 0xFF) shl 8) or (inner[3].toInt() and 0xFF)
        val payload = inner.copyOfRange(4, inner.size)
        if (declared != payload.size) {
            micAudioViolations += "msgLen $declared but ${payload.size} bytes of payload"
            return
        }
        if (payload.size < AUDIO_HEADER_BYTES + 1) {
            micAudioViolations += "frame of ${payload.size} bytes carries no Opus packet"
            return
        }
        micAudioFrames +=
            MicAudioFrame(
                ctrlIdx = payload[0].toInt() and 0xFF,
                seq = ((payload[1].toInt() and 0xFF) shl 8) or (payload[2].toInt() and 0xFF),
                opus = payload.copyOfRange(AUDIO_HEADER_BYTES, payload.size),
            )
    }

    private fun sendHeartbeatAck() {
        val ackEpoch = ackEpochOverride ?: epoch
        val live = lastControllers
        val active = live.length()
        var bitmap = 0
        for (i in 0 until live.length()) {
            bitmap = bitmap or (1 shl live.getJSONObject(i).optInt("ctrlIdx"))
        }
        val payload =
            ByteBuffer
                .allocate(6)
                .put(1)
                .put(active.toByte())
                .putShort(ackEpoch.toShort())
                .putShort(bitmap.toShort())
                .array()
        sendDown(OP_HEARTBEAT_ACK, payload)
    }

    // The test and the heartbeat worker share one outgoing sequence for this session.
    @Synchronized
    private fun sendDown(
        opcode: Int,
        payload: ByteArray,
    ) {
        val key = sessionKey ?: return
        val tokenHex = lastTokenHex ?: return
        val address = lastClientAddress ?: return
        downCounter += 1
        val token = hexToBytes(tokenHex)
        val inner =
            ByteBuffer
                .allocate(4 + payload.size)
                .putShort(opcode.toShort())
                .putShort(payload.size.toShort())
                .put(payload)
                .array()
        val nonce =
            ByteBuffer
                .allocate(12)
                .put(0x01)
                .put(ByteArray(7))
                .putInt(downCounter)
                .array()
        val cipher = chaCha()
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
        cipher.updateAAD(token)
        val sealed = cipher.doFinal(inner)
        val datagram =
            ByteBuffer
                .allocate(8 + sealed.size)
                .put(token)
                .putInt(downCounter)
                .put(sealed)
                .array()
        udp.send(DatagramPacket(datagram, datagram.size, address))
    }

    private fun chaCha(): Cipher =
        runCatching { Cipher.getInstance("ChaCha20/Poly1305/NoPadding") }
            .getOrElse { Cipher.getInstance("ChaCha20-Poly1305") }

    private companion object {
        const val PROTOCOL_VERSION = DISH_PROTOCOL_CURRENT
        const val PROTOCOL_VERSION_MIN = DISH_PROTOCOL_MIN

        const val DISCOVERY_PORT = 9879
        const val BEACON_INTERVAL_MS = 2_000L

        const val OP_GAMEPAD = 0x0001
        const val GAMEPAD_BUTTONS_END = 7
        const val OP_HEARTBEAT = 0x0002
        const val OP_HEARTBEAT_ACK = 0x0003
        const val OP_TOUCHPAD = 0x000C
        const val OP_MIC_AUDIO = 0x0012
        const val OP_SPEAKER_AUDIO = 0x0013
        const val OP_MIC_LED = 0x0014

        // ctrlIdx(1) + seq(u16 BE) ahead of the Opus bytes, both directions.
        const val AUDIO_HEADER_BYTES = 3

        const val CATALOG_ETAG = "\"1.7.0+en\""

        const val PAIR_PATH = "/api/pair"
        const val PAIR_STATUS_PATH = "/api/pair/status"
        const val CONNECTIONS_PATH = "/api/connections"
        const val CONNECTION_PREFIX = "/api/connections/"

        val UNAUTHORIZED = "401 Unauthorized" to """{"error":"unauthorized","code":"BAD_PROOF"}"""
        val NOT_FOUND = "404 Not Found" to """{"error":"unknown route"}"""

        val CAPABILITIES_JSON =
            """
            {"protocolVersion":$PROTOCOL_VERSION,"serverVersion":"1.6.0","maxControllers":16,
             "backend":{"id":"fake","supported":true,"available":true,"errorCode":null},
             "backends":[{"id":"fake","supported":true,"available":true,"errorCode":null,"audio":true}],
             "motion":{"available":true},
             "host":{"catalog":{"supported":true},
                     "mouseControl":{"supported":true,"available":true},
                     "keyboardControl":{"supported":false},
                     "rumble":{"supported":true,"available":true}}}
            """.trimIndent()

        val CAPABILITIES_WITH_SCREEN_JSON =
            """
            {"protocolVersion":$PROTOCOL_VERSION,"serverVersion":"2.6.0","maxControllers":16,
             "backend":{"id":"fake","supported":true,"available":true,"errorCode":null},
             "backends":[{"id":"fake","supported":true,"available":true,"errorCode":null,"audio":true}],
             "motion":{"available":true},
             "host":{"catalog":{"supported":true},
                     "mouseControl":{"supported":true,"available":true},
                     "keyboardControl":{"supported":false},
                     "rumble":{"supported":true,"available":true},
                     "screen":{"supported":true,"available":true},
                     "sound":{"supported":true,"available":true}}}
            """.trimIndent()

        val CATALOG_JSON =
            """
            {"locale":"en","protocolVersion":$PROTOCOL_VERSION,"serverVersion":"1.6.0","catalogVersion":2,
             "controllerTypes":[
               {"id":0,"slug":"xbox360","name":"Xbox 360 Controller","shortName":"Xbox",
                "description":"Best compatibility.",
                "image":{"href":"/api/catalog/images/xbox360","etag":"\"1.6.0\""},
                "features":{"rumble":{"supported":true},"analogTriggers":{"supported":true},
                            "motion":{"supported":false},"lightbar":{"supported":false},
                            "touchpad":{"supported":false},
                            "triggerEffects":{"supported":false},"playerLeds":{"supported":false}}},
               {"id":1,"slug":"ds4","name":"DualShock 4","shortName":"PlayStation",
                "description":"Motion, touchpad and light bar.",
                "image":{"href":"/api/catalog/images/ds4","etag":"\"1.6.0\""},
                "features":{"rumble":{"supported":true},"analogTriggers":{"supported":true},
                            "motion":{"supported":true},"lightbar":{"supported":true},
                            "touchpad":{"supported":true,"modes":["ds4"]},
                            "triggerEffects":{"supported":false},"playerLeds":{"supported":false}}},
               {"id":2,"slug":"dualsense","name":"DualSense Wireless Controller","shortName":"DualSense",
                "description":"Motion, touchpad, light bar and haptics.",
                "image":{"href":"/api/catalog/images/dualsense","etag":"\"1.7.0\""},
                "features":{"rumble":{"supported":true},"analogTriggers":{"supported":true},
                            "motion":{"supported":true},"lightbar":{"supported":true},
                            "touchpad":{"supported":true,"modes":["ds4"]},
                            "triggerEffects":{"supported":true},"playerLeds":{"supported":true},
                            "mic":{"supported":true},"speaker":{"supported":true}}},
               {"id":3,"slug":"switchpro","name":"Switch Pro Controller","shortName":"Switch Pro",
                "description":"Motion and rumble.",
                "image":{"href":"/api/catalog/images/switchpro","etag":"\"1.7.0\""},
                "features":{"rumble":{"supported":true},"analogTriggers":{"supported":false},
                            "motion":{"supported":true},"lightbar":{"supported":false},
                            "touchpad":{"supported":false},
                            "triggerEffects":{"supported":false},"playerLeds":{"supported":true}}}],
             "hostFeatures":{"mouseControl":{"supported":true,"modes":["off","ds4","mouse"]},
                             "keyboardControl":{"supported":false},
                             "rumble":{"supported":true}}}
            """.trimIndent()
    }
}

// Numbers every fake this process starts, so no two share a machineId.
private val INSTANCES = AtomicInteger(0)
private const val HTTPS_BACKLOG = 50

private fun randomHex(bytes: Int): String {
    val raw = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
    return bytesToHex(raw)
}
