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
import com.tinkernorth.dish.databinding.SetupTypeCardBinding
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openBluetoothSettings
import com.tinkernorth.dish.ui.common.openDishAppDetailsSettings
import com.tinkernorth.dish.ui.common.setLeadingIcon
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

@AndroidEntryPoint
class SetupBluetoothHostActivity : BaseGamepadHostActivity() {
    @Inject lateinit var onboarding: OnboardingPreferenceStore

    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    private var binding: ActivitySetupBluetoothHostBinding? = null
    private val nav by lazy { DishNavigator(this) }
    private val viewModel: SetupBluetoothHostViewModel by viewModels()
    private val hostRows = MutableStateFlow<DishList<SetupListCardUi>>(emptyDishList())
    private var latestHosts: List<SetupBluetoothHostViewModel.HostRow> = emptyList()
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
        val views = setScaffoldContent(ActivitySetupBluetoothHostBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)
        wireSetupSkip(views.toolbar, onboarding, nav)
        views.toolbar.setNavigationOnClickListener { handleBack() }
        views.breadcrumb.applyStep(SETUP_STEP_DESTINATION)

        viewModel.bindArgs(intent.getStringExtra(EXTRA_SLOT_ID).orEmpty())

        views.btnBack.setOnClickListener { handleBack() }
        views.btnGrant.setOnClickListener { requestBluetoothPermission() }
        views.btnTryAgain.setOnClickListener { viewModel.retryAdvertising() }
        views.rowPairNew.choiceCard.setOnClickListener { viewModel.onPairNewDevice() }
        installSetupCardList(views.hostContainer, hostRows, themePreferenceStore, ::onHostIdTapped)

        bindPairNewRow(views)
        bindTypeCard(views.cardXbox, GamepadProfile.XBOX)
        bindTypeCard(views.cardPlaystation, GamepadProfile.PLAYSTATION)

        onBackPressedDispatcher.addCallback(this) { handleBack() }
        observe()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PERMISSION_REQUESTED, permissionRequested)
    }

    override fun onStart() {
        super.onStart()
        viewModel.refresh()
    }

    override fun onDestroy() {
        binding = null
        super.onDestroy()
    }

    private fun onHostIdTapped(hostId: String) {
        latestHosts.firstOrNull { it.id == hostId }?.let(viewModel::onHostSelected)
    }

    private fun observe() {
        observeWhileStarted(viewModel.state, ::render)
        observeWhileStarted(viewModel.events, ::onEvent)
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
        val views = binding ?: return
        views.groupPickPc.visibility = visibleIf(state.stage == SetupBluetoothHostViewModel.Stage.PICK_PC)
        views.groupPermission.visibility = visibleIf(state.stage == SetupBluetoothHostViewModel.Stage.PERMISSION)
        views.groupPickType.visibility = visibleIf(state.stage == SetupBluetoothHostViewModel.Stage.PICK_TYPE)
        views.groupAdvertising.visibility = visibleIf(state.stage == SetupBluetoothHostViewModel.Stage.ADVERTISING)

        when (state.stage) {
            SetupBluetoothHostViewModel.Stage.PICK_PC -> {
                views.tvTitle.setText(R.string.setup_bth_pick_pc_title)
                latestHosts = state.hosts
                val rememberedSubtitle = getString(R.string.setup_bth_host_remembered)
                hostRows.value =
                    state.hosts
                        .map { host ->
                            SetupListCardUi(
                                id = host.id,
                                iconRes = R.drawable.ic_pc_monitor,
                                title = host.name,
                                subtitle = rememberedSubtitle,
                                badge = getString(btHostTypeCopy(host.profile).badgeRes),
                            )
                        }.toDishList()
            }
            SetupBluetoothHostViewModel.Stage.PERMISSION -> {
                views.tvTitle.setText(R.string.setup_bth_permission_title)
                val permanentlyDenied = isPermissionPermanentlyDenied()
                views.tvPermissionBody.setText(
                    if (permanentlyDenied) R.string.bt_permission_denied_settings_body else R.string.setup_bth_permission_callout_body,
                )
                views.btnGrant.setText(
                    if (permanentlyDenied) R.string.local_network_open_settings else R.string.setup_bth_permission_action,
                )
                views.btnGrant.setOnClickListener { onPermissionActionClicked(permanentlyDenied) }
            }
            SetupBluetoothHostViewModel.Stage.PICK_TYPE -> {
                views.tvTitle.setText(R.string.setup_bth_pick_type_title)
                renderTypeTables(views)
            }
            SetupBluetoothHostViewModel.Stage.ADVERTISING -> {
                views.tvTitle.setText(R.string.setup_bth_advertising_heading)
                renderAdvertising(views, state)
            }
        }
    }

    private fun bindPairNewRow(views: ActivitySetupBluetoothHostBinding) {
        views.rowPairNew.choiceIcon.setImageResource(R.drawable.ic_add)
        views.rowPairNew.choiceTitle.setText(R.string.setup_bth_pair_new_title)
        views.rowPairNew.choiceBody.setText(R.string.setup_bth_pair_new_body)
        views.rowPairNew.choiceBadge.visibility = View.GONE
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

    private fun renderTypeTables(views: ActivitySetupBluetoothHostBinding) {
        val inputUnknown = viewModel.inputUnknown()
        views.cardXbox.capabilityContainer.bindCapabilityRows(
            capabilityRows(viewModel.capabilityForType(CONTROLLER_TYPE_XBOX), inputUnknown),
        )
        views.cardPlaystation.capabilityContainer.bindCapabilityRows(
            capabilityRows(viewModel.capabilityForType(CONTROLLER_TYPE_PLAYSTATION), inputUnknown),
        )
    }

    private fun renderAdvertising(
        views: ActivitySetupBluetoothHostBinding,
        state: SetupBluetoothHostViewModel.State,
    ) {
        val profile = state.advertisingProfile ?: return
        views.tvAdvertisingType.text =
            getString(R.string.setup_bth_advertising_type, getString(btHostTypeCopy(profile).titleRes))
        views.tvAdvertisingBody.text = getString(R.string.setup_bth_advertising_steps, profile.sdpName)
        val hasError = state.errorMessage != null || state.advertisingStopped
        if (hasError) {
            views.tvDiscoverable.text = state.errorMessage ?: getString(R.string.setup_bth_error_stopped)
            views.tvDiscoverable.setLeadingIcon(R.drawable.ic_bluetooth_off, R.dimen.icon_card_glyph, getColor(R.color.colorError))
        } else {
            views.tvDiscoverable.setText(
                if (state.discoverable) R.string.setup_bth_discoverable_on else R.string.setup_bth_discoverable_waiting,
            )
            views.tvDiscoverable.setLeadingIcon(
                if (state.discoverable) R.drawable.ic_bluetooth_connected else R.drawable.ic_bluetooth_searching,
                R.dimen.icon_card_glyph,
                getColor(if (state.discoverable) R.color.colorPrimary else R.color.colorMuted),
            )
        }
        views.btnTryAgain.visibility = visibleIf(!state.discoverable || hasError)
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
            viewModel.onPermissionResult()
            return
        }
        permissionRequested = true
        permissionLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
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
