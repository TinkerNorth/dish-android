// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import com.tinkernorth.dish.core.net.DroppedPins
import com.tinkernorth.dish.core.net.TofuVerdict
import com.tinkernorth.dish.core.net.Unpinned
import com.tinkernorth.dish.core.net.sha256FingerprintHex
import com.tinkernorth.dish.core.net.tofuVerdict
import org.junit.Assert.assertEquals
import org.junit.Test

class TofuPinningTest {
    @Test
    fun `no prior pin trusts first use`() {
        assertEquals(TofuVerdict.TRUST_FIRST_USE, tofuVerdict(stored = null, presented = "aabb"))
    }

    @Test
    fun `equal fingerprint is a match`() {
        assertEquals(TofuVerdict.MATCH, tofuVerdict(stored = "aabb", presented = "aabb"))
    }

    @Test
    fun `match is case-insensitive on hex`() {
        assertEquals(TofuVerdict.MATCH, tofuVerdict(stored = "AABBcc", presented = "aabbCC"))
    }

    @Test
    fun `different fingerprint is a mismatch`() {
        assertEquals(TofuVerdict.MISMATCH, tofuVerdict(stored = "aabb", presented = "ccdd"))
    }

    @Test
    fun `empty stored string is not treated as absent and can mismatch`() {
        // Only null means "never pinned"; an empty stored value is a present, non-matching pin.
        assertEquals(TofuVerdict.MISMATCH, tofuVerdict(stored = "", presented = "aabb"))
    }

    // ── After drops of the host's pin in this process ─────────────────────────────────────────

    @Test
    fun `a host with a pin answers to it alone, whatever was dropped and whatever the handshake trusts`() {
        for (unpinned in Unpinned.entries) {
            assertEquals(TofuVerdict.MATCH, tofuVerdict("aa", DroppedPins(2, "bb"), "aa", unpinned, dropsAtStart = 0))
            assertEquals(TofuVerdict.MISMATCH, tofuVerdict("aa", DroppedPins(2, "bb"), "bb", unpinned, dropsAtStart = 0))
        }
    }

    @Test
    fun `with no pin and no drop, every handshake trusts on first use`() {
        for (unpinned in Unpinned.entries) {
            assertEquals(TofuVerdict.TRUST_FIRST_USE, tofuVerdict(null, null, "aa", unpinned, dropsAtStart = 0))
        }
    }

    @Test
    fun `first use after a drop pins only for a handshake that began after it`() {
        val dropped = DroppedPins(count = 1, last = "aa")

        assertEquals(TofuVerdict.TRUST_FIRST_USE, tofuVerdict(null, dropped, "bb", Unpinned.FIRST_USE, dropsAtStart = 1))
        assertEquals(TofuVerdict.FORGOTTEN, tofuVerdict(null, dropped, "aa", Unpinned.FIRST_USE, dropsAtStart = 0))
    }

    @Test
    fun `the last pin after a drop is the dropped certificate alone, whenever the handshake began`() {
        val dropped = DroppedPins(count = 1, last = "aa")

        for (dropsAtStart in 0..1) {
            assertEquals(TofuVerdict.MATCH, tofuVerdict(null, dropped, "AA", Unpinned.LAST_PIN, dropsAtStart))
            assertEquals(TofuVerdict.MISMATCH, tofuVerdict(null, dropped, "bb", Unpinned.LAST_PIN, dropsAtStart))
        }
    }

    @Test
    fun `the last pin after a drop that found none is nothing at all`() {
        val dropped = DroppedPins(count = 1, last = null)

        assertEquals(TofuVerdict.FORGOTTEN, tofuVerdict(null, dropped, "aa", Unpinned.LAST_PIN, dropsAtStart = 1))
    }

    @Test
    fun `sha256 of empty array matches the known vector`() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            sha256FingerprintHex(ByteArray(0)),
        )
    }

    @Test
    fun `sha256 of abc matches the known vector`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sha256FingerprintHex(byteArrayOf('a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte())),
        )
    }

    @Test
    fun `sha256 output is lowercase and 64 hex chars`() {
        val hex = sha256FingerprintHex(byteArrayOf(0x00, 0x7F, 0xFF.toByte()))
        assertEquals(64, hex.length)
        assertEquals(hex.lowercase(), hex)
    }
}
