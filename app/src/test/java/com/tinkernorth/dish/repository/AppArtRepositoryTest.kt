// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class AppArtRepositoryTest {
    private val fakePng = buildCompleteTestPng(extraPayloadBytes = 0)

    private val fakePngV2 = buildCompleteTestPng(extraPayloadBytes = 4)

    @Test
    fun `cache stores valid artwork on disk, revalidates via ETag 304, serves offline, and deduplicates concurrent loads`() =
        runBlocking {
            val dir = Files.createTempDirectory("dish-art-test").toFile()
            try {
                val transport = FakeArtTransport(AppArtFetchResult(HttpURLConnection.HTTP_OK, fakePng, "\"v1\""), delayMs = 15L)
                val mem = LinkedHashMap<String, ByteArray>()
                val engine =
                    AppArtCacheEngine(
                        cacheDir = dir,
                        transport = transport,
                        decoder = FakeArtDecoder(validateHeader = true),
                        ioDispatcher = Dispatchers.IO,
                        memoryCache = MapAppArtMemoryCache(mem),
                    )

                // Concurrent cold loads for the same asset collapse into a single transport request.
                val parallel =
                    listOf(
                        async { engine.load("pc-1", "game-1", "cover", expectedEtag = null) },
                        async { engine.load("pc-1", "game-1", "cover", expectedEtag = null) },
                    ).awaitAll()
                assertEquals(1, transport.calls.get())
                assertArrayEquals(fakePng, parallel[0])
                assertArrayEquals(fakePng, parallel[1])

                // Matching expectedEtag serves straight from disk with zero network call even after memory clear.
                mem.clear()
                val diskHit = engine.load("pc-1", "game-1", "cover", expectedEtag = "\"v1\"")
                assertEquals(1, transport.calls.get())
                assertArrayEquals(fakePng, diskHit)

                // Missing/changed expectedEtag sends If-None-Match and honors 304 Not Modified.
                mem.clear()
                transport.reply = AppArtFetchResult(HttpURLConnection.HTTP_NOT_MODIFIED, ByteArray(0), "\"v1\"")
                val revalidated = engine.load("pc-1", "game-1", "cover", expectedEtag = "\"v2\"")
                assertEquals(2, transport.calls.get())
                assertEquals("\"v1\"", transport.seenEtags.last())
                assertArrayEquals(fakePng, revalidated)

                // Offline host falls back to cached disk artwork cleanly.
                mem.clear()
                transport.reply = AppArtFetchResult(0, ByteArray(0), null)
                val offline = engine.load("pc-1", "game-1", "cover", expectedEtag = null)
                assertArrayEquals(fakePng, offline)

                // Updated ETag fetches the newer picture.
                mem.clear()
                transport.reply = AppArtFetchResult(HttpURLConnection.HTTP_OK, fakePngV2, "\"v2\"")
                val refreshed = engine.load("pc-1", "game-1", "cover", expectedEtag = "\"v2\"")
                assertArrayEquals(fakePngV2, refreshed)

                // evictHost wipes cached files for that host.
                engine.evictHost("pc-1")
                transport.reply = AppArtFetchResult(0, ByteArray(0), null)
                assertNull(engine.load("pc-1", "game-1", "cover", expectedEtag = null))
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun `a newer picture replaces the one on disk with its ETag and leaves nothing beside them`() =
        runBlocking {
            val dir = Files.createTempDirectory("dish-art-replace").toFile()
            try {
                assumeTrue("this JVM cannot rename over a file", renamesOverAFile(dir))
                val transport = FakeArtTransport(AppArtFetchResult(HttpURLConnection.HTTP_OK, fakePng, "\"v1\""))
                val mem = LinkedHashMap<String, ByteArray>()
                val engine =
                    AppArtCacheEngine(
                        cacheDir = dir,
                        transport = transport,
                        decoder = FakeArtDecoder(validateHeader = true),
                        ioDispatcher = Dispatchers.IO,
                        memoryCache = MapAppArtMemoryCache(mem),
                    )
                engine.load("pc-1", "game-1", "cover", expectedEtag = "\"v1\"")
                transport.reply = AppArtFetchResult(HttpURLConnection.HTTP_OK, fakePngV2, "\"v2\"")
                engine.load("pc-1", "game-1", "cover", expectedEtag = "\"v2\"")

                mem.clear()
                transport.reply = AppArtFetchResult(0, ByteArray(0), null)
                val fromDisk = engine.load("pc-1", "game-1", "cover", expectedEtag = "\"v2\"")

                assertArrayEquals(fakePngV2, fromDisk)
                assertEquals("the ETag on disk matched, so the PC was not asked again", 2, transport.calls.get())
                val kept = dir.listFiles().orEmpty().map(File::extension)
                assertEquals(listOf("etag", "img"), kept.sorted())
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun `complete image framing validation rejects corrupt or truncated payloads and computeInSampleSize works`() {
        val validJpeg =
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
                ByteArray(6) +
                byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val validWebp = "RIFF".toByteArray(Charsets.US_ASCII) + byteArrayOf(4, 0, 0, 0) + "WEBP".toByteArray(Charsets.US_ASCII)
        assertTrue(hasCompleteSupportedImage(fakePng))
        assertTrue(hasCompleteSupportedImage(validJpeg))
        assertTrue(hasCompleteSupportedImage(validWebp))
        assertFalse(hasCompleteSupportedImage("<html>not an image</html>".toByteArray(Charsets.UTF_8)))
        assertFalse(hasCompleteSupportedImage(byteArrayOf(1, 2, 3)))

        assertEquals(1, computeInSampleSize(400, 600, 420, 630))
        assertEquals(2, computeInSampleSize(1200, 1800, 420, 630))
        assertEquals(4, computeInSampleSize(3840, 2160, 420, 420))
    }

    @Test
    fun `disk LRU trim evicts oldest images when disk budget is exceeded`() =
        runBlocking {
            val dir = Files.createTempDirectory("dish-art-evict").toFile()
            try {
                val payload = buildCompleteTestPng(extraPayloadBytes = 40)
                val mem = LinkedHashMap<String, ByteArray>()
                val engine =
                    AppArtCacheEngine(
                        cacheDir = dir,
                        transport = FakeArtTransport(AppArtFetchResult(HttpURLConnection.HTTP_OK, payload, "\"e\"")),
                        decoder = FakeArtDecoder(validateHeader = false),
                        ioDispatcher = Dispatchers.IO,
                        memoryCache = MapAppArtMemoryCache(mem),
                        maxDiskBytes = payload.size.toLong() * 2L,
                    )
                assertNotNull(engine.load("pc-1", "a", "cover"))
                assertNotNull(engine.load("pc-1", "b", "cover"))
                assertNotNull(engine.load("pc-1", "c", "cover"))
                val imgFiles = dir.listFiles()?.filter { it.name.endsWith(".img") }.orEmpty()
                assertTrue("Expected disk cache trimmed to <= 2 files, got ${imgFiles.size}", imgFiles.size <= 2)
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun `memoryKey includes expectedEtag so updated Satellite artwork never serves stale memory bitmaps`() =
        runBlocking {
            val dir = Files.createTempDirectory("dish-art-etag-mem").toFile()
            try {
                val transport = FakeArtTransport(AppArtFetchResult(HttpURLConnection.HTTP_OK, fakePng, "\"v1\""))
                val mem = LinkedHashMap<String, ByteArray>()
                val engine =
                    AppArtCacheEngine(
                        cacheDir = dir,
                        transport = transport,
                        decoder = FakeArtDecoder(validateHeader = true),
                        ioDispatcher = Dispatchers.IO,
                        memoryCache = MapAppArtMemoryCache(mem),
                    )

                // Warm both memory and disk with v1.
                val first = engine.load("pc-1", "game-1", "cover", expectedEtag = "\"v1\"")
                assertArrayEquals(fakePng, first)
                assertNotNull(engine.peekMemory("pc-1", "game-1", "cover", expectedEtag = "\"v1\""))
                assertNull(engine.peekMemory("pc-1", "game-1", "cover", expectedEtag = "\"v2\""))

                // Update artwork on server to v2 without clearing memory: must NOT serve stale v1 from memory.
                transport.reply = AppArtFetchResult(HttpURLConnection.HTTP_OK, fakePngV2, "\"v2\"")
                val second = engine.load("pc-1", "game-1", "cover", expectedEtag = "\"v2\"")
                assertArrayEquals(fakePngV2, second)
                assertEquals(2, transport.calls.get())

                // Pipe characters inside host/app identifiers never collide in memory or disk keys.
                assertNotEquals(
                    engine.memoryKey("a|b", "c", "cover", "\"e\"", 420, 630),
                    engine.memoryKey("a", "b|c", "cover", "\"e\"", 420, 630),
                )
                assertNotEquals(
                    engine.diskKey("pc-1", "a|b", "c"),
                    engine.diskKey("pc-1", "a", "b|c"),
                )
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun `cancelling leader fetch rethrows CancellationException and never hangs awaiting siblings`() =
        runBlocking {
            val dir = Files.createTempDirectory("dish-art-cancel").toFile()
            try {
                val firstStarted = CompletableDeferred<Unit>()
                val releaseFirst = CompletableDeferred<Unit>()
                val calls = AtomicInteger(0)
                val transport = CancellableArtTransport(firstStarted, releaseFirst, calls, fakePngV2)
                val mem = LinkedHashMap<String, ByteArray>()
                val engine =
                    AppArtCacheEngine(
                        cacheDir = dir,
                        transport = transport,
                        decoder = FakeArtDecoder(validateHeader = true),
                        ioDispatcher = Dispatchers.IO,
                        memoryCache = MapAppArtMemoryCache(mem),
                    )

                var leaderCancelled = false
                val leader =
                    async {
                        try {
                            engine.load("pc-1", "game-9", "cover", expectedEtag = "\"v2\"")
                        } catch (e: CancellationException) {
                            leaderCancelled = true
                            throw e
                        }
                    }
                firstStarted.await()
                val sibling = async { engine.load("pc-1", "game-9", "cover", expectedEtag = "\"v2\"") }
                delay(25L)
                leader.cancelAndJoin()
                assertTrue("Leader cancellation must propagate cleanly", leaderCancelled)

                val siblingBytes = withTimeout(3_000L) { sibling.await() }
                assertArrayEquals(fakePngV2, siblingBytes)
                assertEquals(2, calls.get())
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun `moonlight background revalidation clears stale memory cache when cover bytes change`() =
        runBlocking {
            val dir = Files.createTempDirectory("dish-art-ml-reval").toFile()
            try {
                var clock = 1_000L
                val refreshedSignal = CompletableDeferred<Unit>()
                val transport =
                    FakeArtTransport(
                        AppArtFetchResult(HttpURLConnection.HTTP_OK, fakePng, null),
                        secondFetchSignal = refreshedSignal,
                    )
                val mem = Collections.synchronizedMap(LinkedHashMap<String, ByteArray>())
                val engine =
                    AppArtCacheEngine(
                        cacheDir = dir,
                        transport = transport,
                        decoder = FakeArtDecoder(validateHeader = true),
                        ioDispatcher = Dispatchers.IO,
                        memoryCache = MapAppArtMemoryCache(mem),
                        nowMs = { clock },
                        backgroundScope = this,
                    )

                val hostId = "${MoonlightHost.ID_PREFIX}host-1"
                assertArrayEquals(fakePng, engine.load(hostId, "101", "cover"))
                assertEquals(1, transport.calls.get())

                // Advance past the 6 h background-revalidation threshold while still inside 24 h disk TTL.
                mem.clear()
                clock += MOONLIGHT_REVALIDATE_AFTER_MS + 1_000L
                transport.reply = AppArtFetchResult(HttpURLConnection.HTTP_OK, fakePngV2, null)
                assertArrayEquals(fakePng, engine.load(hostId, "101", "cover"))

                withTimeout(3_000L) { refreshedSignal.await() }
                var attempts = 0
                while (mem.isNotEmpty() && attempts < 50) {
                    delay(10L)
                    attempts++
                }
                assertTrue("memory cache must be cleared after Moonlight cover changes", mem.isEmpty())
                if (renamesOverAFile(dir)) {
                    assertArrayEquals(fakePngV2, engine.load(hostId, "101", "cover"))
                }
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun `truncated PNG, JPEG, and WebP covers are never cached as complete`() =
        runBlocking {
            val dir = Files.createTempDirectory("dish-art-truncated").toFile()
            try {
                // Valid PNG header + IHDR header, cut short before IEND.
                val truncatedPng = fakePng.copyOfRange(0, 18)
                // Valid JPEG header, cut short before FF D9 EOI.
                val truncatedJpeg =
                    byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(8)
                // Valid WebP header declaring 200-byte RIFF payload, cut short at 16 bytes.
                val truncatedWebp =
                    "RIFF".toByteArray(Charsets.US_ASCII) +
                        byteArrayOf(200.toByte(), 0, 0, 0) +
                        "WEBPVP8 ".toByteArray(Charsets.US_ASCII)

                for ((index, truncated) in listOf(truncatedPng, truncatedJpeg, truncatedWebp).withIndex()) {
                    val mem = LinkedHashMap<String, ByteArray>()
                    val engine =
                        AppArtCacheEngine(
                            cacheDir = dir,
                            transport = FakeArtTransport(AppArtFetchResult(HttpURLConnection.HTTP_OK, truncated, null)),
                            decoder = FakeArtDecoder(validateHeader = true),
                            ioDispatcher = Dispatchers.IO,
                            memoryCache = MapAppArtMemoryCache(mem),
                        )
                    val loaded = engine.load("${MoonlightHost.ID_PREFIX}host-1", "app-$index", "cover")
                    assertNull("Truncated image #$index must not be returned as complete", loaded)
                    val cachedFiles = dir.listFiles()?.filter { it.name.endsWith(".img") }.orEmpty()
                    assertEquals("Truncated image #$index must not be written to disk cache", 0, cachedFiles.size)
                }
            } finally {
                dir.deleteRecursively()
            }
        }
}

private class CancellableArtTransport(
    private val firstStarted: CompletableDeferred<Unit>,
    private val releaseFirst: CompletableDeferred<Unit>,
    private val calls: AtomicInteger,
    private val payload: ByteArray,
) : AppArtTransport {
    override suspend fun fetch(
        hostId: String,
        appId: String,
        variant: String,
        etag: String?,
    ): AppArtFetchResult {
        val attempt = calls.incrementAndGet()
        if (attempt == 1) {
            firstStarted.complete(Unit)
            releaseFirst.await()
        }
        return AppArtFetchResult(HttpURLConnection.HTTP_OK, payload, "\"v2\"")
    }
}

private class FakeArtTransport(
    var reply: AppArtFetchResult,
    private val delayMs: Long = 0L,
    private val secondFetchSignal: CompletableDeferred<Unit>? = null,
) : AppArtTransport {
    val calls = AtomicInteger(0)
    val seenEtags = mutableListOf<String?>()

    override suspend fun fetch(
        hostId: String,
        appId: String,
        variant: String,
        etag: String?,
    ): AppArtFetchResult {
        val call = calls.incrementAndGet()
        seenEtags.add(etag)
        if (delayMs > 0L) delay(delayMs)
        val result = reply
        if (call == 2) secondFetchSignal?.complete(Unit)
        return result
    }
}

private fun buildCompleteTestPng(extraPayloadBytes: Int): ByteArray {
    val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    val ihdr = byteArrayOf(0, 0, 0, 13, 'I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte()) + ByteArray(13 + 4)
    val extra =
        if (extraPayloadBytes > 0) {
            byteArrayOf(
                0,
                0,
                0,
                extraPayloadBytes.toByte(),
                't'.code.toByte(),
                'E'.code.toByte(),
                'X'.code.toByte(),
                't'.code.toByte(),
            ) + ByteArray(extraPayloadBytes) { 0x41 } + ByteArray(4)
        } else {
            ByteArray(0)
        }
    val iend = byteArrayOf(0, 0, 0, 0, 'I'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(), 0, 0, 0, 0)
    return sig + ihdr + extra + iend
}

private class FakeArtDecoder(
    private val validateHeader: Boolean,
) : AppArtImageDecoder<ByteArray> {
    override fun decode(
        bytes: ByteArray,
        maxWidthPx: Int,
        maxHeightPx: Int,
    ): ByteArray? = if (validateHeader) bytes.takeIf(::hasCompleteSupportedImage) else bytes

    override fun byteCountOf(image: ByteArray): Int = image.size
}
