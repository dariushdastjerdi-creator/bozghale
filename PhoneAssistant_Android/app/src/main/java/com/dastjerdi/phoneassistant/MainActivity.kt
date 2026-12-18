package com.dastjerdi.phoneassistant

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.net.Uri
import android.content.Intent
import android.provider.Settings
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.background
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
    private var recognizedVoiceText by mutableStateOf("")
    private val requestVoiceInput = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            recognizedVoiceText = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
        }
    }
    private var accessibilityEnabled by mutableStateOf(false)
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
                primary = Color(0xFF67D6C1),
                secondary = Color(0xFF91B7C4),
                background = Color(0xFF0B1118),
                surface = Color(0xFF141F2A)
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
                        voiceText = recognizedVoiceText,
                        onVoiceTextConsumed = { recognizedVoiceText = "" },
                        onVoiceInput = {
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
                                putExtra(RecognizerIntent.EXTRA_PROMPT, "درخواستت را بگو")
                            }
                            runCatching { requestVoiceInput.launch(intent) }.onFailure {
                                Toast.makeText(this@MainActivity, "قابلیت تشخیص گفتار روی گوشی در دسترس نیست.", Toast.LENGTH_LONG).show()
                            }
                        },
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
    voiceText: String,
    onVoiceTextConsumed: () -> Unit,
    onVoiceInput: () -> Unit,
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
    LaunchedEffect(voiceText) {
        if (voiceText.isNotBlank()) {
            instruction = listOf(instruction.trim(), voiceText.trim()).filter { it.isNotBlank() }.joinToString(" ")
            onVoiceTextConsumed()
        }
    }
    var priority by remember { mutableIntStateOf(1) }
    var showSettings by remember { mutableStateOf(false) }
    var showOpenJarvisSettings by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showPriorityMenu by remember { mutableStateOf(false) }
    var showMainMenu by remember { mutableStateOf(false) }
    val screenContext = androidx.compose.ui.platform.LocalContext.current
    val jarvisConfig = remember { OpenJarvisSettings(screenContext).config() }
    val bg = Color(0xFF0B1118)
    val panel = Color(0xFF141F2A)
    val panel2 = Color(0xFF1B2935)
    val accent = Color(0xFF67D6C1)
    val muted = Color(0xFF9AAAB8)
    val activeCount = tasks.count { it.status !in listOf("انجام شد", "لغوشده", "خطا", "عملیات رد شد") }
    val pendingCount = tasks.count { it.status == "در انتظار تأیید کاربر" }

    Surface(Modifier.fillMaxSize(), color = bg) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(shape = MaterialTheme.shapes.large, color = Color(0xFF173B3B)) {
                        Text("ب", modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp), color = accent, style = MaterialTheme.typography.headlineSmall)
                    }
                    Column {
                        Text("بزغاله", color = Color.White, style = MaterialTheme.typography.titleLarge)
                        Text("دستیار شخصی و اجرایی", color = muted, style = MaterialTheme.typography.labelMedium)
                    }
                }
                Box {
                    IconButton(onClick = { showMainMenu = true }) {
                        Text("☰", color = Color.White, style = MaterialTheme.typography.headlineSmall)
                    }
                    DropdownMenu(expanded = showMainMenu, onDismissRequest = { showMainMenu = false }) {
                        DropdownMenuItem(text = { Text("گفتگوی جدید") }, onClick = { selectedTab = 0; showMainMenu = false; instruction = "" })
                        DropdownMenuItem(text = { Text("وظایف و تاریخچه") }, onClick = { selectedTab = 1; showMainMenu = false })
                        DropdownMenuItem(text = { Text("ابزارها و دسترسی‌ها") }, onClick = { selectedTab = 2; showMainMenu = false })
                        DropdownMenuItem(text = { Text("تنظیمات هوش مصنوعی") }, onClick = { showMainMenu = false; showSettings = true })
                    }
                }

            }

            when (selectedTab) {
                0 -> {
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        if (tasks.isEmpty()) {
                            item {
                                Column(
                                    Modifier.fillMaxWidth().padding(top = 52.dp, bottom = 26.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Surface(shape = MaterialTheme.shapes.extraLarge, color = Color(0xFF173B3B)) {
                                        Text("ب", modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp), color = accent, style = MaterialTheme.typography.displaySmall)
                                    }
                                    Text("سلام، چطور می‌تونم کمک کنم؟", color = Color.White, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                                    Text("درخواستت را بنویس یا با دکمه میکروفون بگو. بزغاله آن را پیگیری می‌کند.", color = muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                                }
                            }
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                        SuggestionTile("تحقیق و جست‌وجو", "پیدا کردن منابع معتبر", Modifier.weight(1f)) { instruction = "درباره موضوع موردنظرم تحقیق کن و منابع معتبر را بررسی کن: " }
                                        SuggestionTile("مدیریت فایل‌ها", "بررسی و سامان‌دهی", Modifier.weight(1f)) { instruction = "فایل‌های پوشه کاری متصل را بررسی و سامان‌دهی کن؛ پیش از حذف یا بازنویسی تأیید بگیر." }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                        SuggestionTile("کنترل گوشی", "با اجازه من", Modifier.weight(1f)) { instruction = "برای انجام این کار روی گوشی اقدام کن و پیش از عملیات حساس تأیید بگیر: " }
                                        SuggestionTile("کدنویسی", "بررسی و اصلاح پروژه", Modifier.weight(1f)) { instruction = "پروژه متصل را بررسی و مشکلاتش را اصلاح کن: " }
                                    }
                                }
                            }
                        } else {
                            item {
                                Text("گفتگوهای اخیر", color = muted, style = MaterialTheme.typography.labelLarge)
                            }
                            items(tasks, key = { it.id }) { task ->
                                TaskCard(task, onCancel, onApprove, onReject, onRetry, onExport, onExportPdf)
                            }
                        }
                    }
                }
                1 -> {
                    Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp)) {
                        Text("وظایف و پیگیری", color = Color.White, style = MaterialTheme.typography.headlineSmall)
                        Text("وضعیت، جزئیات و تأیید عملیات", color = muted, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(14.dp))
                        if (tasks.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("هنوز وظیفه‌ای ثبت نشده است.", color = muted)
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                                items(tasks, key = { it.id }) { task ->
                                    TaskCard(task, onCancel, onApprove, onReject, onRetry, onExport, onExportPdf)
                                }
                            }
                        }
                    }
                }
                else -> {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item { Text("ابزارها و دسترسی‌ها", color = Color.White, style = MaterialTheme.typography.headlineSmall) }
                        item {
                            SettingsStatusCard("کنترل رابط گوشی", if (accessibilityEnabled) "فعال" else "غیرفعال", accessibilityEnabled)
                            OutlinedButton(onClick = onOpenAccessibilitySettings, modifier = Modifier.fillMaxWidth()) { Text(if (accessibilityEnabled) "مدیریت دسترسی گوشی" else "فعال‌سازی کنترل گوشی") }
                        }
                        item {
                            SettingsStatusCard("دسترسی حافظه", if (allFilesAccess) "فعال" else "غیرفعال", allFilesAccess)
                            OutlinedButton(onClick = onOpenAllFilesSettings, modifier = Modifier.fillMaxWidth()) { Text("تنظیم دسترسی حافظه") }
                        }
                        item {
                            SettingsStatusCard("پوشه کاری", if (workspaceTreeUri == null) "متصل نیست" else "متصل", workspaceTreeUri != null)
                            OutlinedButton(onClick = onChooseWorkspaceFolder, modifier = Modifier.fillMaxWidth()) { Text(if (workspaceTreeUri == null) "انتخاب پوشه کاری" else "تغییر پوشه کاری") }
                        }
                        item {
                            SettingsStatusCard("OpenJarvis", if (jarvisConfig.enabled && jarvisConfig.hasToken) "اطلاعات اتصال ذخیره شده" else "پیکربندی نشده", jarvisConfig.enabled && jarvisConfig.hasToken)
                            OutlinedButton(onClick = { showOpenJarvisSettings = true }, modifier = Modifier.fillMaxWidth()) { Text("تنظیم اتصال OpenJarvis") }
                            Text("اتصال واقعی فقط پس از راه‌اندازی سرور مستقل کار می‌کند.", color = muted, style = MaterialTheme.typography.labelSmall)
                        }
                        item {
                            SettingsStatusCard("ارائه‌دهنده هوش مصنوعی", if (aiConfig.hasKey && aiConfig.consent) "تنظیم‌شده" else "نیازمند تنظیم", aiConfig.hasKey && aiConfig.consent)
                            OutlinedButton(onClick = { showSettings = true }, modifier = Modifier.fillMaxWidth()) { Text("تنظیم هوش مصنوعی و GitHub") }
                        }
                    }
                }
            }

            if (selectedTab != 2) {
                Surface(color = bg, shadowElevation = 12.dp) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        if (attachmentUri != null) {
                            Surface(color = Color(0xFF243A42), shape = MaterialTheme.shapes.medium) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("فایل پیوست آماده است", color = accent, style = MaterialTheme.typography.labelMedium)
                                    TextButton(onClick = onRemoveAttachment) { Text("حذف پیوست", color = Color(0xFFFFB4A4)) }
                                }
                            }
                        }
                        Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = panel2)) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp)) {
                                OutlinedTextField(
                                    value = instruction,
                                    onValueChange = { instruction = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = { Text("درخواستت را برای بزغاله بنویس…", color = muted) },
                                    minLines = 1,
                                    maxLines = 4,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = Color.Transparent,
                                        unfocusedBorderColor = Color.Transparent,
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White,
                                        cursorColor = accent
                                    )
                                )
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(onClick = onChooseAttachment) { Text("＋", color = muted) }
                                        TextButton(onClick = onVoiceInput) { Text("🎙", color = accent) }
                                        Box {
                                            TextButton(onClick = { showPriorityMenu = true }) { Text(when(priority) { 2 -> "اولویت بالا"; 1 -> "مهم"; else -> "عادی" }, color = muted) }
                                            DropdownMenu(expanded = showPriorityMenu, onDismissRequest = { showPriorityMenu = false }) {
                                                DropdownMenuItem(text = { Text("عادی") }, onClick = { priority = 0; showPriorityMenu = false })
                                                DropdownMenuItem(text = { Text("مهم") }, onClick = { priority = 1; showPriorityMenu = false })
                                                DropdownMenuItem(text = { Text("بالا") }, onClick = { priority = 2; showPriorityMenu = false })
                                            }
                                        }
                                    }
                                    Button(
                                        onClick = { onSubmit(instruction.trim(), priority, attachmentUri?.toString()); instruction = ""; onRemoveAttachment() },
                                        enabled = instruction.isNotBlank(),
                                        shape = MaterialTheme.shapes.extraLarge,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2C9F91), contentColor = Color(0xFF071A1A)),
                                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                                    ) { Text("↑", style = MaterialTheme.typography.titleLarge) }
                                }
                            }
                        }
                        Text("عملیات حساس همچنان به تأیید تو نیاز دارند.", Modifier.fillMaxWidth(), color = Color(0xFF71818D), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                    }
                }
            }

            NavigationBar(containerColor = Color(0xFF101A23), contentColor = accent) {
                NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 }, icon = { Text("⌂") }, label = { Text("خانه") }, colors = NavigationBarItemDefaults.colors(selectedIconColor = accent, selectedTextColor = accent, indicatorColor = Color(0xFF1D3D3D), unselectedIconColor = muted, unselectedTextColor = muted))
                NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1 }, icon = { Text("☷") }, label = { Text("وظایف") }, colors = NavigationBarItemDefaults.colors(selectedIconColor = accent, selectedTextColor = accent, indicatorColor = Color(0xFF1D3D3D), unselectedIconColor = muted, unselectedTextColor = muted))
                NavigationBarItem(selected = selectedTab == 2, onClick = { selectedTab = 2 }, icon = { Text("⚙") }, label = { Text("ابزارها") }, colors = NavigationBarItemDefaults.colors(selectedIconColor = accent, selectedTextColor = accent, indicatorColor = Color(0xFF1D3D3D), unselectedIconColor = muted, unselectedTextColor = muted))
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
private fun DashboardAction(title: String, subtitle: String, symbol: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = modifier, shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = Color(0xFF162430))) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(symbol, color = Color(0xFF67D6C1), style = MaterialTheme.typography.titleLarge)
            Text(title, color = Color.White, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, color = Color(0xFF9AAAB8), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun SettingsStatusCard(title: String, status: String, active: Boolean) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = Color(0xFF162430)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, color = Color.White, style = MaterialTheme.typography.titleSmall)
                Text(status, color = if (active) Color(0xFF67D6C1) else Color(0xFFE9B96C), style = MaterialTheme.typography.labelSmall)
            }
            Text(if (active) "●" else "○", color = if (active) Color(0xFF67D6C1) else Color(0xFFE9B96C))
        }
    }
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
    val scope = rememberCoroutineScope()
    var connectionTestRunning by remember { mutableStateOf(false) }
    var connectionTestResult by remember { mutableStateOf<String?>(null) }
    var githubToken by remember { mutableStateOf("") }
    var githubConfigured by remember { mutableStateOf(!SecureVault(context).readGitHubToken().isNullOrBlank()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("اتصال هوش مصنوعی") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("سرویس سازگار با API استاندارد OpenAI. HTTPS برای سرورهای بیرونی و HTTP فقط برای 127.0.0.1 همین گوشی مجاز است. ارسال فایل‌ها رضایت جداگانه می‌خواهد.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    endpoint = "https://openrouter.ai/api/v1"
                    model = "openrouter/free"
                    apiKey = ""
                    connectionTestResult = null
                }, modifier = Modifier.fillMaxWidth()) { Text("اتصال هوشمند به مدل‌های رایگان (پیشنهادی)") }
                Text("OpenRouter مدل‌های رایگانِ در دسترس را برای هر درخواست به‌صورت خودکار انتخاب می‌کند؛ برای ابزارهای عامل نیز مدل سازگار را برمی‌گزیند. فقط یک کلید OpenRouter لازم است. ساخت کلید: https://openrouter.ai/keys", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = {
                    endpoint = "https://freemodel.in/v1"
                    model = "deepseek-v4.1-flash-1017"
                    apiKey = ""
                    connectionTestResult = null
                }, modifier = Modifier.fillMaxWidth()) { Text("تنظیم جایگزین FreeModel") }
                OutlinedTextField(value = endpoint, onValueChange = { endpoint = it }, label = { Text("نشانی پایه یا کامل API") }, singleLine = true)
                OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("نام مدل") }, singleLine = true)
                OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("کلید API این ارائه‌دهنده (خالی = حفظ کلید ذخیره‌شده همین ارائه‌دهنده)") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Text("کلید هر ارائه‌دهنده جداگانه و رمزگذاری‌شده روی دستگاه نگهداری می‌شود.", style = MaterialTheme.typography.labelSmall)
                OutlinedButton(
                    onClick = {
                        connectionTestResult = null
                        val keyToTest = apiKey.trim().ifBlank { AssistantSettings(context).apiKey().orEmpty() }
                        connectionTestRunning = true
                        scope.launch {
                            connectionTestResult = runCatching {
                                com.dastjerdi.phoneassistant.ai.AiConnectionProbe.test(endpoint, model, keyToTest)
                            }.fold(
                                onSuccess = { it },
                                onFailure = { "آزمون اتصال ناموفق: ${it.localizedMessage ?: "خطای نامشخص"}" }
                            )
                            connectionTestRunning = false
                        }
                    },
                    enabled = !connectionTestRunning && endpoint.isNotBlank() && model.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (connectionTestRunning) "در حال آزمایش اتصال واقعی..." else "آزمایش واقعی اتصال هوش مصنوعی")
                }
                connectionTestResult?.let {
                    Text(it, color = if (it.startsWith("اتصال واقعی موفق")) Color(0xFF67D6C1) else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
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
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.End) {
        Surface(Modifier.fillMaxWidth(0.94f), shape = MaterialTheme.shapes.large, color = Color(0xFF243442)) {
            Text(task.instruction, Modifier.padding(14.dp), color = Color.White, style = MaterialTheme.typography.bodyLarge)
        }
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = Color(0xFF141F2A)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("بزغاله", color = Color(0xFF67D6C1), style = MaterialTheme.typography.labelLarge)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(onClick = {}, label = { Text(task.status) })
                    Text(when (task.priority) { 2 -> "اولویت بالا"; 1 -> "مهم"; else -> "عادی" }, style = MaterialTheme.typography.labelSmall)
                }
                if (task.detail.isNotBlank()) {
                    Text(task.detail, color = Color(0xFFE5EAF0), style = MaterialTheme.typography.bodyMedium)
                    SpeakButton(task.detail)
                }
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
}


@Composable
private fun SpeakButton(text: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var engine by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(context) {
        val speaker = TextToSpeech(context) { }
        engine = speaker
        onDispose {
            speaker.stop()
            speaker.shutdown()
            engine = null
        }
    }
    TextButton(onClick = {
        engine?.let { speaker ->
            val language = speaker.setLanguage(Locale("fa", "IR"))
            if (language >= TextToSpeech.LANG_AVAILABLE) {
                speaker.speak(text, TextToSpeech.QUEUE_FLUSH, null, "bozghale_reply")
            } else {
                Toast.makeText(context, "صدای فارسی در موتور گفتار گوشی نصب نیست.", Toast.LENGTH_LONG).show()
            }
        }
    }) { Text("🔊 خواندن پاسخ") }
}
