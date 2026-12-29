// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.net

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val json = Json { ignoreUnknownKeys = true }

fun jsonGet(
    jsonString: String,
    key: String,
): String? =
    try {
        val element = json.parseToJsonElement(jsonString)
        element.jsonObject[key]?.jsonPrimitive?.content
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

fun hexToBytes(hex: String): ByteArray = hex.hexToByteArray()

internal fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

// The inverse of hexToBytes. Moonlight pairing carries every binary field as hex in the
// query string (salt, certificate, challenge, secret), and lowercase keeps the crypto and
// pairing fixtures directly comparable to what goes out.
fun bytesToHex(bytes: ByteArray): String = bytes.toHexString()
