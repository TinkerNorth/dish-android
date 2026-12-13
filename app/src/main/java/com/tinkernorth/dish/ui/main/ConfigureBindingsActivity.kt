// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.core.net.toUri
import androidx.core.view.isEmpty
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.composer.InputFunctions
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.databinding.ActivityConfigureBindingsBinding
import com.tinkernorth.dish.databinding.BindingApplyStepBinding
import com.tinkernorth.dish.databinding.BindingValueNoneBinding
import com.tinkernorth.dish.repository.TrackpadPick
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DIMMED_ALPHA
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.applyDishSystemBars
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setLeadingIcon
import com.tinkernorth.dish.ui.common.trackpadPickLabelRes
import com.tinkernorth.dish.ui.donate.wireDonateButton
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class ConfigureBindingsActivity : BaseGamepadHostActivity() {
    private lateinit var binding: ActivityConfigureBindingsBinding
    private val viewModel: ConfigureBindingsViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }
    private lateinit var blockerRenderer: ConfigureBindingsBlockerRenderer
    private val pickerDialogs by lazy { ConfigureBindingsPickerDialogs(this, viewModel) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConfigureBindingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        blockerRenderer = ConfigureBindingsBlockerRenderer(this, binding, viewModel)
        installGamepadHost(binding.root)
        applyDishSystemBars(binding.root)
        applyDishActivityTransitions()
        wireDonateButton()

        val slotId = intent.getStringExtra(EXTRA_SLOT_ID)
        if (slotId == null) {
            finish()
            return
        }

        bindFooterButtons()
        viewModel.load(slotId)
        observe()
    }

    // Unbind closes the screen itself: there is nothing left to configure once the slot is free.
    private fun bindFooterButtons() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnCancel.setOnClickListener { finish() }
        binding.btnUnbind.setOnClickListener { unbindAndFinish() }
        binding.btnApply.setOnClickListener { viewModel.apply() }
    }

    private fun unbindAndFinish() {
        viewModel.unbind()
        finish()
    }

    // Re-verify on entering the screen: a Moonlight pairing is remembered trust, and the
    // only way to learn the host revoked it is to ask.
    override fun onStart() {
        super.onStart()
        viewModel.refreshMoonlight()
        // A permission granted (or revoked) in system settings is broadcast nowhere, so
        // the mic row's state is re-read on every return to the screen.
        viewModel.refreshMicPermission()
    }

    private fun observe() {
        observeWhileStarted(viewModel.ui, ::renderUi)
        observeWhileStarted(viewModel.applyState) { renderApplyState(it) }
        observeWhileStarted(viewModel.micPermissionRequests) { requestMicPermission() }
    }

    private fun renderUi(state: ConfigUiState) {
        if (state.loaded) renderContent(state)
        renderBlocker(state)
    }

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onMicPermissionResult)

    // Android stops prompting after the second refusal, so a request that returns denied
    // with no rationale left to show will never reach the user again. Saying so beats a
    // row that keeps offering an ask the system silently swallows.
    private fun onMicPermissionResult(granted: Boolean) {
        viewModel.refreshMicPermission()
        val blocked = !granted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        if (blocked) showMicPermissionBlocked()
    }

    /**
     * Where the RECORD_AUDIO prompt gets launched, from the mic toggle going on or from the row's
     * own "needs permission" note. Asking here is also what lets the foreground service claim its
     * microphone type: that type is while-in-use, so it can only start while the app is in the
     * foreground, and a binding screen is exactly that.
     */
    private fun requestMicPermission() {
        viewModel.refreshMicPermission()
        if (viewModel.ui.value.micPermissionGranted) return
        if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        // Second time round. The system prompt says nothing about why a gamepad app wants a
        // microphone, and the answer is unusual enough to be worth a sentence first.
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.binding_mic_permission_title)
            .setMessage(R.string.binding_mic_permission_rationale)
            .setPositiveButton(R.string.action_grant) { _, _ ->
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }.setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showMicPermissionBlocked() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.binding_mic_permission_title)
            .setMessage(R.string.binding_mic_permission_blocked)
            .setPositiveButton(R.string.action_open_settings) { _, _ -> openAppDetailsSettings() }
            .setNegativeButton(R.string.action_close, null)
            .show()
    }

    private fun openAppDetailsSettings() {
        val intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = "package:$packageName".toUri()
            }
        runCatching { startActivity(intent) }
            .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    private fun renderContent(state: ConfigUiState) {
        val snapshot = state.snapshot ?: return
        binding.tvTitle.text =
            getString(if (snapshot.bound) R.string.binding_activity_title else R.string.binding_activity_title_bind)
        binding.btnApply.text =
            getString(if (snapshot.bound) R.string.binding_activity_apply else R.string.binding_activity_bind)
        binding.btnApply.isEnabled = state.canApply
        binding.btnApply.alpha = if (state.canApply) 1f else DIMMED_ALPHA
        binding.btnUnbind.visibility = if (snapshot.bound) View.VISIBLE else View.GONE
        binding.bottomBar.visibility = if (state.noHosts) View.GONE else View.VISIBLE

        bindInputSection(state, snapshot)
        bindDestinationSection(state, snapshot)
        val session = state.moonlightSession
        binding.sectionMoonlight.root.visibility = if (session == null) View.GONE else View.VISIBLE
        if (session != null) bindMoonlightSection(state, session)
        binding.sectionBinding.root.visibility = if (state.hostChosen) View.VISIBLE else View.GONE
        if (state.hostChosen) bindBindingSection(state)
    }

    private fun bindMoonlightSection(
        state: ConfigUiState,
        session: MoonlightSessionUi,
    ) {
        binding.sectionMoonlight.bindMoonlightSession(
            session = session,
            hostLabel = state.selectedHost?.label.orEmpty(),
            onPickApp = viewModel::selectMoonlightApp,
        ) { action ->
            if (action == MoonlightAction.SEE_BINDINGS) nav.toConnections() else viewModel.onMoonlightAction(action)
        }
    }

    private fun bindInputSection(
        state: ConfigUiState,
        snapshot: BindingSnapshot,
    ) {
        val s = binding.sectionInput
        s.ivInputIcon.setImageResource(snapshot.link.iconRes())
        s.tvInputName.text = getString(R.string.binding_input_name_after_link, snapshot.name)

        val (linkLabel, linkIcon) =
            when {
                snapshot.link == BindingLink.BLUETOOTH -> getString(R.string.binding_link_bluetooth) to R.drawable.ic_bluetooth
                snapshot.link == BindingLink.ONSCREEN -> getString(R.string.binding_link_onscreen) to R.drawable.ic_gamepad_virtual
                state.draft?.directOn == true -> getString(R.string.binding_mode_direct) to R.drawable.ic_bolt
                else -> getString(R.string.binding_mode_standard) to R.drawable.ic_cable
            }
        s.ivConnIcon.setImageResource(linkIcon)
        s.tvConnText.text = linkLabel

        val guessed = snapshot.link == BindingLink.USB && state.draft?.directOn == true && !snapshot.directVerified
        val showDirect = snapshot.link == BindingLink.USB && snapshot.directCapable
        s.directToggle.visibility = if (showDirect) View.VISIBLE else View.GONE
        if (showDirect) {
            val on = state.draft?.directOn == true
            val accent = getColor(if (guessed) R.color.colorWarning else R.color.colorPrimary)
            val labelColor = if (on) accent else getColor(R.color.colorMuted)
            s.tvDirectLabel.setTextColor(labelColor)
            s.ivDirectBolt.imageTintList = ColorStateList.valueOf(labelColor)
            s.swDirect.setOnCheckedChangeListener(null)
            s.swDirect.isChecked = on
            s.swDirect.setOnCheckedChangeListener { _, isChecked -> viewModel.setDirect(isChecked) }
        }

        s.guessedCallout.visibility = if (guessed) View.VISIBLE else View.GONE
        bindInputFunctionPills(s.functionsContainer, state.inputFuncs)
    }

    private fun bindInputFunctionPills(
        container: ViewGroup,
        funcs: InputFunctions,
    ) {
        container.removeAllViews()
        if (!funcs.known) {
            listOf(
                R.string.binding_func_rumble to R.drawable.ic_rumble,
                R.string.binding_func_gyro to R.drawable.ic_motion,
                R.string.binding_func_touchpad to R.drawable.ic_touchpad,
            ).forEach { (label, icon) ->
                container.addView(container.inflateBindingPill(unknownFuncLabel(label), icon, PillTone.OFF))
            }
            return
        }
        if (funcs.rumble) {
            container.addView(
                container.inflateBindingPill(getString(R.string.binding_func_rumble), R.drawable.ic_rumble, PillTone.CAP),
            )
        }
        if (funcs.gyro) {
            container.addView(
                container.inflateBindingPill(getString(R.string.binding_func_gyro), R.drawable.ic_motion, PillTone.CAP),
            )
        }
        if (funcs.touchpad) {
            container.addView(
                container.inflateBindingPill(getString(R.string.binding_func_touchpad), R.drawable.ic_touchpad, PillTone.CAP),
            )
        }
        if (container.isEmpty()) container.addView(noneValue(container))
    }

    private fun unknownFuncLabel(
        @StringRes label: Int,
    ): String = getString(R.string.binding_func_value, getString(label), getString(R.string.binding_state_unknown))

    private fun bindDestinationSection(
        state: ConfigUiState,
        snapshot: BindingSnapshot,
    ) {
        val d = binding.sectionDestination
        d.tvDestLabel.setLeadingIcon(
            destinationGlyphFor(state.selectedHost?.kind),
            R.dimen.config_section_icon_size,
            getColor(R.color.colorMuted),
        )
        d.tvDestLabel.text = getString(R.string.binding_label_destination)

        val noHosts = state.noHosts
        d.hostDropdown.visibility = if (noHosts) View.GONE else View.VISIBLE
        if (!noHosts) {
            val host = state.selectedHost
            d.hostDropdown.text = host?.label ?: getString(R.string.binding_choose_destination)
            d.hostDropdown.setTextColor(getColor(if (host != null) R.color.colorOnSurface else R.color.colorMuted))
            d.hostDropdown.setOnClickListener { pickerDialogs.showHostMenu() }
        }
        val selectedCompat =
            state.selectedHost
                ?.takeIf { !noHosts }
                ?.let { state.hostCompat[it.id] } ?: DishProtocolCompat.UNKNOWN
        d.destCompatPill.bindCompat(selectedCompat)
        val plainSatellite = state.hostChosen && !state.isBluetoothHost && !state.isMoonlightHost
        d.legendSatellite.visibility = if (plainSatellite) View.VISIBLE else View.GONE
        d.legendBt.visibility = if (state.hostChosen && state.isBluetoothHost) View.VISIBLE else View.GONE
        d.noHostsGroup.visibility = if (noHosts) View.VISIBLE else View.GONE
        if (noHosts) {
            d.tvNoHostsBody.text = getString(R.string.binding_no_hosts_body, snapshot.name)
            d.btnManage.setOnClickListener { nav.toConnections() }
        }
    }

    private fun bindBindingSection(state: ConfigUiState) {
        bindEmulateRow(state)
        bindMotionRow(state)
        bindRumbleRow(state)
        bindTrackpadRow(state)
        bindAudioRows(state)
    }

    // A Steam Controller's two trackpads share one pick. The row shows the pick in force, which
    // the type or the host can hold below the stored one (a surface the type lacks, a mouse the
    // host has not granted), so what it says is what the wire carries.
    private fun bindTrackpadRow(state: ConfigUiState) {
        val bz = binding.sectionBinding
        val visible = state.trackpadChoices.isNotEmpty()
        bz.trackpadDivider.visibility = if (visible) View.VISIBLE else View.GONE
        bz.trackpadRow.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        bz.tvTrackpadPick.text = getString(trackpadPickLabelRes(state.trackpadPickInForce))
        bz.trackpadRow.setOnClickListener { showTrackpadMenu(state.trackpadChoices, state.trackpadPickInForce) }
    }

    private fun showTrackpadMenu(
        choices: List<TrackpadPick>,
        current: TrackpadPick,
    ) {
        val labels = choices.map { getString(trackpadPickLabelRes(it)) }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.binding_func_trackpads)
            .setSingleChoiceItems(labels, choices.indexOf(current)) { dialog, which ->
                viewModel.setTrackpadPick(choices[which])
                dialog.dismiss()
            }.setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // The listener is cleared before the checked state is set: setChecked fires it, and a render
    // must not read as the user having flipped the switch.
    private fun bindMotionRow(state: ConfigUiState) {
        val bz = binding.sectionBinding
        val visible = state.motionAvailable
        bz.motionDivider.visibility = if (visible) View.VISIBLE else View.GONE
        bz.motionRow.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        bz.swMotion.setOnCheckedChangeListener(null)
        bz.swMotion.isChecked = state.draft?.motionOn == true
        bz.swMotion.setOnCheckedChangeListener { _, isChecked -> viewModel.setMotion(isChecked) }
    }

    // Rumble shows when the path can carry it: the phone vibrates as a fallback for the on-screen
    // pad, a physical pad needs its own motor, and a Bluetooth host has no return path at all.
    private fun bindRumbleRow(state: ConfigUiState) {
        val bz = binding.sectionBinding
        val visible = state.capabilities.isAvailable(Feature.RUMBLE)
        bz.rumbleDivider.visibility = if (visible) View.VISIBLE else View.GONE
        bz.rumbleRow.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        bz.swRumble.setOnCheckedChangeListener(null)
        bz.swRumble.isChecked = state.draft?.rumbleOn == true
        bz.swRumble.setOnCheckedChangeListener { _, isChecked -> viewModel.setRumble(isChecked) }
    }

    // The emulated pad's own audio endpoints, shown only where the whole path carries
    // them: an audio-capable type, a host with controller audio on, and an input that can
    // capture or play. Mic first, since it is the direction leaving this phone.
    private fun bindAudioRows(state: ConfigUiState) {
        val bz = binding.sectionBinding
        val micVisible = state.micAvailable
        bz.micDivider.visibility = if (micVisible) View.VISIBLE else View.GONE
        bz.micRow.visibility = if (micVisible) View.VISIBLE else View.GONE
        if (micVisible) {
            bz.swMic.setOnCheckedChangeListener(null)
            bz.swMic.isChecked = state.draft?.micOn == true
            bz.swMic.setOnCheckedChangeListener { _, isChecked -> viewModel.setMic(isChecked) }
        }
        bz.tvMicPermission.visibility = if (state.micNeedsPermission) View.VISIBLE else View.GONE
        bz.tvMicPermission.setOnClickListener { viewModel.requestMicPermission() }
        bz.tvMicMuteHint.visibility = if (state.micMuteHintVisible) View.VISIBLE else View.GONE

        val speakerVisible = state.speakerAvailable
        bz.speakerDivider.visibility = if (speakerVisible) View.VISIBLE else View.GONE
        bz.speakerRow.visibility = if (speakerVisible) View.VISIBLE else View.GONE
        if (speakerVisible) {
            bz.swSpeaker.setOnCheckedChangeListener(null)
            bz.swSpeaker.isChecked = state.draft?.speakerOn == true
            bz.swSpeaker.setOnCheckedChangeListener { _, isChecked -> viewModel.setSpeaker(isChecked) }
        }
    }

    // The "Emulate as" type is host-owned. A Bluetooth host shows the static profile pill (unchanged).
    // A satellite host shows a loader until its catalog resolves the type, the dropdown once Ready, or a
    // tap-to-retry affordance if the fetch failed with nothing cached — never a guessed default.
    private fun bindEmulateRow(state: ConfigUiState) {
        if (state.isBluetoothHost) {
            bindLockedEmulateRow(state)
            return
        }
        bindEmulateDropdown(state)
    }

    // A Bluetooth host's persona is fixed by the pairing, so the row states it rather than
    // offering a choice that would be refused.
    private fun bindLockedEmulateRow(state: ConfigUiState) {
        val bz = binding.sectionBinding
        bz.tvEmulateText.text = viewModel.typeLabel(state.draft?.type ?: CONTROLLER_TYPE_XBOX)
        bz.emulatePill.visibility = View.VISIBLE
        bz.emulateLoading.visibility = View.GONE
        bz.emulateDropdown.visibility = View.GONE
    }

    // The error state keeps the dropdown, so the retry sits where the choice will be.
    private fun bindEmulateDropdown(state: ConfigUiState) {
        val bz = binding.sectionBinding
        val loading = state.typeLoad == TypeLoad.Loading
        bz.emulatePill.visibility = View.GONE
        bz.emulateLoading.visibility = if (loading) View.VISIBLE else View.GONE
        bz.emulateDropdown.visibility = if (loading) View.GONE else View.VISIBLE
        when (state.typeLoad) {
            TypeLoad.Loading -> Unit
            TypeLoad.Ready -> {
                state.draft?.type?.let { bz.emulateDropdown.text = viewModel.typeLabel(it) }
                bz.emulateDropdown.setIconResource(R.drawable.ic_chevron_down)
                bz.emulateDropdown.setOnClickListener { pickerDialogs.showTypeMenu() }
            }
            TypeLoad.Error -> {
                bz.emulateDropdown.text = getString(R.string.binding_emulate_load_failed)
                bz.emulateDropdown.setIconResource(R.drawable.ic_refresh)
                bz.emulateDropdown.setOnClickListener { viewModel.retryTypeLoad() }
            }
        }
    }

    private fun noneValue(parent: ViewGroup): View = BindingValueNoneBinding.inflate(layoutInflater, parent, false).root

    private fun renderApplyState(state: ApplyState) {
        when (state) {
            is ApplyState.Idle -> {
                binding.applyOverlay.visibility = View.GONE
                binding.toast.visibility = View.GONE
            }
            is ApplyState.Running -> {
                binding.toast.visibility = View.GONE
                binding.applyOverlay.visibility = View.VISIBLE
                renderSteps(state)
            }
            is ApplyState.Finished -> {
                binding.applyOverlay.visibility = View.GONE
                if (state.errorMessage != null) renderErrorToast(state) else finishWithToast(state)
            }
        }
    }

    private fun renderSteps(state: ApplyState.Running) {
        binding.applySteps.removeAllViews()
        state.steps.forEachIndexed { i, step ->
            val stepB = BindingApplyStepBinding.inflate(layoutInflater, binding.applySteps, false)
            when {
                i < state.doneCount -> stepB.ivStepDone.visibility = View.VISIBLE
                i == state.doneCount -> stepB.pbStepActive.visibility = View.VISIBLE
                else -> stepB.vStepPending.visibility = View.VISIBLE
            }
            stepB.tvStepLabel.text = step.label
            stepB.root.alpha = applyStepAlpha(i, state.doneCount)
            binding.applySteps.addView(stepB.root)
        }
    }

    private fun finishWithToast(state: ApplyState.Finished) {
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

    private fun renderBlocker(state: ConfigUiState) {
        blockerRenderer.renderBlocker(state)
    }

    private fun renderErrorToast(state: ApplyState.Finished) {
        blockerRenderer.renderErrorToast(state)
    }

    companion object {
        const val EXTRA_SLOT_ID = "extra_slot_id"
    }
}
