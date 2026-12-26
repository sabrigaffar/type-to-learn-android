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
        val left: Int,
        val right: Int,
        val priority: Int, // 2 = strict chat bubble ID, 1 = normal visible message text
        val parentKey: Int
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
            "preview", "send", "attach", "emoji", "stickers", "gif", "back", "menu", "more options",
            "call", "video call", "voice call", "read", "delivered", "sent", "new messages",
            "اليوم", "أمس", "امس", "متصل الآن", "يكتب الآن...", "يكتب...", "مراسلة",
            "رسالة", "اكتب رسالة", "بحث", "مكالمة صوتية", "مكالمة فيديو", "رسالة صوتية",
            "معاينة", "إرسال", "ارسال", "مرفق", "إرفاق", "كاميرا", "ملصقات", "رجوع",
            "القائمة", "خيارات إضافية", "المزيد", "تراجع", "إغلاق", "مكالمة", "فيديو",
            "رسائل جديدة", "الرسائل غير المقروءة"
        )

        // Only prune whole subtrees for unmistakable non-chat chrome containers
        private val PRUNE_CONTAINER_IDS = listOf(
            "action_bar", "toolbar", "navigation_bar", "status_bar",
            "emoji_picker", "input_layout", "compose_bar", "bottom_bar",
            "conversation_header", "header_container"
        )

        // Skip only the leaf node's OWN text if its ID indicates metadata (never skip its children!)
        private val SKIP_LEAF_IDS = listOf(
            "date", "time", "status", "badge", "counter", "contact_name", "subtitle",
            "conversation_contact", "quoted_title", "quoted_name", "unread", "send",
            "voice_note", "emoji", "entry", "input", "preview"
        )

        // Strict chat bubble text IDs (removed ambiguous "caption" so UI previews can't hijack results!)
        private val STRICT_MESSAGE_IDS = listOf(
            "message_text", "msg_text", "chat_message_text", "text_message", "bubble_text"
        )

        // UI widget classes that hold button labels (like "معاينة" / "Preview"), never chat messages
        private val SKIP_WIDGET_CLASSES = setOf(
            "android.widget.Button",
            "android.widget.ImageButton",
            "android.widget.ImageView",
            "android.widget.CheckBox",
            "android.widget.Switch",
            "android.widget.RadioButton",
            "android.widget.ToggleButton",
            "android.widget.EditText",
            "android.widget.ProgressBar",
            "android.widget.SeekBar"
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
            if (pkg.isNotEmpty() && pkg != packageName && !isIgnoredPackage(pkg)) {
                val fresh = extractVisibleMessages()
                // Avoid overwriting rich chat history with a tiny single UI label
                if (fresh.isNotEmpty() && (fresh.size >= 2 || fresh.first().length >= 12 || cachedMessages.isEmpty())) {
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

    private fun isIgnoredPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower == packageName.lowercase() ||
            lower.contains("systemui") ||
            lower.contains("inputmethod") ||
            lower.contains("launcher")
    }

    fun extractVisibleMessages(): List<String> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            val appWindows = windows?.filter {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    it.root != null &&
                    !isIgnoredPackage(it.root?.packageName?.toString() ?: "")
            }
            if (!appWindows.isNullOrEmpty()) {
                val sorted = appWindows.sortedByDescending {
                    val b = Rect()
                    it.getBoundsInScreen(b)
                    val areaScore = (b.width().toLong() * b.height().toLong()) / 1000L
                    areaScore + if (it.isActive || it.isFocused) 100_000L else 0L
                }
                for (w in sorted) {
                    w.root?.let { roots.add(it) }
                }
            }
        } catch (_: Exception) {}

        if (roots.isEmpty()) {
            try {
                rootInActiveWindow?.let { root ->
                    if (!isIgnoredPackage(root.packageName?.toString() ?: "")) {
                        roots.add(root)
                    }
                }
            } catch (_: Exception) {}
        }

        if (roots.isEmpty()) return emptyList()

        val displayMetrics = resources.displayMetrics
        val screenHeight = displayMetrics.heightPixels
        val topHeaderCutoff = (screenHeight * 0.10f).toInt()

        var bestMessages: List<String> = emptyList()
        var bestScore = -1

        // Scan ALL application windows and pick the one with the richest chat content
        for (root in roots) {
            val inputBoxTop = findEditableBoxTop(root, screenHeight)
            val bottomCutoff = if (inputBoxTop != null && inputBoxTop > topHeaderCutoff + 80) {
                inputBoxTop - 6
            } else {
                (screenHeight * 0.92f).toInt()
            }

            val candidates = mutableListOf<CandidateMsg>()
            val visitedCounter = IntArray(1)
            collectNodes(root, topHeaderCutoff, bottomCutoff, candidates, depth = 0, parentKey = 0, visited = visitedCounter)

            if (candidates.isEmpty()) continue

            val extracted = finalizeCandidates(candidates)
            if (extracted.isEmpty()) continue

            val score = extracted.sumOf { it.length } + extracted.size * 25
            if (score > bestScore) {
                bestScore = score
                bestMessages = extracted
            }
        }

        return bestMessages
    }

    private fun findEditableBoxTop(root: AccessibilityNodeInfo, screenHeight: Int): Int? {
        var foundTop: Int? = null
        var visited = 0
        fun dfs(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 35 || visited > 600) return
            visited++
            if (node.isEditable && node.isVisibleToUser) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.top > screenHeight * 0.25f && rect.height() > 20) {
                    if (foundTop == null || rect.top < foundTop!!) {
                        foundTop = rect.top
                    }
                }
                return
            }
            val count = node.childCount
            for (i in 0 until count) {
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                if (child != null) dfs(child, depth + 1)
            }
        }
        dfs(root, 0)
        return foundTop
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo?,
        topHeaderCutoff: Int,
        bottomCutoff: Int,
        out: MutableList<CandidateMsg>,
        depth: Int,
        parentKey: Int,
        visited: IntArray
    ) {
        if (node == null || depth > 60 || visited[0] > 2000) return
        visited[0]++

        // Skip editable input fields completely (user's own compose box)
        if (node.isEditable) return

        val viewId = node.viewIdResourceName?.lowercase() ?: ""
        if (viewId.isNotEmpty() && PRUNE_CONTAINER_IDS.any { viewId.contains(it) }) {
            return
        }

        val className = node.className?.toString() ?: ""
        val isButtonWidget = className in SKIP_WIDGET_CLASSES
        val isSkippedLeafId = viewId.isNotEmpty() && SKIP_LEAF_IDS.any { viewId.contains(it) }
        val isStrictMsgId = viewId.isNotEmpty() && STRICT_MESSAGE_IDS.any { viewId.contains(it) }

        val childCount = node.childCount
        val beforeChildOutSize = out.size
        val myNodeKey = System.identityHashCode(node)

        // Recurse into children first so we know if children already yielded message text
        for (i in 0 until childCount) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            if (child != null) {
                collectNodes(child, topHeaderCutoff, bottomCutoff, out, depth + 1, myNodeKey, visited)
            }
        }

        val childrenAddedText = out.size > beforeChildOutSize
        if (isButtonWidget || isSkippedLeafId) return

        // Prefer node.text; fall back to contentDescription ONLY when children didn't already provide text
        val directText = node.text?.toString()?.trim()
        val rawText = when {
            !directText.isNullOrEmpty() -> directText
            !childrenAddedText -> node.contentDescription?.toString()?.trim()
            else -> null
        }

        if (!rawText.isNullOrEmpty() && node.isVisibleToUser) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val centerY = (rect.top + rect.bottom) / 2
            val inChatViewport = rect.width() > 30 &&
                rect.height() > 14 &&
                centerY > topHeaderCutoff &&
                centerY < bottomCutoff

            if (inChatViewport && isMeaningfulMessage(rawText, isStrictMsgId)) {
                out.add(
                    CandidateMsg(
                        text = rawText,
                        bottom = rect.bottom,
                        top = rect.top,
                        left = rect.left,
                        right = rect.right,
                        priority = if (isStrictMsgId) 2 else 1,
                        parentKey = parentKey
                    )
                )
            }
        }
    }

    private fun finalizeCandidates(candidates: List<CandidateMsg>): List<String> {
        val strictOnes = candidates.filter { it.priority >= 2 }
        val generalMaxLen = candidates.maxOfOrNull { it.text.length } ?: 0
        val strictMaxLen = strictOnes.maxOfOrNull { it.text.length } ?: 0

        // Only lock onto strict IDs if they actually captured real messages (not a stray tiny label)
        val chosen = if (strictOnes.isNotEmpty() && (strictOnes.size >= 2 || strictMaxLen >= 15 || strictMaxLen >= generalMaxLen)) {
            strictOnes
        } else {
            candidates
        }

        // Order top-to-bottom so the LAST item is always the newest message at the bottom of the chat
        val sorted = chosen.sortedWith(compareBy<CandidateMsg> { it.top }.thenBy { it.bottom })

        // Merge consecutive paragraphs that belong to the exact same message container (common in WebView/custom chats)
        val merged = mutableListOf<CandidateMsg>()
        for (item in sorted) {
            val prev = merged.lastOrNull()
            if (prev != null) {
                if (prev.text == item.text) continue
                if (item.text.contains(prev.text) && prev.top >= item.top - 10 && prev.bottom <= item.bottom + 10) {
                    merged[merged.lastIndex] = item
                    continue
                }
                if (prev.text.contains(item.text) && item.top >= prev.top - 10 && item.bottom <= prev.bottom + 10) {
                    continue
                }
                val sameContainer = prev.parentKey != 0 && prev.parentKey == item.parentKey
                val smallVerticalGap = (item.top - prev.bottom) in -8..70
                val sameSide = kotlin.math.abs(prev.left - item.left) < 40
                if (sameContainer && smallVerticalGap && sameSide) {
                    merged[merged.lastIndex] = prev.copy(
                        text = "${prev.text}\n${item.text}",
                        bottom = maxOf(prev.bottom, item.bottom)
                    )
                    continue
                }
            }
            merged.add(item)
        }

        val result = merged.map { it.text }
        return if (result.size > 10) result.takeLast(10) else result
    }

    private fun isMeaningfulMessage(text: String, isStrictMsgId: Boolean): Boolean {
        val clean = text.trim()
        if (clean.length < 2) return false
        if (TIMESTAMP_REGEX.matches(clean)) return false
        if (PURE_NUMBERS_REGEX.matches(clean)) return false
        val lower = clean.lowercase()
        if (lower in NOISE_EXACT) return false
        if (lower.startsWith("last seen") || lower.startsWith("آخر ظهور")) return false
        // Reject tiny 1-word UI labels unless they came from an explicit chat message ID
        if (!isStrictMsgId && !clean.contains(' ') && clean.length <= 7) return false
        return clean.any { it.isLetter() }
    }
}
