// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import android.content.Context
import com.tinkernorth.dish.core.controllerdb.CONTROLLERS_FILE
import com.tinkernorth.dish.core.controllerdb.ControllerDbManifest
import com.tinkernorth.dish.core.controllerdb.DownloadedControllerDb
import com.tinkernorth.dish.core.controllerdb.ENGLISH
import com.tinkernorth.dish.core.controllerdb.FileCheck
import com.tinkernorth.dish.core.controllerdb.LoadedControllerDb
import com.tinkernorth.dish.core.controllerdb.MANIFEST_FILE
import com.tinkernorth.dish.core.controllerdb.ParsedDb
import com.tinkernorth.dish.core.controllerdb.ParsedManifest
import com.tinkernorth.dish.core.controllerdb.checkFile
import com.tinkernorth.dish.core.controllerdb.localeOfStringsPath
import com.tinkernorth.dish.core.controllerdb.parseControllerDb
import com.tinkernorth.dish.core.controllerdb.parseManifest
import com.tinkernorth.dish.core.controllerdb.parseStrings
import com.tinkernorth.dish.core.controllerdb.stringsLocaleFor
import com.tinkernorth.dish.core.controllerdb.stringsLocaleForList
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Result of probing the cached controller database relative to the bundled version. */
sealed interface CachedDbLookup {
    data class Loaded(
        val db: LoadedControllerDb,
    ) : CachedDbLookup

    data object Absent : CachedDbLookup

    data object NotNewerThanBundled : CachedDbLookup

    data object Unreadable : CachedDbLookup
}

// The controller database's two copies: the bundled one in the APK's assets, and the last verified
// download under the app's files directory. A download is written whole into a directory beside
// the cache and renamed over it, so a reader sees the old copy or the new one, never half of one.
// Downloaded files in filesDir are always SHA-256 verified against their manifest on read; bundled
// APK assets are already integrity-protected by APK signing and skip redundant SHA-256 hashing.
// Only English and the active locale are parsed eagerly; any other locale is loaded lazily on demand.
@Singleton
class ControllerDbRepository internal constructor(
    private val cacheRoot: File,
    private val readBundled: (String) -> ByteArray,
    private val json: Json,
    private val activeLocale: () -> String = ::defaultLocaleTag,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        json: Json,
    ) : this(
        cacheRoot = File(context.filesDir, CACHE_DIR),
        readBundled = { path -> readAsset(context, path) },
        json = json,
        activeLocale = { contextLocaleTag(context) },
    )

    private val writeLock = Any()

    // The copy built from the same file the native tables were generated from; a bundled copy that
    // does not load is a broken APK.
    fun bundled(): LoadedControllerDb = loadBundled() ?: error("the bundled controller database does not load")

    // The last verified download, or null when there is none or it no longer checks out.
    fun cached(): LoadedControllerDb? = (cachedIfNewerThan(bundledVersion = 0) as? CachedDbLookup.Loaded)?.db

    // Reads only the small manifest first so an obsolete download (dbVersion <= bundledVersion)
    // skips SHA-256 verification and 361 KB controllers.json decoding completely on cold start.
    fun cachedIfNewerThan(bundledVersion: Int): CachedDbLookup {
        val dir = activeCacheDir() ?: return CachedDbLookup.Absent
        val read: (String) -> ByteArray? = { path -> readIfThere(File(dir, path)) }
        val parsed =
            read(MANIFEST_FILE)?.let { parseManifest(it, json) } as? ParsedManifest.Ok
                ?: return CachedDbLookup.Unreadable
        if (parsed.manifest.dbVersion <= bundledVersion) return CachedDbLookup.NotNewerThanBundled
        return loadVerifiedCache(parsed.manifest, read)
    }

    private fun loadVerifiedCache(
        manifest: ControllerDbManifest,
        read: (String) -> ByteArray?,
    ): CachedDbLookup {
        val files = verifiedFiles(manifest, read) ?: return CachedDbLookup.Unreadable
        val loaded = loadedFromFiles(manifest, files) ?: return CachedDbLookup.Unreadable
        return CachedDbLookup.Loaded(loaded)
    }

    private fun activeCacheDir(): File? {
        val current = File(cacheRoot, CURRENT)
        val dir = if (current.isDirectory) current else File(cacheRoot, PREVIOUS)
        return if (dir.isDirectory) dir else null
    }

    // Writes beside, then renames over: the previous copy is kept until the new one is in place.
    fun store(download: DownloadedControllerDb) =
        synchronized(writeLock) {
            val staging = File(cacheRoot, STAGING)
            staging.deleteRecursively()
            download.files.forEach { (path, bytes) -> writeFile(File(staging, path), bytes) }
            writeFile(File(staging, MANIFEST_FILE), download.manifestBytes)
            swapIn(staging)
        }

    private fun swapIn(staging: File) {
        val current = File(cacheRoot, CURRENT)
        val previous = File(cacheRoot, PREVIOUS)
        previous.deleteRecursively()
        if (current.exists() && !current.renameTo(previous)) throw IOException("cannot set the old controller database aside")
        if (!staging.renameTo(current)) throw IOException("cannot move the new controller database in")
        previous.deleteRecursively()
    }

    private fun writeFile(
        file: File,
        bytes: ByteArray,
    ) {
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }

    private fun loadBundled(): LoadedControllerDb? {
        val manifest = readBundled(MANIFEST_FILE).let { parseManifest(it, json) } as? ParsedManifest.Ok ?: return null
        val controllerBytes = readBundled(CONTROLLERS_FILE)
        val db = parseControllerDb(controllerBytes, manifest.manifest.dbVersion, json) as? ParsedDb.Ok ?: return null
        val pathsByLocale = stringsPathsByLocale(manifest.manifest)
        val strings = buildLazyStrings(pathsByLocale, readBundled) ?: return null
        return LoadedControllerDb(db.db, strings)
    }

    private fun loadedFromFiles(
        manifest: ControllerDbManifest,
        files: Map<String, ByteArray>,
    ): LoadedControllerDb? {
        val db = parseControllerDb(files.getValue(CONTROLLERS_FILE), manifest.dbVersion, json) as? ParsedDb.Ok ?: return null
        val pathsByLocale = stringsPathsByLocale(manifest)
        val strings = buildLazyStrings(pathsByLocale) { path -> files[path] } ?: return null
        return LoadedControllerDb(db.db, strings)
    }

    private fun stringsPathsByLocale(manifest: ControllerDbManifest): Map<String, String> {
        val paths = LinkedHashMap<String, String>()
        for (path in manifest.files.keys) {
            val locale = localeOfStringsPath(path) ?: continue
            paths[locale] = path
        }
        return paths
    }

    // Eagerly parse English and the active locale (if present), deferring all other locale files
    // until queried so startup does not read or decode unused translations.
    private fun buildLazyStrings(
        pathsByLocale: Map<String, String>,
        readPath: (String) -> ByteArray?,
    ): Map<String, Map<String, String>>? {
        val englishPath = pathsByLocale[ENGLISH] ?: return null
        val english = readPath(englishPath)?.let { parseStrings(it, json) } ?: return null
        val eager = ConcurrentHashMap<String, Map<String, String>>()
        eager[ENGLISH] = english
        val current = activeLocale()
        val currentPath = if (current != ENGLISH) pathsByLocale[current] else null
        if (currentPath != null) {
            val localized = readPath(currentPath)?.let { parseStrings(it, json) } ?: return null
            eager[current] = localized
        }
        return LazyLocaleStringsMap(
            parsed = eager,
            pathsByLocale = pathsByLocale,
            readPath = readPath,
            json = json,
        )
    }

    private fun verifiedFiles(
        manifest: ControllerDbManifest,
        read: (String) -> ByteArray?,
    ): Map<String, ByteArray>? {
        val files = LinkedHashMap<String, ByteArray>()
        for ((path, expected) in manifest.files) {
            val bytes = read(path) ?: return null
            if (checkFile(bytes, expected) != FileCheck.Ok) return null
            files[path] = bytes
        }
        return files
    }

    private companion object {
        const val CACHE_DIR = "controller-db/v1"
        const val CURRENT = "current"
        const val PREVIOUS = "previous"
        const val STAGING = "staging"
    }
}

private class LazyLocaleStringsMap(
    private val parsed: ConcurrentHashMap<String, Map<String, String>>,
    private val pathsByLocale: Map<String, String>,
    private val readPath: (String) -> ByteArray?,
    private val json: Json,
) : AbstractMap<String, Map<String, String>>() {
    override val size: Int get() = pathsByLocale.size

    override fun containsKey(key: String): Boolean = key in pathsByLocale

    override fun get(key: String): Map<String, String>? {
        parsed[key]?.let { return it }
        val path = pathsByLocale[key] ?: return null
        val loaded = readPath(path)?.let { parseStrings(it, json) } ?: return null
        return parsed.putIfAbsent(key, loaded) ?: loaded
    }

    override val entries: Set<Map.Entry<String, Map<String, String>>>
        get() {
            for (locale in pathsByLocale.keys) {
                if (!parsed.containsKey(locale)) {
                    val decoded = readPath(pathsByLocale.getValue(locale))?.let { parseStrings(it, json) }
                    if (decoded != null) {
                        parsed.putIfAbsent(locale, decoded)
                    }
                }
            }
            return parsed.entries
        }
}

private const val ASSET_DIR = "controllers/v1"

private fun defaultLocaleTag(): String {
    val locale = Locale.getDefault()
    return stringsLocaleFor(locale.language, locale.country)
}

private fun contextLocaleTag(context: Context): String {
    val locales = context.resources.configuration.locales
    val pairs = (0 until locales.size()).map { i -> locales[i].let { it.language to it.country } }
    return stringsLocaleForList(pairs)
}

private fun readIfThere(file: File): ByteArray? = if (file.isFile) file.readBytes() else null

// A bundled file is part of the APK; one that is missing is a broken build and throws.
private fun readAsset(
    context: Context,
    path: String,
): ByteArray = context.assets.open("$ASSET_DIR/$path").use { it.readBytes() }
