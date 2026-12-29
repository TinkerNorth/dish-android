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
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.StreamTileModel
import com.tinkernorth.dish.composer.StreamTilePhase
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
 * with zero deprecated APIs across API 24–37.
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
        if (isLocked) {
            unlockAndRun(::performTileClick)
        } else {
            performTileClick()
        }
    }

    private fun performTileClick() {
        val model = currentModel()
        if (model.phase == StreamTilePhase.STREAMING) {
            val optimistic =
                streamTileModelFor(
                    playState = PlayState(),
                    bindings = hub.bindings.value,
                    connections = hub.connections.value,
                )
            streamingStop.stopEverything()
            renderModel(optimistic)
            return
        }
        val launchIntent = dishDeepLinkIntent(this, "dish://home")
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

    private fun currentModel(): StreamTileModel =
        streamTileModelFor(
            playState = play.state.value,
            bindings = hub.bindings.value,
            connections = hub.connections.value,
        )

    private fun renderModel(model: StreamTileModel) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.qs_tile_stream_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_dish_connected)
        tile.state =
            when (model.phase) {
                StreamTilePhase.STREAMING -> Tile.STATE_ACTIVE
                StreamTilePhase.READY, StreamTilePhase.IDLE -> Tile.STATE_INACTIVE
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle =
                when (model.phase) {
                    StreamTilePhase.STREAMING ->
                        model.hostName?.let { host ->
                            resources.getQuantityString(R.plurals.qs_tile_streaming_subtitle, model.padCount, host, model.padCount)
                        } ?: getString(R.string.dish_streaming)
                    StreamTilePhase.READY -> model.hostName ?: getString(R.string.dish_ready)
                    StreamTilePhase.IDLE -> getString(R.string.qs_tile_idle_subtitle)
                }
        }
        tile.updateTile()
    }

    private companion object {
        const val STREAM_TILE_REQUEST_CODE = 1001
    }
}

/**
 * Prompts Android 13+ (API 33+) system sheet to add [DishStreamTileService] to Quick Settings.
 */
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

/**
 * Requests Android Quick Settings tile refreshes strictly on distinct state transitions so
 * active tiles reflect streaming and microphone changes without polling or 500 ms telemetry churn.
 */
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
