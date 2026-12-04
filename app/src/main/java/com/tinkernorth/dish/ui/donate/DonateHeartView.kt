// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.donate

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.appcompat.widget.AppCompatImageView
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.common.animationsDisabled

private const val HEARTBEAT_SCALE = 1.12f

/** The donate pill's heart, which beats while it can be seen. */
class DonateHeartView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
    ) : AppCompatImageView(context, attrs) {
        private val beat = heartbeatAnimator(this)

        override fun onVisibilityAggregated(isVisible: Boolean) {
            super.onVisibilityAggregated(isVisible)
            if (isVisible) beatOn() else beat.pause()
        }

        private fun beatOn() {
            when {
                beat.isStarted -> beat.resume()
                !context.animationsDisabled() -> beat.start()
            }
        }
    }

private fun heartbeatAnimator(heart: View): ObjectAnimator =
    ObjectAnimator
        .ofPropertyValuesHolder(
            heart,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, HEARTBEAT_SCALE),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, HEARTBEAT_SCALE),
        ).apply {
            duration = heart.resources.getInteger(R.integer.motion_duration_pulse).toLong()
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
        }
