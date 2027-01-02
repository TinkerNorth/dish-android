// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

// What one file holds for the whole app: a second holder would not hear of a change to the first.
class SingleOwnerRulesTest {
    private val layout = discoverRepoLayout()
    private val sources = layout.productionKotlinFiles().associate { layout.relativePath(it) to it.readText() }

    private fun filesHolding(text: String): List<String> = sources.filterValues { text in it }.keys.map { it.substringAfterLast('/') }

    private fun filesMatching(pattern: Regex): List<String> =
        sources.filterValues { pattern.containsMatchIn(it) }.keys.map { it.substringAfterLast('/') }

    @Test
    fun `the preferences file the stores share is named once`() {
        assertEquals(listOf("AppModule.kt"), filesHolding("\"user_preferences\""))
    }

    // A wake lock runs out: the Moonlight session took one of its own, once, and lost it six hours in.
    @Test
    fun `only the holder that renews them takes the wake lock and the Wi-Fi lock`() {
        assertEquals(listOf("RadioWakeLockHolder.kt"), filesHolding("newWakeLock("))
        assertEquals(listOf("RadioWakeLockHolder.kt"), filesHolding("createWifiLock("))
    }

    // LAN calls must go through DirectLanNetwork (Proxy.NO_PROXY) so a system/VPN proxy never hijacks
    // local PC traffic; only the two internet gateways keep system-proxy URL.openConnection().
    @Test
    fun `only DirectLanNetwork opens raw LAN sockets and only DirectLanNetwork plus internet gateways open URL connections`() {
        assertEquals(
            listOf("DirectLanNetwork.kt", "HttpsControllerDbGateway.kt", "UpdateManifestGateway.kt"),
            filesHolding(".openConnection(").sorted(),
        )
        assertEquals(emptyList<String>(), filesHolding("URL::openConnection"))
        assertEquals(
            listOf("DirectLanNetwork.kt"),
            filesMatching(Regex("""(?<![A-Za-z0-9_])Socket\(""")).sorted(),
        )
    }

    // JSON-backed SharedPreferences stores must go through SafeJsonPrefs so an unreadable or
    // corrupt stored payload is never silently treated as empty and overwritten on the next save.
    // Neither /source/store/ codecs nor SharedPreferences-holding files may bypass SafeJsonPrefs.
    @Test
    fun `persisted JSON SharedPreferences stores decode only through SafeJsonPrefs`() {
        val rawPersistedJsonDecoders =
            sources
                .filter { (_, body) ->
                    "decodeFromString" in body &&
                        ("SharedPreferences" in body || "getSharedPreferences(" in body)
                }.keys
                .map { it.substringAfterLast('/') }
                .sorted()
        assertEquals(listOf("SafeJsonPrefs.kt"), rawPersistedJsonDecoders)

        val storeJsonDecoders =
            sources
                .filter { (path, body) ->
                    path.contains("/source/store/") && "decodeFromString" in body
                }.keys
                .map { it.substringAfterLast('/') }
                .sorted()
        assertEquals(emptyList<String>(), storeJsonDecoders)

        val repositoryJsonDecoders =
            sources
                .filter { (path, body) ->
                    path.contains("/repository/") && "decodeFromString" in body
                }.keys
                .map { it.substringAfterLast('/') }
                .sorted()
        assertEquals(
            listOf("SafeJsonPrefs.kt", "SatelliteCapabilitiesRepository.kt", "SatelliteCatalogRepository.kt"),
            repositoryJsonDecoders,
        )
    }
}
