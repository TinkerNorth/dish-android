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
import com.tinkernorth.dish.databinding.SetupBtcPairedRowBinding
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openBluetoothSettings
import com.tinkernorth.dish.ui.common.openDishAppDetailsSettings
import com.tinkernorth.dish.ui.common.setupDishToolbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

// Stage 2 Bluetooth controller (design 2C). Pairing lives in the system Bluetooth
// settings; this screen gates on the runtime permission, lists the controllers
// currently connected, and advances the moment one is tapped. The Activity owns
// the permission prompt and the jump to settings, mirroring ConnectionsActivity.
@AndroidEntryPoint
class SetupBluetoothControllerActivity : BaseGamepadHostActivity() {
    @Inject lateinit var onboarding: OnboardingPreferenceStore

    private lateinit var binding: ActivitySetupBluetoothControllerBinding
    private val viewModel: SetupBluetoothControllerViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }

    private var permissionRequested = false

    private val permissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { _ ->
            permissionRequested = true
            viewModel.onPermissionResult()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionRequested = savedInstanceState?.getBoolean(KEY_PERMISSION_REQUESTED, false) == true
        binding = setScaffoldContent(ActivitySetupBluetoothControllerBinding::inflate)
        setupDishToolbar(binding.toolbar)
        wireSetupSkip(binding.toolbar, onboarding, nav)
        binding.toolbar.setNavigationOnClickListener { handleBack() }
        binding.breadcrumb.applyStep(SETUP_STEP_INPUT)

        binding.btnBack.setOnClickListener { handleBack() }
        binding.btnGrant.setOnClickListener { requestBluetoothPermissions() }
        binding.cardPairNew.setOnClickListener { openBluetoothSettings() }

        onBackPressedDispatcher.addCallback(this) { handleBack() }

        observe()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PERMISSION_REQUESTED, permissionRequested)
    }

    override fun onResume() {
        super.onResume()
        // The grant or a fresh pairing both happen outside this screen; re-poll on return.
        viewModel.refresh()
    }

    private fun observe() {
        observeWhileStarted(viewModel.state) { render(it) }
        observeWhileStarted(viewModel.events) { onEvent(it) }
    }

    private fun onEvent(event: SetupBluetoothControllerViewModel.Event) {
        when (event) {
            is SetupBluetoothControllerViewModel.Event.Proceed -> nav.toSetupConnection(INPUT_BLUETOOTH, event.slotId)
        }
    }

    private fun render(state: SetupBluetoothControllerViewModel.State) {
        binding.groupPermission.visibility = visibleIf(state.permissionMissing)
        binding.groupPaired.visibility = visibleIf(!state.permissionMissing)
        if (state.permissionMissing) {
            val permanentlyDenied = isConnectPermissionPermanentlyDenied()
            binding.tvPermissionBody.setText(
                if (permanentlyDenied) R.string.bt_permission_denied_settings_body else R.string.setup_btc_permission_body,
            )
            binding.btnGrant.setText(
                if (permanentlyDenied) R.string.local_network_open_settings else R.string.setup_btc_permission_action,
            )
            binding.btnGrant.setOnClickListener { onPermissionActionClicked(permanentlyDenied) }
        } else {
            renderControllers(state.controllers)
        }
    }

    private fun onPermissionActionClicked(permanentlyDenied: Boolean) {
        if (permanentlyDenied) openDishAppDetailsSettings() else requestBluetoothPermissions()
    }

    private fun isConnectPermissionPermanentlyDenied(): Boolean =
        permissionRequested &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.BLUETOOTH_CONNECT)

    private fun renderControllers(controllers: List<SetupBluetoothControllerViewModel.Controller>) {
        binding.tvPairedEmpty.visibility = visibleIf(controllers.isEmpty())
        val container = binding.pairedList
        container.removeAllViews()
        for (controller in controllers) {
            val rowBinding = SetupBtcPairedRowBinding.inflate(layoutInflater, container, false)
            rowBinding.pairedName.text = controller.name
            rowBinding.pairedStatus.setText(R.string.setup_btc_status_connected)
            rowBinding.pairedStatus.setTextColor(getColor(R.color.colorSuccess))
            rowBinding.pairedCard.setOnClickListener { viewModel.onControllerTapped(controller) }
            container.addView(rowBinding.root)
        }
    }

    private fun requestBluetoothPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            // Pre-S relies on install-time grants; nothing to prompt for.
            viewModel.onPermissionResult()
            return
        }
        permissionRequested = true
        permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
    }

    // 2C is a single screen with no reversible sub-state, so back always exits the branch.
    private fun handleBack() {
        finish()
    }

    private fun visibleIf(condition: Boolean): Int = if (condition) View.VISIBLE else View.GONE

    private companion object {
        const val KEY_PERMISSION_REQUESTED = "permission_requested"
    }
}
