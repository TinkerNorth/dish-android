// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.content.Context
import androidx.core.content.edit
import com.tinkernorth.dish.core.net.moonlight.BITS_READ_AT_ARRIVAL
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.ServerInfo
import com.tinkernorth.dish.core.net.moonlight.parseServerInfo
import com.tinkernorth.dish.core.net.moonlight.parseSessionUrl
import com.tinkernorth.dish.core.net.moonlight.parseStatus
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed class MoonlightConnectionEvent {
    /** The dish generated [pin]; the user must type it into the host's web UI. */
    data class PairingPinReady(
        val host: MoonlightHost,
        val pin: String,
    ) : MoonlightConnectionEvent()

    data class Error(
        val error: MoonlightError,
    ) : MoonlightConnectionEvent()

    /** The dish asked [host] to close the app it is running; the host does not say whether it will. */
    data class AppCloseRequested(
        val host: MoonlightHost,
    ) : MoonlightConnectionEvent()

    data class Paired(
        val host: MoonlightHost,
    ) : MoonlightConnectionEvent()

    /**
     * Pairing ran and did not end in trust. [reason] names WHICH step gave up:
     * six different things fail this flow and they used to arrive as one
     * indistinguishable event, so a host that was unplugged mid-pairing told the
     * user to check they had typed the code into the right host.
     */
    data class PairingFailed(
        val host: MoonlightHost,
        val reason: String,
    ) : MoonlightConnectionEvent()

    /**
     * The host refused to start an app because one is already running. When
     * [resumable] the dish can take that session over; when it is not, the app
     * belongs to somebody else and the only way forward is to quit it (see
     * [MoonlightConnectionManager.quitHostApp]).
     */
    data class AppAlreadyRunning(
        val host: MoonlightHost,
        val resumable: Boolean,
    ) : MoonlightConnectionEvent()

    /** The host said it would hand its session back and then would not. */
    data class RejoinRefused(
        val host: MoonlightHost,
    ) : MoonlightConnectionEvent()

    /** The host refused for a reason of its own; [message] is its own wording. */
    data class LaunchRefused(
        val host: MoonlightHost,
        val message: String,
    ) : MoonlightConnectionEvent()

    /** The app started and the stream did not come up, so it has been cancelled again. */
    data class SetupFailed(
        val host: MoonlightHost,
    ) : MoonlightConnectionEvent()

    /** The host already carries the four controllers a session can hold. */
    data class HostFull(
        val host: MoonlightHost,
    ) : MoonlightConnectionEvent()

    /** The host answered under a different uniqueid, so the old pairing is dead. */
    data class HostReplaced(
        val host: MoonlightHost,
    ) : MoonlightConnectionEvent()

    /** The host ended the session; nothing is recoverable without starting a new one. */
    data class EndedByHost(
        val host: MoonlightHost,
    ) : MoonlightConnectionEvent()
}

/** Why a Moonlight request failed, as a kind the UI words in the user's language. */
sealed interface MoonlightError {
    data class NoHostAnswered(
        val address: String,
        val httpPort: Int,
    ) : MoonlightError

    data class AddressAlreadyInUse(
        val address: String,
        val httpPort: Int,
    ) : MoonlightError

    data class NoAppsAvailable(
        val hostName: String,
    ) : MoonlightError

    /** The picked app is no longer on the host's list, so nothing was launched. */
    data class AppRemoved(
        val hostName: String,
        val appName: String,
    ) : MoonlightError
}

sealed interface MoonlightManualAddResult {
    data class Added(
        val host: MoonlightHost,
        val alreadyPaired: Boolean,
    ) : MoonlightManualAddResult

    data class Failed(
        val error: MoonlightError,
    ) : MoonlightManualAddResult
}

/** What a host's session must do next, pulled out of the converge for testability. */
internal enum class MoonlightConverge { OPEN, ANNOUNCE, WAIT, RELEASE, CANCEL }

/**
 * The reference count, as one rule. The first pad on a host opens the stream, later
 * pads only announce themselves on the one already up, a launch in flight is left
 * alone, and losing the last pad releases the host, closing the app it started only
 * when a session actually came up.
 */
internal fun moonlightConverge(
    state: MoonlightSessionState,
    wantedPads: Int,
): MoonlightConverge =
    when {
        wantedPads == 0 && state == MoonlightSessionState.Live -> MoonlightConverge.CANCEL
        wantedPads == 0 -> MoonlightConverge.RELEASE
        state == MoonlightSessionState.Live -> MoonlightConverge.ANNOUNCE
        state == MoonlightSessionState.Launching -> MoonlightConverge.WAIT
        else -> MoonlightConverge.OPEN
    }

/** What converging one requested pad does with the pad its slot already holds on the session. */
enum class PadPlacement { ACQUIRE, KEEP, REANNOUNCE }

// A held pad is re-announced only when the host would build another pad for the request: another
// type, or a change in a bit it reads at arrival. A replug unplugs the pad in the game, so a
// change in bits the host never reads keeps the pad as it is (and as the dashboard shows it).
internal fun padPlacement(
    held: MoonlightPad?,
    wanted: MoonlightPadRequest,
): PadPlacement =
    when {
        held == null -> PadPlacement.ACQUIRE
        held.emulatedType != wanted.emulatedType -> PadPlacement.REANNOUNCE
        (held.capabilities xor wanted.capabilities) and BITS_READ_AT_ARRIVAL != 0 -> PadPlacement.REANNOUNCE
        else -> PadPlacement.KEEP
    }

/** One binding's claim on a host session: which slot, and what pad to announce for it. */
data class MoonlightPadRequest(
    val slotId: String,
    val emulatedType: Int,
    val capabilities: Int,
    val supportedButtons: Int,
)

// What a host says about itself in a /serverinfo reply, when it answered one.
internal fun serverInfoIn(reply: MoonlightHttpGateway.Reply): ServerInfo? = reply.takeIf { it.ok }?.let { parseServerInfo(it.body) }

// A phase reply as the host gave it: its status line, and its own words when it had any.
internal fun hostSaid(reply: MoonlightHttpGateway.Reply): String {
    val words = parseStatus(reply.body)?.message.orEmpty()
    return if (words.isBlank()) "HTTP ${reply.status}" else "HTTP ${reply.status}: $words"
}

// A host that answers with no hostname is shown by the address that was typed, which is
// the only name the user has for it.
// The HTTP port is the one that answered. ExternalPort names the port a router forwards from outside,
// which says nothing about the one this network reaches the host on.
internal fun manualHostFrom(
    address: String,
    httpPort: Int,
    info: ServerInfo,
) = MoonlightHost(
    name = info.hostname.ifEmpty { address },
    address = address,
    httpPort = httpPort,
    httpsPort = info.httpsPort ?: MoonlightHost.DEFAULT_HTTPS_PORT,
    uniqueId = info.uniqueId,
    manual = true,
)

// A scan learns only the HTTP port, from the service it found; the HTTPS port is the one the host
// names when asked over HTTP.
internal fun MoonlightHost.withHttpsPortFrom(info: ServerInfo?): MoonlightHost = copy(httpsPort = info?.httpsPort ?: httpsPort)

// The /launch response carries <sessionUrl0>rtsp://host:port</sessionUrl0>; pull the port via DOM + URI.
internal fun parseRtspPort(xml: String): Int? {
    val url = parseSessionUrl(xml) ?: return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    return uri.port.takeIf { uri.scheme.equals("rtsp", ignoreCase = true) && it in 1..65535 }
}

// Lazy per-install Moonlight uniqueid stored once in SharedPreferences.
internal class MoonlightDeviceIdentity(
    private val context: Context,
) {
    val deviceId: String by lazy {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getString(KEY_UNIQUE_ID, null) ?: UUID
            .randomUUID()
            .toString()
            .replace("-", "")
            .take(UNIQUE_ID_LEN)
            .also { id -> prefs.edit { putString(KEY_UNIQUE_ID, id) } }
    }

    private companion object {
        const val PREFS_NAME = "moonlight"
        const val KEY_UNIQUE_ID = "uniqueid"
        const val UNIQUE_ID_LEN = 16
    }
}

// Per-host forget epochs: a probe or pairing notes the epoch it started under and writes nothing
// once it has moved, so a forget is over when it is over.
internal class MoonlightHostEpochs {
    private val epochs = ConcurrentHashMap<String, Int>()

    fun current(hostId: String): Int = epochs[hostId] ?: 0

    fun forgottenSince(
        hostId: String,
        epoch: Int,
    ): Boolean = current(hostId) != epoch

    fun bump(hostId: String) {
        epochs.merge(hostId, 1, Int::plus)
    }

    /**
     * Runs [write] unless the host was forgotten since [epoch], and says whether it did. A forget that
     * comes meanwhile erases what was written, because it erases under [alone] too.
     */
    inline fun writeUnlessForgotten(
        hostId: String,
        epoch: Int,
        write: () -> Unit,
    ): Boolean =
        alone {
            val mayWrite = !forgottenSince(hostId, epoch)
            if (mayWrite) write()
            mayWrite
        }

    /** One at a time: what is written about hosts, and what a forget erases. Nothing here waits for a host. */
    inline fun <T> alone(change: () -> T): T = synchronized(this) { change() }
}
