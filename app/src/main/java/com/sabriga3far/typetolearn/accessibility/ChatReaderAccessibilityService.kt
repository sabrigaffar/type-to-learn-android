package com.sabriga3far.typetolearn.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class ChatReaderAccessibilityService : AccessibilityService() {

    private data class CandidateMsg(
        val text: String,
        val bottom: Int,
        val top: Int,
        val priority: Int // 2 = explicit chat message ID (WhatsApp/Telegram), 1 = generic readable bubble
    )

    companion object {
        @Volatile
        var instance: ChatReaderAccessibilityService? = null
            private set

        @Volatile
        private var cachedMessages: List<String> = emptyList()

        private val TIMESTAMP_REGEX = Regex(
            "^(\\d{1,2}:\\d{2}(\\s?[AaPp][Mm]|\\s?[صم])?|[٠-٩]{1,2}:[٠-٩]{2}(\\s?[صم])?)$"
        )
        private val PURE_NUMBERS_REGEX = Regex("^[\\d٠-٩\\s.,:/\\-+%]+$")
        private val NOISE_EXACT = setOf(
            "today", "yesterday", "online", "typing...", "message", "type a message",
            "search", "camera", "voice message", "missed voice call", "missed video call",
            "اليوم", "أمس", "امس", "متصل الآن", "يكتب الآن...", "يكتب...", "مراسلة",
            "رسالة", "اكتب رسالة", "بحث", "مكالمة صوتية", "مكالمة فيديو", "رسالة صوتية"
        )
        private val SKIP_ID_TOKENS = listOf(
            "entry", "input", "toolbar", "header", "title", "date", "time", "status",
            "badge", "footer", "counter", "action_bar", "contact_name", "subtitle",
            "conversation_contact", "quoted_title", "unread", "send", "voice_note", "emoji"
        )
        private val PRIORITY_ID_TOKENS = listOf(
            "message_text", "caption", "msg_text", "chat_message", "text_message", "bubble_text"
        )

        fun isServiceEnabled(context: Context): Boolean {
            if (instance != null) return true
            return try {
                val expected = ComponentName(context, ChatReaderAccessibilityService::class.java).flattenToString()
                val shortExpected = "${context.packageName}/.accessibility.ChatReaderAccessibilityService"
                val enabledServices = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: return false
                enabledServices.split(':').any {
                    it.equals(expected, ignoreCase = true) || it.equals(shortExpected, ignoreCase = true)
                }
            } catch (_: Exception) {
                false
            }
        }

        fun getLatestMessages(): List<String> {
            val svc = instance
            if (svc != null) {
                val fresh = svc.extractVisibleMessages()
                if (fresh.isNotEmpty()) {
                    cachedMessages = fresh
                    return fresh
                }
            }
            return cachedMessages
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            val pkg = event.packageName?.toString() ?: ""
            if (pkg.isNotEmpty() && pkg != packageName && !pkg.contains("systemui")) {
                val fresh = extractVisibleMessages()
                if (fresh.isNotEmpty()) {
                    cachedMessages = fresh
                }
            }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
    }

    fun extractVisibleMessages(): List<String> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            val appWindows = windows?.filter {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    it.root != null &&
                    it.root?.packageName?.toString() != packageName
            }
            if (!appWindows.isNullOrEmpty()) {
                val sorted = appWindows.sortedByDescending { if (it.isActive || it.isFocused) 1 else 0 }
                for (w in sorted) {
                    w.root?.let { roots.add(it) }
                }
            }
        } catch (_: Exception) {}

        if (roots.isEmpty()) {
            try {
                rootInActiveWindow?.let { root ->
                    if (root.packageName?.toString() != packageName) {
                        roots.add(root)
                    }
                }
            } catch (_: Exception) {}
        }

        if (roots.isEmpty()) return emptyList()

        val displayMetrics = resources.displayMetrics
        val screenHeight = displayMetrics.heightPixels
        val topHeaderCutoff = (screenHeight * 0.11f).toInt()
        val candidates = mutableListOf<CandidateMsg>()

        for (root in roots) {
            collectNodes(root, topHeaderCutoff, candidates, depth = 0)
            if (candidates.isNotEmpty()) break
        }

        if (candidates.isEmpty()) return emptyList()

        // Prefer explicit chat message bubbles when available (e.g. WhatsApp message_text)
        val priorityOnes = candidates.filter { it.priority >= 2 }
        val chosen = if (priorityOnes.isNotEmpty()) priorityOnes else candidates

        // Order top-to-bottom so the LAST item is always the newest message at the bottom of the chat
        val sortedByPosition = chosen.sortedWith(compareBy<CandidateMsg> { it.bottom }.thenBy { it.top })

        val result = mutableListOf<String>()
        for (item in sortedByPosition) {
            val clean = item.text
            if (result.lastOrNull() != clean) {
                result.add(clean)
            }
        }

        return if (result.size > 8) result.takeLast(8) else result
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo?,
        topHeaderCutoff: Int,
        out: MutableList<CandidateMsg>,
        depth: Int
    ) {
        if (node == null || depth > 28) return

        // Skip editable input fields completely (user's own compose box)
        if (node.isEditable) return

        val viewId = node.viewIdResourceName?.lowercase() ?: ""
        if (viewId.isNotEmpty() && SKIP_ID_TOKENS.any { viewId.contains(it) }) {
            return
        }

        val isPriority = viewId.isNotEmpty() && PRIORITY_ID_TOKENS.any { viewId.contains(it) }
        val rawText = node.text?.toString()?.trim()

        if (!rawText.isNullOrEmpty() && node.isVisibleToUser) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val validBounds = rect.width() > 30 && rect.height() > 16 && rect.bottom > topHeaderCutoff
            if (validBounds && isMeaningfulMessage(rawText, isPriority)) {
                out.add(
                    CandidateMsg(
                        text = rawText,
                        bottom = rect.bottom,
                        top = rect.top,
                        priority = if (isPriority) 2 else 1
                    )
                )
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            if (child != null) {
                collectNodes(child, topHeaderCutoff, out, depth + 1)
            }
        }
    }

    private fun isMeaningfulMessage(text: String, isPriority: Boolean): Boolean {
        val clean = text.trim()
        if (clean.length < 2) return false
        if (TIMESTAMP_REGEX.matches(clean)) return false
        if (PURE_NUMBERS_REGEX.matches(clean)) return false
        val lower = clean.lowercase()
        if (lower in NOISE_EXACT) return false
        if (lower.startsWith("last seen") || lower.startsWith("آخر ظهور")) return false
        if (!isPriority && clean.length < 4 && !clean.contains(' ')) return false
        return clean.any { it.isLetter() }
    }
}
