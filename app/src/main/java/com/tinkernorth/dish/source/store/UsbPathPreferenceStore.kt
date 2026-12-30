// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.di.USER_PREFERENCES_NAME
import com.tinkernorth.dish.di.UserPrefs
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.pathChoiceFromStorage
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UsbPathPreferenceStore
    @Inject
    constructor(
        @UserPrefs private val prefs: SharedPreferences,
    ) : AbstractStateSource<Map<String, PathChoice>>(
            initialState = readInitialPathChoices(prefs),
        ) {
        internal constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun choiceFor(
            vendorId: Int,
            productId: Int,
        ): PathChoice? = state.value[usbPathKeyFor(vendorId, productId)]

        fun setChoice(
            vendorId: Int,
            productId: Int,
            choice: PathChoice,
        ) {
            val key = usbPathKeyFor(vendorId, productId)
            if (state.value[key] == choice) return
            val next = state.value + (key to choice)
            persist(next)
            setState(next)
        }

        fun clear(
            vendorId: Int,
            productId: Int,
        ) {
            val key = usbPathKeyFor(vendorId, productId)
            if (key !in state.value) return
            val next = state.value - key
            persist(next)
            setState(next)
        }

        private fun persist(map: Map<String, PathChoice>) {
            val raw = Json.encodeToString(map.mapValues { it.value.toStorageValue() })
            prefs.edit { putString(KEY_CHOICES, raw) }
        }

        companion object {
            const val PREFS_NAME = USER_PREFERENCES_NAME
            const val KEY_CHOICES = "usb_path_choices"
        }
    }

private fun usbPathKeyFor(
    vendorId: Int,
    productId: Int,
): String = "%04x:%04x".format(vendorId and 0xFFFF, productId and 0xFFFF)

// A value this build cannot read drops that one model's pick, and an unreadable blob drops them all.
private fun readInitialPathChoices(prefs: SharedPreferences): Map<String, PathChoice> {
    val raw = prefs.getString(UsbPathPreferenceStore.KEY_CHOICES, null) ?: return emptyMap()
    return runCatching {
        Json
            .decodeFromString<Map<String, String>>(raw)
            .mapNotNull { (k, v) -> pathChoiceFromStorage(v)?.let { k to it } }
            .toMap()
    }.getOrDefault(emptyMap())
}
