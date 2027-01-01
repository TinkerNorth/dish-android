// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import com.tinkernorth.dish.DishApplication
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.LanDiscoverySource
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.di.SessionObserversInitializer
import com.tinkernorth.dish.di.USER_PREFERENCES_NAME
import com.tinkernorth.dish.runtime.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.source.connection.DiscoveryGateway
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.UdpSatelliteBroadcastDiscovery
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightDiscoveryController
import com.tinkernorth.dish.source.store.ControllerDbPreferenceStore
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Locale

private const val KEY_UPDATES_CHECK_ENABLED = "updates_check_enabled"

private val ALLOWED_DEVICE_HOSTS =
    setOf(
        "localhost",
        "localhost.",
        "127.0.0.1",
        "::1",
        "0:0:0:0:0:0:0:1",
        "10.0.2.2",
    )

/**
 * Hermetic instrumentation test runner for Dish device suites.
 *
 * Emulators share the host machine's network (NAT to the LAN and internet). Before any test or
 * Activity starts, this runner:
 * 1. Installs [HermeticDeviceProxySelector] so HTTP/HTTPS connections outside loopback and the
 *    Android emulator host alias (`10.0.2.2`) fail loudly before DNS or TCP connect.
 * 2. Disables automatic internet update checks (`updates_check_enabled`,
 *    `controller_db_checks_enabled`) so background timers do not probe GitHub or
 *    `dish.tinkernorth.com` during tests.
 * 3. Replaces mDNS discovery on [DiscoveryGateway] and [MoonlightDiscoveryController] with no-ops
 *    and constrains Satellite UDP broadcast discovery to `127.0.0.1`, so `FakeSatellite.announce`
 *    still works over loopback while real LAN hosts and mDNS services cannot leak into tests.
 */
class DishHermeticTestRunner : AndroidJUnitRunner() {
    internal val proxySelector = HermeticDeviceProxySelector()

    @Volatile
    internal var isolated: Boolean = false
        private set

    override fun onCreate(arguments: Bundle?) {
        ProxySelector.setDefault(proxySelector)
        super.onCreate(arguments)
    }

    override fun callApplicationOnCreate(app: Application) {
        if (app is DishApplication) {
            disableBackgroundUpdaterPrefs(app)
        }
        super.callApplicationOnCreate(app)
        if (app is DishApplication) {
            isolated = isolateDeviceDiscovery(app)
        }
    }
}

class HermeticDeviceNetworkException(
    message: String,
) : IllegalStateException(message)

class HermeticDeviceProxySelector : ProxySelector() {
    fun isAllowedHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return true
        var normalized = host.trim().lowercase(Locale.ROOT)
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length - 1)
        }
        return normalized in ALLOWED_DEVICE_HOSTS
    }

    override fun select(uri: URI?): List<Proxy> {
        if (uri == null || isAllowedHost(uri.host)) {
            return listOf(Proxy.NO_PROXY)
        }
        throw HermeticDeviceNetworkException(
            "Hermetic device test guard blocked outbound connection to $uri " +
                "(only loopback and 10.0.2.2 are permitted).",
        )
    }

    override fun connectFailed(
        uri: URI?,
        sa: SocketAddress?,
        ioe: IOException?,
    ) = Unit
}

internal class NoOpLanDiscoverySource : LanDiscoverySource {
    override suspend fun discover(timeoutMs: Int): List<DiscoveredServer> = emptyList()
}

private fun disableBackgroundUpdaterPrefs(context: Context) {
    val committed =
        context
            .getSharedPreferences(USER_PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(ControllerDbPreferenceStore.KEY_CHECKS_ENABLED, false)
            .putBoolean(KEY_UPDATES_CHECK_ENABLED, false)
            .commit()
    check(committed) { "Failed to persist hermetic background-updater opt-outs" }
}

private fun isolateDeviceDiscovery(app: DishApplication): Boolean {
    if (DishApplication.nativeLoadFailed) return false
    val sessionObservers =
        app.nativeInitializers
            .get()
            .filterIsInstance<SessionObserversInitializer>()
            .single()
    val discoveryCoordinator =
        sessionObservers.fieldValue("foregroundDiscoveryCoordinator") as ForegroundDiscoveryCoordinator
    val satellite = discoveryCoordinator.fieldValue("satellite") as SatelliteConnectionManager
    val discoveryGateway = satellite.fieldValue("discoveryRepo") as DiscoveryGateway
    setFieldValue(discoveryGateway, "mdns", NoOpLanDiscoverySource())
    setFieldValue(
        discoveryGateway,
        "broadcastDiscovery",
        UdpSatelliteBroadcastDiscovery(bindAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))),
    )

    val moonlight = discoveryCoordinator.fieldValue("moonlight") as MoonlightConnectionManager
    val moonlightDiscovery =
        moonlight.fieldValue("discoveryController") as MoonlightDiscoveryController
    val noOpMoonlight: suspend (Int) -> List<MoonlightHost> = { _ -> emptyList() }
    setFieldValue(moonlightDiscovery, "discoverMoonlight", noOpMoonlight)
    setFieldValue(moonlightDiscovery, "discoverPunktfunk", null)
    return true
}

private fun setFieldValue(
    target: Any,
    name: String,
    value: Any?,
) {
    var cls: Class<*>? = target.javaClass
    while (cls != null) {
        val field = cls.declaredFields.firstOrNull { it.name == name }
        if (field != null) {
            field.isAccessible = true
            field.set(target, value)
            return
        }
        cls = cls.superclass
    }
    error("field $name not found on ${target.javaClass.name}")
}
