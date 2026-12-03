// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.app.Dialog
import android.content.DialogInterface
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.AwayPlay
import com.tinkernorth.dish.composer.offersTheTileFromTheNotification
import com.tinkernorth.dish.databinding.DialogNotificationsOfferBinding
import com.tinkernorth.dish.source.system.TileSupport
import com.tinkernorth.dish.source.system.tileSupportFor

private const val ONE_PAD = 1

internal fun notificationsOfferDialogFor(host: String?): NotificationsOfferDialog =
    NotificationsOfferDialog().apply { arguments = Bundle().apply { putString(OFFER_HOST, host) } }

private fun resultFor(answer: OfferAnswer): Bundle = Bundle().apply { putString(OFFER_ANSWER, answer.name) }

// The picture is of the notification while Dish plays in the background, so it carries the tile's
// button only on a phone whose notification would.
internal fun previewShowsTheTileButton(tile: TileSupport): Boolean = offersTheTileFromTheNotification(AwayPlay.STREAMING, tile)

/**
 * What notifications give a person who plays in the background, with a picture of the streaming
 * notification drawn from its own words, so it is in their language and theme and cannot drift
 * from the real one. The answer goes back to the screen as a fragment result.
 */
class NotificationsOfferDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val views = DialogNotificationsOfferBinding.inflate(layoutInflater)
        views.notificationPreview.tvPreviewBody.text = previewBody()
        views.notificationPreview.tvPreviewFloat.isVisible = previewShowsTheTileButton(tileSupport())
        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.notifications_offer_title)
            .setView(views.root)
            .setPositiveButton(R.string.notifications_offer_turn_on) { _, _ -> answer(OfferAnswer.TURN_ON) }
            .setNegativeButton(R.string.notifications_offer_not_now) { _, _ -> answer(OfferAnswer.NOT_NOW) }
            .create()
    }

    // Back, or a tap outside, is a "not now" as well.
    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        answer(OfferAnswer.NOT_NOW)
    }

    private fun previewBody(): String {
        val host = requireArguments().getString(OFFER_HOST) ?: getString(R.string.satellite_fallback_name)
        return resources.getQuantityString(R.plurals.streaming_notification_body_background, ONE_PAD, ONE_PAD, host)
    }

    private fun tileSupport(): TileSupport {
        val hasPictureInPicture = requireContext().packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        return tileSupportFor(Build.VERSION.SDK_INT, hasPictureInPicture)
    }

    private fun answer(answer: OfferAnswer) = parentFragmentManager.setFragmentResult(OFFER_ANSWER_KEY, resultFor(answer))
}
