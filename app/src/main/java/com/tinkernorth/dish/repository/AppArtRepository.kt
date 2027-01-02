// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.core.util.AtomicFile
import com.tinkernorth.dish.core.net.ScreenRoute
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.di.IoDispatcher
import com.tinkernorth.dish.source.connection.SatelliteScreenApi
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Outcome of one authenticated artwork fetch from Satellite or Moonlight. */
internal data class AppArtFetchResult(
    val status: Int,
    val bytes: ByteArray = ByteArray(0),
    val etag: String? = null,
) {
    val isNotModified: Boolean get() = status == HttpURLConnection.HTTP_NOT_MODIFIED
    val isOk: Boolean get() = status in HttpURLConnection.HTTP_OK until HttpURLConnection.HTTP_MULT_CHOICE && bytes.isNotEmpty()
}

internal interface AppArtTransport {
    suspend fun fetch(
        hostId: String,
        appId: String,
        variant: String,
        etag: String?,
    ): AppArtFetchResult
}

internal interface AppArtImageDecoder<T : Any> {
    fun decode(
        bytes: ByteArray,
        maxWidthPx: Int,
        maxHeightPx: Int,
    ): T?

    fun byteCountOf(image: T): Int
}

internal class NetworkAppArtTransport(
    private val satelliteApi: SatelliteScreenApi,
    private val moonlightManager: MoonlightConnectionManager,
) : AppArtTransport {
    override suspend fun fetch(
        hostId: String,
        appId: String,
        variant: String,
        etag: String?,
    ): AppArtFetchResult =
        if (hostId.startsWith(MoonlightHost.ID_PREFIX)) {
            if (variant != ScreenRoute.ART_VARIANT_COVER && variant != ScreenRoute.ART_VARIANT_HERO) {
                AppArtFetchResult(HttpURLConnection.HTTP_NOT_FOUND)
            } else {
                val reply = moonlightManager.fetchAppAssetBytes(hostId, appId)
                AppArtFetchResult(reply.status, reply.bytes, reply.etag)
            }
        } else {
            val reply = satelliteApi.appArtBytes(hostId, appId, variant, etag)
            AppArtFetchResult(reply.status, reply.bytes, reply.etag)
        }
}

internal class AndroidBitmapArtDecoder : AppArtImageDecoder<Bitmap> {
    override fun decode(
        bytes: ByteArray,
        maxWidthPx: Int,
        maxHeightPx: Int,
    ): Bitmap? {
        if (!hasCompleteSupportedImage(bytes)) return null
        val bounds =
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxWidthPx, maxHeightPx)
        val opts =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }

    override fun byteCountOf(image: Bitmap): Int = image.allocationByteCount.coerceAtLeast(1)
}

internal interface AppArtMemoryCache<T : Any> {
    fun read(key: String): T?

    fun store(
        key: String,
        value: T,
    )

    fun clear()
}

internal class BitmapLruCache(
    maxBytes: Int,
    private val byteCountOf: (Bitmap) -> Int,
) : LruCache<String, Bitmap>(maxBytes),
    AppArtMemoryCache<Bitmap> {
    override fun sizeOf(
        key: String,
        value: Bitmap,
    ): Int = byteCountOf(value)

    override fun read(key: String): Bitmap? = get(key)

    override fun store(
        key: String,
        value: Bitmap,
    ) {
        put(key, value)
    }

    override fun clear() = evictAll()
}

/**
 * Pure-Android offline-first artwork cache (D-104): zero third-party image libraries, zero public
 * internet traffic. Combines a bounded in-memory LRU cache, an ETag-revalidated disk cache under
 * `cacheDir/app_art`, atomic file writes, 64 MiB LRU disk eviction, 4 MiB payload cap, magic-byte
 * validation (PNG/JPEG/WebP), and in-flight request deduplication.
 */
internal class AppArtCacheEngine<T : Any>(
    private val cacheDir: File,
    private val transport: AppArtTransport,
    private val decoder: AppArtImageDecoder<T>,
    private val ioDispatcher: CoroutineDispatcher,
    private val memoryCache: AppArtMemoryCache<T>,
    private val maxDiskBytes: Long = MAX_DISK_CACHE_BYTES,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val backgroundScope: CoroutineScope? = null,
) {
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ByteArray?>>()
    private val negativeCache = ConcurrentHashMap<String, Long>()
    private val revalidating = ConcurrentHashMap.newKeySet<String>()
    private val revalidateSemaphore = Semaphore(MAX_CONCURRENT_REVALIDATIONS)
    private val diskLock = Any()

    fun peekMemory(
        hostId: String,
        appId: String,
        variant: String,
        expectedEtag: String? = null,
        maxWidthPx: Int = DEFAULT_COVER_WIDTH_PX,
        maxHeightPx: Int = DEFAULT_COVER_HEIGHT_PX,
    ): T? = memoryCache.read(memoryKey(hostId, appId, variant, expectedEtag, maxWidthPx, maxHeightPx))

    suspend fun load(
        hostId: String,
        appId: String,
        variant: String = ScreenRoute.ART_VARIANT_COVER,
        expectedEtag: String? = null,
        maxWidthPx: Int = DEFAULT_COVER_WIDTH_PX,
        maxHeightPx: Int = DEFAULT_COVER_HEIGHT_PX,
    ): T? {
        val memKey = memoryKey(hostId, appId, variant, expectedEtag, maxWidthPx, maxHeightPx)
        memoryCache.read(memKey)?.let { return it }
        return withContext(ioDispatcher) {
            val bytes = loadRawBytes(hostId, appId, variant, expectedEtag) ?: return@withContext null
            val decoded = decoder.decode(bytes, maxWidthPx, maxHeightPx) ?: return@withContext null
            memoryCache.store(memKey, decoded)
            decoded
        }
    }

    /** Clears all cached artwork for one host (e.g. when the user forgets a PC). */
    fun evictHost(hostId: String) {
        val prefix = hostPrefix(hostId)
        synchronized(diskLock) {
            cacheDir.listFiles()?.forEach { file ->
                if (file.name.startsWith(prefix)) file.delete()
            }
        }
        clearNegativeCacheForHost(hostId)
        memoryCache.clear()
    }

    /** Clears 404 negative cache entries for [hostId] (e.g. on reconnect or manual library refresh). */
    fun clearNegativeCacheForHost(hostId: String) {
        val prefix = hostPrefix(hostId)
        for (key in negativeCache.keys) {
            if (key.startsWith(prefix)) {
                negativeCache.remove(key)
            }
        }
    }

    internal suspend fun loadRawBytes(
        hostId: String,
        appId: String,
        variant: String,
        expectedEtag: String?,
    ): ByteArray? {
        val diskKey = diskKey(hostId, appId, variant)
        val cached = readDiskEntry(diskKey)
        val now = nowMs()
        if (cached != null && shouldServeDiskDirectly(hostId, cached, expectedEtag, now)) {
            maybeRevalidateMoonlightInBackground(hostId, appId, variant, diskKey, cached, now)
            return cached.bytes
        }
        if (cached == null && isNegativelyCached(diskKey, now)) {
            return null
        }
        val requestKey = framedKey(diskKey, expectedEtag.orEmpty())
        val waiter = CompletableDeferred<ByteArray?>()
        while (true) {
            val existing = inFlight.putIfAbsent(requestKey, waiter)
            if (existing == null) break
            val joined = awaitExistingRequest(existing)
            if (joined.completed) return joined.bytes
        }
        return runLeaderFetch(requestKey, waiter, hostId, appId, variant, diskKey, cached)
    }

    private class AwaitOutcome(
        val completed: Boolean,
        val bytes: ByteArray?,
    )

    private suspend fun awaitExistingRequest(existing: CompletableDeferred<ByteArray?>): AwaitOutcome =
        try {
            AwaitOutcome(completed = true, bytes = existing.await())
        } catch (e: CancellationException) {
            // Re-throw if this caller was cancelled; otherwise the leader was cancelled and we can retry.
            if (!currentCoroutineContext().isActive) throw e
            AwaitOutcome(completed = false, bytes = null)
        }

    private suspend fun runLeaderFetch(
        requestKey: String,
        waiter: CompletableDeferred<ByteArray?>,
        hostId: String,
        appId: String,
        variant: String,
        diskKey: String,
        cached: DiskEntry?,
    ): ByteArray? {
        var resolved: ByteArray? = null
        var cancelCause: CancellationException? = null
        return try {
            resolved = fetchAndUpdateDisk(hostId, appId, variant, diskKey, cached)
            resolved
        } catch (e: CancellationException) {
            cancelCause = e
            throw e
        } finally {
            inFlight.remove(requestKey, waiter)
            val cause = cancelCause
            if (cause != null) {
                waiter.cancel(cause)
            } else if (!waiter.isCompleted) {
                waiter.complete(resolved)
            }
        }
    }

    private suspend fun fetchAndUpdateDisk(
        hostId: String,
        appId: String,
        variant: String,
        diskKey: String,
        cached: DiskEntry?,
    ): ByteArray? {
        val reply =
            runCatching { transport.fetch(hostId, appId, variant, cached?.etag) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrElse { AppArtFetchResult(0) }
        return when {
            reply.isNotModified && cached != null -> {
                touchDiskEntry(diskKey)
                negativeCache.remove(diskKey)
                cached.bytes
            }
            reply.isOk && reply.bytes.size <= MAX_ART_PAYLOAD_BYTES && hasCompleteSupportedImage(reply.bytes) -> {
                val resolvedEtag =
                    reply.etag?.takeIf(String::isNotBlank)
                        ?: if (hostId.startsWith(MoonlightHost.ID_PREFIX)) "ml-${sha256ShortBytes(reply.bytes)}" else null
                writeDiskEntry(diskKey, reply.bytes, resolvedEtag)
                negativeCache.remove(diskKey)
                reply.bytes
            }
            else -> {
                if (reply.status == HttpURLConnection.HTTP_NOT_FOUND && cached == null) {
                    negativeCache[diskKey] = nowMs()
                }
                cached?.bytes
            }
        }
    }

    private fun isNegativelyCached(
        diskKey: String,
        now: Long,
    ): Boolean {
        val recordedAt = negativeCache[diskKey] ?: return false
        if (now - recordedAt < NEGATIVE_CACHE_TTL_MS) return true
        negativeCache.remove(diskKey, recordedAt)
        return false
    }

    private fun shouldServeDiskDirectly(
        hostId: String,
        cached: DiskEntry,
        expectedEtag: String?,
        now: Long,
    ): Boolean {
        if (!expectedEtag.isNullOrBlank()) return cached.etag == expectedEtag
        return hostId.startsWith(MoonlightHost.ID_PREFIX) &&
            (now - cached.lastModifiedMs) in 0L until MOONLIGHT_DISK_TTL_MS
    }

    private fun maybeRevalidateMoonlightInBackground(
        hostId: String,
        appId: String,
        variant: String,
        diskKey: String,
        cached: DiskEntry,
        now: Long,
    ) {
        val scope = backgroundScope ?: return
        if (!hostId.startsWith(MoonlightHost.ID_PREFIX)) return
        if (now - cached.lastModifiedMs < MOONLIGHT_REVALIDATE_AFTER_MS) return
        if (!revalidating.add(diskKey)) return
        scope.launch(ioDispatcher) {
            try {
                revalidateSemaphore.withPermit {
                    val refreshed = fetchAndUpdateDisk(hostId, appId, variant, diskKey, cached)
                    if (refreshed != null && !refreshed.contentEquals(cached.bytes)) {
                        memoryCache.clear()
                    }
                }
            } finally {
                revalidating.remove(diskKey)
            }
        }
    }

    private data class DiskEntry(
        val bytes: ByteArray,
        val etag: String?,
        val lastModifiedMs: Long,
    )

    private fun readDiskEntry(diskKey: String): DiskEntry? =
        synchronized(diskLock) {
            val dataFile = File(cacheDir, "$diskKey.img")
            if (!dataFile.isFile || dataFile.length() !in 1L..MAX_ART_PAYLOAD_BYTES.toLong()) return@synchronized null
            val bytes = runCatching { AtomicFile(dataFile).readFully() }.getOrNull() ?: return@synchronized null
            if (!hasCompleteSupportedImage(bytes)) {
                AtomicFile(dataFile).delete()
                return@synchronized null
            }
            val lastModifiedMs = dataFile.lastModified()
            val etagFile = File(cacheDir, "$diskKey.etag")
            val etag =
                runCatching {
                    etagFile.takeIf(File::isFile)?.let { AtomicFile(it).readFully().toString(Charsets.UTF_8).trim() }
                }.getOrNull()
            DiskEntry(bytes, etag?.takeIf(String::isNotBlank), lastModifiedMs)
        }

    private fun touchDiskEntry(diskKey: String) {
        synchronized(diskLock) {
            val dataFile = File(cacheDir, "$diskKey.img")
            if (dataFile.isFile) {
                dataFile.setLastModified(nowMs())
            }
        }
    }

    private fun writeDiskEntry(
        diskKey: String,
        bytes: ByteArray,
        etag: String?,
    ) {
        synchronized(diskLock) {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val target = File(cacheDir, "$diskKey.img")
            val etagFile = File(cacheDir, "$diskKey.etag")
            runCatching {
                writeAtomically(target, bytes)
                target.setLastModified(nowMs())
                if (!etag.isNullOrBlank()) {
                    writeAtomically(etagFile, etag.toByteArray(Charsets.UTF_8))
                } else if (etagFile.exists()) {
                    AtomicFile(etagFile).delete()
                }
                trimDiskCacheLocked()
            }
        }
    }

    private fun writeAtomically(
        target: File,
        bytes: ByteArray,
    ) {
        val atomic = AtomicFile(target)
        val stream = atomic.startWrite()
        var finished = false
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
            finished = true
        } finally {
            if (!finished) atomic.failWrite(stream)
        }
    }

    private fun trimDiskCacheLocked() {
        val images =
            cacheDir
                .listFiles()
                ?.filter { it.isFile && it.name.endsWith(".img") }
                ?.sortedBy(File::lastModified)
                ?: return
        var total = images.sumOf(File::length)
        var index = 0
        while (total > maxDiskBytes && index < images.size) {
            val victim = images[index++]
            total -= victim.length()
            val etagFile = File(cacheDir, victim.name.removeSuffix(".img") + ".etag")
            victim.delete()
            etagFile.delete()
        }
    }

    internal fun memoryKey(
        hostId: String,
        appId: String,
        variant: String,
        expectedEtag: String?,
        maxWidthPx: Int,
        maxHeightPx: Int,
    ): String =
        framedKey(
            hostId,
            appId,
            variant,
            expectedEtag.orEmpty(),
            maxWidthPx.toString(),
            maxHeightPx.toString(),
        )

    internal fun diskKey(
        hostId: String,
        appId: String,
        variant: String,
    ): String = hostPrefix(hostId) + sha256Short(framedKey(appId, variant))

    private fun hostPrefix(hostId: String): String = "h_${sha256Short(framedKey(hostId))}_"

    private fun framedKey(vararg parts: String): String =
        buildString {
            for (part in parts) {
                append(part.length)
                append('\u0000')
                append(part)
                append('\u0000')
            }
        }
}

@Singleton
class AppArtRepository
    @Inject
    constructor(
        @ApplicationContext context: Context,
        satelliteApi: SatelliteScreenApi,
        moonlightManager: MoonlightConnectionManager,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        scope: CoroutineScope,
    ) {
        private val decoder = AndroidBitmapArtDecoder()
        private val cache =
            BitmapLruCache(
                maxBytes = computeMemoryCacheBytes(),
                byteCountOf = decoder::byteCountOf,
            )
        private val readinessByHost = ConcurrentHashMap<String, MutableStateFlow<Int>>()
        private val engine =
            AppArtCacheEngine(
                cacheDir = File(context.cacheDir, ART_CACHE_DIR),
                transport = NetworkAppArtTransport(satelliteApi, moonlightManager),
                decoder = decoder,
                ioDispatcher = ioDispatcher,
                memoryCache = cache,
                backgroundScope = scope,
            )

        fun peekBitmap(
            hostId: String,
            appId: String,
            variant: String = ScreenRoute.ART_VARIANT_COVER,
            expectedEtag: String? = null,
            maxWidthPx: Int = DEFAULT_COVER_WIDTH_PX,
            maxHeightPx: Int = DEFAULT_COVER_HEIGHT_PX,
        ): Bitmap? = engine.peekMemory(hostId, appId, variant, expectedEtag, maxWidthPx, maxHeightPx)

        suspend fun loadBitmap(
            hostId: String,
            appId: String,
            variant: String = ScreenRoute.ART_VARIANT_COVER,
            expectedEtag: String? = null,
            maxWidthPx: Int = DEFAULT_COVER_WIDTH_PX,
            maxHeightPx: Int = DEFAULT_COVER_HEIGHT_PX,
        ): Bitmap? = engine.load(hostId, appId, variant, expectedEtag, maxWidthPx, maxHeightPx)

        fun readinessFlow(hostId: String): StateFlow<Int> = readinessByHost.computeIfAbsent(hostId) { MutableStateFlow(0) }.asStateFlow()

        fun notifyHostReady(hostId: String) {
            engine.clearNegativeCacheForHost(hostId)
            val flow = readinessByHost.computeIfAbsent(hostId) { MutableStateFlow(0) }
            flow.value = flow.value + 1
        }

        fun evictHost(hostId: String) = engine.evictHost(hostId)

        private companion object {
            const val ART_CACHE_DIR = "app_art"
        }
    }

private const val MIN_MEMORY_CACHE_BYTES = 16 * 1024 * 1024
private const val MAX_MEMORY_CACHE_BYTES = 48 * 1024 * 1024
private const val HEAP_CACHE_DIVISOR = 8

private fun computeMemoryCacheBytes(): Int {
    val fraction = (Runtime.getRuntime().maxMemory() / HEAP_CACHE_DIVISOR).toInt()
    return fraction.coerceIn(MIN_MEMORY_CACHE_BYTES, MAX_MEMORY_CACHE_BYTES)
}

internal const val DEFAULT_COVER_WIDTH_PX = 420
internal const val DEFAULT_COVER_HEIGHT_PX = 630
internal const val MAX_ART_PAYLOAD_BYTES = 4 * 1024 * 1024
internal const val MAX_DISK_CACHE_BYTES = 64L * 1024L * 1024L
internal const val MOONLIGHT_DISK_TTL_MS = 24L * 60L * 60L * 1000L
internal const val MOONLIGHT_REVALIDATE_AFTER_MS = 6L * 60L * 60L * 1000L
internal const val NEGATIVE_CACHE_TTL_MS = 60L * 1000L
private const val MAX_CONCURRENT_REVALIDATIONS = 4

/**
 * Verifies both magic bytes AND container-level end framing so truncated close-delimited covers
 * (X-13) are never accepted or cached on disk as complete artwork.
 */
internal fun hasCompleteSupportedImage(bytes: ByteArray): Boolean =
    bytes.size >= 12 && (isCompletePng(bytes) || isCompleteJpeg(bytes) || isCompleteWebp(bytes))

private fun isCompletePng(bytes: ByteArray): Boolean {
    if (!bytes.startsWithBytes(PNG_SIGNATURE)) return false
    var offset = PNG_SIGNATURE.size
    while (offset.toLong() + PNG_CHUNK_OVERHEAD <= bytes.size.toLong()) {
        val chunkLen =
            ((bytes[offset].toLong() and 0xFFL) shl 24) or
                ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
                ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
                (bytes[offset + 3].toLong() and 0xFFL)
        val nextOffset = offset.toLong() + PNG_CHUNK_OVERHEAD + chunkLen
        if (nextOffset > bytes.size.toLong()) return false
        val isIend =
            bytes[offset + 4] == 'I'.code.toByte() &&
                bytes[offset + 5] == 'E'.code.toByte() &&
                bytes[offset + 6] == 'N'.code.toByte() &&
                bytes[offset + 7] == 'D'.code.toByte()
        if (isIend) return chunkLen == 0L
        offset = nextOffset.toInt()
    }
    return false
}

private fun ByteArray.startsWithBytes(prefix: ByteArray): Boolean {
    if (size < prefix.size) return false
    for (i in prefix.indices) if (this[i] != prefix[i]) return false
    return true
}

private fun isCompleteJpeg(bytes: ByteArray): Boolean {
    val hasHeader =
        bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
    if (!hasHeader) return false
    var end = bytes.size
    while (end > 4 && bytes[end - 1] == 0.toByte()) end--
    return end >= 4 && bytes[end - 2] == 0xFF.toByte() && bytes[end - 1] == 0xD9.toByte()
}

private fun isCompleteWebp(bytes: ByteArray): Boolean {
    val isRiff =
        bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
    val isWebp =
        bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
    if (!isRiff || !isWebp) return false
    val payloadLen =
        (bytes[4].toLong() and 0xFFL) or
            ((bytes[5].toLong() and 0xFFL) shl 8) or
            ((bytes[6].toLong() and 0xFFL) shl 16) or
            ((bytes[7].toLong() and 0xFFL) shl 24)
    return payloadLen >= 4L && RIFF_HEADER_BYTES + payloadLen <= bytes.size.toLong()
}

private val PNG_SIGNATURE =
    byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
private const val PNG_CHUNK_OVERHEAD = 12L
private const val RIFF_HEADER_BYTES = 8L

internal fun computeInSampleSize(
    outWidth: Int,
    outHeight: Int,
    reqWidth: Int,
    reqHeight: Int,
): Int {
    if (minOf(outWidth, outHeight, reqWidth, reqHeight) <= 0) return 1
    var sample = 1
    val halfW = outWidth / 2
    val halfH = outHeight / 2
    while (halfW / sample >= reqWidth && halfH / sample >= reqHeight) {
        sample *= 2
    }
    return sample.coerceAtLeast(1)
}

private fun sha256Short(input: String): String = sha256ShortBytes(input.toByteArray(Charsets.UTF_8))

private fun sha256ShortBytes(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString(0, 8)
