// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.jni

/**
 * One encrypted UDP session to a satellite: the socket, its keys, the heartbeat that keeps
 * it alive and the acks that come back, plus beacon discovery of satellites on the LAN.
 */
object SessionNative {
    init {
        System.loadLibrary("satellite")
    }

    external fun openSocket(
        ip: String,
        port: Int,
    ): Int

    external fun closeSocket(handle: Int)

    external fun setConnectionParams(
        handle: Int,
        token: ByteArray,
        key: ByteArray,
        protocolVersion: Int,
    )

    external fun startHeartbeat(handle: Int)

    external fun stopHeartbeat(handle: Int)

    external fun isConnectionAlive(handle: Int): Boolean

    // Packed enriched heartbeat ack snapshot (bit 63 = present, bit 40 = backendAvailable,
    // bits 32..39 = activeControllers, bits 16..31 = epoch, bits 0..15 = activeBitmap); 0 until one lands.
    external fun getPackedHeartbeatAck(handle: Int): Long

    // CLOSE_REASON_* from an authenticated session-close notify (0x000F); -1 = none.
    // Terminal: the session is gone server-side the moment this is non-negative.
    external fun getSessionCloseReason(handle: Int): Int

    // Send counter for the proactive re-key poll. Clamped at 0xFFFFFFFF past
    // exhaustion so it can never read below the re-PUT threshold again.
    external fun getSendCounter(handle: Int): Long

    // Protocol 5 MSG_POINTER_REFUSED state for this session (true while UIPI refusal is active).
    external fun isPointerRefused(handle: Int): Boolean

    // Protocol 6: whether this session holds the `screen` grant, and the screen epoch (u32) last
    // read. A granted session's heartbeat names the epoch, and only it is handed MSG_SCREEN_STATE.
    external fun setScreenEpoch(
        handle: Int,
        granted: Boolean,
        epoch: Long,
    )

    // Protocol 7: packed MSG_SESSION_MODE snapshot (bit 63 = present, bits 48..55 = mode,
    // bits 40..47 = reason, bits 32..39 = flags low byte, bits 0..31 = screenEpoch); 0 if none.
    external fun getPackedSessionMode(handle: Int): Long

    // Direct-USB feedback bypass gate mask (bit0=rumble, bit1=lightbar, bit2=triggers,
    // bit3=playerLeds, bit4=micLed).
    external fun setDirectFeedbackGates(mask: Int)

    // Starts the session's native receive thread, which drains acks, feedback and the close
    // notify until closeSocket stops it. A second call while it runs does nothing.
    external fun startReceive(handle: Int)

    // One session's own RTT window plus ping/ack/missed tallies; empty for an unknown handle.
    external fun sessionStatsJson(handle: Int): String

    // {"sent":{...},"received":{...}} per wire message kind (message_tally.h); "" once closed.
    external fun sessionMessageCountsJson(handle: Int): String

    // BLOCKING. Call on Dispatchers.IO. Returns JSON array of beacon objects.
    external fun discoverServers(
        discPort: Int,
        timeoutMs: Int,
    ): String

    external fun resetDiscoveryCancel()

    external fun cancelDiscovery()
}
