// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.settings

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivityLicensesBinding
import com.tinkernorth.dish.di.IoDispatcher
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setupDishToolbar
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject

@HiltViewModel
class LicensesViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val json: Json,
        @IoDispatcher private val io: CoroutineDispatcher,
    ) : ViewModel() {
        private val _libraries = MutableStateFlow<List<LicenseEntry>>(emptyList())
        val libraries: StateFlow<List<LicenseEntry>> = _libraries.asStateFlow()

        init {
            viewModelScope.launch {
                _libraries.value = withContext(io) { loadManifest() }
            }
        }

        private fun loadManifest(): List<LicenseEntry> =
            runCatching {
                context.assets.open(MANIFEST_PATH).bufferedReader().use { reader ->
                    json.decodeFromString<LicenseManifest>(reader.readText()).libraries
                }
            }.onFailure { error ->
                Log.w(TAG, "Failed to load open-source licenses manifest", error)
            }.getOrDefault(emptyList())

        private companion object {
            const val TAG = "LicensesViewModel"
            const val MANIFEST_PATH = "licenses/licenses.json"
        }
    }

@AndroidEntryPoint
class LicensesActivity : BaseGamepadHostActivity() {
    private var binding: ActivityLicensesBinding? = null
    private val viewModel: LicensesViewModel by viewModels()
    private val adapter = LicensesAdapter(::openLicenseUrl)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val views = setScaffoldContent(ActivityLicensesBinding::inflate)
        binding = views
        setupDishToolbar(views.toolbar)

        views.toolbar.title = getString(R.string.settings_open_source_licenses_title)
        adapter.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
        views.recyclerLicenses.layoutManager = LinearLayoutManager(this)
        views.recyclerLicenses.adapter = adapter

        observeWhileStarted(viewModel.libraries, adapter::submitList)
    }

    override fun onDestroy() {
        binding = null
        super.onDestroy()
    }

    private fun openLicenseUrl(entry: LicenseEntry) {
        val url = licenseLinkOf(entry) ?: return
        openExternalUrl(url, entry.name.orEmpty().ifBlank { getString(R.string.settings_open_source_licenses_title) })
    }
}
