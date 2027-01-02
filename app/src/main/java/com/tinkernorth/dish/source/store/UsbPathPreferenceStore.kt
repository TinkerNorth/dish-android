// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.di.USER_PREFERENCES_NAME
import com.tinkernorth.dish.di.UserPrefs
import com.tinkernorth.dish.repository.SafeJsonPref
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.pathChoiceFromStorage
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UsbPathPreferenceStore private constructor(
    private val storage: SafeJsonPref<Map<String, String>>,
) : AbstractStateSource<Map<String, PathChoice>>(
        initialState = decodePathChoices(storage.read()),
    ) {
    @Inject
    constructor(
        @UserPrefs prefs: SharedPreferences,
    ) : this(createUsbPathStorage(prefs))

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
        if (persist(next)) setState(next)
    }

    fun clear(
        vendorId: Int,
        productId: Int,
    ) {
        val key = usbPathKeyFor(vendorId, productId)
        if (key !in state.value) return
        val next = state.value - key
        if (persist(next)) setState(next)
    }

    private fun persist(map: Map<String, PathChoice>): Boolean = storage.write(map.mapValues { it.value.toStorageValue() })

    companion object {
        const val PREFS_NAME = USER_PREFERENCES_NAME
        const val KEY_CHOICES = "usb_path_choices"
    }
}

private fun usbPathKeyFor(
    vendorId: Int,
    productId: Int,
): String = "%04x:%04x".format(vendorId and 0xFFFF, productId and 0xFFFF)

private val USB_PATH_MAP_SERIALIZER = MapSerializer(String.serializer(), String.serializer())

private fun createUsbPathStorage(prefs: SharedPreferences): SafeJsonPref<Map<String, String>> =
    SafeJsonPref(
        prefsProvider = { prefs },
        key = UsbPathPreferenceStore.KEY_CHOICES,
        json = Json,
        serializer = USB_PATH_MAP_SERIALIZER,
        empty = emptyMap(),
        logTag = "UsbPathPreferenceStore",
        decodeFailureMessage = "Failed to decode USB path choices; treating as empty.",
    )

// A value this build cannot read drops that one model's pick while preserving readable entries.
private fun decodePathChoices(raw: Map<String, String>): Map<String, PathChoice> =
    raw.mapNotNull { (k, v) -> pathChoiceFromStorage(v)?.let { k to it } }.toMap()
