package com.dastjerdi.phoneassistant.worker

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.dastjerdi.phoneassistant.ai.AiPlanner
import com.dastjerdi.phoneassistant.ai.CompatibleAiClient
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
        val dao = TaskDatabase.get(applicationContext).taskDao()
        val task = dao.getTask(taskId) ?: return@withContext Result.failure()
        if (isStopped) return@withContext Result.failure()

        try {
            dao.updateTask(taskId, "در حال برنامه‌ریزی", "در حال آماده‌سازی نقشه کار...")
            val attachmentText = task.attachmentUri?.let { readTextAttachment(Uri.parse(it)) }
            val attachmentAnalysis = attachmentText?.let(LocalTextAnalyzer::analyze)
            val config = AssistantSettings(applicationContext).config()
            val onlineAiAllowed = config.consent && config.hasKey
            var onlineAiUsed = false
            var onlineAiAttempted = false
            var aiFallbackNote = ""
            val steps = if (onlineAiAllowed) {
                dao.updateTask(taskId, "در حال برنامه‌ریزی هوشمند", "با رضایت ثبت‌شده، دستور برای ساخت نقشه به سرویس انتخاب‌شده ارسال می‌شود.")
                onlineAiAttempted = true
                try {
                    val planner: AiPlanner = CompatibleAiClient(applicationContext)
                    planner.createTaskPlan(task.instruction).also { onlineAiUsed = true }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    aiFallbackNote = "ارتباط با هوش مصنوعی آنلاین موفق نشد؛ برنامه‌ریز محلی جایگزین شد. علت: ${error.localizedMessage ?: "خطای ارتباط"}."
                    createLocalPlan(task.instruction)
                }
            } else {
                createLocalPlan(task.instruction)
            }
            if (isStopped) return@withContext Result.failure()
            dao.deleteSteps(taskId)
            val researchRequested = listOf("تحقیق", "جستجو", "جست‌وجو", "منابع", "بررسی وب", "research", "search").any(task.instruction.lowercase()::contains)
            val researchResults = if (researchRequested && !isStopped) {
                dao.updateTask(taskId, "در حال جست‌وجوی وب", "در حال جست‌وجوی ویکی‌پدیا، ویکی‌داده و پایگاه مقالات Crossref. فقط عبارت جست‌وجو ارسال می‌شود؛ فایل یا اطلاعات خصوصی ارسال نمی‌شود.")
                try {
                    MultiSourceResearchClient().search(extractSearchQuery(task.instruction))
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
                    onlineAiUsed -> "این مرحله توسط مدل هوش مصنوعی پیشنهاد شده؛ اجرای ابزارهای عملیاتی دیگر هنوز جداگانه لازم است."
                    else -> "این مرحله محلی و پیشنهادی است؛ ابزارهای عملیاتی دیگر هنوز متصل نیستند."
                }
                TaskStep(
                    id = "${taskId}_$index", taskId = taskId, title = title,
                    status = when {
                        isAttachmentStep -> "انجام‌شده"
                        isResearchStep && researchResults.isNotEmpty() -> "انجام‌شده"
                        isResearchStep -> "ناموفق"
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
            dao.updateTask(taskId, finalStatus, "نقشه با $source ساخته شد. $aiFallbackNote$researchNote$attachmentNote این نسخه فقط فایل‌های انتخاب‌شده TXT، Markdown، DOCX و PDF متنی را محلی می‌خواند و هنوز عملیات عمومی گوشی را خودکار انجام نمی‌دهد.$privacyNote")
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
