// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.CoreLogSink
import com.tinkernorth.dish.core.model.NoOpCoreLogSink
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLConnection
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager

// One HTTP exchange's outcome. Public (unlike the client itself) because the
// gateway surfaces it to callers that need status/ETag: the catalog's 304
// revalidation can't ride a body-only return.
data class HttpReply(
    val status: Int,
    val body: String,
    val etag: String?,
    val pinMismatch: Boolean = false,
    // The connect or the read ran past its timeout: the host may be there but slow.
    val timedOut: Boolean = false,
) {
    val notModified: Boolean get() = status == HttpURLConnection.HTTP_NOT_MODIFIED

    val unreachable: Boolean get() = status == 0 || body.isBlank()
}

data class BinaryHttpReply(
    val status: Int,
    val bytes: ByteArray,
    val etag: String?,
    val contentType: String? = null,
    val pinMismatch: Boolean = false,
    val timedOut: Boolean = false,
) {
    val ok: Boolean get() = status in HttpURLConnection.HTTP_OK until HttpURLConnection.HTTP_MULT_CHOICE
    val notModified: Boolean get() = status == HttpURLConnection.HTTP_NOT_MODIFIED

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BinaryHttpReply) return false
        return status == other.status &&
            bytes.contentEquals(other.bytes) &&
            etag == other.etag &&
            contentType == other.contentType &&
            pinMismatch == other.pinMismatch &&
            timedOut == other.timedOut
    }

    override fun hashCode(): Int {
        var result = status
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + (etag?.hashCode() ?: 0)
        result = 31 * result + (contentType?.hashCode() ?: 0)
        result = 31 * result + pinMismatch.hashCode()
        return 31 * result + timedOut.hashCode()
    }
}

// What one request adds to the defaults: extra headers, a shorter timeout for a request a person
// is waiting on, and what its handshake trusts when the satellite holds no pin.
data class RequestOptions(
    val headers: Map<String, String> = emptyMap(),
    val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    // True when timeoutMs is the whole exchange's budget, connect and read together, rather than
    // the allowance each of the two gets on its own.
    val singleDeadline: Boolean = false,
    // Only pairing pins a satellite a Forget dropped the pin of: everything else trusts the
    // certificate it had then, so the Forget's own unpair, a session released on the way out and
    // a read already on its way reach that computer and no other, and pin nothing.
    val unpinned: Unpinned = Unpinned.LAST_PIN,
    val pinPolicy: PinPolicy = PinPolicy.Standard(unpinned),
)

// One budget for a whole exchange. The connection's own timeouts each bound one wait, every read of a slow
// answer anew, and Android ignores one set after it has connected, so they never add up to a budget. What
// is not over at the deadline is closed, whatever it is waiting for.
internal class RequestDeadline(
    val totalMs: Int,
    private val conn: HttpURLConnection,
) : Runnable,
    AutoCloseable {
    private val over = CountDownLatch(1)

    @Volatile
    var passed = false
        private set

    override fun run() {
        if (!over.await(totalMs.toLong(), TimeUnit.MILLISECONDS)) hangUp()
    }

    fun hangUp() {
        passed = true
        conn.disconnect()
    }

    override fun close() = over.countDown()
}

private fun watchOnAThread(deadline: RequestDeadline) = Thread(deadline, "dish-request-deadline").apply { isDaemon = true }.start()

private const val DEFAULT_TIMEOUT_MS = 5_000

// Satellite presents a self-signed cert on a LAN IP (no CA to validate against), so the
// handshake is validated by trust-on-first-use cert PINNING ([TofuTrustManager]): the first
// contact pins, every later one must match. TRADEOFF: pairing's FIRST contact has no prior
// pin, so that one handshake is unauthenticated (an attacker already on-path at pairing time
// can still impersonate). UDP gamepad channel has its own ChaCha20-Poly1305 auth.
// All methods BLOCK. Call from Dispatchers.IO.
@Singleton
class SatelliteHttpClient
    internal constructor(
        private val pins: HostPinStore,
        private val log: CoreLogSink,
        private val watch: (RequestDeadline) -> Unit,
        private val dial: (URL) -> URLConnection,
    ) {
        @Inject
        constructor(pins: HostPinStore, log: CoreLogSink) : this(pins, log, ::watchOnAThread, ::openDirectLanConnection)

        constructor(pins: HostPinStore) : this(pins, NoOpCoreLogSink())

        @Volatile private var defaultClientFormFactor: String? = null

        @Volatile private var defaultClientPlatform: String? = null

        fun setClientIdentity(
            formFactor: String?,
            platform: String?,
        ) {
            defaultClientFormFactor = formFactor
            defaultClientPlatform = platform
        }

        // One context per request: the trust manager is bound to the address it pins for.
        private fun socketFactoryOver(trust: TofuTrustManager): SSLSocketFactory =
            directLanSslSocketFactory(
                SSLContext
                    .getInstance(TLS_CONTEXT)
                    .apply { init(null, arrayOf<TrustManager>(trust), SecureRandom()) }
                    .socketFactory,
            )

        // The cert names no host the URL stack could match (a self-signed cert for a LAN IP), so the
        // platform verifier is replaced by the one check that means something here: the negotiated
        // session carries the certificate the handshake's own trust manager accepted.
        private fun sessionVerifierOver(trust: TofuTrustManager): HostnameVerifier =
            HostnameVerifier { _: String?, session: SSLSession? -> trust.accepted(session) }

        // PUT /api/connections: the declarative session upsert.
        fun putSession(
            ip: String,
            port: Int,
            deviceId: String,
            deviceName: String,
            hmacProof: String,
            descriptorsJson: String,
            requestMouseControl: Boolean,
            protocolVersion: Int,
            requestScreen: Boolean = false,
        ): HttpReply =
            request(
                method = "PUT",
                ip = ip,
                port = port,
                path = "/api/connections",
                deviceId = deviceId,
                hmacProof = hmacProof,
                body =
                    sessionPutBody(
                        deviceId = deviceId,
                        deviceName = deviceName,
                        protocolVersion = protocolVersion,
                        descriptorsJson = descriptorsJson,
                        requestMouseControl = requestMouseControl,
                        requestScreen = requestScreen,
                        clientFormFactor = defaultClientFormFactor,
                        clientPlatform = defaultClientPlatform,
                    ),
            )

        // GET /api/connections/{id}: the reconcile endpoint (applied state + epoch).
        fun getSession(
            ip: String,
            port: Int,
            connectionId: String,
            deviceId: String,
            hmacProof: String,
        ): HttpReply =
            request(
                method = "GET",
                ip = ip,
                port = port,
                path = "/api/connections/$connectionId",
                deviceId = deviceId,
                hmacProof = hmacProof,
                body = null,
            )

        // PUT /api/connections/{id}/controllers/{idx}: single-slot descriptor
        // upsert. Converges type/caps/touchpadMode without touching the session
        // (no token rotation), so toggles never churn the UDP channel.
        fun putController(
            ip: String,
            port: Int,
            connectionId: String,
            ctrlIdx: Int,
            deviceId: String,
            hmacProof: String,
            descriptorJson: String,
        ): HttpReply =
            request(
                method = "PUT",
                ip = ip,
                port = port,
                path = "/api/connections/$connectionId/controllers/$ctrlIdx",
                deviceId = deviceId,
                hmacProof = hmacProof,
                body = descriptorJson,
            )

        // DELETE .../controllers/{idx}: removes the SLOT only; the session lives on.
        fun deleteController(
            ip: String,
            port: Int,
            connectionId: String,
            ctrlIdx: Int,
            deviceId: String,
            hmacProof: String,
        ): HttpReply =
            request(
                method = "DELETE",
                ip = ip,
                port = port,
                path = "/api/connections/$connectionId/controllers/$ctrlIdx",
                deviceId = deviceId,
                hmacProof = hmacProof,
                body = null,
            )

        fun disconnect(
            ip: String,
            port: Int,
            connectionId: String,
            deviceId: String,
            hmacProof: String,
        ): HttpReply =
            request(
                method = "DELETE",
                ip = ip,
                port = port,
                path = "/api/connections/$connectionId",
                deviceId = deviceId,
                hmacProof = hmacProof,
                body = disconnectBody(deviceId),
            )

        // DELETE /api/pair: self-unpair (forget on the dish also forgets us on
        // the satellite, closing any live session server-side).
        fun unpair(
            ip: String,
            port: Int,
            deviceId: String,
            hmacProof: String,
        ): HttpReply =
            request(
                method = "DELETE",
                ip = ip,
                port = port,
                path = "/api/pair",
                deviceId = deviceId,
                hmacProof = hmacProof,
                body = null,
            )

        // GET /api/catalog: localized controller-type catalog. Unauthenticated by
        // design (the picker renders before pairing). `acceptLanguage` is the
        // device locale chain; ETag revalidation rides If-None-Match (304 → empty
        // body, caller serves its cache).
        fun getCatalog(
            ip: String,
            port: Int,
            acceptLanguage: String,
            etag: String?,
        ): HttpReply =
            requestWithMeta(
                method = "GET",
                ip = ip,
                port = port,
                path = "/api/catalog",
                deviceId = null,
                hmacProof = null,
                body = null,
                options = RequestOptions(headers = catalogHeaders(acceptLanguage, etag)),
            )

        // GET /api/server/capabilities: live host state. Unauthenticated like the catalog
        // (read before pairing); not ETag'd because it is dynamic, so fetched fresh each probe.
        fun getServerCapabilities(
            ip: String,
            port: Int,
        ): HttpReply =
            requestWithMeta(
                method = "GET",
                ip = ip,
                port = port,
                path = "/api/server/capabilities",
                deviceId = null,
                hmacProof = null,
                body = null,
            )

        // Read-only address-edit probe for GET /api/server/capabilities: verifies [expectedPin]
        // when provided and NEVER writes to [SatellitePinRepository] or `DroppedPins`.
        fun probeServerCapabilities(
            ip: String,
            port: Int,
            expectedPin: String? = null,
        ): HttpReply =
            requestWithMeta(
                method = "GET",
                ip = ip,
                port = port,
                path = "/api/server/capabilities",
                deviceId = null,
                hmacProof = null,
                body = null,
                options = RequestOptions(pinPolicy = PinPolicy.ReadOnlyProbe(expectedPin)),
            )

        // Read-only address-edit probe for GET /api/catalog: verifies [expectedPin] when provided
        // and NEVER writes to [SatellitePinRepository] or `DroppedPins`.
        fun probeCatalog(
            ip: String,
            port: Int,
            acceptLanguage: String,
            etag: String? = null,
            expectedPin: String? = null,
        ): HttpReply =
            requestWithMeta(
                method = "GET",
                ip = ip,
                port = port,
                path = "/api/catalog",
                deviceId = null,
                hmacProof = null,
                body = null,
                options =
                    RequestOptions(
                        headers = catalogHeaders(acceptLanguage, etag),
                        pinPolicy = PinPolicy.ReadOnlyProbe(expectedPin),
                    ),
            )

        // GET /api/connections/{id}/diagnostics (Satellite 2.3.0): this connection's snapshot, asked
        // for while a support report is prepared and given up on after timeoutMs.
        fun getConnectionDiagnostics(
            ip: String,
            port: Int,
            connectionId: String,
            deviceId: String,
            hmacProof: String,
            timeoutMs: Int,
        ): HttpReply =
            requestWithMeta(
                method = "GET",
                ip = ip,
                port = port,
                path = "/api/connections/$connectionId/diagnostics",
                deviceId = deviceId,
                hmacProof = hmacProof,
                body = null,
                options = RequestOptions(timeoutMs = timeoutMs, singleDeadline = true),
            )

        // The /api/screen routes. The host localizes the names of its apps by Accept-Language.
        fun screen(
            ip: String,
            port: Int,
            route: ScreenRoute,
            deviceId: String,
            hmacProof: String,
            acceptLanguage: String,
            body: String?,
            etag: String? = null,
        ): HttpReply {
            val headers =
                buildMap {
                    put(HEADER_ACCEPT_LANGUAGE, acceptLanguage)
                    if (!etag.isNullOrBlank()) put(HEADER_IF_NONE_MATCH, etag)
                }
            return requestWithMeta(
                method = route.method,
                ip = ip,
                port = port,
                path = route.path,
                deviceId = deviceId,
                hmacProof = hmacProof,
                body = body,
                options = RequestOptions(headers = headers, timeoutMs = route.timeoutMs),
            )
        }

        // Binary /api/screen routes (e.g., GET /api/screen/apps/{id}/art?variant=cover) with ETag
        // revalidation and a hard byte cap so untrusted payloads cannot exhaust heap.
        fun screenBytes(
            ip: String,
            port: Int,
            route: ScreenRoute,
            deviceId: String,
            hmacProof: String,
            acceptLanguage: String,
            etag: String? = null,
            maxBytes: Int = MAX_BINARY_BYTES,
        ): BinaryHttpReply {
            val headers =
                buildMap {
                    put(HEADER_ACCEPT_LANGUAGE, acceptLanguage)
                    if (!etag.isNullOrBlank()) put(HEADER_IF_NONE_MATCH, etag)
                }
            return requestBytesWithMeta(
                method = route.method,
                ip = ip,
                port = port,
                path = route.path,
                deviceId = deviceId,
                hmacProof = hmacProof,
                options = RequestOptions(headers = headers, timeoutMs = route.timeoutMs),
                maxBytes = maxBytes,
            )
        }

        // No X-Device-Id: /api/pair is the only client route that bypasses clientAuthorized.
        // Pairing is trust on first use: it pins the satellite at the address.
        fun pair(
            ip: String,
            port: Int,
            deviceId: String,
            deviceName: String,
            pin: String,
            clientPin: String = "",
            protocolVersion: Int = DISH_PROTOCOL_CURRENT,
        ): HttpReply =
            requestWithMeta(
                method = "POST",
                ip = ip,
                port = port,
                path = "/api/pair",
                deviceId = null,
                hmacProof = null,
                body = pairBody(deviceId, deviceName, protocolVersion, pin, clientPin),
                options = PAIRING,
            )

        // Poll for the operator's accept/deny decision on a Path-B request: part of the pairing, so it
        // pins as the pairing does.
        fun pairStatus(
            ip: String,
            port: Int,
            deviceId: String,
        ): HttpReply =
            requestWithMeta(
                method = "GET",
                ip = ip,
                port = port,
                path = pairStatusPath(deviceId),
                deviceId = null,
                hmacProof = null,
                body = null,
                options = PAIRING,
            )

        private fun request(
            method: String,
            ip: String,
            port: Int,
            path: String,
            deviceId: String?,
            hmacProof: String?,
            body: String?,
        ): HttpReply = requestWithMeta(method, ip, port, path, deviceId, hmacProof, body)

        // Never throws: transport failure surfaces as a JSON {error} body (status 0)
        // so callers' decode path stays uniform.
        private fun requestWithMeta(
            method: String,
            ip: String,
            port: Int,
            path: String,
            deviceId: String?,
            hmacProof: String?,
            body: String?,
            options: RequestOptions = RequestOptions(),
        ): HttpReply {
            val url = URL(SCHEME, ip, port, path)
            log.info(TAG, "$method $SCHEME://$ip:$port$path")
            var conn: HttpsURLConnection? = null
            var pooled = false
            val pinMismatch = PinMismatchRecorder()
            var deadline: RequestDeadline? = null
            return try {
                conn =
                    openConnection(
                        url,
                        method,
                        ip,
                        options.pinPolicy,
                        onMismatch = pinMismatch::record,
                        timeoutMs = options.timeoutMs,
                    )
                conn.applyHeaders(deviceId, hmacProof, options.headers)
                if (options.singleDeadline) deadline = RequestDeadline(options.timeoutMs, conn).also(watch)
                if (body != null) conn.writeBody(body)
                val status = conn.responseCode
                val rawBytes = readCheckedTextBody(conn, method, status)
                if (rawBytes == null) {
                    log.warn(TAG, "$method $path truncated response (declared ${conn.contentLengthLong} bytes)")
                    return HttpReply(0, requestFailedBody("truncated response"), null)
                }
                val text = rawBytes.toString(Charsets.UTF_8)
                log.info(TAG, "$method $path -> HTTP $status (${text.length} bytes)")
                // Fully drained: leave normal sockets in the keep-alive pool; never pool read-only probes.
                pooled = options.pinPolicy !is PinPolicy.ReadOnlyProbe
                HttpReply(status, text, conn.getHeaderField(HEADER_ETAG))
            } catch (e: IOException) {
                val timedOut = deadline?.passed == true || isTimeoutCause(e)
                if (timedOut) {
                    log.error(TAG, "$method $path timed out: ${e.message}")
                } else {
                    log.error(TAG, "$method $path failed: ${e.message}")
                }
                HttpReply(0, requestFailedBody(e.message), null, pinMismatch.mismatched, timedOut = timedOut)
            } finally {
                deadline?.close()
                if (!pooled) conn?.disconnect()
            }
        }

        private fun requestBytesWithMeta(
            method: String,
            ip: String,
            port: Int,
            path: String,
            deviceId: String?,
            hmacProof: String?,
            options: RequestOptions,
            maxBytes: Int,
        ): BinaryHttpReply {
            val url = URL(SCHEME, ip, port, path)
            var conn: HttpsURLConnection? = null
            var pooled = false
            val pinMismatch = PinMismatchRecorder()
            return try {
                conn =
                    openConnection(
                        url,
                        method,
                        ip,
                        options.pinPolicy,
                        onMismatch = pinMismatch::record,
                        timeoutMs = options.timeoutMs,
                    )
                conn.applyHeaders(deviceId, hmacProof, options.headers)
                val status = conn.responseCode
                val etag = conn.getHeaderField(HEADER_ETAG)
                val contentType = conn.contentType
                val outcome = readBoundedHttpResponse(conn, method, status, maxBytes)
                pooled = options.pinPolicy !is PinPolicy.ReadOnlyProbe && !outcome.aborted
                if (outcome.aborted) {
                    BinaryHttpReply(0, ByteArray(0), null, null)
                } else {
                    BinaryHttpReply(status, outcome.bytes, etag, contentType)
                }
            } catch (e: IOException) {
                val timedOut = isTimeoutCause(e)
                log.warn(TAG, "$method $path binary failed: ${e.message}")
                BinaryHttpReply(0, ByteArray(0), null, null, pinMismatch.mismatched, timedOut = timedOut)
            } finally {
                if (!pooled) conn?.disconnect()
            }
        }

        private fun readCheckedTextBody(
            conn: HttpsURLConnection,
            method: String,
            status: Int,
        ): ByteArray? {
            if (isBodylessHttpResponse(method, status)) return ByteArray(0)
            val stream = if (status in SUCCESS_STATUSES) conn.inputStream else conn.errorStream
            val rawBytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            val declaredLength = if (conn.contentEncoding == null) conn.contentLengthLong else -1L
            return if (declaredLength >= 0L && rawBytes.size.toLong() != declaredLength) null else rawBytes
        }

        private fun readBoundedHttpResponse(
            conn: HttpsURLConnection,
            method: String,
            status: Int,
            maxBytes: Int,
        ): BoundedReadOutcome {
            if (isBodylessHttpResponse(method, status)) {
                return BoundedReadOutcome(ByteArray(0), aborted = false)
            }
            val declaredLength = if (conn.contentEncoding == null) conn.contentLengthLong else -1L
            if (declaredLength > maxBytes.toLong()) {
                return BoundedReadOutcome(ByteArray(0), aborted = true)
            }
            val stream = if (status in SUCCESS_STATUSES) conn.inputStream else conn.errorStream
            val bytes = if (stream != null) stream.use { readBoundedBytes(it, maxBytes) } else ByteArray(0)
            val truncated = bytes == null || (declaredLength >= 0L && bytes.size.toLong() != declaredLength)
            return if (truncated) {
                BoundedReadOutcome(ByteArray(0), aborted = true)
            } else {
                BoundedReadOutcome(bytes, aborted = false)
            }
        }

        private class BoundedReadOutcome(
            val bytes: ByteArray,
            val aborted: Boolean,
        )

        private class PinMismatchRecorder {
            var mismatched: Boolean = false
                private set

            fun record() {
                mismatched = true
            }
        }

        // The pin is filed under the address the request goes to: on a LAN with no CA, the
        // certificate vouches for the computer at that address, and the address is what a Forget
        // drops and an address change moves.
        internal fun openConnection(
            url: URL,
            method: String,
            address: String,
            unpinned: Unpinned,
            onMismatch: () -> Unit,
            timeoutMs: Int = READ_TIMEOUT_MS,
        ): HttpsURLConnection =
            openConnection(
                url = url,
                method = method,
                address = address,
                pinPolicy = PinPolicy.Standard(unpinned),
                onMismatch = onMismatch,
                timeoutMs = timeoutMs,
            )

        internal fun openConnection(
            url: URL,
            method: String,
            address: String,
            pinPolicy: PinPolicy,
            onMismatch: () -> Unit,
            timeoutMs: Int = READ_TIMEOUT_MS,
        ): HttpsURLConnection {
            val trust = TofuTrustManager(address, pins, pinPolicy, onMismatch, log)
            return (dial(url) as HttpsURLConnection).apply {
                sslSocketFactory = socketFactoryOver(trust)
                hostnameVerifier = sessionVerifierOver(trust)
                requestMethod = method
                connectTimeout = minOf(CONNECT_TIMEOUT_MS, timeoutMs)
                readTimeout = timeoutMs
                setRequestProperty(HEADER_CONTENT_TYPE, MIME_JSON)
            }
        }

        private fun HttpsURLConnection.applyHeaders(
            deviceId: String?,
            hmacProof: String?,
            extraHeaders: Map<String, String>,
        ) {
            if (deviceId != null) setRequestProperty(HEADER_DEVICE_ID, deviceId)
            if (hmacProof != null) setRequestProperty(HEADER_HMAC_PROOF, hmacProof)
            for ((k, v) in extraHeaders) setRequestProperty(k, v)
        }

        private fun HttpsURLConnection.writeBody(body: String) {
            doOutput = true
            outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }

        private companion object {
            const val TAG = "SatelliteHttpClient"
            val PAIRING = RequestOptions(unpinned = Unpinned.FIRST_USE)
            const val SCHEME = "https"
            const val TLS_CONTEXT = "TLS"
            const val CONNECT_TIMEOUT_MS = DEFAULT_TIMEOUT_MS
            const val READ_TIMEOUT_MS = DEFAULT_TIMEOUT_MS
            const val MAX_BINARY_BYTES = 4 * 1024 * 1024

            // The 2xx class: a body on the input stream; anything else has an error stream.
            val SUCCESS_STATUSES = HttpURLConnection.HTTP_OK until HttpURLConnection.HTTP_MULT_CHOICE
        }
    }

private const val BINARY_COPY_BUFFER = 16 * 1024

private fun isBodylessHttpResponse(
    method: String,
    status: Int,
): Boolean =
    status == HttpURLConnection.HTTP_NOT_MODIFIED ||
        status == HttpURLConnection.HTTP_NO_CONTENT ||
        method == "HEAD"

internal fun readBoundedBytes(
    input: java.io.InputStream,
    maxBytes: Int,
): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(BINARY_COPY_BUFFER)
    var total = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > maxBytes.toLong()) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

internal fun isTimeoutCause(error: Throwable): Boolean {
    var current: Throwable? = error
    while (current != null) {
        if (current is SocketTimeoutException) return true
        current = current.cause
    }
    return false
}
