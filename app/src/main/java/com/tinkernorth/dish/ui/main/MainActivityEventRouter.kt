// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.AwayNumbers
import com.tinkernorth.dish.composer.PlayAutoBindUndoToken
import com.tinkernorth.dish.composer.PlayDomainEvent
import com.tinkernorth.dish.composer.PlayDomainNotice
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.initialPlayLayerFor
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.system.StoppedInBackground
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.connections.postMoonlightEventNotification
import com.tinkernorth.dish.ui.screens.DishPlace
import com.tinkernorth.dish.ui.screens.formatPlayNotice
import com.tinkernorth.dish.ui.screens.soundEndedStringRes

/** Narrow UI feedback sink owned by [MainActivity] so [MainActivityEventRouter] stays 100% JVM-testable. */
internal interface MainUiFeedbackSink {
    fun showSnackbar(message: String)

    fun showAutoBindUndo(token: PlayAutoBindUndoToken)

    fun openPlaySurface(
        connectionId: String,
        initialLayer: PlayLayer,
    )

    fun openPairing(server: DiscoveredServer)

    fun openPairingById(connectionId: String)

    fun onPairingError(
        message: String,
        error: ConnectionError?,
    )

    fun selectPlace(place: DishPlace)

    fun openAppSettings()
}

/** Narrow string and error formatting adapter for [MainActivityEventRouter]. */
internal interface MainEventCopy {
    fun string(
        @StringRes resId: Int,
    ): String

    fun string(
        @StringRes resId: Int,
        vararg args: Any,
    ): String

    fun quantityString(
        @PluralsRes resId: Int,
        quantity: Int,
        vararg args: Any,
    ): String

    fun connectionErrorBody(error: ConnectionError): String

    fun formatPlayNotice(notice: PlayDomainNotice): String

    fun postMoonlightEvent(
        notifications: DishNotifications,
        event: MoonlightConnectionEvent,
    )
}

internal class ContextMainEventCopy(
    private val context: Context,
) : MainEventCopy {
    override fun string(resId: Int): String = context.getString(resId)

    override fun string(
        resId: Int,
        vararg args: Any,
    ): String = context.getString(resId, *args)

    override fun quantityString(
        resId: Int,
        quantity: Int,
        vararg args: Any,
    ): String = context.resources.getQuantityString(resId, quantity, *args)

    override fun connectionErrorBody(error: ConnectionError): String = connectionErrorWords(error, ContextStringLookup(context)).body

    override fun formatPlayNotice(notice: PlayDomainNotice): String = formatPlayNotice(context, notice)

    override fun postMoonlightEvent(
        notifications: DishNotifications,
        event: MoonlightConnectionEvent,
    ) = postMoonlightEventNotification(context, notifications, event)
}

/**
 * Pure event-to-notification/snackbar router extracted from [MainActivity].
 * Holds zero `Activity` references so all lifecycle event streams can be verified directly on JVM.
 */
internal class MainActivityEventRouter(
    private val copy: MainEventCopy,
    private val notifications: DishNotifications,
    private val sink: MainUiFeedbackSink,
    private val isTelevision: Boolean,
    private val currentBindings: () -> Map<String, String>,
    private val acknowledgeBackgroundStop: () -> Unit,
    private val acknowledgeAwayNumbers: () -> Unit,
    private val dismissBindingApplyResult: () -> Unit,
) {
    fun handleMainEvent(event: MainEvent) {
        when (event) {
            is MainEvent.ShowConnectionError -> {
                val body = copy.connectionErrorBody(event.error)
                sink.onPairingError(body, event.error)
                notifications.warn(title = body, glyph = R.drawable.ic_satellite_off)
            }
            is MainEvent.ShowPairingDialog -> sink.openPairingById(event.connectionId)
            MainEvent.ShowSteamBlePermissionNeeded -> showSteamBlePermissionNeeded()
        }
    }

    fun handleSatelliteEvent(event: ConnectionEvent) {
        when (event) {
            is ConnectionEvent.PairingRequired -> sink.openPairing(event.server)
            is ConnectionEvent.Error -> sink.onPairingError(copy.connectionErrorBody(event.error), event.error)
        }
    }

    fun handleMoonlightEvent(event: MoonlightConnectionEvent) = copy.postMoonlightEvent(notifications, event)

    fun handleBindingApplyState(state: ApplyState) {
        val finished = state as? ApplyState.Finished ?: return
        if (finished.errorMessage != null) return
        dismissBindingApplyResult()
        val warning = finished.warningMessage
        if (warning != null) {
            notifications.postDeferred(
                severity = DishNotification.Severity.WARN,
                title = copy.string(R.string.binding_apply_warn_title),
                body = warning,
            )
        } else {
            sink.showSnackbar(
                copy.string(R.string.binding_apply_success_detail, finished.controllerName, finished.hostName),
            )
        }
    }

    fun handlePlayDomainEvent(event: PlayDomainEvent) {
        when (event) {
            is PlayDomainEvent.OpenPlaySurface ->
                sink.openPlaySurface(
                    connectionId = event.connectionId,
                    initialLayer =
                        if (isTelevision) {
                            PlayLayer.NONE
                        } else {
                            initialPlayLayerFor(event.connectionId, currentBindings())
                        },
                )
            is PlayDomainEvent.AutoBoundControllers -> sink.showAutoBindUndo(event.token)
            PlayDomainEvent.ShowSoundFailed -> sink.showSnackbar(copy.string(R.string.dish_couldn_t_play_the_sound))
            is PlayDomainEvent.ShowSoundEnded ->
                if (!isTelevision) sink.showSnackbar(copy.string(soundEndedStringRes(event.message)))
            is PlayDomainEvent.ShowNotice -> sink.showSnackbar(copy.formatPlayNotice(event.notice))
        }
    }

    fun handleBackgroundStop(stopped: StoppedInBackground?) {
        if (stopped == null) return
        notifications.warn(
            glyph = R.drawable.ic_satellite_off,
            title = copy.string(R.string.stopped_in_background_title),
            body = copy.string(stoppedInBackgroundBodyFor(stopped)),
            action =
                if (offersAppSettingsFor(stopped)) {
                    DishNotification.Action(copy.string(R.string.stopped_in_background_action), sink::openAppSettings)
                } else {
                    null
                },
            key = "stopped-in-background",
        )
        acknowledgeBackgroundStop()
    }

    fun handleTimeAway(numbers: AwayNumbers?) {
        if (numbers == null) return
        notifications.info(
            glyph = R.drawable.ic_satellite_connected,
            title = copy.quantityString(R.plurals.away_title, numbers.minutes, numbers.minutes),
            body = awayLinesFor(numbers).joinToString(separator = "\n", transform = ::awayLineText).ifEmpty { null },
            key = "away-numbers",
            durationMs = DishNotification.DURATION_LONG,
        )
        acknowledgeAwayNumbers()
    }

    fun handleBtRegistryError(message: String) {
        notifications.error(
            title = copy.string(R.string.dish_bluetooth),
            body = message,
            glyph = R.drawable.ic_bluetooth_off,
        )
    }

    fun handleLocalNetworkPermissionDenied() {
        notifications.warn(
            glyph = R.drawable.ic_satellite_off,
            title = copy.string(R.string.notif_local_network_title),
            body = copy.string(R.string.notif_local_network_body),
            action = DishNotification.Action(label = copy.string(R.string.action_open_settings), sink::openAppSettings),
            key = "local-network-permission",
        )
    }

    private fun showSteamBlePermissionNeeded() {
        notifications.warn(
            glyph = R.drawable.ic_gamepad,
            title = copy.string(R.string.notif_steam_ble_permission_title),
            body = copy.string(R.string.notif_steam_ble_permission_body),
            action = DishNotification.Action(label = copy.string(R.string.action_open), ::openConnectionsPlace),
            key = "steam-ble-permission",
        )
    }

    private fun openConnectionsPlace() {
        sink.selectPlace(DishPlace.CONNECTIONS)
    }

    private fun awayLineText(line: AwayLine): String =
        when (line) {
            is AwayLine.Checks -> copy.string(R.string.away_checks, line.answered, line.sent)
            is AwayLine.Drops -> copy.quantityString(R.plurals.away_drops, line.count, line.count)
        }
}
