package com.dastjerdi.phoneassistant.agent

import android.content.Context
import com.dastjerdi.phoneassistant.data.OpenJarvisSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Optional bridge to a separately hosted OpenJarvis server.
 * The server owns its own connectors, agents, skills, and memory.
 * All remote mutations are approval-gated in Bozghale.
 */
class OpenJarvisTools(context: Context) {
    private val config = OpenJarvisSettings(context.applicationContext).config()
    private val token = OpenJarvisSettings(context.applicationContext).token()

    private fun request(method: String, path: String, body: JSONObject? = null): String {
        check(config.enabled && config.baseUrl.isNotBlank() && !token.isNullOrBlank()) {
            "اتصال OpenJarvis در تنظیمات بزغاله فعال نشده است."
        }
        require(path.startsWith("/") && !path.contains("..") && !path.contains("://")) {
            "مسیر API نامعتبر است."
        }
        val connection = (URL(config.baseUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 12000
            readTimeout = 30000
            instanceFollowRedirects = false
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (body != null) doOutput = true
        }
        try {
            if (body != null) connection.outputStream.use {
                it.write(body.toString().toByteArray(Charsets.UTF_8))
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(24000) }.orEmpty()
            if (status !in 200..299) error("OpenJarvis API ($status): ${raw.take(900)}")
            return raw.ifBlank { "{\"status\":\"ok\",\"http_status\":$status}" }
        } finally {
            connection.disconnect()
        }
    }

    private fun register(
        registry: AgentToolRegistry,
        name: String,
        description: String,
        parameters: String = """{"type":"object","properties":{},"additionalProperties":false}""",
        approval: Boolean = false,
        method: String,
        path: (JSONObject) -> String,
        body: ((JSONObject) -> JSONObject)? = null
    ) {
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(name, description, approval, parameters)
            override suspend fun execute(arguments: JSONObject): AgentToolResult = withContext(Dispatchers.IO) {
                val response = request(method, path(arguments), body?.invoke(arguments))
                AgentToolResult(response, verified = true)
            }
        })
    }

    fun registerInto(registry: AgentToolRegistry) {
        if (!config.enabled || config.baseUrl.isBlank() || token.isNullOrBlank()) return

        register(registry, "openjarvis_run_agent_task",
            "یک درخواست را به عامل چندمرحله‌ای پیکربندی‌شده روی سرور OpenJarvis می‌سپارد. عامل راه دور ممکن است از connectorها و ابزارهای خودش استفاده کند؛ اجرای هر درخواست راه دور نیازمند تأیید کاربر است.",
            """{"type":"object","properties":{"model":{"type":"string","description":"شناسه مدل از openjarvis_list_models"},"task":{"type":"string","description":"دستور کامل برای عامل راه دور"}},"required":["model","task"],"additionalProperties":false}""",
            approval = true, method = "POST", path = { "/v1/chat/completions" },
            body = { a ->
                JSONObject()
                    .put("model", a.getString("model"))
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", a.getString("task"))))
                    .put("temperature", 0.2)
                    .put("max_tokens", 2048)
                    .put("stream", false)
            })

        register(registry, "openjarvis_health",
            "وضعیت سلامت سرور OpenJarvis و موتور هوش مصنوعی متصل به آن را بررسی می‌کند.",
            method = "GET", path = { "/health" })

        register(registry, "openjarvis_list_models",
            "مدل‌های در دسترس روی سرور OpenJarvis را فهرست می‌کند.",
            method = "GET", path = { "/v1/models" })

        register(registry, "openjarvis_list_agents",
            "عامل‌های ثبت‌شده و عامل‌های در حال اجرا روی سرور OpenJarvis را فهرست می‌کند.",
            method = "GET", path = { "/v1/agents" })

        register(registry, "openjarvis_list_skills",
            "مهارت‌های نصب‌شده و ثبت‌شده در سرور OpenJarvis را فهرست می‌کند.",
            method = "GET", path = { "/v1/skills" })

        register(registry, "openjarvis_list_sessions",
            "نشست‌های اخیر عامل‌ها در OpenJarvis را فهرست می‌کند.",
            """{"type":"object","properties":{"limit":{"type":"integer","minimum":1,"maximum":100}},"additionalProperties":false}""",
            method = "GET", path = { "/v1/sessions?limit=${it.optInt("limit", 20).coerceIn(1, 100)}" })

        register(registry, "openjarvis_list_channels",
            "وضعیت کانال‌های پیام‌رسان پیکربندی‌شده در OpenJarvis را می‌خواند.",
            method = "GET", path = { "/v1/channels/status" })

        register(registry, "openjarvis_search_memory",
            "حافظه پایدار و قابل جست‌وجوی OpenJarvis را برای اطلاعات مرتبط با پرسش جست‌وجو می‌کند.",
            """{"type":"object","properties":{"query":{"type":"string"},"top_k":{"type":"integer","minimum":1,"maximum":10}},"required":["query"],"additionalProperties":false}""",
            method = "POST", path = { "/v1/memory/search" },
            body = { a -> JSONObject().put("query", a.getString("query")).put("top_k", a.optInt("top_k", 5).coerceIn(1, 10)) })

        register(registry, "openjarvis_store_memory",
            "یک یادداشت یا واقعیت تأییدشده را در حافظه پایدار OpenJarvis ذخیره می‌کند؛ پیش از ذخیره تأیید کاربر لازم است.",
            """{"type":"object","properties":{"content":{"type":"string"},"source":{"type":"string"}},"required":["content"],"additionalProperties":false}""",
            approval = true, method = "POST", path = { "/v1/memory/store" },
            body = { a -> JSONObject().put("content", a.getString("content")).put("metadata", JSONObject().put("source", a.optString("source", "bozghale"))) })

        register(registry, "openjarvis_create_agent",
            "یک عامل مستقل از نوع پشتیبانی‌شده روی سرور OpenJarvis ایجاد می‌کند؛ این کار نیازمند تأیید کاربر است.",
            """{"type":"object","properties":{"agent_type":{"type":"string"},"agent_id":{"type":"string"},"tools":{"type":"array","items":{"type":"string"}}},"required":["agent_type"],"additionalProperties":false}""",
            approval = true, method = "POST", path = { "/v1/agents" },
            body = { a ->
                val json = JSONObject().put("agent_type", a.getString("agent_type"))
                a.optString("agent_id").takeIf { it.isNotBlank() }?.let { json.put("agent_id", it) }
                a.optJSONArray("tools")?.let { json.put("tools", it) }
                json
            })

        register(registry, "openjarvis_message_agent",
            "برای یک عامل در حال اجرا در OpenJarvis پیام می‌فرستد؛ ارسال پیام نیازمند تأیید کاربر است.",
            """{"type":"object","properties":{"agent_id":{"type":"string"},"message":{"type":"string"}},"required":["agent_id","message"],"additionalProperties":false}""",
            approval = true, method = "POST",
            path = { a -> "/v1/agents/${java.net.URLEncoder.encode(a.getString("agent_id"), "UTF-8")}/message" },
            body = { a -> JSONObject().put("message", a.getString("message")) })

        register(registry, "openjarvis_send_channel_message",
            "از طریق یک کانال پیام‌رسانی که قبلاً در OpenJarvis پیکربندی شده پیام ارسال می‌کند؛ ارسال واقعی پیام نیازمند تأیید کاربر است.",
            """{"type":"object","properties":{"target":{"type":"string"},"message":{"type":"string"}},"required":["target","message"],"additionalProperties":false}""",
            approval = true, method = "POST", path = { "/v1/channels/send" },
            body = { a -> JSONObject().put("target", a.getString("target")).put("message", a.getString("message")) })
    }
}
