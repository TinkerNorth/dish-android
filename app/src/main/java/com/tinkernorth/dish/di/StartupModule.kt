// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

@Module
@InstallIn(SingletonComponent::class)
abstract class StartupModule {
    @Binds
    @IntoSet
    abstract fun bindProcessDefaults(impl: ProcessDefaultsInitializer): ProcessInitializer

    @Binds
    @IntoSet
    @DeferredStartup
    abstract fun bindSatelliteMetadata(impl: SatelliteMetadataInitializer): ProcessInitializer

    @Binds
    @IntoSet
    abstract fun bindStreamingCore(impl: StreamingCoreInitializer): NativeStartupInitializer

    @Binds
    @IntoSet
    abstract fun bindSessionObservers(impl: SessionObserversInitializer): NativeStartupInitializer

    @Binds
    @IntoSet
    abstract fun bindHardwareInput(impl: HardwareInputInitializer): NativeStartupInitializer

    @Binds
    @IntoSet
    abstract fun bindInputLifecycleObservers(impl: InputLifecycleObserversInitializer): NativeStartupInitializer

    @Binds
    @IntoSet
    abstract fun bindBluetoothObservers(impl: BluetoothObserversInitializer): NativeStartupInitializer

    @Binds
    @IntoSet
    @DeferredStartup
    abstract fun bindAudioEngines(impl: AudioEnginesInitializer): NativeStartupInitializer

    @Binds
    @IntoSet
    abstract fun bindNativeBridges(impl: NativeBridgesInitializer): NativeStartupInitializer

    @Binds
    @IntoSet
    abstract fun bindBackgroundLifecycle(impl: BackgroundLifecycleInitializer): NativeStartupInitializer

    @Binds
    @IntoSet
    @DeferredStartup
    abstract fun bindDiagnosticsAndDatabase(impl: DiagnosticsAndDatabaseInitializer): NativeStartupInitializer

    @Binds
    @IntoSet
    @DeferredStartup
    abstract fun bindSystemEcosystem(impl: SystemEcosystemInitializer): NativeStartupInitializer
}
