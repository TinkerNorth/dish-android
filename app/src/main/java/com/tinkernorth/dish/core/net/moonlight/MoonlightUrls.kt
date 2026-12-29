// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.core.net.urlHost
import java.net.URLEncoder

// Builds the Moonlight HTTP/HTTPS request URLs and query strings (Wolf
// rest/servers.cpp routes). Pure string work so it is unit-tested without a
// socket; the gateway opens the connections.
//
// Ports are never hardcoded here: the caller passes the port it read from
// /serverinfo (HTTP 47989 and HTTPS 47984 are only the documented defaults).

fun serverInfoHttp(
    address: String,
    httpPort: Int,
    uniqueId: String,
): String = "http://${urlHost(address)}:$httpPort/serverinfo?" + encodeMoonlightQuery(mapOf("uniqueid" to uniqueId))

fun serverInfoHttps(
    address: String,
    httpsPort: Int,
    uniqueId: String,
): String = "https://${urlHost(address)}:$httpsPort/serverinfo?" + encodeMoonlightQuery(mapOf("uniqueid" to uniqueId))

fun pairHttp(
    address: String,
    httpPort: Int,
    params: Map<String, String>,
): String = "http://${urlHost(address)}:$httpPort/pair?" + encodeMoonlightQuery(params)

fun pairHttps(
    address: String,
    httpsPort: Int,
    params: Map<String, String>,
): String = "https://${urlHost(address)}:$httpsPort/pair?" + encodeMoonlightQuery(params)

fun appList(
    address: String,
    httpsPort: Int,
    uniqueId: String,
): String = "https://${urlHost(address)}:$httpsPort/applist?" + encodeMoonlightQuery(mapOf("uniqueid" to uniqueId))

/**
 * /launch carries the app id, rikey/rikeyid, display mode, surround audio layout, and optional
 * Apollo/Vibepollo virtual display and HDR parameters.
 */
fun launch(
    address: String,
    httpsPort: Int,
    uniqueId: String,
    appId: String,
    rikeyHex: String,
    rikeyId: Int,
    mode: String,
    options: MoonlightLaunchOptions = MoonlightLaunchOptions(),
): String {
    val params =
        LinkedHashMap<String, String>().apply {
            put("uniqueid", uniqueId)
            put("appid", appId)
            put("mode", mode)
            put("additionalStates", "1")
            put("sops", "0")
            put("rikey", rikeyHex)
            put("rikeyid", rikeyId.toString())
            put("localAudioPlayMode", options.localAudioPlayMode.toString())
            put("surroundAudioInfo", surroundAudioInfoFor(options.audioChannels).toString())
            val rateX100 = options.refreshRateX100
            if (rateX100 != null && rateX100 > 0) put("refreshRateX100", rateX100.toString())
            if (options.hdr) put("hdrMode", "1")
            if (options.virtualDisplay) put("virtualDisplay", "1")
            val scale = options.scaleFactor
            if (scale != null && scale > 0) put("scaleFactor", scale.toString())
        }
    return "https://${urlHost(address)}:$httpsPort/launch?" + encodeMoonlightQuery(params)
}

fun resume(
    address: String,
    httpsPort: Int,
    uniqueId: String,
    rikeyHex: String,
    rikeyId: Int,
    mode: String? = null,
    options: MoonlightLaunchOptions? = null,
): String {
    val params =
        LinkedHashMap<String, String>().apply {
            put("uniqueid", uniqueId)
            put("rikey", rikeyHex)
            put("rikeyid", rikeyId.toString())
            if (!mode.isNullOrBlank()) put("mode", mode)
            if (options != null) {
                put("localAudioPlayMode", options.localAudioPlayMode.toString())
                put("surroundAudioInfo", surroundAudioInfoFor(options.audioChannels).toString())
                val rateX100 = options.refreshRateX100
                if (rateX100 != null && rateX100 > 0) put("refreshRateX100", rateX100.toString())
                put("hdrMode", if (options.hdr) "1" else "0")
                if (options.virtualDisplay) put("virtualDisplay", "1")
                val scale = options.scaleFactor
                if (scale != null && scale > 0) put("scaleFactor", scale.toString())
            }
        }
    return "https://${urlHost(address)}:$httpsPort/resume?" + encodeMoonlightQuery(params)
}

fun cancel(
    address: String,
    httpsPort: Int,
    uniqueId: String,
): String = "https://${urlHost(address)}:$httpsPort/cancel?" + encodeMoonlightQuery(mapOf("uniqueid" to uniqueId))

internal fun encodeMoonlightQuery(params: Map<String, String>): String =
    params.entries.joinToString("&") { (k, v) ->
        "$k=" + URLEncoder.encode(v, "UTF-8")
    }
