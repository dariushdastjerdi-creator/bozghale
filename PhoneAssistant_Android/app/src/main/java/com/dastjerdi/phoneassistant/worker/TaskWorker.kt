package com.dastjerdi.phoneassistant.worker

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import com.dastjerdi.phoneassistant.agent.AgentEngine
import com.dastjerdi.phoneassistant.agent.AgentRunStatus
import com.dastjerdi.phoneassistant.agent.AgentToolRegistry
import com.dastjerdi.phoneassistant.agent.AgentCheckpointStore
import com.dastjerdi.phoneassistant.agent.AppWorkspaceTools
import com.dastjerdi.phoneassistant.agent.OpenAiToolCallingBrain
import com.dastjerdi.phoneassistant.agent.PhoneControlTools
import com.dastjerdi.phoneassistant.agent.PhoneStorageTools
import com.dastjerdi.phoneassistant.agent.GitHubTools
import com.dastjerdi.phoneassistant.agent.OpenJarvisTools
import com.dastjerdi.phoneassistant.agent.WebResearchTools
import com.dastjerdi.phoneassistant.data.AssistantSettings
import com.dastjerdi.phoneassistant.data.TaskDatabase
import com.dastjerdi.phoneassistant.data.TaskStep
import com.dastjerdi.phoneassistant.notify.TaskNotifier
import com.dastjerdi.phoneassistant.files.LocalTextAnalyzer
import com.dastjerdi.phoneassistant.files.DocumentTextExtractor
import com.dastjerdi.phoneassistant.research.MultiSourceResearchClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Runs local/optional AI planning, public multi-source research, and bounded local-only document inspection. */
class TaskWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val taskId = inputData.getString("task_id") ?: return@withContext Result.failure()
        val approvedPending = inputData.getBoolean("approved_pending", false)
        val continuationCount = inputData.getInt("continuation_count", 0)
        val dao = TaskDatabase.get(applicationContext).taskDao()
        val task = dao.getTask(taskId) ?: return@withContext Result.failure()
        if (isStopped) return@withContext Result.failure()

        try {
            dao.updateTask(taskId, "در حال برنامه‌ریزی", "در حال آماده‌سازی نقشه کار...")
            val attachmentText = task.attachmentUri?.let { readTextAttachment(Uri.parse(it)) }
            val attachmentAnalysis = attachmentText?.let(LocalTextAnalyzer::analyze)
            val config = AssistantSettings(applicationContext).config()
            val onlineAiAllowed = config.consent && config.hasKey
            if (approvedPending && !onlineAiAllowed) {
                val detail = "برای اجرای عملیات تأییدشده، اتصال هوش مصنوعی و رضایت ارسال دستور باید فعال باشد؛ هیچ عملیاتی اجرا نشد."
                dao.updateTask(taskId, "نیازمند تنظیم اتصال", detail)
                TaskNotifier.show(applicationContext, taskId, "تنظیم اتصال لازم است", detail, false)
                return@withContext Result.success()
            }
            var onlineAiUsed = false
            var onlineAiAttempted = false
            var aiFallbackNote = ""
            var agentAnswer = ""
            val steps = if (onlineAiAllowed) {
                dao.updateTask(taskId, "در حال اجرای عامل هوشمند", "موتور تصمیم‌گیری و ابزارهای مجاز در حال اجرا هستند.")
                onlineAiAttempted = true
                try {
                    val registry = AgentToolRegistry()
                    AppWorkspaceTools(applicationContext, config.fileContentConsent).registerInto(registry)
                    PhoneControlTools(applicationContext).registerInto(registry)
                    PhoneStorageTools(applicationContext, config.fileContentConsent).registerInto(registry)
                    GitHubTools(applicationContext).registerInto(registry)
                    OpenJarvisTools(applicationContext).registerInto(registry)
                    WebResearchTools().registerInto(registry)
                    val engine = AgentEngine(
                        brain = OpenAiToolCallingBrain(applicationContext, registry),
                        tools = registry,
                        checkpoints = AgentCheckpointStore(applicationContext),
                        maxSteps = 24,
                        maxRetries = 1
                    )
                    val report = engine.run(taskId, task.instruction, approvedPending)
                    when (report.status) {
                        AgentRunStatus.COMPLETED -> {
                            onlineAiUsed = true
                            agentAnswer = report.answer
                            report.observations.map { observation ->
                                "ابزار ${observation.toolName}: ${if (observation.verified) "خروجی تأییدشده" else "خروجی نیازمند بررسی"}"
                            }.ifEmpty { listOf("تحلیل و پاسخ عامل هوشمند") } + "پاسخ نهایی عامل"
                        }
                        AgentRunStatus.AWAITING_APPROVAL -> {
                            val pendingArgs = report.pendingArguments ?: org.json.JSONObject()
                            val pendingSummary = when (report.pendingTool) {
                                "delete_selected_phone_file" -> "فایل هدف: ${pendingArgs.optString("relative_path")}"
                                "replace_phone_storage_text_file" -> "بازنویسی فایل حافظه گوشی: ${pendingArgs.optString("relative_path")}؛ ${pendingArgs.optString("content").length} نویسه"
                                "delete_phone_storage_text_file" -> "حذف فایل از حافظه گوشی: ${pendingArgs.optString("relative_path")}"
                                "replace_selected_phone_text_file" -> "فایل هدف: ${pendingArgs.optString("relative_path")}؛ اندازه محتوای جدید: ${pendingArgs.optString("content").toByteArray(Charsets.UTF_8).size} بایت"
                                "open_installed_app" -> "برنامه هدف: ${pendingArgs.optString("package_name")}"
                                "tap_visible_text" -> "متن دقیق عنصر هدف: ${pendingArgs.optString("text")}"
                                "enter_text_in_focused_field" -> "متن دقیق برای ورود در کادر فعال:\n«${pendingArgs.optString("text")}»"
                                "scroll_active_screen" -> "جهت پیمایش: ${pendingArgs.optString("direction")}"
                                "run_phone_workflow" -> {
                                    val actions = pendingArgs.optJSONArray("actions")
                                    if (actions == null) "زنجیره عملیات گوشی" else buildString {
                                        appendLine("این زنجیره با یک تأیید اجرا می‌شود:")
                                        for (i in 0 until actions.length()) {
                                            val item = actions.optJSONObject(i) ?: continue
                                            val action = item.optString("action")
                                            val detail = when (action) {
                                                "open_app" -> item.optString("package_name")
                                                "open_website" -> item.optString("url")
                                                "tap_text" -> "لمس: " + item.optString("text")
                                                "tap_view_id" -> "لمس شناسه: " + item.optString("view_id")
                                                "type_text" -> "ورود متن: " + item.optString("text").take(240)
                                                "scroll" -> "پیمایش: " + item.optString("direction")
                                                "wait" -> "مکث: " + item.optInt("milliseconds", 700) + " ms"
                                                else -> action
                                            }
                                            appendLine("${i + 1}. $detail")
                                        }
                                    }
                                }
                                "open_uncensored_ilm" -> "بازکردن https://uncensored-ilm.vercel.app در مرورگر گوشی"
                                "openjarvis_run_agent_task" -> "واگذاری به عامل راه دور OpenJarvis با مدل ${pendingArgs.optString("model")}: ${pendingArgs.optString("task").take(260)}"
                                "openjarvis_store_memory" -> "ذخیره در حافظه پایدار OpenJarvis: ${pendingArgs.optString("content").take(240)}"
                                "openjarvis_create_agent" -> "ساخت عامل OpenJarvis از نوع: ${pendingArgs.optString("agent_type")}"
                                "openjarvis_message_agent" -> "ارسال پیام به عامل OpenJarvis: ${pendingArgs.optString("agent_id")}؛ متن: ${pendingArgs.optString("message").take(200)}"
                                "openjarvis_send_channel_message" -> "ارسال پیام در کانال ${pendingArgs.optString("target")}: ${pendingArgs.optString("message").take(200)}"
                                else -> "جزئیات ابزار در checkpoint خصوصی نگهداری شده است."
                            }
                            val detail = "عامل درخواست اجرای ابزار «${report.pendingTool}» را دارد. $pendingSummary\nبا زدن دکمه تأیید، همین عملیات اجرا می‌شود."
                            dao.updateTask(taskId, "در انتظار تأیید کاربر", detail)
                            TaskNotifier.show(applicationContext, taskId, "تأیید کاربر لازم است", if (report.pendingTool == "enter_text_in_focused_field") "متن آماده ورود است؛ برای مشاهده و بررسی متن دقیق، کارت وظیفه را در بزغاله باز کن." else detail, false)
                            return@withContext Result.success()
                        }
                        AgentRunStatus.STEP_LIMIT -> {
                            val detail = report.error ?: "عامل به سقف این نوبت رسید؛ نقطه بازیابی ذخیره شده است."
                            if (continuationCount < 8) {
                                val continuation = OneTimeWorkRequestBuilder<TaskWorker>()
                                    .setInputData(workDataOf("task_id" to taskId, "continuation_count" to continuationCount + 1))
                                    .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                                    .build()
                                WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                                    "task_${taskId}_auto_continue",
                                    ExistingWorkPolicy.APPEND_OR_REPLACE,
                                    continuation
                                )
                                val continued = "ادامه خودکار ${continuationCount + 1} از 8 در پس‌زمینه زمان‌بندی شد. نقطه بازیابی حفظ شده است."
                                dao.updateTask(taskId, "ادامه خودکار در پس‌زمینه", continued)
                                TaskNotifier.show(applicationContext, taskId, "بزغاله در حال ادامه کار است", continued, true)
                            } else {
                                val stopped = "سقف ایمنی ادامه خودکار رسید؛ نقطه بازیابی حفظ شده است. $detail"
                                dao.updateTask(taskId, "نیازمند ادامه", stopped)
                                TaskNotifier.show(applicationContext, taskId, "وظیفه نیازمند ادامه است", stopped, false)
                            }
                            return@withContext Result.success()
                        }
                        AgentRunStatus.FAILED -> {
                            if (report.pendingTool != null) {
                                val detail = "اجرای ابزار تأییدشده ناموفق بود و عملیات دوباره اجرا نشد. ابزار: ${report.pendingTool}؛ علت: ${report.error ?: "خطای نامشخص"}. برای تلاش دوباره، وظیفه را مجدداً بررسی و تأیید کن."
                                dao.updateTask(taskId, "خطا", detail)
                                TaskNotifier.show(applicationContext, taskId, "اجرای عملیات ناموفق بود", detail, false)
                                return@withContext Result.failure()
                            }
                            aiFallbackNote = "اجرای عامل هوشمند ناموفق بود: ${report.error ?: "خطای نامشخص"}."
                            createLocalPlan(task.instruction)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    aiFallbackNote = "اجرای عامل هوشمند ناموفق بود؛ برنامه‌ریز محلی جایگزین شد. علت: ${error.localizedMessage ?: "خطای ارتباط"}."
                    createLocalPlan(task.instruction)
                }
            } else {
                createLocalPlan(task.instruction)
            }
            if (isStopped) return@withContext Result.failure()
            dao.deleteSteps(taskId)
            val normalizedInstruction = task.instruction.lowercase()
            val isDeviceAction = listOf("باز کن", "بازکردن", "حذف کن", "پاک کن", "ذخیره کن", "ارسال کن", "پیام بده", "روی گوشی", "فایل‌های", "فایل ها", "کنترل گوشی", "open app", "delete file", "save file").any(normalizedInstruction::contains)
            // Ordinary questions now trigger a real public-web lookup automatically;
            // users no longer need to include the words "search" or "research".
            val researchRequested = !isDeviceAction && task.instruction.trim().length >= 3
            val researchResults = if (researchRequested && !isStopped) {
                dao.updateTask(taskId, "در حال جست‌وجوی وب", "در حال جست‌وجوی عمومی وب با DuckDuckGo. فقط عبارت جست‌وجو ارسال می‌شود؛ فایل یا اطلاعات خصوصی ارسال نمی‌شود.")
                try {
                    // Search works even when no AI API key is configured.
                    // Use the same public-web search tool exposed to the autonomous agent.
                    val webRegistry = AgentToolRegistry().also { WebResearchTools().registerInto(it) }
                    val searchTool = requireNotNull(webRegistry.find("search_web"))
                    val searchOutput = searchTool.execute(
                        org.json.JSONObject()
                            .put("query", extractSearchQuery(task.instruction))
                            .put("limit", 8)
                    ).output
                    val rows = org.json.JSONArray(searchOutput)
                    (0 until rows.length()).mapNotNull { index ->
                        val row = rows.optJSONObject(index) ?: return@mapNotNull null
                        val title = row.optString("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        val url = row.optString("url").takeIf { it.startsWith("https://") } ?: return@mapNotNull null
                        MultiSourceResearchClient.Source(
                            provider = "DuckDuckGo",
                            title = title,
                            extract = row.optString("snippet"),
                            url = url
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    dao.updateTask(taskId, "جست‌وجوی وب ناموفق", "جست‌وجوی منابع عمومی انجام نشد: ${error.localizedMessage ?: "خطای شبکه"}")
                    emptyList()
                }
            } else emptyList()
            if (isStopped) return@withContext Result.failure()

            val allSteps = steps.toMutableList()
            if (researchRequested) allSteps += if (researchResults.isNotEmpty()) "گردآوری ${researchResults.size} نتیجه از چند منبع عمومی" else "جست‌وجوی وب انجام نشد؛ اتصال اینترنت یا دسترسی به منابع در دسترس نبود"
            if (attachmentAnalysis != null) allSteps += "تحلیل آفلاین فایل: خلاصه، تیترها و کلیدواژه‌ها"
            allSteps += "بازبینی نتایج، تفکیک واقعیت از پیشنهاد و تهیه گزارش"
            val stepRows = allSteps.mapIndexed { index, title ->
                val isResearchStep = researchRequested && index == steps.size
                val attachmentStepIndex = steps.size + (if (researchRequested) 1 else 0)
                val isAttachmentStep = attachmentAnalysis != null && index == attachmentStepIndex
                val detail = when {
                    isAttachmentStep -> buildString {
                        val analysis = requireNotNull(attachmentAnalysis)
                        appendLine("تحلیل کاملاً آفلاین انجام شد؛ متن خام فایل ذخیره یا ارسال نشد.")
                        appendLine("تعداد نویسه: ${analysis.characters} | واژه: ${analysis.words} | خط: ${analysis.lines}")
                        if (analysis.headings.isNotEmpty()) appendLine("تیترها: ${analysis.headings.joinToString("، ")}")
                        if (analysis.keywords.isNotEmpty()) appendLine("کلیدواژه‌های پرتکرار: ${analysis.keywords.joinToString("، ")}")
                        append("خلاصه ابتدایی متن: ${analysis.summary}")
                    }
                    isResearchStep && researchResults.isNotEmpty() -> researchResults.joinToString("\n\n") { "[${it.provider}] ${it.title}\n${it.extract}\n${it.url}" }
                    isResearchStep -> "این مرحله اجرا شد اما نتیجه قابل دریافت نبود."
                    onlineAiUsed && title == "پاسخ نهایی عامل" -> agentAnswer.take(6000)
                    onlineAiUsed -> "این مرحله توسط عامل اجرا شده است؛ جزئیات خروجی در همین گزارش ثبت شده است."
                    else -> "این مرحله محلی و پیشنهادی است؛ ابزارهای عملیاتی دیگر هنوز متصل نیستند."
                }
                TaskStep(
                    id = "${taskId}_$index", taskId = taskId, title = title,
                    status = when {
                        isAttachmentStep -> "انجام‌شده"
                        isResearchStep && researchResults.isNotEmpty() -> "انجام‌شده"
                        isResearchStep -> "ناموفق"
                        onlineAiUsed -> "انجام‌شده"
                        index == 0 -> "آماده"
                        else -> "در انتظار"
                    },
                    detail = detail,
                    position = index
                )
            }
            dao.putSteps(stepRows)
            val source = if (onlineAiUsed) "هوش مصنوعی آنلاین" else "برنامه‌ریز محلی"
            val privacyNote = if (onlineAiAttempted) " متن دستور برای تلاش اتصال به سرویس هوش مصنوعی ارسال شد." else " متن دستور به سرویس هوش مصنوعی ارسال نشد."
            val attachmentNote = if (attachmentAnalysis != null) " فایل پیوست به‌صورت آفلاین تحلیل شد: ${attachmentAnalysis.words} واژه، ${attachmentAnalysis.headings.size} تیتر و ${attachmentAnalysis.keywords.size} کلیدواژه استخراج شد؛ متن خام ارسال نشد." else ""
            val providers = researchResults.map { it.provider }.distinct()
            val researchNote = if (!researchRequested) "" else if (researchResults.isNotEmpty()) " ${researchResults.size} نتیجه از منابع عمومی (${providers.joinToString("، ")}) دریافت شد؛ پیوندها در جزئیات مراحل ثبت شده‌اند." else " جست‌وجوی منابع عمومی به نتیجه نرسید."
            val finalStatus = if (researchRequested && researchResults.isEmpty()) "نقشه آماده؛ جست‌وجو ناموفق" else "نقشه آماده است"
            dao.updateTask(taskId, finalStatus, "نتیجه با $source تهیه شد. $aiFallbackNote$researchNote$attachmentNote ابزارهای عامل به workspace خصوصی و پوشه‌ای که کاربر انتخاب کرده محدودند؛ کنترل رابط برنامه‌های دیگر فقط از طریق سرویس دسترس‌پذیری فعال‌شده توسط کاربر و تأیید جداگانه هر عمل ممکن است.$privacyNote")
            TaskNotifier.show(applicationContext, taskId, if (researchRequested && researchResults.isEmpty()) "وظیفه با محدودیت تکمیل شد" else "وظیفه به‌روزرسانی شد", "برای مشاهده نقشه و منابع به بزغاله برگرد.", !(researchRequested && researchResults.isEmpty()))
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val message = error.localizedMessage ?: "خطای نامشخص"
            dao.updateTask(taskId, "خطا", message)
            TaskNotifier.show(applicationContext, taskId, "اجرای وظیفه ناموفق بود", message, false)
            Result.failure()
        }
    }

    private fun readTextAttachment(uri: Uri): String = DocumentTextExtractor.read(applicationContext, uri)

    private fun extractSearchQuery(instruction: String): String {
        var query = instruction
        listOf("لطفاً", "لطفا", "تحقیق کن", "جستجو کن", "جست‌وجو کن", "بررسی کن", "درباره", "در مورد", "منابع", "مقایسه کن", "گزارش تهیه کن", "گزارش بنویس", "research", "search", "please")
            .forEach { query = query.replace(it, "", ignoreCase = true) }
        return query.replace(Regex("\\s+"), " ").trim().take(160).ifBlank { instruction.trim().take(160) }
    }

    private fun createLocalPlan(instruction: String): List<String> {
        val text = instruction.lowercase()
        val plan = mutableListOf("تحلیل دستور و مشخص‌کردن خروجی مورد انتظار", "تقسیم کار به مراحل کوچک و تعیین پیش‌نیازها")
        if (listOf("تحقیق", "جستجو", "جست‌وجو", "منابع", "مقایسه", "research", "search").any(text::contains)) {
            plan += listOf("تعیین پرسش‌های پژوهش و معیار اعتبار منابع", "جست‌وجوی منابع عمومی فارسی و علمی از چند سرویس (در صورت درخواست تحقیق اجرا می‌شود)", "مقایسه نتایج و استخراج نکات قابل استناد")
        }
        if (listOf("pdf", "پی دی اف", "پی‌دی‌اف", "گزارش", "فایل").any(text::contains)) {
            plan += listOf("تهیه و بازبینی متن خروجی", "آماده‌سازی گزارش برای ذخیره به‌صورت TXT یا PDF از داخل برنامه")
        }
        if (plan.size == 2) plan += listOf("انتخاب ابزارهای لازم برای انجام درخواست", "اجرای مراحل با ابزارهای مجاز (نیازمند اتصال ابزارها)")
        plan += "بررسی نتیجه، ثبت محدودیت‌ها و تهیه گزارش نهایی"
        return plan.distinct()
    }
}
