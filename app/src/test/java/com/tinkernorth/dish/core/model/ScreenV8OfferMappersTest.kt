// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenV8OfferMappersTest {
    private val sampleVideo = StreamVideoDto(codec = "hevc", width = 1920, height = 1080, fps = 60)
    private val sampleEntry =
        ActiveStreamInfoDto(
            streamId = 7L,
            displaySourceId = "phys:0",
            hasAudio = true,
            audioChannels = 6,
            soundStrategy = "virtual_sink",
            inputPolicy = "view_only",
            video = sampleVideo,
        )

    @Test
    fun `streamCreateOfferOf rejects non-ok, missing stream, or non-positive streamId and maps fallbacks`() {
        assertNull(streamCreateOfferOf(StreamCreateReplyDto(ok = false, stream = sampleEntry)))
        assertNull(streamCreateOfferOf(StreamCreateReplyDto(ok = true, stream = null)))
        assertNull(streamCreateOfferOf(StreamCreateReplyDto(ok = true, stream = sampleEntry.copy(streamId = 0L))))

        val offer =
            streamCreateOfferOf(
                StreamCreateReplyDto(
                    ok = true,
                    stream = sampleEntry,
                    port = 9880,
                    salt = "aa".repeat(16),
                    viewerTag = "bb".repeat(8),
                    aead = "aes-256-gcm",
                    audioChannels = 8,
                    capturedChannels = 6,
                    displayId = "virt:1",
                    inputPolicy = "interactive",
                ),
            )!!
        assertEquals(7L, offer.streamId)
        assertTrue(offer.hasSound)
        assertEquals(8, offer.audioChannels)
        assertEquals(6, offer.capturedChannels)
        assertEquals("virt:1", offer.displayId)
        assertEquals(InputControlMode.INTERACTIVE, offer.inputPolicy)
        assertEquals("aes-256-gcm", offer.aead)
        assertEquals(HostSoundStrategy.VIRTUAL_SINK, offer.soundStrategy)

        // Fallback to entry fields when top-level optional fields are blank or zero.
        val fallback =
            streamCreateOfferOf(
                StreamCreateReplyDto(
                    ok = true,
                    stream = sampleEntry.copy(hasAudio = false, audioChannels = 0, video = null),
                    aead = "  ",
                    audioChannels = 0,
                    capturedChannels = 0,
                    displayId = "",
                    inputPolicy = null,
                ),
            )!!
        assertFalse(fallback.hasSound)
        assertNull(fallback.aead)
        assertNull(fallback.capturedChannels)
        assertEquals("phys:0", fallback.displayId)
        assertEquals(InputControlMode.VIEW_ONLY, fallback.inputPolicy)
    }

    @Test
    fun `streamPatchResultOf handles non-ok, fastPath 1-2, and fastPath 3 rotated credentials`() {
        assertNull(streamPatchResultOf(StreamPatchReplyDto(ok = false)))

        val minimal = streamPatchResultOf(StreamPatchReplyDto(ok = true, stream = null, audioChannels = 0, capturedChannels = 0))!!
        assertEquals(0L, minimal.streamId)
        assertFalse(minimal.hasSound)
        assertEquals(SOUND_CHANNELS, minimal.audioChannels)
        assertNull(minimal.rotatedOffer)
        assertNull(minimal.displayId)
        assertNull(minimal.inputPolicy)

        // fastPath 3 without complete credentials produces no rotatedOffer.
        val noRotate =
            streamPatchResultOf(
                StreamPatchReplyDto(
                    ok = true,
                    fastPath = kotlinx.serialization.json.JsonPrimitive(3),
                    stream = sampleEntry,
                    port = 9880,
                    salt = "",
                    viewerTag = "tag",
                ),
            )!!
        assertEquals(3, noRotate.fastPath)
        assertNull(noRotate.rotatedOffer)

        // fastPath 3 with complete credentials builds rotatedOffer.
        val rotated =
            streamPatchResultOf(
                StreamPatchReplyDto(
                    ok = true,
                    fastPath = kotlinx.serialization.json.JsonPrimitive(3),
                    stream = sampleEntry,
                    port = 9882,
                    salt = "11".repeat(16),
                    viewerTag = "22".repeat(8),
                    aead = "chacha20-poly1305",
                    audioChannels = 8,
                    capturedChannels = 8,
                    displayId = "virt:2",
                    inputPolicy = "interactive",
                ),
            )!!
        val rot = rotated.rotatedOffer
        assertNotNull(rot)
        assertEquals(9882, rot!!.port)
        assertEquals("chacha20-poly1305", rot.aead)
        assertEquals(8, rot.audioChannels)
        assertEquals("virt:2", rot.displayId)
        assertEquals(InputControlMode.INTERACTIVE, rot.inputPolicy)
    }

    @Test
    fun `nativeDishTvMatchOf rejects null or completely blank entries and maps populated ones`() {
        assertNull(nativeDishTvMatchOf(null))
        assertNull(nativeDishTvMatchOf(NativeDishTvMatchDto(deviceId = "  ", name = "")))
        val match =
            nativeDishTvMatchOf(
                NativeDishTvMatchDto(deviceId = "shield-1", name = "Shield TV", online = true, platform = "android"),
            )
        assertEquals(NativeDishTvMatch("shield-1", "Shield TV", online = true, platform = "android"), match)
    }
}
