// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.di

import android.os.SystemClock
import android.util.Log
import com.tinkernorth.dish.composer.BindingOrchestratorPort
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionDetailCopy
import com.tinkernorth.dish.composer.HostStateCleanup
import com.tinkernorth.dish.composer.HostStateCleanupPort
import com.tinkernorth.dish.composer.ScreenControlPort
import com.tinkernorth.dish.composer.StreamingRunPort
import com.tinkernorth.dish.core.jni.DefaultPlaySurfaceNativeGateway
import com.tinkernorth.dish.core.jni.PlaySurfaceNativeGateway
import com.tinkernorth.dish.core.model.CoreLogSink
import com.tinkernorth.dish.core.model.ElapsedClock
import com.tinkernorth.dish.core.net.HostPinStore
import com.tinkernorth.dish.core.net.LanDiscoverySource
import com.tinkernorth.dish.core.net.SatellitePairingPort
import com.tinkernorth.dish.core.net.WakeOnLanPort
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.runtime.AndroidConnectionDetailCopy
import com.tinkernorth.dish.runtime.StreamingLifecycle
import com.tinkernorth.dish.source.connection.MdnsDiscovery
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.WakeOnLanCoordinator
import com.tinkernorth.dish.source.screen.NativeScreenViewers
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenViewers
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Hilt bindings connecting pure `core/` and `composer/` ports to their platform implementations. */
@Module
@InstallIn(SingletonComponent::class)
object PortsModule {
    @Provides
    @Singleton
    fun provideCoreLogSink(): CoreLogSink = AndroidCoreLogSink()

    @Provides
    @Singleton
    fun provideElapsedClock(): ElapsedClock = AndroidElapsedClock()

    @Provides
    @Singleton
    fun provideHostPinStore(repo: SatellitePinRepository): HostPinStore = repo

    @Provides
    @Singleton
    fun provideLanDiscoverySource(mdns: MdnsDiscovery): LanDiscoverySource = mdns

    @Provides
    @Singleton
    fun provideConnectionDetailCopy(copy: AndroidConnectionDetailCopy): ConnectionDetailCopy = copy

    @Provides
    @Singleton
    fun provideStreamingRunPort(lifecycle: StreamingLifecycle): StreamingRunPort = lifecycle

    @Provides
    @Singleton
    fun provideScreenViewers(viewers: NativeScreenViewers): ScreenViewers = viewers

    @Provides
    @Singleton
    fun provideScreenControlPort(controller: ScreenController): ScreenControlPort = controller

    @Provides
    @Singleton
    fun provideBindingOrchestratorPort(coordinator: ConnectionCoordinator): BindingOrchestratorPort = coordinator

    @Provides
    @Singleton
    fun provideWakeOnLanPort(coordinator: WakeOnLanCoordinator): WakeOnLanPort = coordinator

    @Provides
    @Singleton
    fun provideHostStateCleanupPort(cleanup: HostStateCleanup): HostStateCleanupPort = cleanup

    @Provides
    @Singleton
    fun provideSatellitePairingPort(manager: SatelliteConnectionManager): SatellitePairingPort = manager

    @Provides
    @Singleton
    fun providePlaySurfaceNativeGateway(gateway: DefaultPlaySurfaceNativeGateway): PlaySurfaceNativeGateway = gateway
}

private class AndroidElapsedClock : ElapsedClock {
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
}

private class AndroidCoreLogSink : CoreLogSink {
    override fun info(
        tag: String,
        message: String,
    ) {
        Log.i(tag, message)
    }

    override fun warn(
        tag: String,
        message: String,
    ) {
        Log.w(tag, message)
    }

    override fun error(
        tag: String,
        message: String,
    ) {
        Log.e(tag, message)
    }
}
