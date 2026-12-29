// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.di

import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.lifecycle.LifecycleRegistry
import com.tinkernorth.dish.composer.BindingOrchestratorPort
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.LifecycleRegistryFactory
import com.tinkernorth.dish.composer.ScreenControlPort
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.jni.DefaultPlaySurfaceNativeGateway
import com.tinkernorth.dish.core.jni.PlaySurfaceNativeGateway
import com.tinkernorth.dish.core.net.SatellitePairingPort
import com.tinkernorth.dish.core.net.WakeOnLanPort
import com.tinkernorth.dish.repository.KeystoreSecretSealer
import com.tinkernorth.dish.repository.SecretSealer
import com.tinkernorth.dish.source.bluetooth.AndroidHidProxyClient
import com.tinkernorth.dish.source.bluetooth.BluetoothDeviceScanner
import com.tinkernorth.dish.source.bluetooth.BluetoothHidSession
import com.tinkernorth.dish.source.bluetooth.HidProxyClient
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.WakeOnLanCoordinator
import com.tinkernorth.dish.source.screen.NativeScreenViewers
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenViewers
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MainDispatcher

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    // SupervisorJob + handler: one composer's combine throwing must not silently
    // kill its collection or cancel siblings.
    @Provides
    @Singleton
    fun provideSecretSealer(): SecretSealer = KeystoreSecretSealer()

    @Provides
    @Singleton
    fun provideApplicationScope(): CoroutineScope {
        val handler =
            CoroutineExceptionHandler { ctx, throwable ->
                Log.e(
                    "DishAppScope",
                    "Uncaught exception in application scope (job=${ctx[kotlinx.coroutines.Job]})",
                    throwable,
                )
            }
        return CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
    }

    // Injected so tests can swap in UnconfinedTestDispatcher.
    @Provides
    @Singleton
    @IoDispatcher
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    @MainDispatcher
    fun provideMainDispatcher(): CoroutineDispatcher = Dispatchers.Main.immediate

    @Provides
    @Singleton
    fun provideLifecycleRegistryFactory(): LifecycleRegistryFactory = LifecycleRegistryFactory(::LifecycleRegistry)

    @Provides
    @Singleton
    fun provideJson(): Json =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
        }

    // Fresh client per session: Android's profile-proxy binding is single-use.
    @Provides
    @Singleton
    fun provideHidProxyFactory(
        @ApplicationContext context: Context,
    ): @JvmSuppressWildcards () -> HidProxyClient =
        {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                AndroidHidProxyClient(context)
            } else {
                UnavailableHidProxyClient()
            }
        }

    @Provides
    @Singleton
    fun provideBluetoothHidSession(factory: @JvmSuppressWildcards () -> HidProxyClient): BluetoothHidSession = BluetoothHidSession(factory)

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
    fun provideSatellitePairingPort(manager: SatelliteConnectionManager): SatellitePairingPort = manager

    @Provides
    @Singleton
    fun providePlaySurfaceNativeGateway(gateway: DefaultPlaySurfaceNativeGateway): PlaySurfaceNativeGateway = gateway

    // The pad-audio route lookup the capture and playback engines depend on, bound to the real
    // registry-backed one. An interface because a device with no pad endpoints is a legitimate
    // implementation, and because the engines have no business knowing a slot id is a device id.
    @Provides
    @Singleton
    fun provideSlotAudioRoutes(
        routing: com.tinkernorth.dish.source.audio.PadAudioRouting,
    ): com.tinkernorth.dish.source.audio.SlotAudioRoutes = routing

    // The Moonlight client identity is keystore-backed; bind the interface the
    // pairing/gateway code depends on to the concrete provider.
    @Provides
    @Singleton
    fun provideMoonlightIdentity(
        provider: com.tinkernorth.dish.source.connection.moonlight.MoonlightIdentityProvider,
    ): com.tinkernorth.dish.core.net.moonlight.MoonlightIdentity = provider

    // Adapter resolved per call so a runtime BT toggle is reflected without re-injection.
    @Provides
    @Singleton
    fun provideBluetoothDeviceScanner(
        @ApplicationContext context: Context,
    ): BluetoothDeviceScanner =
        BluetoothDeviceScanner(context) {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        }
}

private class UnavailableHidProxyClient : HidProxyClient {
    override fun isAdapterEnabled(): Boolean = false

    override fun acquire(events: HidProxyClient.Events) {
        events.onError("Bluetooth HID Device requires Android 9+")
    }

    override fun registerApp(profile: GamepadProfile) = Unit

    override fun connectToHost(mac: String) = Unit

    override fun disconnectCurrentHost() = Unit

    override fun findOsConnectedHost(mac: String): String? = null

    override fun sendReport(report: ByteArray): Boolean = false

    override fun unregisterAndRelease() = Unit
}
