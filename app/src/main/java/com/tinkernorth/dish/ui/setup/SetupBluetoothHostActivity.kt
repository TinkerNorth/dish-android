// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.setup

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.app.ActivityCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.databinding.ActivitySetupBluetoothHostBinding
import com.tinkernorth.dish.databinding.SetupChoiceRowBinding
import com.tinkernorth.dish.databinding.SetupTypeCardBinding
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openBluetoothSettings
import com.tinkernorth.dish.ui.common.openDishAppDetailsSettings
import com.tinkernorth.dish.ui.common.setLeadingIcon
import com.tinkernorth.dish.ui.common.setupDishToolbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

// Stage 3 Bluetooth host (design 5H). Owns the two Android-only pieces the
// ViewModel can't: the runtime BLUETOOTH grant prompt and the system
// make-discoverable prompt (the passkey is a pure OS dialog, no UI of ours).
// Everything else (host list, type lock, advertising session, the proceed gate)
// lives in the ViewModel.
@AndroidEntryPoint
class SetupBluetoothHostActivity : BaseGamepadHostActivity() {
    @Inject lateinit var onboarding: OnboardingPreferenceStore

    private lateinit var binding: ActivitySetupBluetoothHostBinding
    private val nav by lazy { DishNavigator(this) }
    private val viewModel: SetupBluetoothHostViewModel by viewModels()

    private var permissionRequested = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
            permissionRequested = true
            viewModel.onPermissionResult()
        }

    private val discoverableLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            viewModel.onDiscoverableResult(result.resultCode != Activity.RESULT_CANCELED)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionRequested = savedInstanceState?.getBoolean(KEY_PERMISSION_REQUESTED, false) == true
        binding = setScaffoldContent(ActivitySetupBluetoothHostBinding::inflate)
        setupDishToolbar(binding.toolbar)
        wireSetupSkip(binding.toolbar, onboarding, nav)
        binding.toolbar.setNavigationOnClickListener { handleBack() }
        binding.breadcrumb.applyStep(SETUP_STEP_DESTINATION)

        viewModel.bindArgs(intent.getStringExtra(EXTRA_SLOT_ID).orEmpty())

        binding.btnBack.setOnClickListener { handleBack() }
        binding.btnGrant.setOnClickListener { requestBluetoothPermission() }
        binding.btnTryAgain.setOnClickListener { viewModel.retryAdvertising() }
        binding.rowPairNew.choiceCard.setOnClickListener { viewModel.onPairNewDevice() }

        bindPairNewRow()
        bindTypeCard(binding.cardXbox, GamepadProfile.XBOX)
        bindTypeCard(binding.cardPlaystation, GamepadProfile.PLAYSTATION)

        onBackPressedDispatcher.addCallback(this) { handleBack() }

        observe()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PERMISSION_REQUESTED, permissionRequested)
    }

    override fun onStart() {
        super.onStart()
        // The OS never broadcasts a grant/revoke; re-poll whenever we return.
        viewModel.refresh()
    }

    private fun observe() {
        observeWhileStarted(viewModel.state) { render(it) }
        observeWhileStarted(viewModel.events) { onEvent(it) }
    }

    private fun onEvent(event: SetupBluetoothHostViewModel.Event) {
        when (event) {
            is SetupBluetoothHostViewModel.Event.RequestDiscoverable -> requestDiscoverable()
            is SetupBluetoothHostViewModel.Event.RequestEnableBluetooth -> requestEnableBluetooth()
            is SetupBluetoothHostViewModel.Event.Done ->
                finishToDashboard(event.hostName, getString(btHostTypeCopy(event.profile).titleRes), event.bound)
            is SetupBluetoothHostViewModel.Event.Error -> {
                val body = event.message ?: event.messageRes?.let(::getString).orEmpty()
                notifications.error(title = getString(R.string.dish_bluetooth), body = body, glyph = R.drawable.ic_bluetooth_off)
            }
        }
    }

    private fun requestEnableBluetooth() {
        try {
            startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        } catch (e: SecurityException) {
            Log.w(TAG, "enable request refused: ${e.message}")
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "no activity for Bluetooth enable: ${e.message}")
        }
        openBluetoothSettings()
    }

    private fun render(state: SetupBluetoothHostViewModel.State) {
        binding.groupPickPc.visibility = visibleIf(state.stage == SetupBluetoothHostViewModel.Stage.PICK_PC)
        binding.groupPermission.visibility = visibleIf(state.stage == SetupBluetoothHostViewModel.Stage.PERMISSION)
        binding.groupPickType.visibility = visibleIf(state.stage == SetupBluetoothHostViewModel.Stage.PICK_TYPE)
        binding.groupAdvertising.visibility = visibleIf(state.stage == SetupBluetoothHostViewModel.Stage.ADVERTISING)

        when (state.stage) {
            SetupBluetoothHostViewModel.Stage.PICK_PC -> {
                binding.tvTitle.setText(R.string.setup_bth_pick_pc_title)
                renderHosts(state.hosts)
            }
            SetupBluetoothHostViewModel.Stage.PERMISSION -> {
                binding.tvTitle.setText(R.string.setup_bth_permission_title)
                val permanentlyDenied = isPermissionPermanentlyDenied()
                binding.tvPermissionBody.setText(
                    if (permanentlyDenied) R.string.bt_permission_denied_settings_body else R.string.setup_bth_permission_callout_body,
                )
                binding.btnGrant.setText(
                    if (permanentlyDenied) R.string.local_network_open_settings else R.string.setup_bth_permission_action,
                )
                binding.btnGrant.setOnClickListener { onPermissionActionClicked(permanentlyDenied) }
            }
            SetupBluetoothHostViewModel.Stage.PICK_TYPE -> {
                binding.tvTitle.setText(R.string.setup_bth_pick_type_title)
                renderTypeTables()
            }
            SetupBluetoothHostViewModel.Stage.ADVERTISING -> {
                binding.tvTitle.setText(R.string.setup_bth_advertising_heading)
                renderAdvertising(state)
            }
        }
    }

    private fun renderHosts(hosts: List<SetupBluetoothHostViewModel.HostRow>) {
        val container = binding.hostContainer
        container.removeAllViews()
        val inflater = LayoutInflater.from(container.context)
        hosts.forEach { host ->
            val row = SetupChoiceRowBinding.inflate(inflater, container, false)
            row.choiceIcon.setImageResource(R.drawable.ic_pc_monitor)
            row.choiceTitle.text = host.name
            row.choiceBadge.visibility = View.VISIBLE
            row.choiceBadge.text = getString(btHostTypeCopy(host.profile).badgeRes)
            row.choiceBody.setText(R.string.setup_bth_host_remembered)
            row.choiceCard.setOnClickListener { viewModel.onHostSelected(host) }
            container.addView(row.root)
        }
    }

    private fun bindPairNewRow() {
        binding.rowPairNew.choiceIcon.setImageResource(R.drawable.ic_add)
        binding.rowPairNew.choiceTitle.setText(R.string.setup_bth_pair_new_title)
        binding.rowPairNew.choiceBody.setText(R.string.setup_bth_pair_new_body)
        binding.rowPairNew.choiceBadge.visibility = View.GONE
    }

    private fun bindTypeCard(
        card: SetupTypeCardBinding,
        profile: GamepadProfile,
    ) {
        val copy = btHostTypeCopy(profile)
        card.typeTitle.setText(copy.titleRes)
        card.typeGlyph.setImageResource(copy.glyphRes)
        card.typeCard.setOnClickListener { viewModel.onTypeChosen(profile) }
    }

    // A Bluetooth host is never a Satellite, so its transport carries only the gamepad:
    // motion/touchpad/rumble resolve off for both types via the capability layers.
    private fun renderTypeTables() {
        val inputUnknown = viewModel.inputUnknown()
        binding.cardXbox.capabilityContainer.bindCapabilityRows(
            capabilityRows(viewModel.capabilityForType(CONTROLLER_TYPE_XBOX), inputUnknown),
        )
        binding.cardPlaystation.capabilityContainer.bindCapabilityRows(
            capabilityRows(viewModel.capabilityForType(CONTROLLER_TYPE_PLAYSTATION), inputUnknown),
        )
    }

    private fun renderAdvertising(state: SetupBluetoothHostViewModel.State) {
        val profile = state.advertisingProfile ?: return
        binding.tvAdvertisingType.text =
            getString(R.string.setup_bth_advertising_type, getString(btHostTypeCopy(profile).titleRes))
        binding.tvAdvertisingBody.text = getString(R.string.setup_bth_advertising_steps, profile.sdpName)
        val hasError = state.errorMessage != null || state.advertisingStopped
        if (hasError) {
            binding.tvDiscoverable.text = state.errorMessage ?: getString(R.string.setup_bth_error_stopped)
            binding.tvDiscoverable.setLeadingIcon(
                R.drawable.ic_bluetooth_off,
                R.dimen.icon_card_glyph,
                getColor(R.color.colorError),
            )
        } else {
            binding.tvDiscoverable.setText(
                if (state.discoverable) R.string.setup_bth_discoverable_on else R.string.setup_bth_discoverable_waiting,
            )
            binding.tvDiscoverable.setLeadingIcon(
                if (state.discoverable) R.drawable.ic_bluetooth_connected else R.drawable.ic_bluetooth_searching,
                R.dimen.icon_card_glyph,
                getColor(if (state.discoverable) R.color.colorPrimary else R.color.colorMuted),
            )
        }
        // The system discoverable prompt can be denied or dismissed with no result, or the HID
        // registration can fail; offer a retry so the user is never stranded here.
        binding.btnTryAgain.visibility = visibleIf(!state.discoverable || hasError)
    }

    private fun onPermissionActionClicked(permanentlyDenied: Boolean) {
        if (permanentlyDenied) openDishAppDetailsSettings() else requestBluetoothPermission()
    }

    private fun isPermissionPermanentlyDenied(): Boolean =
        permissionRequested &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.BLUETOOTH_CONNECT) &&
            !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.BLUETOOTH_SCAN)

    private fun requestBluetoothPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            // Pre-S relies on install-time grants; nothing to prompt for.
            viewModel.onPermissionResult()
            return
        }
        permissionRequested = true
        permissionLauncher.launch(
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN),
        )
    }

    private fun requestDiscoverable() {
        val intent =
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
        runCatching { discoverableLauncher.launch(intent) }
            .onFailure { viewModel.onDiscoverableResult(false) }
    }

    private fun handleBack() {
        if (!viewModel.back()) finish()
    }

    // A Bluetooth host needs no Stage 4: the bind already happened on connect, so
    // post a toast for the dashboard and finish, like SetupConfigureActivity. If the
    // controller vanished before the bond, the host paired but nothing is bound yet.
    private fun finishToDashboard(
        hostName: String,
        controllerName: String,
        bound: Boolean,
    ) {
        if (bound) {
            notifications.postDeferred(
                severity = DishNotification.Severity.SUCCESS,
                title = getString(R.string.setup_cfg_done_title),
                body = getString(R.string.setup_cfg_done_body, controllerName, hostName),
            )
        } else {
            notifications.postDeferred(
                severity = DishNotification.Severity.WARN,
                title = getString(R.string.binding_apply_warn_title),
                body = getString(R.string.setup_bth_bind_warn, hostName),
            )
        }
        onboarding.markWelcomeCompleted()
        nav.finishSetupToDashboard()
    }

    private fun visibleIf(condition: Boolean): Int = if (condition) View.VISIBLE else View.GONE

    private companion object {
        const val TAG = "SetupBluetoothHostAct"
        const val DISCOVERABLE_SECONDS = 120
        const val KEY_PERMISSION_REQUESTED = "permission_requested"
    }
}
