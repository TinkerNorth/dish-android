// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.donate

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.common.slidePillIn
import com.tinkernorth.dish.ui.common.slidePillOut

fun AppCompatActivity.attachDonatePill() {
    val ask = donatePillAsk(TIP_OFFER, donatePillDismissed(this)) { it.isSupporter(this) } ?: return

    val docked = findViewById<View>(R.id.donatePill)
    val hide = if (docked != null) attachDockedDonatePill(docked, ask) else attachFloatingDonatePill(ask)
    if (hide != null) hideOnceSupporting(ask.supporters, hide)
}

private fun AppCompatActivity.attachDockedDonatePill(
    docked: View,
    ask: TipOffer.Ask,
): () -> Unit {
    docked.isVisible = true
    val hide = { slidePillOut(docked) { docked.isVisible = false } }
    wireDonatePill(docked, ask, hide)
    return hide
}

private fun AppCompatActivity.attachFloatingDonatePill(ask: TipOffer.Ask): (() -> Unit)? {
    val content = findViewById<ViewGroup>(android.R.id.content) ?: return null
    val pill = layoutInflater.inflate(R.layout.view_donate_pill, content, false)
    val baseGap = resources.getDimensionPixelSize(R.dimen.spacing_5xl)
    placePillBottomEnd(pill, baseGap)

    content.addView(pill)
    val hide = { slidePillOut(pill) { content.removeView(pill) } }
    wireDonatePill(pill, ask, hide)
    return hide
}

// The pill floats over the content, so it keeps its own gap clear of the system bars rather than
// relying on a parent that does not inset.
private fun placePillBottomEnd(
    pill: View,
    baseGap: Int,
) {
    (pill.layoutParams as? FrameLayout.LayoutParams)?.apply {
        gravity = Gravity.BOTTOM or Gravity.END
        marginEnd = baseGap
        bottomMargin = baseGap
    }
    ViewCompat.setOnApplyWindowInsetsListener(pill) { v, insets -> marginPillForSystemBars(v, insets, baseGap) }
}

private fun marginPillForSystemBars(
    pill: View,
    insets: WindowInsetsCompat,
    baseGap: Int,
): WindowInsetsCompat {
    val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
    pill.updateLayoutParams<FrameLayout.LayoutParams> {
        marginEnd = baseGap + bars.right
        bottomMargin = baseGap + bars.bottom
    }
    return insets
}

// Checked on every resume rather than once: the tip may be bought on the donate screen this
// pill opened, and the observer removes itself the first time it fires.
private class HideOnceSupporting(
    private val context: Context,
    private val supporters: SupporterCheck,
    private val hide: () -> Unit,
) : DefaultLifecycleObserver {
    override fun onResume(owner: LifecycleOwner) {
        if (!supporters.isSupporter(context)) return
        hide()
        owner.lifecycle.removeObserver(this)
    }
}

private fun AppCompatActivity.hideOnceSupporting(
    supporters: SupporterCheck,
    hide: () -> Unit,
) {
    lifecycle.addObserver(HideOnceSupporting(this, supporters, hide))
}

private fun AppCompatActivity.wireDonatePill(
    pill: View,
    ask: TipOffer.Ask,
    onDismiss: () -> Unit,
) {
    pill.findViewById<TextView>(R.id.donatePillAsk).setText(ask.pillAsk)
    pill.setOnClickListener { openDonateScreen() }
    pill.findViewById<View>(R.id.donatePillDismiss).setOnClickListener { dismissAndNotify(onDismiss) }
    slidePillIn(pill)
}

private fun AppCompatActivity.dismissAndNotify(onDismiss: () -> Unit) {
    dismissDonatePill(this)
    onDismiss()
}
