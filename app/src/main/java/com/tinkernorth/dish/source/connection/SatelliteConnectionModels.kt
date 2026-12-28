// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.SessionResponse
import com.tinkernorth.dish.core.net.ControllerDescriptor
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.TOKEN_BYTES
import com.tinkernorth.dish.core.net.deriveSessionKey
import com.tinkernorth.dish.core.net.hexToBytes
import com.tinkernorth.dish.core.net.isValidSessionSaltSize
import com.tinkernorth.dish.source.store.DeviceNameStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.UUID

// USER_INITIATED surfaces failures; the silent intents rely on the row chip for feedback.
enum class ConnectIntent { USER_INITIATED, AUTO_RECONNECT, RETRY_AFTER_DEATH }

sealed interface ManualSatelliteConnectResult {
    data class Connected(
        val connectionId: String,
    ) : ManualSatelliteConnectResult

    data class PairingRequired(
        val server: DiscoveredServer,
    ) : ManualSatelliteConnectResult

    data class Failed(
        val error: ConnectionError,
    ) : ManualSatelliteConnectResult
}

sealed class ConnectionEvent {
    data class PairingRequired(
        val server: DiscoveredServer,
    ) : ConnectionEvent()

    data class Error(
        val error: ConnectionError,
    ) : ConnectionEvent()
}

internal data class LateSlotConverge(
    val resyncs: List<Int>,
    val deletes: List<Int>,
)

internal fun lateSlotConverge(
    sent: List<ControllerDescriptor>,
    desired: List<ControllerDescriptor>,
): LateSlotConverge {
    val sentByIdx = sent.associateBy { it.ctrlIdx }
    val desiredIdx = desired.mapTo(mutableSetOf()) { it.ctrlIdx }
    return LateSlotConverge(
        resyncs = desired.filter { sentByIdx[it.ctrlIdx] != it }.map { it.ctrlIdx },
        deletes = sent.map { it.ctrlIdx }.filter { it !in desiredIdx },
    )
}

// How a diagnostics request for one satellite went: never asked for want of a live session or
// of the pairing key to prove with, or asked and answered as the transport saw it.
sealed interface DiagnosticsAnswer {
    data object NotLive : DiagnosticsAnswer

    data object NoKey : DiagnosticsAnswer

    data class Asked(
        val reply: HttpReply,
    ) : DiagnosticsAnswer
}

// A round trip that failed reads as no reply. A caller cancelled meanwhile stops here instead:
// runCatching alone would hand it a null to act on as though the satellite had not answered.
internal suspend inline fun <T> replyOrNull(call: () -> T): T? {
    val reply = runCatching(call).getOrNull()
    currentCoroutineContext().ensureActive()
    return reply
}

// Token + salt are server-supplied: malformed values must degrade like a
// refused connect, not crash the coroutine. Per-session key derivation
// keeps the pairing key off the UDP path; null means no wire came up.
internal fun ControllerRepository.openWire(
    server: DiscoveredServer,
    pairingKey: ByteArray,
    tokenHex: String,
    saltHex: String,
    negotiated: Int,
): Int? {
    val token = runCatching { hexToBytes(tokenHex) }.getOrNull()
    val salt = runCatching { hexToBytes(saltHex) }.getOrNull()
    val tokenIsWhole = token != null && token.size == TOKEN_BYTES
    val saltIsWhole = salt != null && isValidSessionSaltSize(salt.size)
    if (!tokenIsWhole || !saltIsWhole) return null
    val sessionKey = deriveSessionKey(pairingKey, salt, token)
    val handle = openSocket(server.ip, server.udpPort)
    if (handle < 0) return null
    setConnectionParams(handle, token, sessionKey, negotiated)
    return handle
}

internal fun unreachableMessage(reply: HttpReply?): ConnectionError =
    if (reply?.pinMismatch == true) ConnectionError.IdentityChanged else ConnectionError.ServerUnreachable

internal fun rejectsOurCredentials(code: String?): Boolean =
    code == SessionResponse.CODE_NOT_PAIRED || code == SessionResponse.CODE_BAD_PROOF

/**
 * The session a live connection's callbacks and converge steps speak for: the generation it was
 * adopted under, the server connection id, and its native socket handle. A fresh PUT keeps the
 * generation and server id while rotating token/key; the monotonically assigned handle separates
 * callbacks from the old UDP session from the replacement.
 */
internal class SessionTicket(
    val generation: Int,
    val connectionId: String,
    val handle: Int,
)

// Pairing key + proof for an authenticated REST call; null when the key
// is absent or undecodable (both mean: re-pair).
internal class SatelliteCredentials(
    val pairingKey: ByteArray,
    val proof: String,
)

// Tears a live session down for a fresh session PUT (reconcile, rekey): the PUT rotates token and key.
internal fun SatelliteConnection.restartForFreshPut(requiresLiveSession: Boolean): Boolean {
    if (requiresLiveSession && state.value != SatelliteSessionState.Live) return false
    markDisconnected()
    markConnecting()
    return true
}

// Live heartbeat-ack occupancy snapshot for one satellite session.
data class SatelliteLiveOccupancy(
    val totalActiveControllers: Int,
    val activeBitmap: Int,
    val vigemAvailable: Boolean?,
    val pointerRefused: Boolean,
)

// Transient & persistent link diagnostics per satellite id surfaced on PC cards (P11, P14, P16, P24, P26, P29).
data class SatelliteLinkDiagnostics(
    val retryAtMs: Long? = null,
    val closeReason: Int? = null,
    val busy503: Boolean = false,
    val identityChanged: Boolean = false,
    val awaitingApproval: Boolean = false,
)

internal fun SatelliteConnectionManager.resolveServerById(connectionId: String): DiscoveredServer? =
    remembered().firstOrNull { it.id == connectionId }?.toDiscovered()
        ?: discoveredServers.value.firstOrNull { satelliteConnectionIdFor(it) == connectionId }
        ?: connections.value[connectionId]?.server?.value

// Lazy per-install satellite client identity (device id persisted once, editable display name).
internal class SatelliteDeviceIdentity(
    private val context: Context,
    private val deviceNameStore: DeviceNameStore? = null,
) {
    val deviceId: String by lazy { loadOrCreateDeviceId() }
    val deviceName: String
        get() = deviceNameStore?.currentName() ?: (Build.MODEL ?: DeviceNameStore.DEFAULT_FALLBACK)

    private fun loadOrCreateDeviceId(): String {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return p.getString(KEY_DEVICE_ID, null) ?: UUID
            .randomUUID()
            .toString()
            .replace("-", "")
            .also { p.edit { putString(KEY_DEVICE_ID, it) } }
    }

    private companion object {
        const val PREFS_NAME = "satellite"
        const val KEY_DEVICE_ID = "deviceId"
    }
}

// Stop: the user's disconnect of every satellite the manager holds, whatever its state. One idle
// after its link died is waiting out the backoff of a silent retry, and would come back by itself.
fun SatelliteConnectionManager.disconnectAll() = connections.value.keys.forEach(::disconnect)

private const val DISTINCT_PIN_ATTEMPTS = 16

/**
 * Generates a fresh 4-digit pairing PIN distinct from [previousPin] so retrying Path B approval
 * always presents a new code to confirm on the PC.
 */
internal fun nextDistinctPairingPin(
    previousPin: String,
    generator: () -> String = ::generatePin,
): String {
    repeat(DISTINCT_PIN_ATTEMPTS) {
        val candidate = generator()
        if (candidate != previousPin) return candidate
    }
    val numeric = previousPin.toIntOrNull() ?: 0
    return ((numeric + 1) % 10_000).toString().padStart(4, '0')
}
