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
