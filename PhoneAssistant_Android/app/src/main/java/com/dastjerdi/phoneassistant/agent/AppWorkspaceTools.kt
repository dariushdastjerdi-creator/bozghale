package com.dastjerdi.phoneassistant.agent

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import com.dastjerdi.phoneassistant.data.WorkspaceAccess
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.dastjerdi.phoneassistant.research.MultiSourceResearchClient

/**
 * Agent tools scoped to the app-private workspace and the single SAF tree explicitly
 * selected by the user. No broad shared-storage, contacts, messages, or other-app access.
 */
class AppWorkspaceTools(context: Context, private val allowFileContents: Boolean) {
    private val context = context.applicationContext
    private val root = File(context.filesDir, "agent-workspace").canonicalFile.apply { mkdirs() }

    fun registerInto(registry: AgentToolRegistry) {
        if (allowFileContents) {
            registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "list_selected_phone_folder",
                description = "فایل‌ها و پوشه‌های داخل پوشه‌ای را فهرست می‌کند که کاربر صریحاً با انتخاب‌گر اندروید به برنامه داده است.",
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string","description":"مسیر نسبی داخل پوشه انتخاب‌شده؛ خالی برای ریشه"}},"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val root = selectedTree() ?: error("کاربر هنوز پوشه کاری گوشی را انتخاب نکرده است.")
                val directory = resolveDocument(root, arguments.optString("relative_path", ""))
                require(directory.isDirectory) { "پوشه انتخابی یا مسیر موردنظر در دسترس نیست." }
                val rows = JSONArray()
                directory.listFiles().take(200).forEach { file ->
                    rows.put(JSONObject()
                        .put("name", file.name ?: "")
                        .put("type", if (file.isDirectory) "directory" else "file")
                        .put("size", if (file.isFile) file.length() else JSONObject.NULL))
                }
                return AgentToolResult(rows.toString(), verified = true)
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "read_selected_phone_text_file",
                description = "یک فایل متنی UTF-8 را فقط از پوشه انتخاب‌شده توسط کاربر می‌خواند؛ سقف 256 کیلوبایت.",
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string","description":"مسیر نسبی فایل متنی"}},"required":["relative_path"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val root = selectedTree() ?: error("کاربر هنوز پوشه کاری گوشی را انتخاب نکرده است.")
                val file = resolveDocument(root, arguments.getString("relative_path"))
                require(file.isFile) { "فایل وجود ندارد یا پوشه است." }
                require(file.length() <= MAX_FILE_BYTES) { "اندازه فایل خارج از محدوده مجاز است." }
                val bytes = context.contentResolver.openInputStream(file.uri)?.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_FILE_BYTES) { "فایل از حد مجاز بزرگ‌تر است." }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                } ?: error("امکان خواندن فایل وجود ندارد.")
                return AgentToolResult(String(bytes, Charsets.UTF_8), verified = true, JSONObject().put("bytes", bytes.size))
            }
        })
        }
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "create_selected_phone_text_file",
                description = "فایل متنی جدید را داخل پوشه انتخاب‌شده کاربر می‌سازد؛ فایل موجود را بازنویسی نمی‌کند؛ حداکثر 256 کیلوبایت.",
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string","description":"مسیر نسبی فایل جدید در پوشه انتخاب‌شده"},"content":{"type":"string","description":"محتوای UTF-8 فایل"}},"required":["relative_path","content"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val root = selectedTree() ?: error("کاربر هنوز پوشه کاری گوشی را انتخاب نکرده است.")
                require(root.canWrite()) { "برای پوشه انتخاب‌شده مجوز نوشتن وجود ندارد؛ پوشه را دوباره با دسترسی خواندن و نوشتن انتخاب کن." }
                val relativePath = arguments.getString("relative_path")
                val segments = safeSegments(relativePath)
                require(segments.last().substringAfterLast('.', "").lowercase() in setOf("txt", "md", "json", "csv", "xml", "html", "css", "js", "kt", "py")) { "پسوند فایل در فهرست مجاز نیست." }
                val content = arguments.getString("content")
                val bytes = content.toByteArray(Charsets.UTF_8)
                require(bytes.size <= MAX_FILE_BYTES) { "محتوای فایل از 256 کیلوبایت بیشتر است." }
                var parent = root
                segments.dropLast(1).forEach { segment ->
                    parent = parent.findFile(segment)?.takeIf { it.isDirectory }
                        ?: error("پوشه مقصد وجود ندارد: $segment")
                }
                val name = segments.last()
                val existing = parent.findFile(name)
                if (existing != null) {
                    require(existing.isFile) { "نام مقصد به یک پوشه موجود اشاره می‌کند." }
                    require(existing.length() <= MAX_FILE_BYTES) { "فایل موجود از حد مجاز بزرگ‌تر است و بازنویسی خودکار آن ایمن نیست." }
                    val existingBytes = context.contentResolver.openInputStream(existing.uri)?.use { it.readBytes() }
                        ?: error("امکان بررسی فایل موجود وجود ندارد.")
                    require(existingBytes.contentEquals(bytes)) { "فایل از قبل وجود دارد و محتوایش متفاوت است؛ برای جلوگیری از بازنویسی، نام دیگری انتخاب کن." }
                    return AgentToolResult("فایل از اجرای قبلی موجود است و محتوایش با خروجی موردنظر یکسان است: $relativePath", verified = true)
                }
                val created = parent.createFile("text/plain", name) ?: error("ساخت فایل در پوشه انتخابی ممکن نشد.")
                try {
                    context.contentResolver.openOutputStream(created.uri, "w")?.use { it.write(bytes) }
                        ?: error("امکان نوشتن فایل وجود ندارد.")
                } catch (error: Exception) {
                    created.delete()
                    throw error
                }
                val verified = created.isFile && created.length() == bytes.size.toLong()
                require(verified) { "فایل ساخته شد اما بررسی اندازه آن موفق نبود." }
                return AgentToolResult("فایل جدید ساخته شد: $relativePath", verified = true, JSONObject().put("uri", created.uri.toString()).put("bytes", created.length()))
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "replace_selected_phone_text_file",
                description = "محتوای یک فایل متنی موجود را در پوشه انتخاب‌شده جایگزین می‌کند. این عملیات محتوای قبلی را بازنویسی می‌کند و پیش از اجرا تأیید صریح کاربر لازم دارد؛ سقف 256 کیلوبایت.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string","description":"مسیر نسبی فایل موجود"},"content":{"type":"string","description":"محتوای جدید UTF-8"}},"required":["relative_path","content"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val root = selectedTree() ?: error("کاربر هنوز پوشه کاری گوشی را انتخاب نکرده است.")
                require(root.canWrite()) { "برای پوشه انتخاب‌شده مجوز نوشتن وجود ندارد." }
                val relativePath = arguments.getString("relative_path")
                val segments = safeSegments(relativePath)
                require(segments.last().substringAfterLast('.', "").lowercase() in setOf("txt", "md", "json", "csv", "xml", "html", "css", "js", "kt", "py")) { "پسوند فایل در فهرست مجاز نیست." }
                val file = resolveDocument(root, relativePath)
                require(file.isFile) { "فایل موجود نیست یا مسیر به پوشه اشاره می‌کند." }
                val bytes = arguments.getString("content").toByteArray(Charsets.UTF_8)
                require(bytes.size <= MAX_FILE_BYTES) { "محتوای جدید از 256 کیلوبایت بیشتر است." }
                context.contentResolver.openOutputStream(file.uri, "w")?.use { it.write(bytes) }
                    ?: error("امکان بازنویسی فایل وجود ندارد.")
                require(file.length() == bytes.size.toLong()) { "بازنویسی انجام شد اما بررسی اندازه فایل موفق نبود." }
                return AgentToolResult("محتوای فایل جایگزین شد: $relativePath", verified = true, JSONObject().put("bytes", file.length()))
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "delete_selected_phone_file",
                description = "یک فایل مشخص را از پوشه انتخاب‌شده کاربر حذف می‌کند. این عملیات برگشت‌ناپذیر است و حتماً پیش از اجرا تأیید صریح کاربر لازم دارد؛ پوشه‌ها حذف نمی‌شوند.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string","description":"مسیر نسبی فایل برای حذف"}},"required":["relative_path"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val root = selectedTree() ?: error("کاربر هنوز پوشه کاری گوشی را انتخاب نکرده است.")
                require(root.canWrite()) { "برای پوشه انتخاب‌شده مجوز نوشتن وجود ندارد." }
                val segments = safeSegments(arguments.getString("relative_path"))
                var file = root
                segments.forEach { segment ->
                    val next = file.findFile(segment)
                        ?: return AgentToolResult("فایل از قبل وجود ندارد؛ تغییری اعمال نشد.", verified = true)
                    file = next
                }
                require(file.isFile) { "فقط فایل قابل حذف است؛ پوشه یا مسیر نامعتبر پذیرفته نیست." }
                val name = file.name ?: "فایل"
                val deleted = file.delete()
                require(deleted && !file.exists()) { "حذف فایل توسط ارائه‌دهنده ذخیره‌سازی تأیید نشد." }
                return AgentToolResult("فایل حذف شد: $name", verified = true)
            }
        })
        if (allowFileContents) {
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
        }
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
        if (allowFileContents) {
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
    }

    private fun selectedTree(): DocumentFile? {
        val uri = WorkspaceAccess(context).treeUri() ?: return null
        return DocumentFile.fromTreeUri(context, uri)?.takeIf { it.canRead() }
    }

    private fun safeSegments(path: String): List<String> {
        require(path.isNotBlank() && path.length <= 240) { "مسیر نسبی نامعتبر است." }
        val parts = path.split('/')
        require(parts.size <= 12 && parts.all { it.isNotBlank() && it != "." && it != ".." && !it.contains('\\') }) {
            "مسیر نسبی نامعتبر است."
        }
        return parts
    }

    private fun resolveDocument(root: DocumentFile, path: String): DocumentFile {
        if (path.isBlank()) return root
        return safeSegments(path).fold(root) { parent, segment ->
            parent.findFile(segment) ?: error("مسیر پیدا نشد: $segment")
        }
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
