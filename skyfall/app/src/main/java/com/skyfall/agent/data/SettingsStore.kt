package com.skyfall.agent.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Everything the user can configure, persisted in SharedPreferences. */
data class Settings(
    // Keyless by default: ChatGAI's 22-model bank (exact direct-gateway port).
    // chatgpt-proxy 401s without the CLI's CHATGPT_ACCESS_TOKEN, so it must
    // never be the out-of-the-box pick.
    val providerId: String = "chatgai",
    val modelId: String = "gpt-6-luna",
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

    private fun load(): Settings {
        val storedProvider = prefs.getString("providerId", null) ?: "chatgai"
        val storedKey = prefs.getString("apiKey", null) ?: ""
        // Auto-heal: the old default (chatgpt-proxy) always 401s without a
        // token. If the user never pasted one, move them to the keyless
        // ChatGAI bank instead of leaving them on a broken combo.
        val providerId =
            if (storedProvider == "chatgpt-proxy" && storedKey.isBlank()) "chatgai"
            else storedProvider
        val modelId =
            if (providerId != storedProvider) "gpt-6-luna"
            else prefs.getString("modelId", null) ?: "gpt-6-luna"
        return settingsFrom(providerId, modelId, storedKey)
    }

    private fun settingsFrom(providerId: String, modelId: String, storedKey: String): Settings = Settings(
        providerId = providerId,
        modelId = modelId,
        apiKey = storedKey,
        baseUrlOverride = prefs.getString("baseUrlOverride", null) ?: "",
        maxTurns = prefs.getInt("maxTurns", 10).coerceIn(1, 50),
        confirmations = prefs.getBoolean("confirmations", true),
        speakReplies = prefs.getBoolean("speakReplies", false),
        speechLocale = prefs.getString("speechLocale", null) ?: "en-IN",
        firstRun = prefs.getBoolean("firstRun", true),
    )
}
