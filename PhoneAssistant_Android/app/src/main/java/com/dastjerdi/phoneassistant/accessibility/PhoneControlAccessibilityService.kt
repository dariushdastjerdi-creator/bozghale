package com.dastjerdi.phoneassistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * User-enabled, foreground UI control. Every action is individually approved by the user
 * through the agent's pending-action card before this service is called.
 */
class PhoneControlAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun executeOnUiThread(action: String, args: org.json.JSONObject): String {
        return when (action) {
            "describe_active_screen" -> {
                val root = rootInActiveWindow ?: error("صفحه فعال در دسترس نیست؛ ابتدا برنامه موردنظر را باز کن.")
                val rows = org.json.JSONArray()
                val queue = ArrayDeque<AccessibilityNodeInfo>()
                queue.add(root)
                var visited = 0
                while (queue.isNotEmpty() && visited < 250) {
                    val node = queue.removeFirst()
                    visited++
                    val label = (node.text?.toString() ?: node.contentDescription?.toString()).orEmpty().trim()
                    val viewId = node.viewIdResourceName.orEmpty()
                    if (label.isNotBlank() || viewId.isNotBlank() || node.isClickable || node.isEditable) {
                        rows.put(org.json.JSONObject()
                            .put("text", label.take(180))
                            .put("view_id", viewId.take(180))
                            .put("class", node.className?.toString()?.take(100) ?: "")
                            .put("clickable", node.isClickable)
                            .put("editable", node.isEditable)
                            .put("enabled", node.isEnabled))
                    }
                    for (index in 0 until node.childCount) node.getChild(index)?.let(queue::addLast)
                }
                org.json.JSONObject().put("elements", rows).put("visited_nodes", visited).toString()
            }
            "tap_view_id" -> {
                val viewId = args.getString("view_id").trim()
                require(viewId.matches(Regex("[A-Za-z0-9_:.]+"))) { "شناسه عنصر نامعتبر است." }
                val root = rootInActiveWindow ?: error("صفحه فعال در دسترس نیست.")
                val node = findNode(root) { it.viewIdResourceName == viewId }
                    ?: error("عنصر با شناسه «$viewId» در صفحه فعال پیدا نشد.")
                val clickable = generateSequence(node) { it.parent }.take(6).firstOrNull { it.isClickable } ?: node
                require(clickable.isEnabled && clickable.isClickable) { "عنصر پیدا شد اما قابل لمس یا فعال نیست." }
                require(clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "لمس عنصر توسط اندروید پذیرفته نشد." }
                "درخواست لمس عنصر با شناسه «$viewId» ارسال شد."
            }
            "press_back" -> {
                require(performGlobalAction(GLOBAL_ACTION_BACK)) { "اندروید فرمان بازگشت را نپذیرفت." }
                "فرمان بازگشت ارسال شد."
            }

            "tap_visible_text" -> {
                val label = args.getString("text").trim()
                require(label.isNotBlank() && label.length <= 120) { "متن هدف نامعتبر است." }
                val root = rootInActiveWindow ?: error("صفحه فعال در دسترس نیست؛ برنامه موردنظر را باز کن.")
                val node = findNode(root) { node ->
                    (node.text?.toString() ?: node.contentDescription?.toString())
                        ?.trim()?.equals(label, ignoreCase = true) == true
                } ?: error("عنصر قابل‌مشاهده با متن دقیق «$label» پیدا نشد.")
                val clickable = generateSequence(node) { it.parent }.take(6).firstOrNull { it.isClickable }
                    ?: node
                require(clickable.isEnabled && clickable.isClickable) { "عنصر پیدا شد اما قابل لمس یا فعال نیست." }
                require(clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "لمس عنصر توسط اندروید پذیرفته نشد." }
                "درخواست لمس عنصر «$label» به اندروید ارسال شد."
            }
            "enter_text" -> {
                val text = args.getString("text")
                require(text.length <= 2000) { "متن ورودی بیش از 2000 نویسه است." }
                val root = rootInActiveWindow ?: error("صفحه فعال در دسترس نیست.")
                val focused = findNode(root) { it.isFocused && (it.isEditable || it.className?.toString()?.contains("EditText", true) == true) }
                    ?: error("کادر متنی فعال پیدا نشد؛ ابتدا روی کادر موردنظر بزن.")
                require(!focused.isPassword) { "برای محافظت از گذرواژه‌ها و کدهای امنیتی، ورود متن در فیلدهای رمز عبور ممنوع است." }
                val bundle = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
                require(focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)) { "برنامه مقصد ورود متن را نپذیرفت." }
                "متن در کادر فعال وارد شد (0 نویسه)."
            }
            "scroll_screen" -> {
                val direction = args.getString("direction")
                require(direction == "forward" || direction == "backward") { "جهت پیمایش نامعتبر است." }
                val root = rootInActiveWindow ?: error("صفحه فعال در دسترس نیست.")
                val scrollable = findNode(root) { it.isScrollable } ?: root
                val actionId = if (direction == "forward") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                require(scrollable.performAction(actionId)) { "صفحه فعال پیمایش را نپذیرفت." }
                "درخواست پیمایش صفحه ارسال شد."
            }
            else -> error("عملیات دسترس‌پذیری ناشناخته است.")
        }
    }

    private fun findNode(root: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 500) {
            val node = queue.removeFirst()
            visited++
            if (predicate(node)) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::addLast)
        }
        return null
    }

    companion object {
        @Volatile private var instance: PhoneControlAccessibilityService? = null

        suspend fun executeApproved(action: String, args: org.json.JSONObject): String =
            withTimeout(12_000L) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine { continuation ->
                        val service = instance
                        if (service == null) {
                            continuation.resumeWith(Result.failure(IllegalStateException(
                                "سرویس کنترل گوشی فعال نیست. آن را در تنظیمات دسترس‌پذیری اندروید فعال کن."
                            )))
                        } else {
                            runCatching { service.executeOnUiThread(action, org.json.JSONObject(args.toString())) }
                                .onSuccess { continuation.resume(it) }
                                .onFailure { continuation.resumeWith(Result.failure(it)) }
                        }
                    }
                }
            }

        fun isEnabled(context: android.content.Context): Boolean {
            val manager = context.getSystemService(ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
            return manager.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo.serviceInfo.name == PhoneControlAccessibilityService::class.java.name }
        }
    }
}
