// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.setup

import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE_EDGE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_SWITCHPRO
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.moonlight.AUTO
import com.tinkernorth.dish.core.net.moonlight.NINTENDO
import com.tinkernorth.dish.core.net.moonlight.PLAYSTATION
import com.tinkernorth.dish.core.net.moonlight.XBOX
import com.tinkernorth.dish.databinding.ActivitySetupConfigureBinding
import com.tinkernorth.dish.databinding.SetupTypeCardBinding
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.bundledControllerTypeGlyphRes
import com.tinkernorth.dish.ui.common.moonlightTypeGlyphRes
import com.tinkernorth.dish.ui.common.moonlightTypeLabelRes
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.ApplyState
import com.tinkernorth.dish.ui.main.BindingLink
import com.tinkernorth.dish.ui.main.BindingSnapshot
import com.tinkernorth.dish.ui.main.ConfigUiState
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.ContextStringLookup
import com.tinkernorth.dish.ui.main.MoonlightAction
import com.tinkernorth.dish.ui.main.capabilityForCandidate
import com.tinkernorth.dish.ui.main.iconRes
import com.tinkernorth.dish.ui.main.moonlightEndpoint
import com.tinkernorth.dish.ui.main.moonlightResolvedType
import com.tinkernorth.dish.ui.main.onMoonlightAction
import com.tinkernorth.dish.ui.main.selectMoonlightApp
import com.tinkernorth.dish.ui.main.typeLabel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

@AndroidEntryPoint
class SetupConfigureActivity : BaseGamepadHostActivity() {
    @Inject lateinit var onboarding: OnboardingPreferenceStore

    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    private var binding: ActivitySetupConfigureBinding? = null
    private val nav by lazy { DishNavigator(this) }
    private val viewModel: ConfigureBindingsViewModel by viewModels()
    private val strings = ContextStringLookup(this)

    private val reviewCards = MutableStateFlow<DishList<SetupReviewCardUi>>(emptyDishList())
    private val moonlightSession = MutableStateFlow<SetupMoonlightSessionState?>(null)

    private var step = Step.TYPE
    private var current = ConfigUiState()
    private var finished = false
    private var bindBusy = false
    private var errorDialog: AlertDialog? = null
    private var resolvedSlotId = VIRTUAL_SLOT_ID

    private enum class Step { TYPE, SESSION, FEEL, REVIEW }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            step = savedInstanceState.getString(KEY_STEP)?.let(::stepFromName) ?: Step.TYPE
            finished = savedInstanceState.getBoolean(KEY_FINISHED, false)
        }
        val views = setScaffoldContent(ActivitySetupConfigureBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)
        wireSetupSkip(views.toolbar, onboarding, nav)
        views.breadcrumb.applyStep(SETUP_STEP_BINDING)

        val slotId = intent.getStringExtra(EXTRA_SLOT_ID)
        val connectionId = intent.getStringExtra(EXTRA_CONNECTION_ID)
        if (slotId == null || connectionId == null) {
            finish()
            return
        }

        resolvedSlotId = resolveSlotId(slotId)
        viewModel.load(resolvedSlotId)
        viewModel.setHost(connectionId)
        wire(views)
        observe()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_STEP, step.name)
        outState.putBoolean(KEY_FINISHED, finished)
    }

    override fun onDestroy() {
        errorDialog?.dismiss()
        errorDialog = null
        binding = null
        super.onDestroy()
    }

    private fun stepFromName(name: String): Step? = Step.entries.firstOrNull { it.name == name }

    private fun wire(views: ActivitySetupConfigureBinding) {
        views.toolbar.setNavigationOnClickListener { handleBack() }
        onBackPressedDispatcher.addCallback(this) { handleBack() }
        views.btnBack.setOnClickListener { handleBack() }
        views.btnContinue.setOnClickListener { advance() }

        views.cardTypeXbox.typeCard.setOnClickListener { pickType(CONTROLLER_TYPE_XBOX) }
        views.cardTypePlaystation.typeCard.setOnClickListener { pickType(CONTROLLER_TYPE_PLAYSTATION) }
        views.cardTypeDualsense.typeCard.setOnClickListener { pickType(CONTROLLER_TYPE_DUALSENSE) }
        views.cardTypeSwitchpro.typeCard.setOnClickListener { pickType(CONTROLLER_TYPE_SWITCHPRO) }
        views.cardTypeDualsenseEdge.typeCard.setOnClickListener { pickType(CONTROLLER_TYPE_DUALSENSE_EDGE) }

        views.cardMlAuto.typeCard.setOnClickListener { pickType(AUTO) }
        views.cardMlXbox.typeCard.setOnClickListener { pickType(XBOX) }
        views.cardMlPlaystation.typeCard.setOnClickListener { pickType(PLAYSTATION) }
        views.cardMlNintendo.typeCard.setOnClickListener { pickType(NINTENDO) }

        installSetupReviewCards(views.reviewContainer, reviewCards, themePreferenceStore)
        installSetupMoonlightSession(
            composeView = views.groupMoonlightSession,
            sessionFlow = moonlightSession,
            themePreferenceStore = themePreferenceStore,
            onPickApp = viewModel::selectMoonlightApp,
            onAction = ::onMoonlightSessionAction,
        )
    }

    private fun onMoonlightSessionAction(action: MoonlightAction) {
        if (action == MoonlightAction.SEE_BINDINGS) nav.toConnections() else viewModel.onMoonlightAction(action)
    }

    private fun observe() {
        observeWhileStarted(viewModel.ui, ::onUiState)
        observeWhileStarted(viewModel.applyState, ::renderApplyState)
    }

    private fun onUiState(state: ConfigUiState) {
        current = state
        if (state.loaded) render(state)
    }

    private fun render(state: ConfigUiState) {
        val views = binding ?: return
        val snapshot = state.snapshot ?: return
        views.groupType.visibility = visibleIf(step == Step.TYPE)
        views.groupMoonlightSession.visibility = visibleIf(step == Step.SESSION)
        views.groupFeel.visibility = visibleIf(step == Step.FEEL)
        views.groupReview.visibility = visibleIf(step == Step.REVIEW)
        when (step) {
            Step.TYPE -> renderType(views, state)
            Step.SESSION -> renderSession(views, state)
            Step.FEEL -> renderFeel(views, state)
            Step.REVIEW -> renderReview(views, state, snapshot)
        }
    }

    private fun renderType(
        views: ActivitySetupConfigureBinding,
        state: ConfigUiState,
    ) {
        val moonlight = state.isMoonlightHost
        views.tvTitle.setText(if (moonlight) R.string.ml_type_title else R.string.setup_cfg_type_title)
        views.tvSubtitle.text = getString(typeSubtitleRes(state.selectedHost?.kind), state.selectedHost?.label.orEmpty())
        views.btnContinue.setText(R.string.setup_cfg_continue)
        views.btnContinue.visibility = visibleIf(state.isBluetoothHost)

        val locked = state.isBluetoothHost
        val selectedType = state.draft?.type ?: CONTROLLER_TYPE_XBOX
        val padCards =
            listOf(
                views.cardTypeXbox to CONTROLLER_TYPE_XBOX,
                views.cardTypePlaystation to CONTROLLER_TYPE_PLAYSTATION,
                views.cardTypeDualsense to CONTROLLER_TYPE_DUALSENSE,
                views.cardTypeSwitchpro to CONTROLLER_TYPE_SWITCHPRO,
                views.cardTypeDualsenseEdge to CONTROLLER_TYPE_DUALSENSE_EDGE,
            )
        for ((card, type) in padCards) {
            bindTypeCard(card, state, type, locked)
            card.typeCard.visibility = visibleIf(!moonlight && (!locked || selectedType == type))
        }
        bindMoonlightTypeCard(views.cardMlAuto, state, AUTO, moonlight)
        bindMoonlightTypeCard(views.cardMlXbox, state, XBOX, moonlight)
        bindMoonlightTypeCard(views.cardMlPlaystation, state, PLAYSTATION, moonlight)
        bindMoonlightTypeCard(views.cardMlNintendo, state, NINTENDO, moonlight)
    }

    private fun bindTypeCard(
        card: SetupTypeCardBinding,
        state: ConfigUiState,
        candidateType: Int,
        locked: Boolean,
    ) {
        card.typeTitle.text = viewModel.typeLabel(candidateType)
        card.typeGlyph.setImageResource(
            if (state.isBluetoothHost && candidateType == CONTROLLER_TYPE_XBOX) {
                R.drawable.ic_ctrl_xbox
            } else {
                bundledControllerTypeGlyphRes(candidateType)
            },
        )
        card.typeChevron.visibility = visibleIf(!locked)
        card.typeCard.isClickable = !locked
        card.typeCard.isChecked = state.draft?.type == candidateType
        card.capabilityContainer.bindCapabilityRows(
            capabilityRows(
                viewModel.capabilityForCandidate(
                    slotId = resolvedSlotId,
                    candidateType = candidateType,
                    candidateHostKind = state.selectedHost?.kind ?: ConnectionKind.SATELLITE,
                    candidateHostId = state.draft?.hostId,
                ),
                inputUnknown = state.inputUnknown,
            ),
        )
    }

    private fun bindMoonlightTypeCard(
        card: SetupTypeCardBinding,
        state: ConfigUiState,
        candidateType: Int,
        visible: Boolean,
    ) {
        card.typeCard.visibility = visibleIf(visible)
        if (!visible) return
        val resolved = viewModel.moonlightResolvedType(candidateType)
        card.typeTitle.setText(moonlightTypeLabelRes(candidateType))
        card.typeGlyph.setImageResource(moonlightTypeGlyphRes(candidateType))
        card.typeChevron.visibility = View.GONE
        card.typeCard.isClickable = true
        card.typeCard.isChecked = state.draft?.type == candidateType
        val auto = candidateType == AUTO
        card.typeBadge.visibility = visibleIf(auto)
        card.typeCaption.visibility = visibleIf(auto)
        if (auto) {
            card.typeBadge.setText(R.string.ml_type_auto_badge)
            card.typeCaption.text = getString(R.string.ml_type_auto_resolved, getString(moonlightTypeLabelRes(resolved)))
        }
        card.capabilityContainer.bindCapabilityRows(
            capabilityRows(
                viewModel.capabilityForCandidate(
                    slotId = resolvedSlotId,
                    candidateType = resolved,
                    candidateHostKind = ConnectionKind.MOONLIGHT,
                    candidateHostId = state.draft?.hostId,
                ),
                inputUnknown = state.inputUnknown,
            ),
        )
    }

    private fun renderSession(
        views: ActivitySetupConfigureBinding,
        state: ConfigUiState,
    ) {
        views.tvTitle.setText(R.string.setup_cfg_session_title)
        views.tvSubtitle.setText(R.string.setup_cfg_session_subtitle)
        views.btnContinue.setText(R.string.setup_cfg_continue)
        views.btnContinue.visibility = View.VISIBLE
        val session = state.moonlightSession ?: return
        moonlightSession.value = buildSetupMoonlightSessionState(session, state.selectedHost?.label.orEmpty(), strings)
    }

    private fun renderFeel(
        views: ActivitySetupConfigureBinding,
        state: ConfigUiState,
    ) {
        views.tvTitle.setText(R.string.setup_cfg_feel_title)
        views.tvSubtitle.setText(R.string.setup_cfg_feel_subtitle)
        views.btnContinue.setText(R.string.setup_cfg_continue)
        views.btnContinue.visibility = View.VISIBLE

        val motionVisible = state.motionAvailable
        val rumbleVisible = state.capabilities.isAvailable(Feature.RUMBLE)
        views.motionRow.visibility = visibleIf(motionVisible)
        if (motionVisible) {
            views.swMotion.setOnCheckedChangeListener(null)
            views.swMotion.isChecked = state.draft?.motionOn == true
            views.swMotion.setOnCheckedChangeListener { _, isChecked -> viewModel.setMotion(isChecked) }
        }
        views.rumbleDivider.visibility = visibleIf(rumbleVisible && motionVisible)
        views.rumbleRow.visibility = visibleIf(rumbleVisible)
        if (rumbleVisible) {
            views.swRumble.setOnCheckedChangeListener(null)
            views.swRumble.isChecked = state.draft?.rumbleOn == true
            views.swRumble.setOnCheckedChangeListener { _, isChecked -> viewModel.setRumble(isChecked) }
        }
        views.tvFeelEmpty.visibility = visibleIf(!motionVisible && !rumbleVisible)
    }

    private fun renderReview(
        views: ActivitySetupConfigureBinding,
        state: ConfigUiState,
        snapshot: BindingSnapshot,
    ) {
        views.tvTitle.setText(R.string.setup_cfg_review_title)
        views.tvSubtitle.setText(R.string.setup_cfg_review_subtitle)
        views.btnContinue.setText(R.string.setup_cfg_bind)
        views.btnContinue.visibility = View.VISIBLE

        val model =
            reviewModelFor(
                caps = state.capabilities,
                motionOn = state.draft?.motionOn == true,
                rumbleOn = state.draft?.rumbleOn == true,
                micOn = state.draft?.micOn == true,
                speakerOn = state.draft?.speakerOn == true,
            )
        val nodes = reviewGraph(reviewInputFor(state, snapshot), model, strings)
        reviewCards.value =
            nodes
                .mapIndexed { idx, node ->
                    SetupReviewCardUi(
                        key = "$idx:${node.name}",
                        iconRes = node.icon,
                        kindLabel = getString(node.kind),
                        name = node.name,
                        sublabel = node.sublabel,
                        compat = node.compat,
                        sends = node.sends.toDishList(),
                        gets = node.gets.toDishList(),
                    )
                }.toDishList()
    }

    private fun reviewInputFor(
        state: ConfigUiState,
        snapshot: BindingSnapshot,
    ): ReviewInput =
        ReviewInput(
            onScreenInput = snapshot.link == BindingLink.ONSCREEN,
            inputName = snapshot.name,
            inputIcon = snapshot.link.iconRes(),
            inputLinkLabel = inputLinkLabel(state, snapshot),
            inputUnknown = state.inputUnknown,
            hostKind = state.selectedHost?.kind ?: ConnectionKind.SATELLITE,
            hostLabel = state.selectedHost?.label.orEmpty(),
            hostCompat = state.draft?.hostId?.let { state.hostCompat[it] } ?: DishProtocolCompat.UNKNOWN,
            padTypeLabel =
                if (state.isMoonlightHost) {
                    getString(moonlightTypeLabelRes(viewModel.moonlightResolvedType(state.draft?.type ?: AUTO)))
                } else {
                    viewModel.typeLabel(state.draft?.type ?: CONTROLLER_TYPE_XBOX)
                },
            moonlightEndpoint = viewModel.moonlightEndpoint(state.draft?.hostId.orEmpty()),
        )

    private fun renderApplyState(state: ApplyState) {
        when (state) {
            is ApplyState.Idle -> setBindBusy(false)
            is ApplyState.Running -> setBindBusy(true)
            is ApplyState.Finished -> {
                setBindBusy(false)
                if (state.errorMessage != null) {
                    errorDialog?.dismiss()
                    errorDialog = showSetupError(this, nav, onboarding, state.errorMessage) { viewModel.apply() }
                } else {
                    finishToDashboard(state)
                }
            }
        }
    }

    private fun setBindBusy(busy: Boolean) {
        bindBusy = busy
        val views = binding ?: return
        views.loader.visibility = if (busy) View.VISIBLE else View.INVISIBLE
        views.btnBindProgress.visibility = visibleIf(busy && step == Step.REVIEW)
        views.btnContinue.isEnabled = !busy
        views.btnBack.isEnabled = !busy
    }

    private fun finishToDashboard(state: ApplyState.Finished) {
        if (finished) return
        finished = true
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
                title = getString(R.string.setup_cfg_done_title),
                body = getString(R.string.setup_cfg_done_body, state.controllerName, state.hostName),
            )
        }
        onboarding.markWelcomeCompleted()
        val fromSettings = intent.getBooleanExtra(DishNavigator.EXTRA_LAUNCHED_FROM_SETTINGS, false)
        nav.finishSetupToDashboard(fromSettings = fromSettings)
    }

    private fun pickType(type: Int) {
        viewModel.setType(type)
        if (!current.isBluetoothHost) goTo(if (current.isMoonlightHost) Step.SESSION else Step.FEEL)
    }

    private fun advance() {
        when (step) {
            Step.TYPE -> goTo(if (current.isMoonlightHost) Step.SESSION else Step.FEEL)
            Step.SESSION -> goTo(Step.FEEL)
            Step.FEEL -> goTo(Step.REVIEW)
            Step.REVIEW -> viewModel.apply()
        }
    }

    private fun handleBack() {
        if (bindBusy) return
        when (step) {
            Step.REVIEW -> goTo(Step.FEEL)
            Step.FEEL -> goTo(if (current.isMoonlightHost) Step.SESSION else Step.TYPE)
            Step.SESSION -> goTo(Step.TYPE)
            Step.TYPE -> finish()
        }
    }

    private fun goTo(next: Step) {
        step = next
        binding?.scroll?.scrollTo(0, 0)
        if (current.loaded) render(current)
    }

    private fun inputLinkLabel(
        state: ConfigUiState,
        snapshot: BindingSnapshot,
    ): String =
        when (snapshot.link) {
            BindingLink.USB ->
                if (state.draft?.directOn == true) {
                    getString(R.string.setup_cfg_link_usb_direct)
                } else {
                    getString(R.string.setup_cfg_link_usb_standard)
                }
            BindingLink.BLUETOOTH -> getString(R.string.binding_link_bluetooth)
            BindingLink.ONSCREEN -> getString(R.string.binding_link_onscreen)
        }

    private fun resolveSlotId(slotId: String): String {
        if (slotId == VIRTUAL_SLOT_ID) return slotId
        val devices = gamepadRegistry.devices.value
        if (slotId.toIntOrNull()?.let { devices.containsKey(it) } == true) return slotId
        val sole = devices.values.singleOrNull { !it.isDisconnecting }
        return sole?.id?.toString() ?: slotId
    }

    private fun visibleIf(condition: Boolean): Int = if (condition) View.VISIBLE else View.GONE

    private companion object {
        const val KEY_STEP = "setup_configure_step"
        const val KEY_FINISHED = "setup_configure_finished"
    }
}
