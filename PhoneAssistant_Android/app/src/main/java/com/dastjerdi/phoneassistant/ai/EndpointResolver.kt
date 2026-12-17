package com.dastjerdi.phoneassistant.ai

import java.net.URI

/** Normalizes an OpenAI-compatible base URL; cleartext HTTP is restricted to loopback only. */
internal object EndpointResolver {
    fun chatCompletionsUrl(endpoint: String): String {
        val raw = endpoint.trim()
        require(raw.isNotBlank()) { "نشانی سرویس خالی است." }
        val parsed = try {
            URI(raw)
        } catch (_: Exception) {
            throw IllegalArgumentException("نشانی سرویس معتبر نیست.")
        }
        val scheme = parsed.scheme.orEmpty()
        val localHost = parsed.host.equals("127.0.0.1", ignoreCase = true) ||
            parsed.host.equals("localhost", ignoreCase = true)
        require(scheme.equals("https", ignoreCase = true) ||
            (scheme.equals("http", ignoreCase = true) && localHost)) {
            "فقط HTTPS یا HTTP محلی روی همین گوشی مجاز است."
        }
        require(!parsed.host.isNullOrBlank() && parsed.userInfo == null) {
            "نشانی سرویس معتبر نیست؛ نام میزبان لازم است و اطلاعات ورود نباید داخل نشانی باشد."
        }
        require(parsed.query == null && parsed.fragment == null) {
            "نشانی سرویس نباید Query یا Fragment داشته باشد."
        }
        val path = parsed.path.orEmpty().trimEnd('/')
        val normalizedPath = if (path.endsWith("/chat/completions")) path else "$path/chat/completions"
        return URI(scheme.lowercase(), null, parsed.host, parsed.port, normalizedPath, null, null).toASCIIString()
    }
}
