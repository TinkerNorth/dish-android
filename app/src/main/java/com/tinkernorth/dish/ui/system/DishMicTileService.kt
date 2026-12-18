// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.system

import android.app.PendingIntent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.MicCaptureComposer
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.MicTileModel
import com.tinkernorth.dish.composer.MicTilePhase
import com.tinkernorth.dish.composer.micTileModelFor
import com.tinkernorth.dish.source.audio.micIndicatorStateOf
import com.tinkernorth.dish.source.notification.dishDeepLinkIntent
import dagger.hilt.android.AndroidEntryPoint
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

    override fun onStartListening() {
        super.onStartListening()
        renderCurrentState()
    }

    override fun onClick() {
        super.onClick()
        when (currentModel().phase) {
            MicTilePhase.LIVE -> toggleMicAndRefresh()
            MicTilePhase.MUTED -> {
                if (isLocked) {
                    unlockAndRun(::toggleMicAndRefresh)
                } else {
                    toggleMicAndRefresh()
                }
            }
            MicTilePhase.UNAVAILABLE -> {
                val launchIntent = dishDeepLinkIntent(this, "dish://controllers")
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
        micIndicator.toggleAll()
        renderCurrentState()
    }

    private fun currentModel(): MicTileModel = micTileModelFor(micIndicatorStateOf(micCapture.state.value))

    private fun renderCurrentState() {
        val tile = qsTile ?: return
        val model = currentModel()
        tile.label = getString(R.string.qs_tile_mic_label)
        val iconRes = if (model.phase == MicTilePhase.LIVE) R.drawable.ic_mic else R.drawable.ic_mic_off
        tile.icon = Icon.createWithResource(this, iconRes)
        tile.state =
            when (model.phase) {
                MicTilePhase.LIVE -> Tile.STATE_ACTIVE
                MicTilePhase.MUTED -> Tile.STATE_INACTIVE
                MicTilePhase.UNAVAILABLE -> Tile.STATE_UNAVAILABLE
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle =
                when (model.phase) {
                    MicTilePhase.LIVE -> getString(R.string.session_bar_mic_live)
                    MicTilePhase.MUTED -> getString(R.string.qs_tile_mic_muted)
                    MicTilePhase.UNAVAILABLE -> getString(R.string.qs_tile_mic_unavailable)
                }
        }
        tile.updateTile()
    }

    private companion object {
        const val MIC_TILE_REQUEST_CODE = 1002
    }
}
