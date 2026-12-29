// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.TextView
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.DialogPairPinBinding
import com.tinkernorth.dish.ui.common.setLoading

// No auto-dismiss on submit: caller drives setBusy / showError around the in-flight pair call
// so a failure keeps the typed PIN and routes the message through TextInputLayout's setError
// (the M3 live-region announces it for TalkBack).
class PairPinDialog(
    context: Context,
    // The PIN this dish shows for Path-B (operator-accepts) pairing. "" hides
    // that whole section, leaving a plain enter-the-satellite's-PIN dialog.
    // That's why it and onRequestApproval default, keeping onSubmit the
    // trailing lambda for existing call sites.
    private val clientPin: String = "",
    private val onRequestApproval: () -> Unit = {},
    private val onCancel: () -> Unit = {},
    private val onSubmit: (pin: String) -> Unit,
) : Dialog(context, R.style.Theme_Dish_Dialog) {
    private var binding: DialogPairPinBinding? = null

    // Callers set dishTitle/dishSubtitle before show(); binding inflates on first show().
    private var pendingTitle: CharSequence? = null
    private var pendingSubtitle: CharSequence? = null
    private var cancelNotified = false

    var dishTitle: CharSequence
        get() = binding?.tvPairTitle?.text ?: pendingTitle ?: ""
        set(value) {
            val current = binding
            if (current != null) {
                current.tvPairTitle.text = value
            } else {
                pendingTitle = value
            }
        }

    var dishSubtitle: CharSequence
        get() = binding?.tvPairSubtitle?.text ?: pendingSubtitle ?: ""
        set(value) {
            val current = binding
            if (current != null) {
                current.tvPairSubtitle.text = value
            } else {
                pendingSubtitle = value
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val views = DialogPairPinBinding.inflate(LayoutInflater.from(context))
        binding = views
        setContentView(views.root)
        applyWindowChrome()
        setCancelable(true)
        setCanceledOnTouchOutside(true)
        pendingTitle?.let { views.tvPairTitle.text = it }
        pendingSubtitle?.let { views.tvPairSubtitle.text = it }
        bindButtons(views)
        bindClientPinSection(views)
    }

    override fun onStart() {
        super.onStart()
        cancelNotified = false
    }

    override fun cancel() {
        if (!cancelNotified) {
            cancelNotified = true
            onCancel()
        }
        super.cancel()
    }

    // The layout draws its own card, so the dialog window itself must not draw a second one
    // behind it. Width is capped to the D-080 sheet maximum so wide screens never stretch the card.
    private fun applyWindowChrome() {
        window?.setBackgroundDrawableResource(android.R.color.transparent)
        val screenWidth = context.resources.displayMetrics.widthPixels
        val maxWidth = context.resources.getDimensionPixelSize(R.dimen.dish_sheet_max_width)
        val dialogWidth = if (screenWidth > 0) minOf(screenWidth, maxWidth) else FrameLayout.LayoutParams.MATCH_PARENT
        window?.setLayout(
            dialogWidth,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    private fun bindButtons(views: DialogPairPinBinding) {
        views.btnPairCancel.setOnClickListener { cancel() }
        views.btnPairSubmit.setOnClickListener { submitTypedPin() }
        views.btnPairApprove.setOnClickListener { onRequestApproval() }
        views.etPin.setOnEditorActionListener(PinDoneActionListener())
    }

    private inner class PinDoneActionListener : TextView.OnEditorActionListener {
        override fun onEditorAction(
            v: TextView?,
            actionId: Int,
            event: KeyEvent?,
        ): Boolean {
            if (actionId != EditorInfo.IME_ACTION_DONE) return false
            submitTypedPin()
            return true
        }
    }

    private fun submitTypedPin() {
        val views = binding ?: return
        val pin = views.etPin.text.toString()
        if (!isValidPin(pin)) {
            showError(context.getString(R.string.pair_dialog_error_empty))
            views.etPin.requestFocus()
            return
        }
        showError(null)
        onSubmit(pin)
    }

    private fun bindClientPinSection(views: DialogPairPinBinding) {
        views.tvClientPin.text = clientPin
        views.clientPinSection.visibility =
            if (clientPin.isNotEmpty()) View.VISIBLE else View.GONE
    }

    fun setBusy(busy: Boolean) {
        val views = binding ?: return
        val lockState = pairPinLockStateForBusy(busy)
        views.btnPairSubmit.setLoading(
            loading = lockState.submitLoading,
            loadingText = context.getString(R.string.pair_dialog_pairing),
            restingText = context.getString(R.string.pair_dialog_submit),
        )
        views.btnPairCancel.isEnabled = lockState.cancelEnabled
        views.etPin.isEnabled = lockState.pinEditable
        setCanceledOnTouchOutside(lockState.canceledOnTouchOutside)
        setCancelable(lockState.cancelable)
    }

    fun setAwaitingApproval(awaiting: Boolean) {
        val views = binding ?: return
        views.btnPairApprove.setLoading(
            loading = awaiting,
            loadingText = context.getString(R.string.pair_dialog_awaiting),
            restingText = context.getString(R.string.pair_dialog_request_approval),
        )
        setCanceledOnTouchOutside(true)
        setCancelable(true)
    }

    fun showError(message: CharSequence?) {
        binding?.tilPin?.error = message
    }
}

internal data class PairPinUiLockState(
    val submitLoading: Boolean,
    val cancelEnabled: Boolean,
    val pinEditable: Boolean,
    val cancelable: Boolean,
    val canceledOnTouchOutside: Boolean,
)

internal fun pairPinLockStateForBusy(busy: Boolean): PairPinUiLockState =
    PairPinUiLockState(
        submitLoading = busy,
        cancelEnabled = true,
        pinEditable = !busy,
        cancelable = true,
        canceledOnTouchOutside = true,
    )
