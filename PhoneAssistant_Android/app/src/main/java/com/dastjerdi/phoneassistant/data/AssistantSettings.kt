package com.dastjerdi.phoneassistant.data

import android.content.Context

 data class AiConfig(val endpoint: String, val model: String, val consent: Boolean, val hasKey: Boolean, val fileContentConsent: Boolean)

class AssistantSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("assistant_settings", Context.MODE_PRIVATE)
    private val vault = SecureVault(context)

    fun config(): AiConfig = AiConfig(
        endpoint = prefs.getString("endpoint", "https://api.groq.com/openai/v1") ?: "https://api.groq.com/openai/v1",
        model = prefs.getString("model", "llama-3.3-70b-versatile") ?: "llama-3.3-70b-versatile",
        consent = prefs.getBoolean("send_consent", false),
        hasKey = !vault.readApiKey().isNullOrBlank(),
        fileContentConsent = prefs.getBoolean("file_content_consent", false)
    )

    fun save(endpoint: String, model: String, apiKey: String, consent: Boolean, fileContentConsent: Boolean) {
        require(endpoint.startsWith("https://")) { "نشانی سرویس باید با HTTPS شروع شود." }
        require(model.isNotBlank()) { "نام مدل خالی است." }
        prefs.edit().putString("endpoint", endpoint.trim().trimEnd('/'))
            .putString("model", model.trim()).putBoolean("send_consent", consent)
            .putBoolean("file_content_consent", fileContentConsent).apply()
        if (apiKey.isNotBlank()) vault.saveApiKey(apiKey.trim())
    }

    fun clearKey() = vault.clearApiKey()
    fun apiKey(): String? = vault.readApiKey()
}
