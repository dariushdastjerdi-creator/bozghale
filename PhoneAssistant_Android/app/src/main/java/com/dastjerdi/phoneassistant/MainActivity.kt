package com.dastjerdi.phoneassistant

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.content.Intent
import android.provider.Settings
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.dastjerdi.phoneassistant.agent.AgentCheckpointStore
import com.dastjerdi.phoneassistant.accessibility.PhoneControlAccessibilityService
import com.dastjerdi.phoneassistant.data.AssistantSettings
import com.dastjerdi.phoneassistant.data.AiConfig
import com.dastjerdi.phoneassistant.data.AssistantTask
import com.dastjerdi.phoneassistant.data.WorkspaceAccess
import com.dastjerdi.phoneassistant.data.TaskDatabase
import com.dastjerdi.phoneassistant.data.TaskStep
import com.dastjerdi.phoneassistant.files.PdfReportWriter
import com.dastjerdi.phoneassistant.worker.TaskWorker
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    private val dao by lazy { TaskDatabase.get(this).taskDao() }
    private var pendingReport = ""
    private var accessibilityEnabled by mutableStateOf(PhoneControlAccessibilityService.isEnabled(this))
    private var selectedAttachment by mutableStateOf<Uri?>(null)
    private var selectedWorkspaceTree by mutableStateOf<Uri?>(null)
    private val openWorkspaceFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val persisted = runCatching { contentResolver.takePersistableUriPermission(uri, flags) }.isSuccess
            if (persisted) {
                WorkspaceAccess(this).saveTreeUri(uri)
                selectedWorkspaceTree = uri
                Toast.makeText(this, "پوشه کاری انتخاب شد؛ دسترسی فقط به همین پوشه داده شده است.", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "مجوز پایدار پوشه دریافت نشد؛ دوباره پوشه را انتخاب کن.", Toast.LENGTH_LONG).show()
            }
        }
    }
    private val openTextAttachment = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            selectedAttachment = uri
            Toast.makeText(this, "فایل پیوست شد؛ محتوای قابل استخراج فقط محلی پردازش می‌شود.", Toast.LENGTH_LONG).show()
        }
    }
    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val createPdf = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching { PdfReportWriter.write(this, uri, pendingReport) }
            .onSuccess { Toast.makeText(this, "گزارش PDF ذخیره شد.", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(this, "ساخت PDF ناموفق بود: ${it.localizedMessage}", Toast.LENGTH_LONG).show() }
    }

    private val createReport = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(pendingReport) }
                ?: error("امکان نوشتن فایل وجود ندارد")
        }.onSuccess {
            Toast.makeText(this, "گزارش ذخیره شد.", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "ذخیره گزارش ناموفق بود: ${it.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun createReportText(task: AssistantTask, steps: List<TaskStep>): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(task.createdAt))
        return buildString {
            appendLine("گزارش وظیفه بزغاله")
            appendLine("تاریخ ثبت: $date")
            appendLine("وضعیت: ${task.status}")
            appendLine("\nدستور کاربر:\n${task.instruction}")
            appendLine("\nجزئیات:\n${task.detail}")
            appendLine("\nمراحل:")
            steps.forEachIndexed { index, step ->
                appendLine("${index + 1}. ${step.title} — ${step.status}")
                if (step.detail.isNotBlank()) appendLine("   ${step.detail}")
            }
            appendLine("\nاین گزارش وضعیت واقعی قابلیت‌های فعال برنامه را منعکس می‌کند.")
        }
    }

    override fun onResume() {
        super.onResume()
        accessibilityEnabled = PhoneControlAccessibilityService.isEnabled(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        selectedWorkspaceTree = WorkspaceAccess(this).treeUri()
        WindowCompat.setDecorFitsSystemWindows(window, true)
        setContent {
            val tasks by dao.observeTasks().collectAsState(initial = emptyList())
            var aiConfig by remember { mutableStateOf(AssistantSettings(this@MainActivity).config()) }
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFFD8B978),
                secondary = Color(0xFF9AB7A4),
                background = Color(0xFF101A17),
                surface = Color(0xFF1D2B25)
            )) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    AssistantScreen(
                        tasks = tasks,
                        aiConfig = aiConfig,
                        accessibilityEnabled = accessibilityEnabled,
                        onOpenAccessibilitySettings = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                        onSaveAi = { endpoint, model, key, consent, fileContentConsent ->
                            val result = runCatching { AssistantSettings(this@MainActivity).save(endpoint, model, key, consent, fileContentConsent) }
                            if (result.isSuccess) {
                                aiConfig = AssistantSettings(this@MainActivity).config()
                                Toast.makeText(this@MainActivity, "تنظیمات ذخیره شد.", Toast.LENGTH_SHORT).show()
                                true
                            } else {
                                Toast.makeText(this@MainActivity, result.exceptionOrNull()?.localizedMessage ?: "خطا در ذخیره تنظیمات", Toast.LENGTH_LONG).show()
                                false
                            }
                        },
                        onClearKey = {
                            AssistantSettings(this@MainActivity).clearKey()
                            aiConfig = AssistantSettings(this@MainActivity).config()
                            Toast.makeText(this@MainActivity, "کلید ذخیره‌شده پاک شد.", Toast.LENGTH_SHORT).show()
                        },
                        attachmentUri = selectedAttachment,
                        workspaceTreeUri = selectedWorkspaceTree,
                        onChooseWorkspaceFolder = { openWorkspaceFolder.launch(selectedWorkspaceTree) },
                        onChooseAttachment = { openTextAttachment.launch(arrayOf("text/*", "application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/octet-stream")) },
                        onRemoveAttachment = { selectedAttachment = null },
                        onSubmit = { instruction, priority, attachmentUri ->
                            val id = UUID.randomUUID().toString()
                            lifecycleScope.launch {
                                // Persist before enqueueing to avoid a worker/DB race.
                                dao.putTask(AssistantTask(id, instruction, "در صف", System.currentTimeMillis(), priority = priority, attachmentUri = attachmentUri))
                                val request = OneTimeWorkRequestBuilder<TaskWorker>()
                                    .setInputData(workDataOf("task_id" to id))
                                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                                    .build()
                                WorkManager.getInstance(this@MainActivity).enqueueUniqueWork("task_$id", ExistingWorkPolicy.KEEP, request)
                            }
                        },
                        onCancel = { id ->
                            WorkManager.getInstance(this).cancelUniqueWork("task_$id")
                            lifecycleScope.launch { dao.updateTask(id, "لغوشده", "وظیفه به درخواست کاربر لغو شد.") }
                        },
                        onApprove = { id ->
                            lifecycleScope.launch {
                                dao.updateTask(id, "در صف اجرای تأییدشده", "کاربر اجرای عملیات معلق را تأیید کرد.")
                                val approved = OneTimeWorkRequestBuilder<TaskWorker>()
                                    .setInputData(workDataOf("task_id" to id, "approved_pending" to true))
                                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                                    .build()
                                WorkManager.getInstance(this@MainActivity).enqueueUniqueWork("task_$id", ExistingWorkPolicy.REPLACE, approved)
                            }
                        },
                        onReject = { id ->
                            AgentCheckpointStore(this@MainActivity).delete(id)
                            lifecycleScope.launch { dao.updateTask(id, "عملیات رد شد", "کاربر اجرای عملیات معلق را رد کرد؛ هیچ تغییری توسط آن ابزار انجام نشد.") }
                        },
                        onRetry = { id ->
                            lifecycleScope.launch {
                                dao.updateTask(id, "در صف", "درخواست اجرای دوباره ثبت شد.")
                                val retry = OneTimeWorkRequestBuilder<TaskWorker>()
                                    .setInputData(workDataOf("task_id" to id))
                                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                                    .build()
                                WorkManager.getInstance(this@MainActivity).enqueueUniqueWork("task_$id", ExistingWorkPolicy.REPLACE, retry)
                            }
                        },
                        onExport = { task, steps ->
                            pendingReport = createReportText(task, steps)
                            createReport.launch("Bozghale_Report_${task.id.take(8)}.txt")
                        },
                        onExportPdf = { task, steps ->
                            pendingReport = createReportText(task, steps)
                            createPdf.launch("Bozghale_Report_${task.id.take(8)}.pdf")
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantScreen(
    tasks: List<AssistantTask>,
    aiConfig: AiConfig,
    accessibilityEnabled: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
    onSaveAi: (String, String, String, Boolean, Boolean) -> Boolean,
    onClearKey: () -> Unit,
    attachmentUri: Uri?,
    workspaceTreeUri: Uri?,
    onChooseWorkspaceFolder: () -> Unit,
    onChooseAttachment: () -> Unit,
    onRemoveAttachment: () -> Unit,
    onSubmit: (String, Int, String?) -> Unit,
    onCancel: (String) -> Unit,
    onApprove: (String) -> Unit,
    onReject: (String) -> Unit,
    onRetry: (String) -> Unit,
    onExport: (AssistantTask, List<TaskStep>) -> Unit,
    onExportPdf: (AssistantTask, List<TaskStep>) -> Unit
) {
    var instruction by remember { mutableStateOf("") }
    var priority by remember { mutableIntStateOf(1) }
    var showSettings by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = Color(0xFF101A17)) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("بزغاله", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("دستیار اجرایی شخصی", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { showSettings = true }) { Text("تنظیمات هوش مصنوعی") }
            }
            Text(if (aiConfig.consent && aiConfig.hasKey) "اتصال هوش مصنوعی تنظیم شده؛ دستورها فقط با تأیید ذخیره‌شده ارسال می‌شوند." else "حالت فعلی: برنامه‌ریزی محلی؛ اتصال آنلاین هنوز پیکربندی نشده است.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF24372E))) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (accessibilityEnabled) "کنترل رابط گوشی فعال است." else "کنترل رابط گوشی هنوز فعال نشده است.", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                    Text("برای لمس دکمه‌ها، ورود متن و پیمایش در برنامه‌های دیگر، سرویس دسترس‌پذیری را خودت در تنظیمات اندروید فعال کن. هر عمل قبل از اجرا تأیید جداگانه می‌خواهد.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = onOpenAccessibilitySettings, modifier = Modifier.fillMaxWidth()) {
                        Text(if (accessibilityEnabled) "مدیریت دسترسی دسترس‌پذیری" else "رفتن به تنظیمات و فعال‌سازی کنترل گوشی")
                    }
                }
            }
            OutlinedTextField(
                value = instruction,
                onValueChange = { instruction = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("چه کاری انجام بدهم؟") },
                placeholder = { Text("مثلاً: درباره ساخت میز چوبی تحقیق کن و گزارش تهیه کن") },
                minLines = 3
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("اولویت")
                FilterChip(selected = priority == 0, onClick = { priority = 0 }, label = { Text("عادی") })
                FilterChip(selected = priority == 1, onClick = { priority = 1 }, label = { Text("مهم") })
                FilterChip(selected = priority == 2, onClick = { priority = 2 }, label = { Text("بالا") })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onChooseAttachment, modifier = Modifier.weight(1f)) { Text("پیوست TXT / MD / PDF / DOCX") }
                if (attachmentUri != null) TextButton(onClick = onRemoveAttachment) { Text("حذف پیوست") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onChooseWorkspaceFolder, modifier = Modifier.weight(1f)) { Text(if (workspaceTreeUri == null) "انتخاب پوشه کاری گوشی" else "تغییر پوشه کاری") }
                Text(if (workspaceTreeUri == null) "بدون دسترسی به پوشه مشترک" else "پوشه کاری متصل است", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
            }
            if (attachmentUri != null) Text("یک فایل انتخاب شده است؛ متن قابل استخراج در همین گوشی خوانده می‌شود و به سرویس هوش مصنوعی ارسال نخواهد شد.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
            Button(onClick = { onSubmit(instruction.trim(), priority, attachmentUri?.toString()); instruction = ""; onRemoveAttachment() }, modifier = Modifier.fillMaxWidth(), enabled = instruction.isNotBlank()) {
                Text("ثبت وظیفه")
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("مرکز وظایف (${tasks.size})", style = MaterialTheme.typography.titleLarge)
                Text("نسخه توسعه", color = MaterialTheme.colorScheme.primary)
            }
            if (tasks.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("هنوز وظیفه‌ای ثبت نشده است.", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(tasks, key = { it.id }) { task -> TaskCard(task, onCancel, onApprove, onReject, onRetry, onExport, onExportPdf) }
                }
            }
            Text(
                "کنترل برنامه‌های دیگر فقط با سرویس دسترس‌پذیری فعال‌شده توسط کاربر و تأیید جداگانه هر عمل ممکن است. بزغاله گذرواژه‌ها یا کدهای امنیتی را خودکار وارد نمی‌کند.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    if (showSettings) AiSettingsDialog(
        current = aiConfig,
        onDismiss = { showSettings = false },
        onSave = { endpoint, model, key, consent, fileContentConsent -> if (onSaveAi(endpoint, model, key, consent, fileContentConsent)) showSettings = false },
        onClearKey = onClearKey
    )
}

@Composable
private fun AiSettingsDialog(
    current: AiConfig,
    onDismiss: () -> Unit,
    onSave: (String, String, String, Boolean, Boolean) -> Unit,
    onClearKey: () -> Unit
) {
    var endpoint by remember(current) { mutableStateOf(current.endpoint) }
    var model by remember(current) { mutableStateOf(current.model) }
    var apiKey by remember { mutableStateOf("") }
    var consent by remember(current) { mutableStateOf(current.consent) }
    var fileContentConsent by remember(current) { mutableStateOf(current.fileContentConsent) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("اتصال هوش مصنوعی") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("سرویس سازگار با API استاندارد OpenAI. نشانی پایه (مثل https://api.example.com/v1) یا نشانی کامل /chat/completions پذیرفته می‌شود. ارسال فایل‌ها رضایت جداگانه می‌خواهد.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    endpoint = "https://YOUR-FREELLMAPI-DOMAIN/v1"
                    model = "auto"
                    apiKey = ""
                }, modifier = Modifier.fillMaxWidth()) { Text("تنظیم سریع FreeLLMAPI") }
                Text("پس از راه‌اندازی FreeLLMAPI روی سرور و فعال‌کردن HTTPS، دامنه نمونه را با نشانی واقعی سرور جایگزین کن. کلید یکپارچه را از بخش Keys در داشبورد FreeLLMAPI بگیر.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(value = endpoint, onValueChange = { endpoint = it }, label = { Text("نشانی پایه یا کامل API") }, singleLine = true)
                OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("نام مدل") }, singleLine = true)
                OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text(if (current.hasKey) "کلید جدید (خالی = حفظ کلید قبلی)" else "کلید API") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Text(if (current.hasKey) "یک کلید رمزگذاری‌شده روی دستگاه ذخیره شده است." else "هنوز کلیدی ذخیره نشده است.", style = MaterialTheme.typography.labelSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = consent, onCheckedChange = { consent = it })
                    Text("اجازه می‌دهم متن دستورها برای پردازش به سرویس ثالث ارسال شود.", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = fileContentConsent, onCheckedChange = { fileContentConsent = it })
                    Text("اجازه می‌دهم نام و محتوای فایل‌هایی که عامل از پوشه انتخابی می‌خواند نیز برای پردازش به سرویس هوش مصنوعی ارسال شود.", style = MaterialTheme.typography.bodySmall)
                }
                Text("کلید با Android Keystore رمزگذاری می‌شود؛ آن را در چت برای هیچ‌کس نفرست. فقط از کلید و حسابی استفاده کن که مجاز به استفاده از آن هستی؛ محدودیت سنی یا پرداختی سرویس را دور نزن. هزینه و سیاست حریم خصوصی به ارائه‌دهنده بستگی دارد.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(endpoint, model, apiKey, consent, fileContentConsent) }) { Text("ذخیره") } },
        dismissButton = {
            Row {
                if (current.hasKey) TextButton(onClick = onClearKey) { Text("پاک‌کردن کلید") }
                TextButton(onClick = onDismiss) { Text("انصراف") }
            }
        }
    )
}

@Composable
private fun TaskCard(task: AssistantTask, onCancel: (String) -> Unit, onApprove: (String) -> Unit, onReject: (String) -> Unit, onRetry: (String) -> Unit, onExport: (AssistantTask, List<TaskStep>) -> Unit, onExportPdf: (AssistantTask, List<TaskStep>) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val dao = remember { TaskDatabase.get(context).taskDao() }
    val steps by dao.observeSteps(task.id).collectAsState(initial = emptyList())
    var expanded by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF1D2B25))) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(task.instruction, style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = {}, label = { Text(task.status) })
                Text(when (task.priority) { 2 -> "اولویت بالا"; 1 -> "مهم"; else -> "عادی" }, style = MaterialTheme.typography.labelSmall)
            }
            if (task.detail.isNotBlank()) Text(task.detail, style = MaterialTheme.typography.bodySmall)
            if (task.status == "در انتظار تأیید کاربر") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onApprove(task.id) }, modifier = Modifier.weight(1f)) {
                        Text("تأیید و ادامه")
                    }
                    OutlinedButton(onClick = { onReject(task.id) }, modifier = Modifier.weight(1f)) {
                        Text("رد عملیات")
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "بستن مراحل" else "نمایش مراحل") }
                TextButton(onClick = { onExport(task, steps) }) { Text("گزارش متنی") }
                TextButton(onClick = { onExportPdf(task, steps) }) { Text("خروجی PDF") }
                if (task.status == "خطا" || task.status == "لغوشده" || task.status == "نیازمند ادامه" || task.status == "نیازمند تنظیم اتصال" || task.status.contains("ناموفق")) TextButton(onClick = { onRetry(task.id) }) { Text("تلاش دوباره") }
                if (task.status !in listOf("لغوشده", "خطا", "عملیات رد شد", "نقشه آماده است", "نقشه آماده؛ جست‌وجو ناموفق")) TextButton(onClick = { onCancel(task.id) }) { Text("لغو") }
            }
            if (expanded) {
                HorizontalDivider(color = Color(0xFF405349))
                if (steps.isEmpty()) Text("مراحل هنوز ایجاد نشده‌اند.", style = MaterialTheme.typography.bodySmall)
                steps.forEachIndexed { index, step ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${index + 1}. ${step.title}", style = MaterialTheme.typography.bodySmall)
                        Text(step.status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        if (step.detail.isNotBlank()) Text(step.detail, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
