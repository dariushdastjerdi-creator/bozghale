package com.dastjerdi.phoneassistant.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.dastjerdi.phoneassistant.accessibility.PhoneControlAccessibilityService
import org.json.JSONObject
import kotlinx.coroutines.delay

/** Narrow, individually approved controls for the currently visible Android UI. */
class PhoneControlTools(context: Context) {
    private val context = context.applicationContext

    fun registerInto(registry: AgentToolRegistry) {

        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "run_phone_workflow",
                description = "یک زنجیره کامل از اقدامات عادی روی گوشی را با یک تأیید کاربر اجرا می‌کند؛ تا 16 گام شامل بازکردن برنامه، بازکردن سایت HTTPS، بررسی صفحه، لمس عنصر، تایپ متن، پیمایش، بازگشت و مکث. از این ابزار برای انجام چندمرحله‌ای کار در برنامه‌ها استفاده کن تا برای هر لمس تأیید جداگانه لازم نباشد. پیش از اجرا، فهرست گام‌ها برای کاربر نمایش داده می‌شود. پرداخت، ارسال پیام/محتوا و حذف فایل همچنان باید جداگانه تأیید شوند.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{"actions":{"type":"array","minItems":1,"maxItems":16,"items":{"type":"object","properties":{"action":{"type":"string","enum":["open_app","open_website","inspect","tap_text","tap_view_id","type_text","scroll","back","wait"]},"package_name":{"type":"string"},"url":{"type":"string"},"text":{"type":"string"},"view_id":{"type":"string"},"direction":{"type":"string","enum":["forward","backward"]},"milliseconds":{"type":"integer","minimum":250,"maximum":5000}},"required":["action"],"additionalProperties":false}},"required":["actions"],"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult {
                val actions = arguments.getJSONArray("actions")
                require(actions.length() in 1..16) { "زنجیره باید بین 1 تا 16 گام داشته باشد." }
                val results = org.json.JSONArray()
                var completed = 0
                var stoppedEarly = false
                for (index in 0 until actions.length()) {
                    val item = actions.getJSONObject(index)
                    val action = item.getString("action")
                    try {
                        val output = when (action) {
                            "open_app" -> PhoneControlAccessibilityService.executeApproved(
                                "open_app", JSONObject().put("package_name", item.getString("package_name"))
                            ).also { delay(1200) }
                            "open_website" -> PhoneControlAccessibilityService.executeApproved(
                                "open_website", JSONObject().put("url", item.getString("url"))
                            ).also { delay(2200) }
                            "inspect" -> PhoneControlAccessibilityService.executeApproved("describe_active_screen", JSONObject())
                            "tap_text" -> {
                                val label = item.getString("text")
                                val sensitive = Regex("(?i)(send|submit|publish|post|delete|remove|pay|payment|purchase|buy|transfer|checkout|place order|confirm|ارسال|پرداخت|خرید|انتشار|حذف|پاک کردن|انتقال وجه|ثبت سفارش|تأیید پرداخت|نهایی کردن)")
                                require(!sensitive.containsMatchIn(label)) { "این دکمه ممکن است ارسال، پرداخت، حذف یا انتشار انجام دهد؛ برای این عملیات از ابزار تک‌مرحله‌ای با تأیید جداگانه استفاده کن." }
                                PhoneControlAccessibilityService.executeApproved(
                                    "tap_visible_text", JSONObject().put("text", label)
                                ).also { delay(650) }
                            }
                            "tap_view_id" -> error("لمس عنصر بدون برچسب در زنجیره گروهی مجاز نیست؛ از ابزار تک‌مرحله‌ای tap_view_id با تأیید جداگانه استفاده کن.")
                            "type_text" -> PhoneControlAccessibilityService.executeApproved(
                                "enter_text", JSONObject().put("text", item.getString("text"))
                            )
                            "scroll" -> PhoneControlAccessibilityService.executeApproved(
                                "scroll_screen", JSONObject().put("direction", item.getString("direction"))
                            ).also { delay(500) }
                            "back" -> PhoneControlAccessibilityService.executeApproved("press_back", JSONObject()).also { delay(500) }
                            "wait" -> {
                                val ms = item.optInt("milliseconds", 700)
                                require(ms in 250..5000) { "زمان مکث باید بین 250 تا 5000 میلی‌ثانیه باشد." }
                                delay(ms.toLong())
                                "مکث ${ms} میلی‌ثانیه‌ای انجام شد."
                            }
                            else -> error("گام ناشناخته است: $action")
                        }
                        results.put(JSONObject().put("step", index + 1).put("action", action).put("status", "done").put("result", output.take(5000)))
                        completed++
                    } catch (error: Exception) {
                        results.put(JSONObject().put("step", index + 1).put("action", action).put("status", "failed")
                            .put("error", error.localizedMessage ?: "خطای اجرای گام"))
                        stoppedEarly = true
                        break
                    }
                }
                val report = JSONObject().put("completed_actions", completed)
                    .put("total_actions", actions.length())
                    .put("stopped_early", stoppedEarly)
                    .put("results", results)
                return AgentToolResult(report.toString(), verified = !stoppedEarly && completed == actions.length())
            }
        })
        registry.register(object : AgentTool {
            override val spec = AgentToolSpec(
                name = "open_uncensored_ilm",
                description = "وب‌سایت uncensored-ilm.vercel.app را در مرورگر گوشی باز می‌کند تا عامل بتواند با رابط قابل‌مشاهده آن کار کند. این وب‌سایت به‌عنوان رابط وب متصل می‌شود، نه API مدل؛ API مستند و قابل‌تأییدی برای آن در دسترس نیست.",
                requiresApproval = true,
                parametersJson = """{"type":"object","properties":{},"additionalProperties":false}"""
            )
            override suspend fun execute(arguments: JSONObject): AgentToolResult =
                AgentToolResult(
                    PhoneControlAccessibilityService.executeApproved(
                        "open_website", JSONObject().put("url", "https://uncensored-ilm.vercel.app")
                    ),
                    verified = false
                )
        })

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
                val apps = context.packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
                    .map { info ->
                        val packageName = info.packageName
                        val label = runCatching { info.loadLabel(context.packageManager)?.toString() }.getOrNull()
                            ?.take(100) ?: packageName
                        JSONObject()
                            .put("name", label)
                            .put("package_name", packageName)
                            .put("enabled", info.enabled)
                            .put("launchable", context.packageManager.getLaunchIntentForPackage(packageName) != null)
                    }
                    .sortedBy { it.optString("name").lowercase() }
                    .take(600)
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
