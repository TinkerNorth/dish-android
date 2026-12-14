// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.Manifest
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.databinding.ActivityConfigureBindingsBinding
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.enableDishEdgeToEdge
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.screens.ButtonRemapScreen
import com.tinkernorth.dish.ui.screens.ControllerDetailIntent
import com.tinkernorth.dish.ui.screens.ControllerDetailScreen
import com.tinkernorth.dish.ui.screens.ControllerDetailUi
import com.tinkernorth.dish.ui.screens.ControllerDetailViewModel
import com.tinkernorth.dish.ui.screens.UnifiedDetailCallbacks
import com.tinkernorth.dish.ui.screens.buildUnifiedControllerDetailUi
import com.tinkernorth.dish.ui.screens.controllerRowsFrom
import com.tinkernorth.dish.ui.screens.dispatchUnifiedDetailIntent
import com.tinkernorth.dish.ui.screens.hostDestinationMetaMap
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.theme.DishTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Standalone entry point for configuring a controller binding (D-70, D-82): hosts the exact same
 * unified single-page [ControllerDetailScreen] shared with the in-app shell so every entry point
 * (deep link, notification, card tap, Bind) renders zero split-brain.
 */
@AndroidEntryPoint
class ConfigureBindingsActivity : BaseGamepadHostActivity() {
    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    private lateinit var binding: ActivityConfigureBindingsBinding
    private val viewModel: ConfigureBindingsViewModel by viewModels()
    private val detailViewModel: ControllerDetailViewModel by viewModels()
    private val mainViewModel: MainViewModel by viewModels()
    private val connectionsViewModel: ConnectionsViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }

    override val showsStreamingPill: Boolean get() = false

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshMicPermissions() }

    private fun refreshMicPermissions() {
        detailViewModel.refreshMicPermission()
        viewModel.refreshMicPermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConfigureBindingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        installGamepadHost(binding.root)
        enableDishEdgeToEdge()
        ViewCompat.setOnApplyWindowInsetsListener(binding.lowPowerChipContainer, ::padOverlayForSystemBars)
        binding.root.findViewById<View>(R.id.llMicChip)?.let { micChip ->
            ViewCompat.setOnApplyWindowInsetsListener(micChip, ::padOverlayForSystemBars)
        }
        applyDishActivityTransitions()

        val slotId = intent.getStringExtra(EXTRA_SLOT_ID)
        if (slotId == null) {
            finish()
            return
        }
        viewModel.load(slotId)
        binding.composeBindingEditor.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeBindingEditor.setContent {
            ConfigureBindingsComposeRoot(
                initialSlotId = slotId,
                viewModel = viewModel,
                detailViewModel = detailViewModel,
                mainViewModel = mainViewModel,
                connectionsViewModel = connectionsViewModel,
                themePreferenceStore = themePreferenceStore,
                onCheckButtons = nav::toInputInspector,
                onOpenSettings = nav::toSettings,
                onManageConnections = nav::toConnections,
                onRequestMicPermission = ::requestMicPermission,
                onFinishedSuccess = ::finishWithSuccessToast,
                onNavigateBack = ::finish,
            )
        }
    }

    private fun requestMicPermission() {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    override fun onStart() {
        super.onStart()
        viewModel.refreshMoonlight()
        refreshMicPermissions()
    }

    private fun padOverlayForSystemBars(
        view: View,
        insets: WindowInsetsCompat,
    ): WindowInsetsCompat {
        val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
        val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        val edges = Insets.max(bars, cutout)
        view.updatePadding(left = edges.left, top = edges.top, right = edges.right, bottom = edges.bottom)
        return insets
    }

    private fun finishWithSuccessToast(state: ApplyState.Finished) {
        val warning = state.warningMessage
        if (warning != null) {
            notifications.postDeferred(
                severity = DishNotification.Severity.WARN,
                title = getString(R.string.binding_apply_warn_title),
                body = warning,
            )
        } else {
            notifications.postDeferred(
                severity = DishNotification.Severity.SUCCESS,
                title = getString(R.string.binding_apply_success_title),
                body = getString(R.string.binding_apply_success_detail, state.controllerName, state.hostName),
            )
        }
        finish()
    }

    companion object {
        const val EXTRA_SLOT_ID = "extra_slot_id"
    }
}

@Composable
private fun ConfigureBindingsComposeRoot(
    initialSlotId: String,
    viewModel: ConfigureBindingsViewModel,
    detailViewModel: ControllerDetailViewModel,
    mainViewModel: MainViewModel,
    connectionsViewModel: ConnectionsViewModel,
    themePreferenceStore: ThemePreferenceStore,
    onCheckButtons: (slotId: String, name: String) -> Unit,
    onOpenSettings: () -> Unit,
    onManageConnections: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onFinishedSuccess: (ApplyState.Finished) -> Unit,
    onNavigateBack: () -> Unit,
) {
    val context = LocalContext.current
    val configState by viewModel.ui.collectAsStateWithLifecycle()
    val applyState by viewModel.applyState.collectAsStateWithLifecycle()
    val mainUi by mainViewModel.uiState.collectAsStateWithLifecycle()
    val connUi by connectionsViewModel.ui.collectAsStateWithLifecycle()
    val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
    val remaps by detailViewModel.remapMap.collectAsStateWithLifecycle()
    val deadzones by detailViewModel.deadzoneMap.collectAsStateWithLifecycle()
    val motion by detailViewModel.motionState.collectAsStateWithLifecycle()
    val rumble by detailViewModel.rumbleState.collectAsStateWithLifecycle()
    val mic by detailViewModel.micState.collectAsStateWithLifecycle()
    val speaker by detailViewModel.speakerState.collectAsStateWithLifecycle()
    val trackpad by detailViewModel.trackpadState.collectAsStateWithLifecycle()
    val globals by detailViewModel.globalFeatures.collectAsStateWithLifecycle()

    LaunchedEffect(applyState) {
        val finished = applyState as? ApplyState.Finished ?: return@LaunchedEffect
        if (finished.errorMessage == null) onFinishedSuccess(finished)
    }
    LaunchedEffect(viewModel) {
        viewModel.micPermissionRequests.collect { onRequestMicPermission() }
    }

    val activeSlotId = configState.snapshot?.slotId ?: initialSlotId
    val rows = remember(mainUi) { controllerRowsFrom(mainUi) }
    val selectedRow = remember(rows, activeSlotId) { rows.firstOrNull { it.slot.id == activeSlotId } }
    val hostMeta = remember(connUi) { hostDestinationMetaMap(connUi) }
    val storeTouchCount =
        deadzones.size + motion.size + rumble.size + mic.size + speaker.size + trackpad.size +
            globals.lightBarMode.wireKey.length
    val detailUi =
        buildUnifiedControllerDetailUi(
            context = context,
            row = selectedRow.takeIf { storeTouchCount >= 0 },
            detailViewModel = detailViewModel,
            bindingViewModel = viewModel,
            configState = configState,
            applyState = applyState,
            hostMetaById = hostMeta,
        )

    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        ConfigureBindingsContent(
            detailUi = detailUi,
            remapOverrides = detailUi?.slotId?.let { remaps[it] }.orEmpty(),
            detailViewModel = detailViewModel,
            bindingViewModel = viewModel,
            onCheckButtons = onCheckButtons,
            onOpenSettings = onOpenSettings,
            onManageConnections = onManageConnections,
            onRequestMicPermission = onRequestMicPermission,
            onNavigateBack = onNavigateBack,
        )
    }
}

@Composable
private fun ConfigureBindingsContent(
    detailUi: ControllerDetailUi?,
    remapOverrides: Map<RemapButton, RemapButton>,
    detailViewModel: ControllerDetailViewModel,
    bindingViewModel: ConfigureBindingsViewModel,
    onCheckButtons: (slotId: String, name: String) -> Unit,
    onOpenSettings: () -> Unit,
    onManageConnections: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onNavigateBack: () -> Unit,
) {
    var showingRemap by rememberSaveable { mutableStateOf(false) }
    val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.ime)
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(DishTheme.colors.background)
                .windowInsetsPadding(safeInsets),
    ) {
        if (showingRemap && detailUi != null) {
            ButtonRemapScreen(
                controllerName = detailUi.name,
                overrides = remapOverrides,
                onSetMapping = { src, dst -> detailViewModel.setRemap(detailUi.slotId, src, dst) },
                onResetAll = { detailViewModel.resetRemaps(detailUi.slotId) },
                onBack = { showingRemap = false },
            )
        } else if (detailUi != null) {
            val callbacks =
                UnifiedDetailCallbacks(
                    onOpenButtonRemap = { _ -> showingRemap = true },
                    onCheckButtons = onCheckButtons,
                    onOpenSettings = onOpenSettings,
                    onAddConnection = onManageConnections,
                    onRequestMicPermission = onRequestMicPermission,
                    onUnbindConfirmed = { targetSlot -> unbindAndLeave(detailViewModel, targetSlot, onNavigateBack) },
                )
            ControllerDetailScreen(
                ui = detailUi,
                showBackButton = true,
                onBack = onNavigateBack,
                onIntent = { intent ->
                    dispatchUnifiedActivityIntent(
                        slotId = detailUi.slotId,
                        name = detailUi.name,
                        intent = intent,
                        detailViewModel = detailViewModel,
                        bindingViewModel = bindingViewModel,
                        callbacks = callbacks,
                    )
                },
            )
        }
    }
}

private fun unbindAndLeave(
    detailViewModel: ControllerDetailViewModel,
    slotId: String,
    onNavigateBack: () -> Unit,
) {
    detailViewModel.unbindWithUndo(slotId)
    onNavigateBack()
}

private fun dispatchUnifiedActivityIntent(
    slotId: String,
    name: String,
    intent: ControllerDetailIntent,
    detailViewModel: ControllerDetailViewModel,
    bindingViewModel: ConfigureBindingsViewModel,
    callbacks: UnifiedDetailCallbacks,
) {
    dispatchUnifiedDetailIntent(
        slotId = slotId,
        controllerName = name,
        intent = intent,
        detailViewModel = detailViewModel,
        bindingViewModel = bindingViewModel,
        callbacks = callbacks,
    )
}
