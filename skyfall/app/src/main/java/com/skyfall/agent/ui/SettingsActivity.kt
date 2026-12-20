package com.skyfall.agent.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.skyfall.agent.SkyfallApp
import com.skyfall.agent.agent.AgentRuntime
import com.skyfall.agent.databinding.ActivitySettingsBinding
import com.skyfall.agent.net.EndpointCatalog
import com.skyfall.agent.net.LlmClient
import com.skyfall.agent.net.Msg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private var modelIds: List<String> = emptyList()

    private val locales = listOf("en-IN", "ta-IN", "hi-IN", "en-US", "en-GB")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.title = getString(com.skyfall.agent.R.string.settings_title)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val settings = SkyfallApp.settings.current()

        // Provider spinner -------------------------------------------------
        val providers = EndpointCatalog.all
        binding.spinProvider.adapter = android.widget.ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            providers.map { it.labelWithFlag() },
        )
        val startProvider = providers.indexOfFirst { it.id == settings.providerId }.coerceAtLeast(0)
        binding.spinProvider.setSelection(startProvider)

        fun bindModels(providerIndex: Int) {
            val endpoint = providers[providerIndex]
            modelIds = endpoint.models
            binding.spinModel.adapter = android.widget.ArrayAdapter(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                endpoint.models,
            )
            val wanted = modelIds.indexOf(settings.modelId)
            binding.spinModel.setSelection(if (wanted >= 0) wanted else 0)
            binding.inputBaseUrl.isEnabled = true
            binding.endpointHint.text =
                if (endpoint.needsKey) {
                    "⚠ This endpoint needs its access token — paste it in API key below " +
                        "(the CLI's CHATGPT_ACCESS_TOKEN)."
                } else {
                    "✓ No key needed for this endpoint."
                }
        }

        binding.spinProvider.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) =
                bindModels(position)

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        bindModels(startProvider)

        // Prefill ------------------------------------------------------------
        binding.inputApiKey.setText(settings.apiKey)
        binding.inputBaseUrl.setText(settings.baseUrlOverride)
        binding.inputMaxTurns.setText(settings.maxTurns.toString())
        binding.switchConfirm.isChecked = settings.confirmations
        binding.switchSpeak.isChecked = settings.speakReplies

        binding.spinLocale.adapter = android.widget.ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            locales,
        )
        binding.spinLocale.setSelection(
            (locales.indexOf(settings.speechLocale)).coerceAtLeast(0)
        )

        binding.btnSave.setOnClickListener {
            val provider = providers[binding.spinProvider.selectedItemPosition]
            val model = modelIds.getOrElse(binding.spinModel.selectedItemPosition) { provider.models.first() }
            SkyfallApp.settings.update(
                SkyfallApp.settings.current().copy(
                    providerId = provider.id,
                    modelId = model,
                    apiKey = binding.inputApiKey.text?.toString()?.trim().orEmpty(),
                    baseUrlOverride = binding.inputBaseUrl.text?.toString()?.trim().orEmpty(),
                    maxTurns = binding.inputMaxTurns.text?.toString()?.toIntOrNull() ?: 10,
                    confirmations = binding.switchConfirm.isChecked,
                    speakReplies = binding.switchSpeak.isChecked,
                    speechLocale = locales.getOrElse(binding.spinLocale.selectedItemPosition) { "en-IN" },
                )
            )
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
            finish()
        }

        binding.btnTest.setOnClickListener {
            val provider = providers[binding.spinProvider.selectedItemPosition]
            val model = modelIds.getOrElse(binding.spinModel.selectedItemPosition) { "" }
            val key = binding.inputApiKey.text?.toString()?.trim().orEmpty()
            val baseUrl = binding.inputBaseUrl.text?.toString()?.trim().orEmpty()
            binding.btnTest.isEnabled = false
            binding.btnTest.text = "Testing…"
            lifecycleScope.launch {
                try {
                    val reply = withContext(Dispatchers.IO) {
                        LlmClient().ping(provider, model, key, baseUrl)
                    }
                    Toast.makeText(this@SettingsActivity, "✓ $reply", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this@SettingsActivity, "✗ ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    binding.btnTest.isEnabled = true
                    binding.btnTest.text = getString(com.skyfall.agent.R.string.settings_test)
                }
            }
        }
    }
}
