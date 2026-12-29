// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.system

import android.app.PendingIntent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.tinkernorth.dish.composer.MicCaptureComposer
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.MicTileModel
import com.tinkernorth.dish.composer.MicTilePhase
import com.tinkernorth.dish.composer.micTileModelFor
import com.tinkernorth.dish.di.MainDispatcher
import com.tinkernorth.dish.source.audio.MicCapturePlan
import com.tinkernorth.dish.source.audio.micIndicatorStateOf
import com.tinkernorth.dish.source.notification.dishDeepLinkIntent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Quick Settings tile for toggling controller microphone mute. Muting runs immediately; unmuting
 * while the device is locked requires [unlockAndRun] so an unauthenticated lock-screen tap can
 * never open the microphone.
 */
@AndroidEntryPoint
class DishMicTileService : TileService() {
    @Inject lateinit var micCapture: MicCaptureComposer

    @Inject lateinit var micIndicator: MicIndicatorCoordinator

    @Inject
    @MainDispatcher
    lateinit var mainDispatcher: CoroutineDispatcher

    private var listeningScope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        renderModel(currentModel())
        listeningScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
        listeningScope = scope
        scope.launch {
            micCapture.state
                .map(::modelForPlan)
                .distinctUntilChanged()
                .drop(1)
                .collect(::renderModel)
        }
    }

    override fun onStopListening() {
        listeningScope?.cancel()
        listeningScope = null
        super.onStopListening()
    }

    override fun onDestroy() {
        listeningScope?.cancel()
        listeningScope = null
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        when (val action = resolveMicTileClick(currentModel(), isLocked)) {
            is QsMicTileClickAction.ToggleMic -> {
                if (action.requiresUnlock) unlockAndRun(::toggleMicAndRefresh) else toggleMicAndRefresh()
            }
            is QsMicTileClickAction.OpenDeepLink -> {
                val launchIntent = dishDeepLinkIntent(this, action.uri)
                val wrapper =
                    PendingIntentActivityWrapper(
                        this,
                        MIC_TILE_REQUEST_CODE,
                        launchIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT,
                        false,
                    )
                TileServiceCompat.startActivityAndCollapse(this, wrapper)
            }
        }
    }

    private fun toggleMicAndRefresh() {
        val optimistic = optimisticMicModelAfterToggle(currentModel())
        micIndicator.toggleAll()
        renderModel(optimistic)
    }

    private fun currentModel(): MicTileModel = modelForPlan(micCapture.state.value)

    private fun modelForPlan(plan: MicCapturePlan): MicTileModel = micTileModelFor(micIndicatorStateOf(plan))

    private fun renderModel(model: MicTileModel) {
        val tile = qsTile ?: return
        val spec = mapMicTileVisual(model)
        tile.label = getString(spec.labelRes)
        tile.icon = Icon.createWithResource(this, spec.iconRes)
        tile.state = spec.tileState
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val sub = spec.subtitle as QsTileSubtitle.Resource
            tile.subtitle = getString(sub.resId)
        }
        tile.updateTile()
    }

    private companion object {
        const val MIC_TILE_REQUEST_CODE = 1002
    }
}

internal fun optimisticMicModelAfterToggle(current: MicTileModel): MicTileModel =
    when (current.phase) {
        MicTilePhase.LIVE -> MicTileModel(MicTilePhase.MUTED)
        MicTilePhase.MUTED -> MicTileModel(MicTilePhase.LIVE)
        MicTilePhase.UNAVAILABLE -> current
    }
