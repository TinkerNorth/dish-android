// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.util.Collections

/**
 * Single owner for reading and writing a JSON-serialized preference key in [SharedPreferences].
 *
 * When a stored key exists on disk but cannot be decoded (corrupt JSON, unexpected preference
 * type, or schema from a newer build), reads fall back to [empty] with a warning log and the slot
 * refuses subsequent [write] calls so the unreadable raw data is never silently overwritten.
 * Only an explicit [clear] removes the key and lifts the unreadable lock.
 */
class SafeJsonPref<T>(
    private val prefsProvider: () -> SharedPreferences,
    private val key: String,
    private val json: Json,
    private val serializer: KSerializer<T>,
    private val empty: T,
    private val logTag: String,
    private val decodeFailureMessage: String,
) {
    @Volatile
    private var checkedDisk = false

    @Volatile
    private var unreadable = false

    val isUnreadable: Boolean get() = unreadable

    fun read(): T {
        val raw = readRawOrMarkUnreadable(logFailure = true) ?: return empty
        return runCatching { json.decodeFromString(serializer, raw) }
            .onSuccess {
                unreadable = false
                checkedDisk = true
            }.getOrElse { err ->
                unreadable = true
                checkedDisk = true
                Log.w(logTag, "$decodeFailureMessage Cause: ${err.javaClass.simpleName}: ${err.message}")
                empty
            }
    }

    /**
     * Persists [value] under [key], unless [key] currently holds an unreadable payload on disk.
     * Returns `true` when written, or `false` when skipped to protect unreadable data.
     */
    fun write(value: T): Boolean {
        if (!checkedDisk) probeDiskUnreadable()
        if (unreadable) {
            Log.w(logTag, "Refusing to overwrite unreadable preference key '$key'; preserving stored payload.")
            return false
        }
        val raw = json.encodeToString(serializer, value)
        prefsProvider().edit { putString(key, raw) }
        return true
    }

    /** Explicitly deletes [key] and clears any unreadable lock. */
    fun clear() {
        unreadable = false
        checkedDisk = true
        prefsProvider().edit { remove(key) }
    }

    private fun probeDiskUnreadable() {
        val raw = readRawOrMarkUnreadable(logFailure = false) ?: return
        unreadable = runCatching { json.decodeFromString(serializer, raw) }.isFailure
        checkedDisk = true
    }

    private fun readRawOrMarkUnreadable(logFailure: Boolean): String? {
        val prefs = prefsProvider()
        return try {
            val raw = prefs.getString(key, null)
            if (raw == null) {
                unreadable = false
                checkedDisk = true
            }
            raw
        } catch (err: ClassCastException) {
            unreadable = true
            checkedDisk = true
            if (logFailure) {
                Log.w(logTag, "$decodeFailureMessage Cause: ${err.javaClass.simpleName}: ${err.message}")
            }
            null
        }
    }
}

/**
 * Multi-key counterpart of [SafeJsonPref] for stores that hold one JSON document per dynamic key
 * (such as per-skin pad arrangements). A corrupt key is protected independently without blocking
 * healthy sibling keys in the same [SharedPreferences] file.
 */
class SafeJsonPrefKeyed<T>(
    private val prefsProvider: () -> SharedPreferences,
    private val json: Json,
    private val serializer: KSerializer<T>,
    private val logTag: String,
    private val failureMessageFor: (key: String, err: Throwable) -> String,
) {
    private val checkedKeys: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val unreadableKeys: MutableSet<String> = Collections.synchronizedSet(HashSet())

    fun isUnreadable(key: String): Boolean = key in unreadableKeys

    fun read(key: String): T? {
        val raw = readRaw(key, logFailure = true) ?: return null
        return runCatching { json.decodeFromString(serializer, raw) }
            .onSuccess {
                unreadableKeys.remove(key)
                checkedKeys.add(key)
            }.getOrElse { err ->
                unreadableKeys.add(key)
                checkedKeys.add(key)
                Log.w(logTag, failureMessageFor(key, err))
                null
            }
    }

    fun write(
        key: String,
        value: T,
    ): Boolean {
        if (key !in checkedKeys) probeKey(key)
        if (key in unreadableKeys) {
            Log.w(logTag, "Refusing to overwrite unreadable preference key '$key'; preserving stored payload.")
            return false
        }
        val raw = json.encodeToString(serializer, value)
        prefsProvider().edit { putString(key, raw) }
        return true
    }

    fun remove(key: String) {
        unreadableKeys.remove(key)
        checkedKeys.add(key)
        prefsProvider().edit { remove(key) }
    }

    private fun probeKey(key: String) {
        val raw = readRaw(key, logFailure = false) ?: return
        if (runCatching { json.decodeFromString(serializer, raw) }.isFailure) {
            unreadableKeys.add(key)
        } else {
            unreadableKeys.remove(key)
        }
        checkedKeys.add(key)
    }

    private fun readRaw(
        key: String,
        logFailure: Boolean,
    ): String? {
        val prefs = prefsProvider()
        return try {
            val raw = prefs.getString(key, null)
            if (raw == null) {
                unreadableKeys.remove(key)
                checkedKeys.add(key)
            }
            raw
        } catch (err: ClassCastException) {
            unreadableKeys.add(key)
            checkedKeys.add(key)
            if (logFailure) Log.w(logTag, failureMessageFor(key, err))
            null
        }
    }
}
