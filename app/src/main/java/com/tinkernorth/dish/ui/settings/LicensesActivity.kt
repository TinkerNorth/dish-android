// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.settings

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivityLicensesBinding
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.setupDishToolbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

@AndroidEntryPoint
class LicensesActivity : BaseGamepadHostActivity() {
    private lateinit var binding: ActivityLicensesBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = setScaffoldContent(ActivityLicensesBinding::inflate)
        setupDishToolbar(binding.toolbar)

        binding.toolbar.title = getString(R.string.settings_open_source_licenses_title)
        binding.recyclerLicenses.layoutManager = LinearLayoutManager(this)

        lifecycleScope.launch {
            val manifest = withContext(Dispatchers.IO) { loadManifest() }
            binding.recyclerLicenses.adapter = LicensesAdapter(manifest.libraries, ::openLicenseUrl)
        }
    }

    private fun loadManifest(): LicenseManifest =
        assets.open("licenses/licenses.json").bufferedReader().use { reader ->
            JSON.decodeFromString<LicenseManifest>(reader.readText())
        }

    private fun openLicenseUrl(entry: LicenseEntry) {
        val url = entry.licenses.firstOrNull()?.url ?: entry.url ?: return
        openExternalUrl(url)
    }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
