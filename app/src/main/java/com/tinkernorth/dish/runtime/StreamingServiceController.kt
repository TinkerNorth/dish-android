// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.runtime

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.tinkernorth.dish.architecture.abstracts.AbstractController
import com.tinkernorth.dish.composer.ServiceLife
import com.tinkernorth.dish.composer.StreamingServiceLiveness
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.source.usb.directClaimCount
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StreamingServiceController
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val wakeState: WakeStateController,
        private val usbGamepadManager: UsbGamepadManager,
        private val liveness: StreamingServiceLiveness,
        private val crashReporting: CrashReportingController,
        scope: CoroutineScope,
        private val tvFormFactor: TvFormFactor,
    ) : AbstractController<StreamingServiceController.Input>(scope) {
        internal constructor(
            context: Context,
            wakeState: WakeStateController,
            usbGamepadManager: UsbGamepadManager,
            liveness: StreamingServiceLiveness,
            crashReporting: CrashReportingController,
            scope: CoroutineScope,
        ) : this(
            context = context,
            wakeState = wakeState,
            usbGamepadManager = usbGamepadManager,
            liveness = liveness,
            crashReporting = crashReporting,
            scope = scope,
            tvFormFactor = TvFormFactor(isTelevision = false),
        )

        data class Input(
            val work: Int,
            val life: ServiceLife,
        )

        private var lastWork = 0
        private var startPending = false

        override fun upstream(): Flow<Input> =
            combine(
                wakeState.streamingSlotCount,
                wakeState.isPlayingSoundAlone,
                usbGamepadManager.controllersByUnit,
                liveness.state,
            ) { slots, playingSoundAlone, controllers, life ->
                Input(slots + controllers.directClaimCount() + (if (playingSoundAlone) 1 else 0), life)
            }

        override fun onStarting() {
            lastWork = 0
            startPending = false
        }

        // A start is pending until the service is seen up, or gone again: one whose own foreground
        // start was refused never comes up, and the next rising work asks for it again. On a TV,
        // Dish never runs a background foreground service (D-92).
        override fun apply(value: Input) {
            if (tvFormFactor.isTelevision) return
            val rising = value.work > 0 && lastWork <= 0
            lastWork = value.work
            when (value.life) {
                ServiceLife.LIVE -> {
                    startPending = false
                    return
                }
                ServiceLife.GONE -> startPending = false
                ServiceLife.STARTING -> Unit
            }
            if (rising && !startPending) startService()
        }

        private fun startService() {
            liveness.markStarting()
            startPending =
                try {
                    ContextCompat.startForegroundService(context, Intent(context, StreamingService::class.java))
                    true
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "foreground service start refused: ${e.message}")
                    crashReporting.recordNonFatal(e)
                    liveness.markGone()
                    false
                }
        }

        private companion object {
            const val TAG = "StreamingServiceController"
        }
    }
