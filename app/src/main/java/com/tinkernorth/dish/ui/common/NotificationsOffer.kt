// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.hostLabelOf
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.notification.NotificationAccess
import com.tinkernorth.dish.source.notification.NotificationAccessSource
import com.tinkernorth.dish.source.store.NotificationAskStore
import com.tinkernorth.dish.source.store.NotificationAsks
import com.tinkernorth.dish.source.system.TvFormFactor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

// The offer is made once: the first time a Direct pad plays while Dish cannot show the notification
// that says so.
internal fun notificationsOfferIsDue(
    play: PlayState,
    access: NotificationAccess,
    answered: Boolean,
): Boolean {
    val aDirectPadPlays = play.playingWithoutTheWindow.isNotEmpty()
    val isHidden = access != NotificationAccess.ALLOWED
    return !answered && aDirectPadPlays && isHidden
}

private fun offerDue(
    play: PlayState,
    access: NotificationAccess,
    asks: NotificationAsks,
): Boolean = notificationsOfferIsDue(play, access, asks.offerAnswered)

// What the offer hands back to the screen that showed it.
internal enum class OfferAnswer { TURN_ON, NOT_NOW }

internal const val OFFER_ANSWER_KEY = "com.tinkernorth.dish.NOTIFICATIONS_OFFER"
internal const val OFFER_ANSWER = "answer"
internal const val OFFER_HOST = "host"
internal const val OFFER_TAG = "notifications_offer"
private const val LATER_KEY = "notifications-later"

internal fun offerAnswerIn(result: Bundle): OfferAnswer {
    val named = result.getString(OFFER_ANSWER)
    return OfferAnswer.entries.firstOrNull { it.name == named } ?: OfferAnswer.NOT_NOW
}

// What a screen needs to make the offer, gathered once so each screen asks for one thing.
@Singleton
class NotificationsOffers
    @Inject
    constructor(
        private val play: PlayComposer,
        private val access: NotificationAccessSource,
        private val asks: NotificationAskStore,
        private val notificationsAsks: NotificationsAsks,
        private val notifications: DishNotifications,
        private val hub: ConnectionCoordinator,
        private val tvFormFactor: TvFormFactor,
    ) {
        // While the screen is being created, which is when it may still take a result callback.
        fun attach(activity: AppCompatActivity) {
            if (!tvFormFactor.policy.postsNotifications) return
            NotificationsOfferHost(activity, play, access, asks, notifications, hub, notificationsAsks).install()
        }
    }

/**
 * The notifications offer on one screen: shown while that screen is the one in front and the offer
 * is due, as a dialog that outlives a rotation, and answered here. Installed beside the gamepad host
 * on every screen, so it comes up wherever a person is when their first Direct pad plays.
 */
class NotificationsOfferHost internal constructor(
    private val activity: AppCompatActivity,
    private val play: PlayComposer,
    private val access: NotificationAccessSource,
    private val asks: NotificationAskStore,
    private val notifications: DishNotifications,
    private val hub: ConnectionCoordinator,
    notificationsAsks: NotificationsAsks,
) {
    private val ask = notificationsAsks.register(activity, ::sayTheWayBack)

    internal fun install() {
        activity.supportFragmentManager.setFragmentResultListener(OFFER_ANSWER_KEY, activity) { _, result -> onAnswer(result) }
        activity.lifecycleScope.launch { activity.repeatOnLifecycle(Lifecycle.State.RESUMED) { due().collect(::offerIfDue) } }
    }

    private fun due(): Flow<Boolean> = combine(play.state, access.state, asks.state, ::offerDue).distinctUntilChanged()

    private fun offerIfDue(isDue: Boolean) {
        val fragments = activity.supportFragmentManager
        val isOffered = fragments.findFragmentByTag(OFFER_TAG) != null
        if (!isDue || isOffered || fragments.isStateSaved) return
        notificationsOfferDialogFor(theHostItPlaysTo()).show(fragments, OFFER_TAG)
    }

    private fun theHostItPlaysTo(): String? =
        hostLabelOf(play.state.value.playingWithoutTheWindow, hub.bindings.value, hub.connections.value)

    private fun onAnswer(result: Bundle) {
        asks.noteOfferAnswered()
        when (offerAnswerIn(result)) {
            OfferAnswer.TURN_ON -> ask.turnOn()
            OfferAnswer.NOT_NOW -> sayTheWayBack()
        }
    }

    private fun sayTheWayBack() {
        notifications.info(
            title = activity.getString(R.string.notifications_later),
            glyph = R.drawable.ic_notifications,
            action = DishNotification.Action(activity.getString(R.string.action_open_settings), ::openSettings),
            key = LATER_KEY,
            durationMs = DishNotification.DURATION_LONG,
        )
    }

    private fun openSettings() = DishNavigator(activity).toSettings()
}
