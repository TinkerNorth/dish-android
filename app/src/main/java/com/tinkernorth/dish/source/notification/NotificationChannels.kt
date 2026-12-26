// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.notification

import android.content.Context
import androidx.annotation.StringRes
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat
import com.tinkernorth.dish.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

// A person's choices for a channel hang on its id, so these never change.
const val STREAMING_CHANNEL = "dish.streaming"
const val SOUND_CHANNEL = "dish.sound"
const val MOONLIGHT_CHANNEL = "dish.moonlight"
internal const val LEAVING_CHANNEL = "dish.leaving"

// One of Dish's notification channels: its words and how loudly Android may show it.
internal data class ChannelSpec(
    val id: String,
    @param:StringRes val nameRes: Int,
    @param:StringRes val descriptionRes: Int,
    val importance: Int,
    val isSilent: Boolean,
)

// The two session channels are quiet status lines. The leaving channel stands in for a toast
// Android would not show, so it pops up as the toast would have, without a sound.
internal val DISH_CHANNELS: List<ChannelSpec> =
    listOf(
        ChannelSpec(
            id = STREAMING_CHANNEL,
            nameRes = R.string.streaming_channel_name,
            descriptionRes = R.string.streaming_channel_description,
            importance = NotificationManagerCompat.IMPORTANCE_LOW,
            isSilent = false,
        ),
        ChannelSpec(
            id = SOUND_CHANNEL,
            nameRes = R.string.sound_channel_name,
            descriptionRes = R.string.sound_channel_description,
            importance = NotificationManagerCompat.IMPORTANCE_LOW,
            isSilent = false,
        ),
        ChannelSpec(
            id = MOONLIGHT_CHANNEL,
            nameRes = R.string.ml_service_channel_name,
            descriptionRes = R.string.ml_service_channel_description,
            importance = NotificationManagerCompat.IMPORTANCE_LOW,
            isSilent = false,
        ),
        ChannelSpec(
            id = LEAVING_CHANNEL,
            nameRes = R.string.leave_channel_name,
            descriptionRes = R.string.leave_channel_description,
            importance = NotificationManagerCompat.IMPORTANCE_HIGH,
            isSilent = true,
        ),
    )

/**
 * Dish's notification channels, declared in one place. Android keeps a channel's name and
 * description as they were when it was made, and declaring a channel that exists changes only
 * those words: so they are declared at every process start and again when the phone's language
 * changes, and a person never reads a channel in a language they have left.
 */
@Singleton
class NotificationChannels
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        fun declare() {
            NotificationManagerCompat.from(context).createNotificationChannelsCompat(DISH_CHANNELS.map(::channelOf))
        }

        private fun channelOf(spec: ChannelSpec): NotificationChannelCompat {
            val channel =
                NotificationChannelCompat
                    .Builder(spec.id, spec.importance)
                    .setName(context.getString(spec.nameRes))
                    .setDescription(context.getString(spec.descriptionRes))
                    .setShowBadge(false)
            if (spec.isSilent) channel.setSound(null, null).setVibrationEnabled(false)
            return channel.build()
        }
    }
