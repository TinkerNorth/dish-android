// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.jni

/**
 * One encrypted UDP session to a satellite: the socket, its keys, the heartbeat that keeps
 * it alive and the acks that come back.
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

    // Fills summaryOut10 = [n, min, p50, p90, p99, max, mean, pings, acks, missed] (us) and
    // optionally copies up to 32 recent RTT samples (us, oldest first) into recentOut32.
    // Returns recent count, or -1 for an unknown/closed handle.
    external fun readSessionStats(
        handle: Int,
        summaryOut10: DoubleArray,
        recentOut32: DoubleArray?,
    ): Int

    // 14 per-kind message tallies: sent[0..4] followed by received[5..13]; null once closed.
    external fun sessionMessageCounts(handle: Int): LongArray?
}
