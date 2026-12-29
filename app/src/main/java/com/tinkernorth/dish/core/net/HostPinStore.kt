// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import java.security.MessageDigest

/** Result of comparing a presented cert fingerprint against what its host is trusted by. */
enum class TofuVerdict {
    TRUST_FIRST_USE,
    MATCH,
    MISMATCH,

    // The host was forgotten and nothing it presents is trusted: the handshake began before the
    // Forget, or the host held no pin when it was forgotten.
    FORGOTTEN,
}

/** What a handshake with a host that holds no pin trusts. */
enum class Unpinned {
    /**
     * The certificate presented, which is pinned: trust on first use. Not by a handshake that
     * began before the host's pin was dropped: a request already on its way when its host was
     * forgotten pins nothing.
     */
    FIRST_USE,

    /**
     * Once the host's pin has been dropped in this process, the certificate it held then and no
     * other, and nothing is pinned; if it held none, nothing at all. Until then, [FIRST_USE].
     */
    LAST_PIN,
}

/** What the drops of one host's pin in this process left. */
data class DroppedPins(
    val count: Int,
    val last: String?,
)

/**
 * Pure TOFU certificate pin-store port implemented by `repository.SatellitePinRepository` so
 * `core/net/` TLS handshakes never depend upward on `repository/`.
 */
interface HostPinStore {
    fun pinnedFingerprint(hostId: String): String?

    fun drops(hostId: String): Int

    fun settle(
        hostId: String,
        presented: String,
        unpinned: Unpinned,
        dropsAtStart: Int,
    ): TofuVerdict
}

// Pure TOFU decision: no prior pin trusts this first contact; otherwise the
// presented fingerprint must equal the stored one (hex, case-insensitive).
fun tofuVerdict(
    stored: String?,
    presented: String,
): TofuVerdict =
    when {
        stored == null -> TofuVerdict.TRUST_FIRST_USE
        stored.equals(presented, ignoreCase = true) -> TofuVerdict.MATCH
        else -> TofuVerdict.MISMATCH
    }

// The same decision for a handshake that began after [dropsAtStart] drops of its host's pin, given
// what the drops so far left: a host with a pin answers to it alone, whatever was dropped before.
fun tofuVerdict(
    pinned: String?,
    dropped: DroppedPins?,
    presented: String,
    unpinned: Unpinned,
    dropsAtStart: Int,
): TofuVerdict =
    when {
        pinned != null -> tofuVerdict(pinned, presented)
        unpinned == Unpinned.LAST_PIN && dropped != null ->
            dropped.last?.let { tofuVerdict(it, presented) } ?: TofuVerdict.FORGOTTEN
        (dropped?.count ?: 0) != dropsAtStart -> TofuVerdict.FORGOTTEN
        else -> TofuVerdict.TRUST_FIRST_USE
    }

// Lowercase hex SHA-256 of a DER-encoded cert. Pure so the verifier and tests share it.
fun sha256FingerprintHex(certDer: ByteArray): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(certDer)
        .joinToString("") { "%02x".format(it) }
