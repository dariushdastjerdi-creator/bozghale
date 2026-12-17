package com.dastjerdi.phoneassistant.agent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.dastjerdi.phoneassistant.research.MultiSourceResearchClient

/**
 * Read-only tools scoped to the app-private workspace. This intentionally does not
 * grant broad access to shared storage, contacts, messages, or other apps.
 */
class AppWorkspaceTools(context: Context) {
    private val root = File(context.filesDir, "agent-workspace").canonicalFile.apply { mkdirs() }

    fun registerInto(registry: AgentToolRegistry) {
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "list_workspace",
                description = "فهرست فایل‌ها و پوشه‌های workspace خصوصی برنامه را نمایش می‌دهد.",
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string","description":"مسیر نسبی پوشه؛ خالی برای ریشه"}},"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val directory = resolve(arguments.optString("relative_path", ""))
                require(directory.isDirectory) { "مسیر پوشه نیست یا وجود ندارد." }
                val children = directory.listFiles()?.sortedBy { it.name } ?: emptyList()
                val output = JSONArray()
                children.take(200).forEach { file ->
                    output.put(JSONObject()
                        .put("name", file.name)
                        .put("type", if (file.isDirectory) "directory" else "file")
                        .put("size", if (file.isFile) file.length() else JSONObject.NULL))
                }
                return AgentToolResult(output.toString(), verified = true)
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "create_workspace_text_file",
                description = "یک فایل متنی جدید در فضای خصوصی برنامه می‌سازد. فایل موجود را بازنویسی نمی‌کند؛ فقط UTF-8 و حداکثر 256 کیلوبایت.",
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string","description":"مسیر نسبی فایل جدید، مانند reports/result.md"},"content":{"type":"string","description":"متن فایل"}},"required":["relative_path","content"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val relativePath = arguments.getString("relative_path")
                require(relativePath.isNotBlank() && relativePath.length <= 240) { "مسیر فایل نامعتبر است." }
                val content = arguments.getString("content")
                val bytes = content.toByteArray(Charsets.UTF_8)
                require(bytes.size <= MAX_FILE_BYTES) { "محتوای فایل از 256 کیلوبایت بیشتر است." }
                val file = resolve(relativePath)
                require(file.extension.lowercase() in setOf("txt", "md", "json", "csv", "xml", "html", "css", "js", "kt", "py")) { "پسوند فایل در فهرست مجاز نیست." }
                require(!file.exists()) { "فایل از قبل وجود دارد؛ برای جلوگیری از بازنویسی، نام دیگری انتخاب کن." }
                val parent = file.parentFile ?: error("پوشه مقصد نامعتبر است.")
                require(parent.isDirectory) { "پوشه مقصد وجود ندارد؛ ابتدا پوشه را در workspace بساز." }
                file.writeBytes(bytes)
                return AgentToolResult(
                    "فایل جدید ساخته شد: " + relativePath + " (" + file.length() + " بایت).",
                    verified = file.isFile && file.length() == bytes.size.toLong(),
                    JSONObject().put("relative_path", relativePath).put("bytes", file.length())
                )
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "search_public_sources",
                description = "برای یک عبارت عمومی، ویکی‌پدیای فارسی، ویکی‌داده و Crossref را جست‌وجو می‌کند. فقط عبارت جست‌وجو ارسال می‌شود؛ هیچ فایل یا داده خصوصی ارسال نمی‌شود.",
                parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"عبارت عمومی جست‌وجو، حداکثر 180 نویسه"}},"required":["query"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val query = arguments.getString("query").trim().take(180)
                require(query.isNotBlank()) { "عبارت جست‌وجو خالی است." }
                val results = MultiSourceResearchClient().search(query, perSource = 3)
                val output = JSONArray()
                results.forEach { row ->
                    output.put(JSONObject()
                        .put("source", row.provider)
                        .put("title", row.title)
                        .put("extract", row.extract)
                        .put("url", row.url))
                }
                return AgentToolResult(output.toString(), verified = true, JSONObject().put("count", results.size))
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "read_workspace_file",
                description = "محتوای متنی یک فایل در workspace خصوصی برنامه را می‌خواند؛ فقط UTF-8 و حداکثر 256 کیلوبایت.",
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string","description":"مسیر نسبی فایل"}},"required":["relative_path"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val file = resolve(arguments.getString("relative_path"))
                require(file.isFile) { "فایل وجود ندارد." }
                require(file.length() <= MAX_FILE_BYTES) { "فایل از حد مجاز بزرگ‌تر است." }
                val content = file.readText(Charsets.UTF_8)
                return AgentToolResult(content, verified = true, JSONObject().put("bytes", file.length()))
            }
        })
    }

    private fun resolve(relativePath: String): File {
        require(relativePath.isNotBlank() || relativePath.isEmpty())
        val candidate = File(root, relativePath).canonicalFile
        require(candidate.path == root.path || candidate.path.startsWith(root.path + File.separator)) {
            "دسترسی خارج از workspace مجاز نیست."
        }
        return candidate
    }

    private companion object { const val MAX_FILE_BYTES = 256 * 1024L }
}
