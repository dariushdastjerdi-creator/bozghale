package com.dastjerdi.phoneassistant.agent

import android.content.Context
import android.content.Intent
import com.dastjerdi.phoneassistant.accessibility.PhoneControlAccessibilityService
import org.json.JSONObject

/** Narrow, individually approved controls for the currently visible Android UI. */
class PhoneControlTools(context: Context) {
    private val context = context.applicationContext

    fun registerInto(registry: AgentToolRegistry) {
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "describe_active_screen",
                description = "ساختار قابل‌دسترسی صفحه باز فعلی را می‌خواند تا عامل بتواند دکمه‌ها، متن‌ها و کادرهای ورودی را تشخیص دهد. برای حفظ حریم خصوصی هر بار تأیید کاربر لازم است.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{},"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult =
                AgentToolResult(PhoneControlAccessibilityService.executeApproved("describe_active_screen", arguments), verified = false)
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "tap_view_id",
                description = "عنصر رابط کاربری را با شناسه منبع دقیق که از بررسی صفحه به دست آمده لمس می‌کند. هر بار نیازمند تأیید کاربر است.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{"view_id":{"type":"string","description":"شناسه کامل view از خروجی بررسی صفحه"}},"required":["view_id"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult =
                AgentToolResult(PhoneControlAccessibilityService.executeApproved("tap_view_id", arguments), verified = false)
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "press_back",
                description = "فرمان بازگشت اندروید را در برنامه فعال اجرا می‌کند. هر بار نیازمند تأیید کاربر است.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{},"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult =
                AgentToolResult(PhoneControlAccessibilityService.executeApproved("press_back", arguments), verified = false)
        })

        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "list_installed_apps",
                description = "فهرست برنامه‌های قابل‌اجرا و نصب‌شده گوشی را همراه نام و شناسه بسته برمی‌گرداند تا عامل بتواند برنامه درست را پیدا و با تأیید کاربر باز کند.",
                parametersJson = """{"type":"object","properties":{},"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val apps = context.packageManager.queryIntentActivities(intent, 0)
                    .mapNotNull { info ->
                        val packageName = info.activityInfo?.packageName ?: return@mapNotNull null
                        val label = info.loadLabel(context.packageManager)?.toString()?.take(100) ?: packageName
                        JSONObject().put("name", label).put("package_name", packageName)
                    }
                    .distinctBy { it.optString("package_name") }
                    .sortedBy { it.optString("name").lowercase() }
                    .take(300)
                return AgentToolResult(JSONObject().put("count", apps.size).put("apps", org.json.JSONArray(apps)).toString(), verified = true)
            }
        })

        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "open_installed_app",
                description = "یک برنامه نصب‌شده را با شناسه بسته دقیق باز می‌کند. هر بار نیازمند تأیید صریح کاربر است.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{"package_name":{"type":"string","description":"شناسه بسته برنامه، مانند com.android.settings"}},"required":["package_name"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val packageName = arguments.getString("package_name").trim()
                require(packageName.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) { "شناسه بسته نامعتبر است." }
                val launch = context.packageManager.getLaunchIntentForPackage(packageName)
                    ?: error("برنامه نصب نیست یا نقطه ورود قابل اجرا ندارد: $packageName")
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                return AgentToolResult("درخواست بازکردن برنامه $packageName به اندروید ارسال شد؛ نمایش واقعی برنامه روی صفحه باید بررسی شود.", verified = false)
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "tap_visible_text",
                description = "عنصر قابل‌مشاهده با متن یا توضیح دسترس‌پذیری دقیق را در صفحه فعال لمس می‌کند. هر لمس نیازمند تأیید صریح کاربر است.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{"text":{"type":"string","description":"متن دقیق دکمه یا عنصر قابل‌مشاهده"}},"required":["text"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult =
                AgentToolResult(PhoneControlAccessibilityService.executeApproved("tap_visible_text", arguments), verified = false)
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "enter_text_in_focused_field",
                description = "متن را در کادر متنی که هم‌اکنون در برنامه مقصد فوکوس دارد وارد می‌کند؛ حداکثر 2000 نویسه. هر بار نیازمند تأیید صریح کاربر است.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{"text":{"type":"string","description":"متن موردنظر برای ورود در کادر فعال"}},"required":["text"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult =
                AgentToolResult(PhoneControlAccessibilityService.executeApproved("enter_text", arguments), verified = false)
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "scroll_active_screen",
                description = "صفحه فعال را یک گام به جلو یا عقب پیمایش می‌کند. هر بار نیازمند تأیید صریح کاربر است.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{"direction":{"type":"string","enum":["forward","backward"]}},"required":["direction"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult =
                AgentToolResult(PhoneControlAccessibilityService.executeApproved("scroll_screen", arguments), verified = false)
        })
    }
}
