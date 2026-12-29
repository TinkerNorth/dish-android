// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.util.Log
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.net.moonlight.AUTO
import com.tinkernorth.dish.core.net.moonlight.MoonlightApp
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.core.net.moonlight.appAsset
import com.tinkernorth.dish.core.net.moonlight.fromStored
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

private const val LIBRARY_TAG = "MoonlightLibraryClient"

internal interface MoonlightLibraryHost {
    fun hostFor(hostId: String): MoonlightHost?

    fun connectionFor(hostId: String): MoonlightConnection?

    fun findOrCreateConnection(host: MoonlightHost): MoonlightConnection
}

/**
 * Handles Moonlight app catalog queries, box-art fetches, play/reconfigure stream launches,
 * local frame pacing, and remembered host/app metadata persistence.
 */
internal class MoonlightLibraryClient(
    private val ioDispatcher: CoroutineDispatcher,
    private val gateway: MoonlightHttpGateway,
    private val deviceIdentity: MoonlightDeviceIdentity,
    private val store: RememberedMoonlightRepository,
    private val hostFacts: MoonlightHostFactsStore,
    private val pairingCoordinator: MoonlightPairingCoordinator,
    private val sessionLauncher: MoonlightSessionLauncher,
    private val host: MoonlightLibraryHost,
) {
    fun rememberApp(
        hostId: String,
        appId: String,
        appName: String,
    ) {
        val entry = store.get(hostId)
        if (entry == null) {
            val foundHost = host.hostFor(hostId)
            if (foundHost == null) {
                Log.w(LIBRARY_TAG, "app pick for unknown host $hostId discarded")
                return
            }
            Log.i(LIBRARY_TAG, "app pick $appId for $hostId on a host with no record yet; recording interest")
            rememberPaired(foundHost, appId, appName, paired = false)
            return
        }
        Log.i(LIBRARY_TAG, "app for $hostId settled on $appId ($appName)")
        store.put(entry.copy(lastAppId = appId, lastAppName = appName))
    }

    fun rememberInterest(target: MoonlightHost) {
        if (store.get(target.id) != null) return
        Log.i(LIBRARY_TAG, "remembering ${target.address} as ${target.id} (not paired)")
        rememberPaired(target, paired = false)
    }

    fun rememberInterest(hostId: String) {
        val target = host.hostFor(hostId)
        if (target == null) {
            Log.w(LIBRARY_TAG, "cannot remember unknown Moonlight host $hostId")
            return
        }
        rememberInterest(target)
    }

    fun rememberPaired(
        target: MoonlightHost,
        appId: String = store.get(target.id)?.lastAppId.orEmpty(),
        appName: String = store.get(target.id)?.lastAppName.orEmpty(),
        paired: Boolean,
        answeredUniqueId: String = "",
    ) {
        val known = store.get(target.id)
        store.put(
            buildRememberedMoonlightRecord(
                host = target,
                known = known,
                appId = appId,
                appName = appName,
                emulatedType = rememberedEmulatedType(target.id),
                paired = paired,
                answeredUniqueId = answeredUniqueId,
            ),
        )
    }

    fun rememberedEmulatedType(hostId: String): Int = fromStored(store.get(hostId)?.emulatedType ?: AUTO)

    fun rememberedAppId(hostId: String): String = store.get(hostId)?.lastAppId.orEmpty()

    fun rememberedAppName(hostId: String): String = store.get(hostId)?.lastAppName.orEmpty()

    suspend fun fetchAppList(hostId: String): List<MoonlightApp> =
        withContext(ioDispatcher) {
            val target = host.hostFor(hostId) ?: return@withContext emptyList()
            runCatching { pairingCoordinator.fetchAppList(target) }.getOrDefault(emptyList())
        }

    suspend fun fetchAppAssetBytes(
        hostId: String,
        appId: String,
    ): MoonlightHttpGateway.BinaryReply =
        withContext(ioDispatcher) {
            val target = host.hostFor(hostId) ?: return@withContext MoonlightHttpGateway.BinaryReply(0, ByteArray(0))
            val url = appAsset(target.address, target.httpsPort, deviceIdentity.deviceId, appId)
            gateway.getHttpsBytes(url, target.id)
        }

    fun setLocalPicturePacing(
        hostId: String,
        pacing: StreamFramePacing,
    ) {
        host.connectionFor(hostId)?.setPicturePacing(pacing.nativeCode)
    }

    suspend fun playAppStream(
        hostId: String,
        appId: String,
        appName: String,
        resolved: ResolvedStreamSettings,
        device: ViewerDeviceSource,
    ): Boolean =
        withContext(ioDispatcher) {
            val target = host.hostFor(hostId) ?: return@withContext false
            val conn = host.findOrCreateConnection(target)
            conn.updateHost(target)
            val info = hostFacts.state.value[hostId]
            val request = buildMoonlightPlayStreamRequest(target, info, appId, appName, resolved, device)
            sessionLauncher.openPlayStream(conn, target, request)
        }

    suspend fun reconfigureLiveStream(
        hostId: String,
        resolved: ResolvedStreamSettings,
        device: ViewerDeviceSource,
    ): Boolean =
        withContext(ioDispatcher) {
            val target = host.hostFor(hostId) ?: return@withContext false
            val conn = host.connectionFor(hostId) ?: return@withContext false
            val appId = conn.sessionAppId ?: store.get(hostId)?.lastAppId ?: return@withContext false
            val appName = conn.sessionAppName ?: store.get(hostId)?.lastAppName.orEmpty()
            val info = hostFacts.state.value[hostId]
            val request = buildMoonlightPlayStreamRequest(target, info, appId, appName, resolved, device)
            sessionLauncher.reconfigurePlayStream(conn, target, request)
        }
}

internal fun buildRememberedMoonlightRecord(
    host: MoonlightHost,
    known: RememberedMoonlight?,
    appId: String,
    appName: String,
    emulatedType: Int,
    paired: Boolean,
    answeredUniqueId: String,
): RememberedMoonlight =
    RememberedMoonlight(
        id = host.id,
        name = host.name,
        address = host.address,
        httpPort = host.httpPort,
        httpsPort = host.httpsPort,
        uniqueId = answeredUniqueId.ifEmpty { known?.uniqueId.orEmpty() },
        lastAppId = appId,
        lastAppName = appName,
        emulatedType = emulatedType,
        paired = paired || known?.paired == true,
    )
