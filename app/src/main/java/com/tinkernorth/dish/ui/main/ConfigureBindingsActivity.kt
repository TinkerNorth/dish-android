// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.os.Bundle
import android.view.View
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.databinding.ActivityConfigureBindingsBinding
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.enableDishEdgeToEdge
import com.tinkernorth.dish.ui.screens.BindingEditorScreen
import com.tinkernorth.dish.ui.screens.BindingEditorUi
import com.tinkernorth.dish.ui.screens.BindingHostOptionUi
import com.tinkernorth.dish.ui.screens.BindingTypeOptionUi
import com.tinkernorth.dish.ui.screens.featureMatrixChips
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.theme.DishTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Binding Editor activity (D-70, D-5, N-14):
 * Hosts [BindingEditorScreen] drafting ONLY Destination + Emulate as, showing "Last used on <PC>",
 * live 12-feature preview, [com.tinkernorth.dish.ui.kit.DishApplyOverlay], and N-14 dirty-draft
 * leave confirmation.
 */
@AndroidEntryPoint
class ConfigureBindingsActivity : BaseGamepadHostActivity() {
    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    private lateinit var binding: ActivityConfigureBindingsBinding
    private val viewModel: ConfigureBindingsViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }

    override val showsStreamingPill: Boolean get() = false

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
                viewModel = viewModel,
                themePreferenceStore = themePreferenceStore,
                onManageConnections = nav::toConnections,
                onFinishedSuccess = ::finishWithSuccessToast,
                onNavigateBack = ::finish,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.refreshMoonlight()
        viewModel.refreshMicPermission()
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
    viewModel: ConfigureBindingsViewModel,
    themePreferenceStore: ThemePreferenceStore,
    onManageConnections: () -> Unit,
    onFinishedSuccess: (ApplyState.Finished) -> Unit,
    onNavigateBack: () -> Unit,
) {
    val context = LocalContext.current
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val applyState by viewModel.applyState.collectAsStateWithLifecycle()
    val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()

    var initialHostId by rememberSaveable { mutableStateOf<String?>(null) }
    var initialType by rememberSaveable { mutableStateOf<Int?>(null) }
    var seeded by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.loaded) {
        if (state.loaded && !seeded) {
            initialHostId = state.draft?.hostId
            initialType = state.draft?.type
            seeded = true
        }
    }
    LaunchedEffect(applyState) {
        val finished = applyState as? ApplyState.Finished ?: return@LaunchedEffect
        if (finished.errorMessage == null) onFinishedSuccess(finished)
    }

    val ui = buildBindingEditorUi(context, viewModel, state, applyState, seeded, initialHostId, initialType)
    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        BindingEditorScreen(
            ui = ui,
            onSelectHost = viewModel::setHost,
            onSelectType = viewModel::setType,
            onApply = viewModel::apply,
            onManageConnections = onManageConnections,
            onNavigateBack = onNavigateBack,
        )
    }
}

private fun buildBindingEditorUi(
    context: Context,
    viewModel: ConfigureBindingsViewModel,
    state: ConfigUiState,
    applyState: ApplyState,
    seeded: Boolean,
    initialHostId: String?,
    initialType: Int?,
): BindingEditorUi {
    val hostId = state.draft?.hostId
    val selectedType = state.draft?.type
    val selectedHost = state.selectedHost
    val lastUsed = hostId?.let(viewModel::lastUsedTypeFor)
    val lastUsedHint =
        if (lastUsed != null && selectedHost != null) {
            context.getString(R.string.binding_last_used_on_pc, viewModel.typeLabel(lastUsed), selectedHost.label)
        } else {
            null
        }
    val applyingMessage =
        when (applyState) {
            is ApplyState.Running ->
                applyState.steps.getOrNull(applyState.doneCount)?.label ?: context.getString(R.string.dish_applying)
            else -> null
        }
    val errorMessage = (applyState as? ApplyState.Finished)?.errorMessage
    val isDirty = seeded && (hostId != initialHostId || selectedType != initialType)
    return BindingEditorUi(
        controllerName = state.snapshot?.name.orEmpty(),
        isBound = state.snapshot?.bound == true,
        hosts =
            state.hosts.map { host ->
                BindingHostOptionUi(
                    id = host.id,
                    label = host.label,
                    kindLabel = context.getString(hostKindLabelRes(host.kind)),
                )
            },
        selectedHostId = hostId,
        types =
            state.typeOptions.map { option ->
                BindingTypeOptionUi(
                    id = option.id,
                    label = option.label,
                    lastUsedHere = option.id == lastUsed,
                )
            },
        selectedTypeId = selectedType,
        selectedHostName = selectedHost?.label,
        lastUsedHint = lastUsedHint,
        isDirty = isDirty,
        canApply = state.canApply,
        applyingMessage = applyingMessage,
        errorMessage = errorMessage,
        featurePreview = featureMatrixChips(context, state.capabilities),
    )
}

private fun hostKindLabelRes(kind: ConnectionKind): Int =
    when (kind) {
        ConnectionKind.SATELLITE -> R.string.pc_kind_satellite
        ConnectionKind.MOONLIGHT -> R.string.pc_kind_moonlight
        ConnectionKind.BLUETOOTH -> R.string.pc_kind_bluetooth
    }
