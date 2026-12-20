package com.skyfall.agent.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Everything the user can configure, persisted in SharedPreferences. */
data class Settings(
    val providerId: String = "chatgpt-proxy",
    val modelId: String = "gpt-6-mini",
    val apiKey: String = "",
    val baseUrlOverride: String = "",
    val maxTurns: Int = 10,
    val confirmations: Boolean = true,
    val speakReplies: Boolean = false,
    val speechLocale: String = "en-IN",
    val firstRun: Boolean = true,
)

class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("skyfall_settings", Context.MODE_PRIVATE)

    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<Settings> = _flow

    fun current(): Settings = _flow.value

    fun update(new: Settings) {
        prefs.edit()
            .putString("providerId", new.providerId)
            .putString("modelId", new.modelId)
            .putString("apiKey", new.apiKey)
            .putString("baseUrlOverride", new.baseUrlOverride)
            .putInt("maxTurns", new.maxTurns.coerceIn(1, 50))
            .putBoolean("confirmations", new.confirmations)
            .putBoolean("speakReplies", new.speakReplies)
            .putString("speechLocale", new.speechLocale)
            .putBoolean("firstRun", new.firstRun)
            .apply()
        _flow.value = new
    }

    private fun load(): Settings = Settings(
        providerId = prefs.getString("providerId", null) ?: "chatgpt-proxy",
        modelId = prefs.getString("modelId", null) ?: "gpt-6-mini",
        apiKey = prefs.getString("apiKey", null) ?: "",
        baseUrlOverride = prefs.getString("baseUrlOverride", null) ?: "",
        maxTurns = prefs.getInt("maxTurns", 10).coerceIn(1, 50),
        confirmations = prefs.getBoolean("confirmations", true),
        speakReplies = prefs.getBoolean("speakReplies", false),
        speechLocale = prefs.getString("speechLocale", null) ?: "en-IN",
        firstRun = prefs.getBoolean("firstRun", true),
    )
}
