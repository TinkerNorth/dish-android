// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.setup

import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivitySetupUsbBinding
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.usb.DirectClaimFailure
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.common.toSetupConnection
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

@AndroidEntryPoint
class SetupUsbActivity : BaseGamepadHostActivity() {
    @Inject lateinit var onboarding: OnboardingPreferenceStore

    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    private var binding: ActivitySetupUsbBinding? = null
    private val viewModel: SetupUsbViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }
    private val controllerRows = MutableStateFlow<DishList<SetupListCardUi>>(emptyDishList())
    private var errorDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val views = setScaffoldContent(ActivitySetupUsbBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)
        wireSetupSkip(views.toolbar, onboarding, nav)
        views.toolbar.setNavigationOnClickListener { handleBack() }
        views.breadcrumb.applyStep(SETUP_STEP_INPUT)

        views.btnBack.setOnClickListener { handleBack() }
        views.cardDirect.setOnClickListener { viewModel.chooseDirect() }
        views.cardStandard.setOnClickListener { viewModel.chooseStandard() }
        views.btnGrant.setOnClickListener { viewModel.showPrompt() }
        installSetupCardList(views.usbList, controllerRows, themePreferenceStore, ::onControllerKeyTapped)

        onBackPressedDispatcher.addCallback(this) { handleBack() }
        observe()
    }

    private fun onControllerKeyTapped(keyId: String) {
        keyId.toIntOrNull()?.let(viewModel::selectController)
    }

    private fun observe() {
        observeWhileStarted(viewModel.state, ::render)
        observeWhileStarted(viewModel.events, ::onEvent)
    }

    private fun onEvent(event: SetupUsbViewModel.Event) {
        when (event) {
            is SetupUsbViewModel.Event.Proceed -> nav.toSetupConnection(INPUT_USB, event.slotId)
            is SetupUsbViewModel.Event.Recover -> showRecovery(event.reason)
        }
    }

    private fun render(state: SetupUsbViewModel.State) {
        val views = binding ?: return
        views.loader.visibility = if (state.working) View.VISIBLE else View.INVISIBLE
        views.groupDetect.visibility = visibleIf(state.stage == SetupUsbViewModel.Stage.DETECTING)
        views.groupMode.visibility = visibleIf(state.stage == SetupUsbViewModel.Stage.MODE)
        views.groupGrant.visibility = visibleIf(state.stage == SetupUsbViewModel.Stage.GRANTING)

        when (state.stage) {
            SetupUsbViewModel.Stage.DETECTING -> {
                views.tvTitle.setText(R.string.setup_usb_detect_title)
                views.tvStatus.setText(
                    if (state.controllers.isEmpty()) R.string.setup_usb_status_scanning else R.string.setup_usb_status_detected,
                )
                controllerRows.value =
                    state.controllers
                        .map { ctrl ->
                            SetupListCardUi(
                                id = ctrl.key.toString(),
                                iconRes = R.drawable.ic_gamepad,
                                title = ctrl.name,
                                subtitle = ctrl.code,
                            )
                        }.toDishList()
            }
            SetupUsbViewModel.Stage.MODE -> {
                views.tvTitle.setText(R.string.setup_usb_mode_title)
                renderMode(views, state.verified)
            }
            SetupUsbViewModel.Stage.GRANTING -> views.tvTitle.setText(R.string.setup_usb_grant_title)
        }
    }

    private fun renderMode(
        views: ActivitySetupUsbBinding,
        verified: Boolean,
    ) {
        views.calloutVerified.visibility = visibleIf(verified)
        views.calloutUnverified.visibility = visibleIf(!verified)
        views.pillDirect.visibility = visibleIf(verified)
        views.pillStandard.visibility = visibleIf(!verified)
        views.directWarningRow.visibility = visibleIf(!verified)
        views.tvDirectBody.setText(
            if (verified) R.string.setup_usb_direct_body else R.string.setup_usb_direct_unverified_body,
        )
        views.tvStandardBody.setText(
            if (verified) R.string.setup_usb_standard_body else R.string.setup_usb_standard_verified_body,
        )
    }

    private fun handleBack() {
        if (!viewModel.back()) finish()
    }

    override fun onDestroy() {
        errorDialog?.dismiss()
        errorDialog = null
        binding = null
        super.onDestroy()
    }

    private fun showRecovery(reason: DirectClaimFailure?) {
        val message = reason?.let { getString(directFailureReasonRes(it)) }
        errorDialog?.dismiss()
        errorDialog = showSetupError(this, nav, onboarding, message, ::retryAfterRecovery)
    }

    private fun retryAfterRecovery() {
        when (viewModel.state.value.stage) {
            SetupUsbViewModel.Stage.GRANTING -> viewModel.showPrompt()
            else -> viewModel.chooseStandard()
        }
    }

    private fun visibleIf(condition: Boolean): Int = if (condition) View.VISIBLE else View.GONE
}
