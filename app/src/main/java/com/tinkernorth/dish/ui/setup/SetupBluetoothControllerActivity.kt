// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.setup

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.app.ActivityCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivitySetupBluetoothControllerBinding
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openBluetoothSettings
import com.tinkernorth.dish.ui.common.openDishAppDetailsSettings
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.common.toSetupConnection
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

@AndroidEntryPoint
class SetupBluetoothControllerActivity : BaseGamepadHostActivity() {
    @Inject lateinit var onboarding: OnboardingPreferenceStore

    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    private var binding: ActivitySetupBluetoothControllerBinding? = null
    private val viewModel: SetupBluetoothControllerViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }
    private val pairedRows = MutableStateFlow<DishList<SetupListCardUi>>(emptyDishList())
    private var latestControllers: List<SetupBluetoothControllerViewModel.Controller> = emptyList()
    private var permissionRequested = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            permissionRequested = true
            viewModel.onPermissionResult()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionRequested = savedInstanceState?.getBoolean(KEY_PERMISSION_REQUESTED, false) == true
        val views = setScaffoldContent(ActivitySetupBluetoothControllerBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)
        wireSetupSkip(views.toolbar, onboarding, nav)
        views.toolbar.setNavigationOnClickListener { handleBack() }
        views.breadcrumb.applyStep(SETUP_STEP_INPUT)

        views.btnBack.setOnClickListener { handleBack() }
        views.btnGrant.setOnClickListener { requestBluetoothPermissions() }
        views.cardPairNew.setOnClickListener { openBluetoothSettings() }
        installSetupCardList(views.pairedList, pairedRows, themePreferenceStore, ::onPairedControllerTapped)

        onBackPressedDispatcher.addCallback(this) { handleBack() }
        observe()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PERMISSION_REQUESTED, permissionRequested)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
    }

    override fun onDestroy() {
        binding = null
        super.onDestroy()
    }

    private fun onPairedControllerTapped(slotId: String) {
        latestControllers.firstOrNull { it.slotId == slotId }?.let(viewModel::onControllerTapped)
    }

    private fun observe() {
        observeWhileStarted(viewModel.state, ::render)
        observeWhileStarted(viewModel.events, ::onEvent)
    }

    private fun onEvent(event: SetupBluetoothControllerViewModel.Event) {
        when (event) {
            is SetupBluetoothControllerViewModel.Event.Proceed -> nav.toSetupConnection(INPUT_BLUETOOTH, event.slotId)
        }
    }

    private fun render(state: SetupBluetoothControllerViewModel.State) {
        val views = binding ?: return
        views.groupPermission.visibility = visibleIf(state.permissionMissing)
        views.groupPaired.visibility = visibleIf(!state.permissionMissing)
        if (state.permissionMissing) {
            val permanentlyDenied = isConnectPermissionPermanentlyDenied()
            views.tvPermissionBody.setText(
                if (permanentlyDenied) R.string.bt_permission_denied_settings_body else R.string.setup_btc_permission_body,
            )
            views.btnGrant.setText(
                if (permanentlyDenied) R.string.local_network_open_settings else R.string.setup_btc_permission_action,
            )
            views.btnGrant.setOnClickListener { onPermissionActionClicked(permanentlyDenied) }
        } else {
            latestControllers = state.controllers
            views.tvPairedEmpty.visibility = visibleIf(state.controllers.isEmpty())
            val connectedLabel = getString(R.string.setup_btc_status_connected)
            pairedRows.value =
                state.controllers
                    .map { ctrl ->
                        SetupListCardUi(
                            id = ctrl.slotId,
                            iconRes = R.drawable.ic_gamepad,
                            title = ctrl.name,
                            subtitle = connectedLabel,
                            subtitleTone = DishTone.SUCCESS,
                        )
                    }.toDishList()
        }
    }

    private fun onPermissionActionClicked(permanentlyDenied: Boolean) {
        if (permanentlyDenied) openDishAppDetailsSettings() else requestBluetoothPermissions()
    }

    private fun isConnectPermissionPermanentlyDenied(): Boolean =
        permissionRequested &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.BLUETOOTH_CONNECT)

    private fun requestBluetoothPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            viewModel.onPermissionResult()
            return
        }
        permissionRequested = true
        permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
    }

    private fun handleBack() {
        finish()
    }

    private fun visibleIf(condition: Boolean): Int = if (condition) View.VISIBLE else View.GONE

    private companion object {
        const val KEY_PERMISSION_REQUESTED = "permission_requested"
    }
}
