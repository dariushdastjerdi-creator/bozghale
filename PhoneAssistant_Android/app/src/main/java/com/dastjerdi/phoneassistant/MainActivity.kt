package com.dastjerdi.phoneassistant

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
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
import com.dastjerdi.phoneassistant.data.SecureVault
import com.dastjerdi.phoneassistant.data.AiConfig
import com.dastjerdi.phoneassistant.data.OpenJarvisSettings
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
    private var allFilesAccess by mutableStateOf(Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager())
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
        allFilesAccess = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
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
                        allFilesAccess = allFilesAccess,
                        onOpenAccessibilitySettings = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                        onOpenAllFilesSettings = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                val settingsIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                                runCatching { startActivity(settingsIntent) }
                                    .onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                            }
                        },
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
    allFilesAccess: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenAllFilesSettings: () -> Unit,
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
    var showOpenJarvisSettings by remember { mutableStateOf(false) }
    val screenContext = androidx.compose.ui.platform.LocalContext.current
    var showTools by remember { mutableStateOf(false) }
    val bg = Color(0xFF212121)
    val panel = Color(0xFF2F2F2F)
    val subtle = Color(0xFF3A3A3A)
    Surface(Modifier.fillMaxSize(), color = bg) {
        Column(Modifier.fillMaxSize()) {
            // ChatGPT-inspired compact app bar.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(shape = MaterialTheme.shapes.large, color = subtle) {
                        Text("ب", modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp), color = Color.White, style = MaterialTheme.typography.titleMedium)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text("بزغاله", color = Color.White, style = MaterialTheme.typography.titleMedium)
                        Text("دستیار اجرایی", color = Color(0xFFAAAAAA), style = MaterialTheme.typography.labelSmall)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { showSettings = true }) { Text("تنظیمات", color = Color(0xFFE5E5E5)) }
                    TextButton(onClick = { showTools = !showTools }) { Text(if (showTools) "بستن ابزارها" else "ابزارها", color = Color(0xFFE5E5E5)) }
                }
            }
            HorizontalDivider(color = Color(0xFF383838))
            if (showTools) {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    colors = CardDefaults.cardColors(containerColor = panel),
                    shape = MaterialTheme.shapes.large
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (accessibilityEnabled) "کنترل رابط گوشی فعال است" else "کنترل رابط گوشی غیرفعال است", color = Color.White, style = MaterialTheme.typography.titleSmall)
                        Text("بزغاله می‌تواند برنامه‌ها را شناسایی کند و زنجیره‌ای از کارهای عادی را با یک تأیید اجرا کند؛ عملیات حساس مثل پرداخت، ارسال و حذف تأیید جداگانه می‌خواهند.", color = Color(0xFFB8B8B8), style = MaterialTheme.typography.bodySmall)
                        val jarvisConfig = OpenJarvisSettings(screenContext).config()
                        Text(if (jarvisConfig.enabled && jarvisConfig.hasToken) "تنظیم اتصال OpenJarvis ذخیره شده است؛ سلامت سرور هنگام اجرای ابزار بررسی می‌شود." else "سرور OpenJarvis اختیاری است؛ برای عامل‌های چندگانه، حافظه و کانال‌های راه دور به یک سرور HTTPS نیاز دارد.", color = Color(0xFFAAAAAA), style = MaterialTheme.typography.labelSmall)
                        OutlinedButton(onClick = { showOpenJarvisSettings = true }, modifier = Modifier.fillMaxWidth()) { Text("تنظیم اتصال OpenJarvis") }
                        OutlinedButton(onClick = onOpenAccessibilitySettings, modifier = Modifier.fillMaxWidth()) {
                            Text(if (accessibilityEnabled) "مدیریت دسترسی گوشی" else "فعال‌سازی کنترل گوشی")
                        }
                        OutlinedButton(onClick = onOpenAllFilesSettings, modifier = Modifier.fillMaxWidth()) {
                            Text(if (allFilesAccess) "مدیریت دسترسی گسترده حافظه" else "فعال‌سازی دسترسی گسترده حافظه")
                        }
                        Text(if (allFilesAccess) "دسترسی گسترده حافظه فعال است" else "برای خواندن و ذخیره فایل در حافظه اشتراکی، مجوز All files access را فعال کن.", color = Color(0xFFAAAAAA), style = MaterialTheme.typography.labelSmall)
                        OutlinedButton(onClick = onChooseWorkspaceFolder, modifier = Modifier.fillMaxWidth()) {
                            Text(if (workspaceTreeUri == null) "انتخاب پوشه کاری گوشی" else "تغییر پوشه کاری")
                        }
                        Text(if (workspaceTreeUri == null) "پوشه کاری متصل نیست" else "پوشه کاری متصل است", color = Color(0xFFAAAAAA), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            if (!aiConfig.consent || !aiConfig.hasKey) {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF34312A)),
                    shape = MaterialTheme.shapes.large
                ) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("برای پاسخ هوشمند، اتصال را در تنظیمات پیکربندی کن.", color = Color(0xFFE7D8B5), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { showSettings = true }) { Text("تنظیم اتصال") }
                    }
                }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (tasks.isEmpty()) {
                    item {
                        Column(
                            Modifier.fillMaxWidth().padding(top = 54.dp, bottom = 36.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(shape = MaterialTheme.shapes.extraLarge, color = subtle) {
                                Text("ب", modifier = Modifier.padding(horizontal = 22.dp, vertical = 14.dp), color = Color.White, style = MaterialTheme.typography.headlineLarge)
                            }
                            Text("چطور می‌تونم کمکت کنم؟", color = Color.White, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                            Text("یک کار را بنویس؛ بزغاله آن را ثبت و در پس‌زمینه پیگیری می‌کند.", color = Color(0xFFAAAAAA), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SuggestionTile("تحقیق و گزارش", "موضوعی را بررسی کن", Modifier.weight(1f)) { instruction = "درباره یک موضوع تحقیق کن و گزارش تهیه کن: " }
                            SuggestionTile("مدیریت فایل", "فایل‌ها را سامان بده", Modifier.weight(1f)) { instruction = "فایل‌های پوشه کاری را بررسی و پیشنهاد سامان‌دهی بده؛ پیش از هر حذف یا تغییر تأیید بگیر." }
                        }
                    }
                } else {
                    item {
                        Text("گفت‌وگوها و وظایف", color = Color(0xFFAAAAAA), style = MaterialTheme.typography.labelLarge)
                    }
                    items(tasks, key = { it.id }) { task ->
                        TaskCard(task, onCancel, onApprove, onReject, onRetry, onExport, onExportPdf)
                    }
                }
            }
            // Composer stays anchored at the bottom, like a conversational assistant.
            Surface(color = bg, shadowElevation = 8.dp) {
                Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = panel),
                        shape = MaterialTheme.shapes.extraLarge
                    ) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(
                                value = instruction,
                                onValueChange = { instruction = it },
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = { Text("پیام خود را برای بزغاله بنویسید…", color = Color(0xFFAAAAAA)) },
                                minLines = 1,
                                maxLines = 5,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Color.Transparent,
                                    unfocusedBorderColor = Color.Transparent,
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    cursorColor = Color.White
                                )
                            )
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    TextButton(onClick = { showTools = !showTools }) { Text("＋ ابزار", color = Color(0xFFDDDDDD)) }
                                    TextButton(onClick = onChooseAttachment) { Text("پیوست", color = Color(0xFFDDDDDD)) }
                                    if (attachmentUri != null) TextButton(onClick = onRemoveAttachment) { Text("×", color = Color(0xFFE7B4A8)) }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box {
                                        var expanded by remember { mutableStateOf(false) }
                                        TextButton(onClick = { expanded = true }) { Text(when(priority) { 2 -> "بالا"; 1 -> "مهم"; else -> "عادی" }, color = Color(0xFFCCCCCC)) }
                                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                            DropdownMenuItem(text = { Text("عادی") }, onClick = { priority = 0; expanded = false })
                                            DropdownMenuItem(text = { Text("مهم") }, onClick = { priority = 1; expanded = false })
                                            DropdownMenuItem(text = { Text("بالا") }, onClick = { priority = 2; expanded = false })
                                        }
                                    }
                                    Button(
                                        onClick = { onSubmit(instruction.trim(), priority, attachmentUri?.toString()); instruction = ""; onRemoveAttachment() },
                                        enabled = instruction.isNotBlank(),
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                        shape = MaterialTheme.shapes.extraLarge
                                    ) { Text("↑") }
                                }
                            }
                        }
                    }
                    Text(
                        if (attachmentUri != null) "فایل پیوست شده؛ محتوای فایل فقط طبق رضایت تنظیم‌شده پردازش می‌شود." else "بزغاله ممکن است اشتباه کند؛ پیش از عملیات حساس، نتیجه را بررسی کنید.",
                        Modifier.fillMaxWidth(),
                        color = Color(0xFF888888),
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
    if (showSettings) AiSettingsDialog(
        current = aiConfig,
        onDismiss = { showSettings = false },
        onSave = { endpoint, model, key, consent, fileContentConsent -> if (onSaveAi(endpoint, model, key, consent, fileContentConsent)) showSettings = false },
        onClearKey = onClearKey
    )
    if (showOpenJarvisSettings) OpenJarvisConnectionDialog(onDismiss = { showOpenJarvisSettings = false })
}

@Composable
private fun SuggestionTile(title: String, subtitle: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = Color(0xFF2F2F2F)),
        shape = MaterialTheme.shapes.large
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, color = Color(0xFFEAEAEA), style = MaterialTheme.typography.titleSmall)
            Text(subtitle, color = Color(0xFFAAAAAA), style = MaterialTheme.typography.labelSmall)
        }
    }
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
    val context = androidx.compose.ui.platform.LocalContext.current
    var githubToken by remember { mutableStateOf("") }
    var githubConfigured by remember { mutableStateOf(!SecureVault(context).readGitHubToken().isNullOrBlank()) }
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
                OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("کلید API این ارائه‌دهنده (خالی = حفظ کلید ذخیره‌شده همین ارائه‌دهنده)") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Text("کلید هر ارائه‌دهنده جداگانه و رمزگذاری‌شده روی دستگاه نگهداری می‌شود.", style = MaterialTheme.typography.labelSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = consent, onCheckedChange = { consent = it })
                    Text("اجازه می‌دهم متن دستورها برای پردازش به سرویس ثالث ارسال شود.", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = fileContentConsent, onCheckedChange = { fileContentConsent = it })
                    Text("اجازه می‌دهم نام و محتوای فایل‌هایی که عامل از پوشه انتخابی می‌خواند نیز برای پردازش به سرویس هوش مصنوعی ارسال شود.", style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
                Text("اتصال GitHub برای خواندن مخزن و ثبت تغییرات", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(value = githubToken, onValueChange = { githubToken = it }, label = { Text("GitHub fine-grained token") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Text(if (githubConfigured) "توکن GitHub به‌صورت رمزگذاری‌شده روی گوشی ذخیره شده است." else "GitHub هنوز متصل نشده است.", style = MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { if (githubToken.isNotBlank()) { SecureVault(context).saveGitHubToken(githubToken.trim()); githubToken = ""; githubConfigured = true } }, enabled = githubToken.isNotBlank()) { Text("ذخیره توکن GitHub") }
                    if (githubConfigured) TextButton(onClick = { SecureVault(context).clearGitHubToken(); githubConfigured = false }) { Text("قطع اتصال") }
                }
                Text("برای GitHub یک Fine-grained Personal Access Token فقط با دسترسی مخزن موردنیاز بساز. برای خواندن Contents دسترسی Read و برای ثبت فایل/PR دسترسی Contents و Pull requests با Write لازم است. عملیات نوشتن و ساخت PR در هر بار نیازمند تأیید داخل بزغاله است.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun OpenJarvisConnectionDialog(onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings = remember { OpenJarvisSettings(context) }
    val current = remember { settings.config() }
    var enabled by remember { mutableStateOf(current.enabled) }
    var baseUrl by remember { mutableStateOf(current.baseUrl) }
    var token by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("اتصال بزغاله به OpenJarvis") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("این اتصال، سرور مستقل OpenJarvis را به ابزارهای بزغاله وصل می‌کند. سرور باید جداگانه روی رایانه یا سرور اینترنتی نصب و اجرا شده باشد؛ اجرای کامل OpenJarvis داخل گوشی انجام نمی‌شود.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("دامنه اصلی سرور HTTPS") }, placeholder = { Text("https://jarvis.example.com") }, singleLine = true)
                OutlinedTextField(value = token, onValueChange = { token = it }, label = { Text("کلید API سرور (خالی = حفظ کلید قبلی)") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = enabled, onCheckedChange = { enabled = it })
                    Text("فعال‌کردن اتصال OpenJarvis", style = MaterialTheme.typography.bodySmall)
                }
                Text(if (current.hasToken) "کلید قبلی به‌صورت رمزگذاری‌شده روی گوشی ذخیره شده است." else "هنوز کلید API ذخیره نشده است.", style = MaterialTheme.typography.labelSmall)
                Text("برای ایمنی، فقط دامنه عمومی HTTPS پذیرفته می‌شود. کلید سرور را در چت نفرست؛ در همین بخش وارد کن.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val result = runCatching { settings.save(enabled, baseUrl, token) }
                if (result.isSuccess) {
                    android.widget.Toast.makeText(context, if (enabled) "اتصال OpenJarvis ذخیره شد." else "اتصال OpenJarvis غیرفعال شد.", android.widget.Toast.LENGTH_LONG).show()
                    onDismiss()
                } else {
                    android.widget.Toast.makeText(context, result.exceptionOrNull()?.localizedMessage ?: "ذخیره اتصال ناموفق بود.", android.widget.Toast.LENGTH_LONG).show()
                }
            }) { Text("ذخیره اتصال") }
        },
        dismissButton = {
            Row {
                if (current.enabled || current.hasToken) TextButton(onClick = {
                    settings.disconnect()
                    android.widget.Toast.makeText(context, "اتصال و کلید OpenJarvis پاک شد.", android.widget.Toast.LENGTH_SHORT).show()
                    onDismiss()
                }) { Text("قطع و پاک‌کردن") }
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
