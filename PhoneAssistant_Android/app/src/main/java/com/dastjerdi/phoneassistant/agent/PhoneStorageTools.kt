package com.dastjerdi.phoneassistant.agent

import android.content.Context
import android.os.Build
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Shared-storage tools. Access is available only after the user enables Android's
 * special all-files access in system settings. Android still protects other apps'
 * private sandboxes and certain restricted directories.
 */
class PhoneStorageTools(context: Context, private val allowFileContents: Boolean) {
    private val context = context.applicationContext
    private val root = Environment.getExternalStorageDirectory().canonicalFile

    fun registerInto(registry: AgentToolRegistry) {
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "list_phone_storage_files",
                description = "فایل‌ها و پوشه‌های حافظه اشتراکی گوشی را در مسیر نسبی مشخص فهرست می‌کند؛ برای دیدن نام و اندازه فایل‌ها. نیازمند فعال‌بودن دسترسی گسترده حافظه در تنظیمات اندروید است.",
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string","description":"مسیر نسبی پوشه؛ خالی برای ریشه حافظه داخلی"}},"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                requireAccess()
                val directory = resolve(arguments.optString("relative_path", ""))
                require(directory.isDirectory) { "مسیر انتخاب‌شده پوشه نیست یا وجود ندارد." }
                val rows = JSONArray()
                val children = directory.listFiles()?.sortedBy { it.name } ?: error("فهرست پوشه قابل خواندن نیست.")
                children.take(300).forEach { file ->
                    rows.put(JSONObject()
                        .put("name", file.name)
                        .put("relative_path", file.relativeTo(root).invariantSeparatorsPath)
                        .put("type", if (file.isDirectory) "directory" else "file")
                        .put("size_bytes", if (file.isFile) file.length() else JSONObject.NULL))
                }
                return AgentToolResult(JSONObject().put("path", directory.relativeTo(root).invariantSeparatorsPath)
                    .put("count", rows.length()).put("items", rows).toString(), verified = true)
            }
        })

        if (allowFileContents) {
            registry.register(object : AgentTool {
                override val spec = AgentToolSpec(
                    name = "read_phone_storage_text_file",
                    description = "محتوای فایل متنی حافظه اشتراکی گوشی را می‌خواند؛ فقط پسوندهای متنی مجاز و حداکثر یک مگابایت. ارسال محتوا به مدل تابع رضایت کاربر است.",
                    parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string"}},"required":["relative_path"],"additionalProperties":false}"""
                )
                override suspend fun execute(arguments: JSONObject): AgentToolResult {
                    requireAccess()
                    val file = resolve(arguments.getString("relative_path"))
                    require(file.isFile) { "فایل وجود ندارد." }
                    require(isTextFile(file)) { "این ابزار فقط فایل متنی مجاز را می‌خواند." }
                    require(file.length() in 1..MAX_FILE_BYTES) { "اندازه فایل باید حداکثر یک مگابایت باشد." }
                    val text = file.readText(Charsets.UTF_8)
                    return AgentToolResult(text, verified = true, JSONObject().put("bytes", file.length()))
                }
            })
        }

        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "create_phone_storage_text_file",
                description = "فایل متنی جدید را در حافظه اشتراکی گوشی ایجاد می‌کند؛ فایل موجود را بازنویسی نمی‌کند. حداکثر یک مگابایت.",
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string"},"content":{"type":"string"}},"required":["relative_path","content"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                requireAccess()
                val file = resolve(arguments.getString("relative_path"))
                require(isTextFile(file)) { "پسوند فایل مجاز نیست." }
                val bytes = arguments.getString("content").toByteArray(Charsets.UTF_8)
                require(bytes.size <= MAX_FILE_BYTES) { "فایل از یک مگابایت بیشتر است." }
                require(!file.exists()) { "فایل از قبل وجود دارد؛ برای جلوگیری از بازنویسی، نام دیگری انتخاب کن." }
                val parent = file.parentFile ?: error("پوشه مقصد نامعتبر است.")
                require(parent.mkdirs() || parent.isDirectory) { "ساخت پوشه مقصد ممکن نشد." }
                file.writeBytes(bytes)
                require(file.isFile && file.length() == bytes.size.toLong()) { "ذخیره فایل تأیید نشد." }
                return AgentToolResult("فایل ساخته شد: ${file.relativeTo(root).invariantSeparatorsPath}", true,
                    JSONObject().put("bytes", file.length()))
            }
        })

        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "replace_phone_storage_text_file",
                description = "محتوای فایل متنی موجود در حافظه اشتراکی گوشی را بازنویسی می‌کند؛ نیازمند تأیید صریح کاربر. حداکثر یک مگابایت.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string"},"content":{"type":"string"}},"required":["relative_path","content"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                requireAccess()
                val file = resolve(arguments.getString("relative_path"))
                require(file.isFile && isTextFile(file)) { "فایل متنی مجاز موجود نیست." }
                val bytes = arguments.getString("content").toByteArray(Charsets.UTF_8)
                require(bytes.size <= MAX_FILE_BYTES) { "محتوای جدید از یک مگابایت بیشتر است." }
                file.writeBytes(bytes)
                require(file.length() == bytes.size.toLong()) { "بازنویسی فایل تأیید نشد." }
                return AgentToolResult("فایل بازنویسی شد: ${file.relativeTo(root).invariantSeparatorsPath}", true)
            }
        })

        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "delete_phone_storage_text_file",
                description = "فایل متنی مشخصی را از حافظه اشتراکی گوشی حذف می‌کند؛ حذف پوشه یا فایل غیرمتنی مجاز نیست و تأیید صریح کاربر لازم است.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{"relative_path":{"type":"string"}},"required":["relative_path"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                requireAccess()
                val file = resolve(arguments.getString("relative_path"))
                require(file.isFile && isTextFile(file)) { "فقط فایل متنی مجاز قابل حذف است." }
                val name = file.relativeTo(root).invariantSeparatorsPath
                require(file.delete() && !file.exists()) { "حذف فایل تأیید نشد." }
                return AgentToolResult("فایل حذف شد: $name", true)
            }
        })
    }

    private fun requireAccess() {
        val allowed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED
        }
        check(allowed) { "دسترسی گسترده حافظه فعال نیست؛ در تنظیمات اندروید برای بزغاله گزینه All files access را فعال کن." }
    }

    private fun resolve(relativePath: String): File {
        require(relativePath.length <= 240 && !relativePath.startsWith("/") && !relativePath.contains('\\')) {
            "مسیر نسبی نامعتبر است."
        }
        val segments = relativePath.split('/').filter { it.isNotEmpty() }
        require(segments.size <= 16 && segments.none { it == "." || it == ".." }) { "مسیر نسبی نامعتبر است." }
        val file = File(root, relativePath).canonicalFile
        require(file.path == root.path || file.path.startsWith(root.path + File.separator)) {
            "دسترسی خارج از حافظه اشتراکی گوشی مجاز نیست."
        }
        val rel = file.relativeTo(root).invariantSeparatorsPath
        require(!rel.startsWith("Android/data/") && !rel.startsWith("Android/obb/") &&
            rel != "Android/data" && rel != "Android/obb") {
            "اندروید دسترسی مستقیم به این پوشه محافظت‌شده را محدود کرده است."
        }
        return file
    }

    private fun isTextFile(file: File): Boolean =
        file.extension.lowercase() in setOf("txt", "md", "json", "csv", "xml", "html", "css", "js", "kt", "py", "log", "yaml", "yml")

    private companion object { const val MAX_FILE_BYTES = 1024L * 1024L }
}
