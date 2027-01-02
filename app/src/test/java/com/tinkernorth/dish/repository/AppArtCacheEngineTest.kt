// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import com.tinkernorth.dish.core.net.ScreenRoute
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.HttpURLConnection

@OptIn(ExperimentalCoroutinesApi::class)
class AppArtCacheEngineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeTransport(
        var resultProvider: (hostId: String, appId: String, variant: String, etag: String?) -> AppArtFetchResult,
    ) : AppArtTransport {
        var fetchCount = 0

        override suspend fun fetch(
            hostId: String,
            appId: String,
            variant: String,
            etag: String?,
        ): AppArtFetchResult {
            fetchCount += 1
            return resultProvider(hostId, appId, variant, etag)
        }
    }

    private class FakeDecoder : AppArtImageDecoder<String> {
        override fun decode(
            bytes: ByteArray,
            maxWidthPx: Int,
            maxHeightPx: Int,
        ): String? = if (hasCompleteSupportedImage(bytes)) bytes.decodeToString() else null

        override fun byteCountOf(image: String): Int = image.length.coerceAtLeast(1)
    }

    private fun pngBytes(tag: String): ByteArray {
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val payload = tag.encodeToByteArray()
        val textChunk =
            byteArrayOf(0, 0, 0, payload.size.toByte()) +
                "tEXt".toByteArray(Charsets.US_ASCII) +
                payload +
                ByteArray(4)
        val iend = byteArrayOf(0, 0, 0, 0) + "IEND".toByteArray(Charsets.US_ASCII) + ByteArray(4)
        return sig + textChunk + iend
    }

    @Test
    fun `Moonlight SWR serves fresh disk art for 24h, revalidates after 6h, and evicts host on forget`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var now = 1_000_000L
            val memory = LinkedHashMap<String, String>()
            val transport =
                FakeTransport { _, _, _, _ ->
                    AppArtFetchResult(HttpURLConnection.HTTP_OK, pngBytes("v1"), etag = null)
                }
            val engine =
                AppArtCacheEngine(
                    cacheDir = tempFolder.newFolder("art"),
                    transport = transport,
                    decoder = FakeDecoder(),
                    ioDispatcher = dispatcher,
                    memoryCache = MapAppArtMemoryCache(memory),
                    nowMs = { now },
                    backgroundScope = backgroundScope,
                )

            val first = engine.load("moonlight:host-1", "100", ScreenRoute.ART_VARIANT_HERO)
            assertNotNull(first)
            assertEquals(1, transport.fetchCount)

            // Clear RAM cache; within 6h disk SWR serves immediately without hitting network.
            memory.clear()
            now += 2 * 60 * 60 * 1_000L
            val fromDiskFresh = engine.load("moonlight:host-1", "100", ScreenRoute.ART_VARIANT_HERO)
            assertEquals(first, fromDiskFresh)
            assertEquals(1, transport.fetchCount)

            // Past 6h (still within 24h): returns cached art immediately AND kicks off background revalidation.
            memory.clear()
            now += 6 * 60 * 60 * 1_000L
            transport.resultProvider = { _, _, _, _ ->
                AppArtFetchResult(HttpURLConnection.HTTP_OK, pngBytes("v2"), etag = null)
            }
            val staleServed = engine.load("moonlight:host-1", "100", ScreenRoute.ART_VARIANT_HERO)
            assertEquals(first, staleServed)
            advanceUntilIdle()
            assertEquals(2, transport.fetchCount)

            // Subsequent load sees updated v2 bytes from disk/RAM.
            assumeTrue("this JVM cannot rename over a file", renamesOverAFile(tempFolder.root))
            memory.clear()
            val refreshed = engine.load("moonlight:host-1", "100", ScreenRoute.ART_VARIANT_HERO)
            assertEquals(pngBytes("v2").decodeToString(), refreshed)

            // Evicting host clears RAM and disk entries for that host.
            engine.evictHost("moonlight:host-1")
            assertNull(engine.peekMemory("moonlight:host-1", "100", ScreenRoute.ART_VARIANT_HERO))
            transport.resultProvider = { _, _, _, _ -> AppArtFetchResult(HttpURLConnection.HTTP_NOT_FOUND) }
            assertNull(engine.load("moonlight:host-1", "100", ScreenRoute.ART_VARIANT_HERO))
        }

    @Test
    fun `negative 404 cache suppresses rapid refetches for 60s and clears on host ready`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var now = 5_000_000L
            val memory = LinkedHashMap<String, String>()
            val transport = FakeTransport { _, _, _, _ -> AppArtFetchResult(HttpURLConnection.HTTP_NOT_FOUND) }
            val engine =
                AppArtCacheEngine(
                    cacheDir = tempFolder.newFolder("art_neg"),
                    transport = transport,
                    decoder = FakeDecoder(),
                    ioDispatcher = dispatcher,
                    memoryCache = MapAppArtMemoryCache(memory),
                    nowMs = { now },
                )

            assertNull(engine.load("sat-1", "game-1", ScreenRoute.ART_VARIANT_COVER))
            assertEquals(1, transport.fetchCount)

            // Within 60s window: suppressed without hitting transport again.
            now += 15_000L
            assertNull(engine.load("sat-1", "game-1", ScreenRoute.ART_VARIANT_COVER))
            assertEquals(1, transport.fetchCount)

            // Host reconnect / readiness clears negative cache immediately so retry fetches fresh art.
            transport.resultProvider = { _, _, _, _ ->
                AppArtFetchResult(HttpURLConnection.HTTP_OK, pngBytes("ok"), etag = "\"e1\"")
            }
            engine.clearNegativeCacheForHost("sat-1")
            val retried = engine.load("sat-1", "game-1", ScreenRoute.ART_VARIANT_COVER, expectedEtag = "\"e1\"")
            assertNotNull(retried)
            assertEquals(2, transport.fetchCount)
        }
}
