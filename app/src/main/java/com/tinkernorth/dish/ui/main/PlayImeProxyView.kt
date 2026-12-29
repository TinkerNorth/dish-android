// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.os.SystemClock
import android.text.InputType
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.tinkernorth.dish.core.net.moonlight.androidKeyCodeToHidUsage

/**
 * Listener invoked by [PlayImeProxyView] when the Android soft keyboard commits UTF-8 text,
 * triggers backspace, or emits an Android key event.
 */
interface PlayImeInputListener {
    fun onImeCommitText(text: CharSequence)

    fun onImeBackspace()

    fun onImeKeyEvent(
        down: Boolean,
        hidUsage: Int,
        repeat: Boolean,
        eventTimeUs: Long,
    )
}

/**
 * Invisible `1 dp` XML-inflated text editor view inside `activity_play_surface.xml` that hosts a
 * real Android [InputConnection] without fullscreen extract UI or predictive text interference
 * (D-106). Zero programmatic instantiation; sized via `@dimen/ime_proxy_size`.
 */
class PlayImeProxyView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
    ) : View(context, attrs, defStyleAttr) {
        var imeListener: PlayImeInputListener? = null

        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onCheckIsTextEditor(): Boolean = true

        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
            outAttrs.inputType =
                InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            outAttrs.imeOptions =
                EditorInfo.IME_ACTION_NONE or
                EditorInfo.IME_FLAG_NO_FULLSCREEN or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI
            return PlayStreamInputConnection(this)
        }
    }

/**
 * Named [BaseInputConnection] (zero anonymous `object :`) translating soft-keyboard commits and
 * delete/navigation keys straight to [PlayImeProxyView.imeListener].
 */
private class PlayStreamInputConnection(
    private val proxyView: PlayImeProxyView,
) : BaseInputConnection(proxyView, false) {
    override fun commitText(
        text: CharSequence?,
        newCursorPosition: Int,
    ): Boolean {
        if (!text.isNullOrEmpty()) {
            proxyView.imeListener?.onImeCommitText(text)
        }
        return true
    }

    override fun deleteSurroundingText(
        beforeLength: Int,
        afterLength: Int,
    ): Boolean {
        val count = beforeLength.coerceIn(1, MAX_BACKSPACE_BURST)
        var i = 0
        while (i < count) {
            proxyView.imeListener?.onImeBackspace()
            i += 1
        }
        return true
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val isUp = event.action == KeyEvent.ACTION_UP
        if (!isDown && !isUp) return true
        val hid = androidKeyCodeToHidUsage(event.keyCode)
        if (hid != 0) {
            val nowUs = SystemClock.elapsedRealtimeNanos() / NS_PER_US
            proxyView.imeListener?.onImeKeyEvent(
                down = isDown,
                hidUsage = hid,
                repeat = event.repeatCount > 0,
                eventTimeUs = nowUs,
            )
            return true
        }
        return super.sendKeyEvent(event)
    }

    private companion object {
        const val MAX_BACKSPACE_BURST = 8
        const val NS_PER_US = 1_000L
    }
}
