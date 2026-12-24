// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.repository.SatelliteCapabilitiesRepository
import com.tinkernorth.dish.repository.SatelliteCatalogRepository
import javax.inject.Inject

/**
 * What the app knows about each satellite host, keyed by its id: the features it advertised,
 * its live runtime state, the per-controller motion backend status, its controller-type
 * catalog, and the probe that refreshes the first two.
 */
class SatelliteHostFacts
    @Inject
    constructor(
        val features: SatelliteHostFeaturesStore,
        val runtime: SatelliteHostRuntimeStore,
        val motionBackend: SatelliteMotionBackendStatusStore,
        val catalog: SatelliteCatalogRepository,
        val capabilities: SatelliteCapabilitiesRepository,
        val deviceName: DeviceNameStore,
        val pointerRefused: PointerRefusedStore,
        val screen: SatelliteScreenFacts,
    ) {
        internal constructor(
            features: SatelliteHostFeaturesStore,
            runtime: SatelliteHostRuntimeStore,
            motionBackend: SatelliteMotionBackendStatusStore,
            catalog: SatelliteCatalogRepository,
            capabilities: SatelliteCapabilitiesRepository,
            screen: SatelliteScreenFacts = SatelliteScreenFacts({ false }, ScreenGrantStore(), ScreenNoticeStore()),
        ) : this(
            features = features,
            runtime = runtime,
            motionBackend = motionBackend,
            catalog = catalog,
            capabilities = capabilities,
            deviceName = DeviceNameStore(null, DeviceNameStore.DEFAULT_FALLBACK),
            pointerRefused = PointerRefusedStore(),
            screen = screen,
        )

        fun migrateConnection(
            oldId: String,
            newId: String,
        ) {
            if (oldId == newId) return
            features.migrateConnection(oldId, newId)
            runtime.migrateConnection(oldId, newId)
            motionBackend.migrateConnection(oldId, newId)
            catalog.migrateConnection(oldId, newId)
            capabilities.migrateConnection(oldId, newId)
        }
    }
