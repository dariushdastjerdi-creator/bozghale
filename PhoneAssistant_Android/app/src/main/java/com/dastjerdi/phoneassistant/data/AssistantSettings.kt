package com.dastjerdi.phoneassistant.data

import android.content.Context

data class AiConfig(val endpoint: String, val model: String, val consent: Boolean, val hasKey: Boolean, val fileContentConsent: Boolean)

class AssistantSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("assistant_settings", Context.MODE_PRIVATE)
    private val vault = SecureVault(context)
    private val defaultEndpoint = "https://freemodel.in/v1"

    fun config(): AiConfig {
        val endpoint = prefs.getString("endpoint", defaultEndpoint) ?: defaultEndpoint
        return AiConfig(
            endpoint = endpoint,
            model = prefs.getString("model", "deepseek-v4.1-flash-1017") ?: "deepseek-v4.1-flash-1017",
            consent = prefs.getBoolean("send_consent", false),
            hasKey = !apiKeyFor(endpoint).isNullOrBlank(),
            fileContentConsent = prefs.getBoolean("file_content_consent", false)
        )
    }

    fun save(endpoint: String, model: String, apiKey: String, consent: Boolean, fileContentConsent: Boolean) {
        val previousEndpoint = prefs.getString("endpoint", defaultEndpoint) ?: defaultEndpoint
        if (prefs.getString("legacy_key_endpoint", null) == null && !vault.readApiKey().isNullOrBlank()) {
            prefs.edit().putString("legacy_key_endpoint", previousEndpoint.trimEnd('/')).apply()
        }
        val normalizedEndpoint = endpoint.trim().trimEnd('/')
        val uri = java.net.URI(normalizedEndpoint)
        val localHttp = uri.scheme.equals("http", true) &&
            (uri.host.equals("127.0.0.1", true) || uri.host.equals("localhost", true))
        require(uri.scheme.equals("https", true) || localHttp) {
            "فقط HTTPS یا HTTP محلی روی همین گوشی (127.0.0.1) مجاز است."
        }
        require(model.isNotBlank()) { "نام مدل خالی است." }
        prefs.edit().putString("endpoint", normalizedEndpoint)
            .putString("model", model.trim()).putBoolean("send_consent", consent)
            .putBoolean("file_content_consent", fileContentConsent).apply()
        if (apiKey.isNotBlank()) vault.saveApiKey(apiKey.trim(), normalizedEndpoint)
    }

    fun clearKey() {
        val endpoint = prefs.getString("endpoint", defaultEndpoint) ?: defaultEndpoint
        val normalized = endpoint.trimEnd('/')
        vault.clearApiKey(normalized)
        if (prefs.getString("legacy_key_endpoint", null) == normalized) vault.clearApiKey()
    }

    fun apiKey(): String? {
        val endpoint = prefs.getString("endpoint", defaultEndpoint) ?: defaultEndpoint
        return apiKeyFor(endpoint)
    }

    private fun apiKeyFor(endpoint: String): String? {
        val normalized = endpoint.trimEnd('/')
        return vault.readApiKey(normalized) ?:
            if (prefs.getString("legacy_key_endpoint", normalized) == normalized) vault.readApiKey() else null
    }
}
