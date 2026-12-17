package com.dastjerdi.phoneassistant.ai

import java.net.URI

/** Normalizes an OpenAI-compatible base URL or a complete chat-completions URL. */
internal object EndpointResolver {
    fun chatCompletionsUrl(endpoint: String): String {
        val raw = endpoint.trim()
        require(raw.isNotBlank()) { "نشانی سرویس خالی است." }
        val parsed = try {
            URI(raw)
        } catch (_: Exception) {
            throw IllegalArgumentException("نشانی سرویس معتبر نیست.")
        }
        require(parsed.scheme.equals("https", ignoreCase = true)) {
            "نشانی سرویس باید با HTTPS شروع شود."
        }
        require(!parsed.host.isNullOrBlank() && parsed.userInfo == null) {
            "نشانی سرویس معتبر نیست؛ نام میزبان لازم است و اطلاعات ورود نباید داخل نشانی باشد."
        }
        require(parsed.query == null && parsed.fragment == null) {
            "نشانی سرویس نباید Query یا Fragment داشته باشد."
        }

        val path = parsed.path.orEmpty().trimEnd('/')
        val normalizedPath = if (path.endsWith("/chat/completions")) {
            path
        } else {
            "$path/chat/completions"
        }
        return URI("https", null, parsed.host, parsed.port, normalizedPath, null, null).toASCIIString()
    }
}
