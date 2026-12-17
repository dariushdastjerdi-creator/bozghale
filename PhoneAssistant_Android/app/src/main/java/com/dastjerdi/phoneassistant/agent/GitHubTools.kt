package com.dastjerdi.phoneassistant.agent

import android.content.Context
import com.dastjerdi.phoneassistant.data.SecureVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/** GitHub REST tools. Writes are approval-gated and limited to the configured token's permissions. */
class GitHubTools(context: Context) {
    private val vault = SecureVault(context.applicationContext)
    private fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        val token = vault.readGitHubToken()?.takeIf { it.isNotBlank() }
            ?: error("برای اتصال GitHub، توکن را در تنظیمات بزغاله ذخیره کن.")
        require(path.startsWith("/repos/") && !path.contains("..")) { "مسیر GitHub نامعتبر است." }
        val c = (URL("https://api.github.com$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (body != null) doOutput = true
        }
        try {
            if (body != null) c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = c.responseCode
            val stream = if (status in 200..299) c.inputStream else c.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(500000) }.orEmpty()
            if (status !in 200..299) error("GitHub API ($status): ${raw.take(700)}")
            return when {
                raw.isBlank() -> JSONObject().put("status", status)
                raw.trimStart().startsWith("[") -> JSONObject().put("_items", org.json.JSONArray(raw))
                else -> JSONObject(raw)
            }
        } finally { c.disconnect() }
    }

    fun registerInto(registry: AgentToolRegistry) {
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec("github_list_files", "فهرست فایل‌ها و پوشه‌های یک مسیر مخزن GitHub را می‌خواند.", parametersJson = """{"type":"object","properties":{"repository":{"type":"string","description":"owner/repo"},"path":{"type":"string"},"ref":{"type":"string"}},"required":["repository"],"additionalProperties":false}""")
            override suspend fun execute(arguments: JSONObject) = withContext(Dispatchers.IO) {
                val repo = arguments.getString("repository"); require(repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
                val path = arguments.optString("path").trim('/').takeIf { it.isNotBlank() }?.let { "/$it" }.orEmpty()
                val ref = arguments.optString("ref").takeIf { it.isNotBlank() }?.let { "?ref=" + java.net.URLEncoder.encode(it, "UTF-8") }.orEmpty()
                val result = request("GET", "/repos/$repo/contents$path$ref")
                AgentToolResult(result.toString().take(20000), true)
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec("github_read_file", "محتوای فایل متنی مخزن GitHub را می‌خواند.", parametersJson = """{"type":"object","properties":{"repository":{"type":"string"},"path":{"type":"string"},"ref":{"type":"string"}},"required":["repository","path"],"additionalProperties":false}""")
            override suspend fun execute(arguments: JSONObject) = withContext(Dispatchers.IO) {
                val repo=arguments.getString("repository"); val path=arguments.getString("path")
                require(repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) && path.isNotBlank() && !path.split('/').contains(".."))
                val ref=arguments.optString("ref").takeIf { it.isNotBlank() }?.let { "?ref="+java.net.URLEncoder.encode(it,"UTF-8") }.orEmpty()
                val obj=request("GET","/repos/$repo/contents/$path$ref")
                require(obj.optString("encoding")=="base64") { "فایل متنی قابل خواندن نیست." }
                val bytes=Base64.getMimeDecoder().decode(obj.getString("content"))
                require(bytes.size<=300000) { "فایل بزرگ‌تر از سقف 300 کیلوبایت است." }
                AgentToolResult(String(bytes,Charsets.UTF_8),true,JSONObject().put("sha",obj.optString("sha")))
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                "github_search_code",
                "در کد مخزن GitHub جست‌وجو می‌کند و مسیر فایل‌ها و قطعه‌های منطبق را برمی‌گرداند.",
                parametersJson = """{"type":"object","properties":{"repository":{"type":"string","description":"owner/repo"},"query":{"type":"string","description":"عبارت جست‌وجوی کد"}},"required":["repository","query"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject) = withContext(Dispatchers.IO) {
                val repo = arguments.getString("repository")
                val query = arguments.getString("query").trim().take(180)
                require(repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) && query.isNotBlank())
                val encoded = java.net.URLEncoder.encode("$query repo:$repo", "UTF-8")
                val result = request("GET", "/search/code?q=$encoded&per_page=10")
                AgentToolResult(result.toString().take(20000), true)
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                "github_list_branches",
                "شاخه‌های مخزن GitHub و SHA آخرین commit هر شاخه را فهرست می‌کند.",
                parametersJson = """{"type":"object","properties":{"repository":{"type":"string"}},"required":["repository"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject) = withContext(Dispatchers.IO) {
                val repo = arguments.getString("repository")
                require(repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
                val result = request("GET", "/repos/$repo/branches?per_page=100")
                AgentToolResult(result.optJSONArray("_items")?.toString() ?: "[]", true)
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                "github_create_branch",
                "از شاخه یا commit موجود یک شاخه جدید می‌سازد. تغییر مخزن است و نیازمند تأیید کاربر است.",
                true,
                """{"type":"object","properties":{"repository":{"type":"string"},"branch":{"type":"string","description":"نام شاخه جدید"},"from_ref":{"type":"string","description":"شاخه یا commit مبنا؛ پیش‌فرض main"}},"required":["repository","branch"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject) = withContext(Dispatchers.IO) {
                val repo = arguments.getString("repository")
                val branch = arguments.getString("branch").trim()
                val base = arguments.optString("from_ref").ifBlank { "main" }
                require(repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
                require(branch.matches(Regex("[A-Za-z0-9._/-]{1,120}")) && !branch.startsWith("/") && !branch.endsWith("/") && !branch.contains(".."))
                require(base.matches(Regex("[A-Za-z0-9_.-]{1,120}")))
                val source = request("GET", "/repos/$repo/commits/" + java.net.URLEncoder.encode(base, "UTF-8"))
                val sha = source.optString("sha").takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
                    ?: error("SHA شاخه مبنا دریافت نشد.")
                val body = JSONObject().put("ref", "refs/heads/$branch").put("sha", sha)
                val result = request("POST", "/repos/$repo/git/refs", body)
                AgentToolResult("شاخه ساخته شد: $branch (مبنا: $base، SHA: $sha)", true, result)
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec("github_create_or_update_file", "فایل متنی را در مخزن GitHub ایجاد یا به‌روزرسانی و commit می‌کند. نیازمند تأیید کاربر است.", true, """{"type":"object","properties":{"repository":{"type":"string"},"path":{"type":"string"},"content":{"type":"string"},"message":{"type":"string"},"branch":{"type":"string"},"sha":{"type":"string"}},"required":["repository","path","content","message","branch"],"additionalProperties":false}""")
            override suspend fun execute(arguments: JSONObject) = withContext(Dispatchers.IO) {
                val repo=arguments.getString("repository"); val path=arguments.getString("path")
                require(repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) && path.isNotBlank() && !path.split('/').contains(".."))
                val content=arguments.getString("content"); require(content.toByteArray(Charsets.UTF_8).size<=300000)
                val body=JSONObject().put("message",arguments.getString("message")).put("content",Base64.getEncoder().encodeToString(content.toByteArray(Charsets.UTF_8))).put("branch",arguments.getString("branch"))
                arguments.optString("sha").takeIf { it.isNotBlank() }?.let { body.put("sha",it) }
                val result=request("PUT","/repos/$repo/contents/$path",body)
                AgentToolResult("Commit انجام شد: ${result.optJSONObject("commit")?.optString("sha")}",true,result)
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec("github_create_pull_request", "یک Pull Request در GitHub ایجاد می‌کند. نیازمند تأیید صریح کاربر است.", true, """{"type":"object","properties":{"repository":{"type":"string"},"title":{"type":"string"},"body":{"type":"string"},"head":{"type":"string"},"base":{"type":"string"}},"required":["repository","title","head","base"],"additionalProperties":false}""")
            override suspend fun execute(arguments: JSONObject) = withContext(Dispatchers.IO) {
                val repo=arguments.getString("repository"); require(repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
                val body=JSONObject().put("title",arguments.getString("title")).put("head",arguments.getString("head")).put("base",arguments.getString("base")).put("body",arguments.optString("body"))
                val result=request("POST","/repos/$repo/pulls",body)
                AgentToolResult("Pull Request ساخته شد: ${result.optString("html_url")}",true,result)
            }
        })
    }
}
