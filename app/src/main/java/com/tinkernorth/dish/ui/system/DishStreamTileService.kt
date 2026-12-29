// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.system

import android.app.Activity
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.StreamTileModel
import com.tinkernorth.dish.composer.micTileModelFor
import com.tinkernorth.dish.composer.streamTileModelFor
import com.tinkernorth.dish.di.MainDispatcher
import com.tinkernorth.dish.runtime.StreamingStop
import com.tinkernorth.dish.source.notification.dishDeepLinkIntent
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Quick Settings tile showing live Dish streaming status. Tapping while streaming stops play
 * immediately; tapping while idle opens Dish via [TileServiceCompat.startActivityAndCollapse]
 * with zero deprecated APIs across API 24-37.
 */
@AndroidEntryPoint
class DishStreamTileService : TileService() {
    @Inject lateinit var play: PlayComposer

    @Inject lateinit var hub: ConnectionCoordinator

    @Inject lateinit var streamingStop: StreamingStop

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
            combine(play.state, hub.bindings, hub.connections, ::streamTileModelFor)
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
        if (isLocked) unlockAndRun(::performTileClick) else performTileClick()
    }

    private fun performTileClick() {
        when (val action = resolveStreamTileClick(currentModel(), hub.bindings.value, hub.connections.value)) {
            is QsStreamTileClickAction.StopStreaming -> {
                streamingStop.stopEverything()
                renderModel(action.optimistic)
            }
            is QsStreamTileClickAction.OpenDeepLink -> {
                val launchIntent = dishDeepLinkIntent(this, action.uri)
                val wrapper =
                    PendingIntentActivityWrapper(
                        this,
                        STREAM_TILE_REQUEST_CODE,
                        launchIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT,
                        false,
                    )
                TileServiceCompat.startActivityAndCollapse(this, wrapper)
            }
        }
    }

    private fun currentModel(): StreamTileModel =
        streamTileModelFor(
            playState = play.state.value,
            bindings = hub.bindings.value,
            connections = hub.connections.value,
        )

    private fun renderModel(model: StreamTileModel) {
        val tile = qsTile ?: return
        val spec = mapStreamTileVisual(model)
        tile.label = getString(spec.labelRes)
        tile.icon = Icon.createWithResource(this, spec.iconRes)
        tile.state = spec.tileState
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle =
                when (val sub = spec.subtitle) {
                    is QsTileSubtitle.Resource -> getString(sub.resId)
                    is QsTileSubtitle.Literal -> sub.text
                    is QsTileSubtitle.StreamingPlurals ->
                        resources.getQuantityString(R.plurals.qs_tile_streaming_subtitle, sub.padCount, sub.hostName, sub.padCount)
                }
        }
        tile.updateTile()
    }

    private companion object {
        const val STREAM_TILE_REQUEST_CODE = 1001
    }
}

fun requestAddDishQuickSettingsTile(activity: Activity) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val statusBar = activity.getSystemService(StatusBarManager::class.java) ?: return
    val component = ComponentName(activity.applicationContext, DishStreamTileService::class.java)
    val label = activity.getString(R.string.qs_tile_stream_label)
    val icon = Icon.createWithResource(activity.applicationContext, R.drawable.ic_dish_connected)
    statusBar.requestAddTileService(
        component,
        label,
        icon,
        ContextCompat.getMainExecutor(activity),
        NoOpTileAddConsumer,
    )
}

private object NoOpTileAddConsumer : java.util.function.Consumer<Int> {
    override fun accept(t: Int) = Unit
}

class DishTileStateObserver
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val play: PlayComposer,
        private val hub: ConnectionCoordinator,
        private val micIndicator: MicIndicatorCoordinator,
        private val scope: CoroutineScope,
    ) {
        fun start() {
            scope.launch {
                combine(play.state, hub.bindings, hub.connections, ::streamTileModelFor)
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { requestListening(DishStreamTileService::class.java) }
            }
            scope.launch {
                micIndicator.state
                    .map(::micTileModelFor)
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { requestListening(DishMicTileService::class.java) }
            }
        }

        private fun requestListening(serviceClass: Class<out TileService>) {
            val error =
                runCatching {
                    TileService.requestListeningState(context, ComponentName(context, serviceClass))
                }.exceptionOrNull()
            if (error != null) {
                Log.d(TILE_LOG_TAG, "Tile refresh skipped for ${serviceClass.simpleName}", error)
            }
        }
    }

private const val TILE_LOG_TAG = "DishTileStateObserver"
