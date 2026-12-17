package com.dastjerdi.phoneassistant.data

import android.content.Context
import java.net.URI

data class OpenJarvisConfig(
    val enabled: Boolean,
    val baseUrl: String,
    val hasToken: Boolean
)

/** Optional secure bridge to a user-operated OpenJarvis API server. */
class OpenJarvisSettings(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("openjarvis_connection", Context.MODE_PRIVATE)
    private val vault = SecureVault(app)

    fun config(): OpenJarvisConfig = OpenJarvisConfig(
        enabled = prefs.getBoolean("enabled", false),
        baseUrl = prefs.getString("base_url", "") ?: "",
        hasToken = !vault.readOpenJarvisToken().isNullOrBlank()
    )

    fun token(): String? = vault.readOpenJarvisToken()

    fun save(enabled: Boolean, baseUrl: String, token: String) {
        if (!enabled) {
            prefs.edit().putBoolean("enabled", false).apply()
            if (token.isNotBlank()) vault.saveOpenJarvisToken(token.trim())
            return
        }
        val normalized = baseUrl.trim().trimEnd('/')
        val uri = runCatching { URI(normalized) }.getOrNull()
            ?: error("نشانی سرور OpenJarvis معتبر نیست.")
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank()) {
            "برای اتصال از راه اینترنت، نشانی سرور باید HTTPS عمومی باشد."
        }
        require(uri.userInfo == null && uri.query == null && uri.fragment == null &&
            (uri.path.isNullOrBlank() || uri.path == "/")) {
            "فقط نشانی اصلی دامنه را وارد کن؛ بدون مسیر، پارامتر یا اطلاعات ورود."
        }
        val host = uri.host.lowercase()
        require(host != "localhost" && !host.endsWith(".local") &&
            !host.startsWith("127.") && !host.startsWith("10.") &&
            !host.startsWith("192.168.") && !host.startsWith("172.16.") &&
            !host.startsWith("172.17.") && !host.startsWith("172.18.") &&
            !host.startsWith("172.19.") && !host.startsWith("172.2") &&
            !host.startsWith("172.30.") && !host.startsWith("172.31.")) {
            "برای اتصال امن از اینترنت، دامنه عمومی HTTPS لازم است."
        }
        if (token.isNotBlank()) vault.saveOpenJarvisToken(token.trim())
        require(!vault.readOpenJarvisToken().isNullOrBlank()) {
            "کلید دسترسی API سرور OpenJarvis را وارد کن."
        }
        prefs.edit().putString("base_url", normalized).putBoolean("enabled", true).apply()
    }

    fun disconnect() {
        prefs.edit().putBoolean("enabled", false).apply()
        vault.clearOpenJarvisToken()
    }
}
