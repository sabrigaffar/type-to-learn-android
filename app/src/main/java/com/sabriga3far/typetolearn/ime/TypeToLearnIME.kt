package com.sabriga3far.typetolearn.ime

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import com.sabriga3far.typetolearn.R
import com.sabriga3far.typetolearn.data.InstantDictionary
import com.sabriga3far.typetolearn.data.StorageManager
import com.sabriga3far.typetolearn.engine.AudioPlayer
import com.sabriga3far.typetolearn.engine.TranslationEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TypeToLearnIME : InputMethodService() {

    private enum class LayoutMode { ARABIC, ARABIC_SHIFT, ENGLISH, ENGLISH_SHIFT, SYMBOLS }

    private lateinit var storage: StorageManager
    private lateinit var audioPlayer: AudioPlayer
    private val imeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var currentMode = LayoutMode.ARABIC
    private var rootView: View? = null
    private var keysContainer: LinearLayout? = null
    private var btnToggleTranslate: TextView? = null
    private var tvLearningChip: TextView? = null

    private var lastOriginalWord: String? = null
    private var lastTranslatedWord: String? = null
    private var lastSpeakLang: String = "en"

    private val reverseMap = mutableMapOf<String, String>()
    private val backspaceHandler = Handler(Looper.getMainLooper())
    private var isBackspaceHeld = false

    private val repeatBackspaceRunnable = object : Runnable {
        override fun run() {
            if (isBackspaceHeld) {
                currentInputConnection?.deleteSurroundingText(1, 0)
                backspaceHandler.postDelayed(this, 65)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        storage = StorageManager(this)
        audioPlayer = AudioPlayer(this)
        refreshReverseMap()
        currentMode = if (storage.sourceLang == "ar") LayoutMode.ARABIC else LayoutMode.ENGLISH
    }

    override fun onDestroy() {
        super.onDestroy()
        audioPlayer.release()
        imeScope.cancel()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        refreshReverseMap()
        updateToolbarState()
    }

    private fun refreshReverseMap() {
        reverseMap.clear()
        reverseMap.putAll(storage.getReverseLookupMap())
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.keyboard_view, null)
        rootView = view
        keysContainer = view.findViewById(R.id.keysContainer)
        btnToggleTranslate = view.findViewById(R.id.btnToggleTranslate)
        tvLearningChip = view.findViewById(R.id.tvLearningChip)

        // Toggle instant translation ON/OFF
        btnToggleTranslate?.setOnClickListener {
            vibrateLight()
            storage.isTranslationEnabled = !storage.isTranslationEnabled
            updateToolbarState()
            val msg = if (storage.isTranslationEnabled) "الترجمة الفورية مفعّلة ✓" else "الترجمة متوقفة ⏸"
            tvLearningChip?.text = msg
        }

        // Tap learning chip -> speak or show info
        tvLearningChip?.setOnClickListener {
            vibrateLight()
            val word = lastTranslatedWord
            if (!word.isNullOrEmpty()) {
                audioPlayer.speak(word, lastSpeakLang, imeScope)
            }
        }

        // Audio button
        view.findViewById<TextView>(R.id.btnSpeak)?.setOnClickListener {
            vibrateLight()
            val toSpeak = lastTranslatedWord ?: getWordBeforeCursor()
            if (!toSpeak.isNullOrEmpty()) {
                audioPlayer.speak(toSpeak, lastSpeakLang, imeScope)
            }
        }

        // Paste & Translate clipboard automatically
        view.findViewById<TextView>(R.id.btnPasteTranslate)?.setOnClickListener {
            vibrateLight()
            handlePasteAndTranslate()
        }

        // Translate entire sentence before cursor
        view.findViewById<TextView>(R.id.btnSentenceTranslate)?.setOnClickListener {
            vibrateLight()
            handleTranslateFullSentence()
        }

        updateToolbarState()
        renderKeyboard()
        return view
    }

    private fun updateToolbarState() {
        val enabled = storage.isTranslationEnabled
        val sl = storage.sourceLang.uppercase()
        val tl = storage.targetLang.uppercase()
        btnToggleTranslate?.apply {
            text = if (enabled) "⚡ $sl→$tl" else "⏸ $sl→$tl"
            setBackgroundResource(if (enabled) R.drawable.bg_pill_active else R.drawable.bg_pill_inactive)
            setTextColor(Color.parseColor(if (enabled) "#38BDF8" else "#94A3B8"))
        }
    }

    private fun renderKeyboard() {
        val container = keysContainer ?: return
        container.removeAllViews()

        val rows: List<List<String>> = when (currentMode) {
            LayoutMode.ARABIC -> listOf(
                listOf("ض", "ص", "ث", "ق", "ف", "غ", "ع", "ه", "خ", "ح", "ج"),
                listOf("ش", "س", "ي", "ب", "ل", "ا", "ت", "ن", "م", "ك", "ط"),
                listOf("⇧", "ئ", "ء", "ؤ", "ر", "لا", "ى", "ة", "و", "ز", "ظ", "⌫"),
                listOf("123", "🌐", "،", "SPACE", ".", "↵")
            )
            LayoutMode.ARABIC_SHIFT -> listOf(
                listOf("د", "ذ", "أ", "إ", "آ", "ً", "ٌ", "ٍ", "َ", "ُ", "ِ"),
                listOf("ش", "س", "ي", "ب", "ل", "أ", "ت", "ن", "م", "ك", "ط"),
                listOf("⇧", "ئ", "ء", "ؤ", "ر", "لأ", "ى", "ة", "و", "ز", "ظ", "⌫"),
                listOf("123", "🌐", "؟", "SPACE", "!", "↵")
            )
            LayoutMode.ENGLISH -> listOf(
                listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
                listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
                listOf("⇧", "z", "x", "c", "v", "b", "n", "m", "⌫"),
                listOf("123", "🌐", ",", "SPACE", ".", "↵")
            )
            LayoutMode.ENGLISH_SHIFT -> listOf(
                listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"),
                listOf("A", "S", "D", "F", "G", "H", "J", "K", "L"),
                listOf("⇧", "Z", "X", "C", "V", "B", "N", "M", "⌫"),
                listOf("123", "🌐", "?", "SPACE", "!", "↵")
            )
            LayoutMode.SYMBOLS -> listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
                listOf("@", "#", "\$", "_", "&", "-", "+", "(", ")", "/"),
                listOf("=", "*", "\"", "'", ":", ";", "!", "?", "⌫"),
                listOf("ABC", "🌐", ",", "SPACE", ".", "↵")
            )
        }

        val keyHeight = dpToPx(47)
        val marginPx = dpToPx(2.2f)

        for (rowKeys in rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    keyHeight
                ).apply {
                    topMargin = dpToPx(4)
                }
                gravity = Gravity.CENTER
            }

            for (key in rowKeys) {
                val weight = when (key) {
                    "SPACE" -> 4.2f
                    "⇧", "⌫", "123", "ABC", "↵" -> 1.45f
                    "🌐" -> 1.2f
                    else -> 1f
                }

                val isAction = key == "↵"
                val isSpecial = key in setOf("⇧", "⌫", "123", "ABC", "🌐", "،", ",", ".", "؟", "?", "!")

                val keyBtn = TextView(this).apply {
                    text = when (key) {
                        "SPACE" -> if (currentMode == LayoutMode.ARABIC || currentMode == LayoutMode.ARABIC_SHIFT) "مسافة" else "Space"
                        else -> key
                    }
                    gravity = Gravity.CENTER
                    setTextColor(
                        when {
                            isAction -> Color.WHITE
                            key == "⇧" && (currentMode == LayoutMode.ARABIC_SHIFT || currentMode == LayoutMode.ENGLISH_SHIFT) -> Color.parseColor("#38BDF8")
                            isSpecial -> Color.parseColor("#CBD5E1")
                            else -> Color.parseColor("#F8FAFC")
                        }
                    )
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, when {
                        key == "SPACE" -> 13f
                        key in setOf("123", "ABC") -> 12f
                        key in setOf("⇧", "⌫", "↵", "🌐") -> 17f
                        else -> 18f
                    })
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setBackgroundResource(
                        when {
                            isAction -> R.drawable.bg_key_action
                            isSpecial -> R.drawable.bg_key_special
                            else -> R.drawable.bg_key_normal
                        }
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply {
                        leftMargin = marginPx
                        rightMargin = marginPx
                    }
                    isClickable = true
                }

                if (key == "⌫") {
                    setupBackspaceKey(keyBtn)
                } else {
                    keyBtn.setOnClickListener {
                        vibrateLight()
                        handleKeyPress(key)
                    }
                }

                rowLayout.addView(keyBtn)
            }
            container.addView(rowLayout)
        }
    }

    private fun setupBackspaceKey(keyBtn: TextView) {
        keyBtn.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    vibrateLight()
                    handleSmartBackspace()
                    isBackspaceHeld = true
                    backspaceHandler.postDelayed(repeatBackspaceRunnable, 420)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    isBackspaceHeld = false
                    backspaceHandler.removeCallbacks(repeatBackspaceRunnable)
                    true
                }
                else -> false
            }
        }
    }

    private fun handleKeyPress(key: String) {
        val ic = currentInputConnection ?: return
        when (key) {
            "SPACE" -> handleSpaceWithInstantTranslation()
            "↵" -> {
                val action = currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
                if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                    ic.performEditorAction(action)
                } else {
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                }
            }
            "⇧" -> {
                currentMode = when (currentMode) {
                    LayoutMode.ARABIC -> LayoutMode.ARABIC_SHIFT
                    LayoutMode.ARABIC_SHIFT -> LayoutMode.ARABIC
                    LayoutMode.ENGLISH -> LayoutMode.ENGLISH_SHIFT
                    LayoutMode.ENGLISH_SHIFT -> LayoutMode.ENGLISH
                    LayoutMode.SYMBOLS -> LayoutMode.ENGLISH
                }
                renderKeyboard()
            }
            "123" -> {
                currentMode = LayoutMode.SYMBOLS
                renderKeyboard()
            }
            "ABC" -> {
                currentMode = if (storage.sourceLang == "ar") LayoutMode.ARABIC else LayoutMode.ENGLISH
                renderKeyboard()
            }
            "🌐" -> {
                currentMode = when (currentMode) {
                    LayoutMode.ARABIC, LayoutMode.ARABIC_SHIFT -> LayoutMode.ENGLISH
                    else -> LayoutMode.ARABIC
                }
                renderKeyboard()
            }
            else -> {
                ic.commitText(key, 1)
                if (currentMode == LayoutMode.ENGLISH_SHIFT) {
                    currentMode = LayoutMode.ENGLISH
                    renderKeyboard()
                } else if (currentMode == LayoutMode.ARABIC_SHIFT) {
                    currentMode = LayoutMode.ARABIC
                    renderKeyboard()
                }
            }
        }
    }

    // Core Feature 1: Instant non-blocking translation on Space
    private fun handleSpaceWithInstantTranslation() {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(80, 0)?.toString() ?: ""

        // Insert space immediately so typing never lags
        ic.commitText(" ", 1)

        if (!storage.isTranslationEnabled) return
        val sl = storage.sourceLang
        val tl = storage.targetLang
        if (sl == tl) return

        val regex = getWordRegex(sl)
        val match = regex.find(before) ?: return
        val originalWord = match.groupValues[1]
        if (originalWord.isBlank() || storage.isIgnored(originalWord)) return

        // 1) Instant 0ms offline cache / dictionary lookup
        val cached = storage.getCachedTranslation(originalWord, sl, tl)
        if (!cached.isNullOrBlank()) {
            replaceRecentWord(originalWord, cached)
            storage.recordTranslation(originalWord, sl, tl, cached)
            updateLearningBanner(originalWord, cached, tl)
            return
        }

        // 2) Async background translation (non-blocking)
        imeScope.launch {
            val translated = TranslationEngine.translate(originalWord, sl, tl)
            if (translated.isNotBlank() && !translated.equals(originalWord, ignoreCase = true)) {
                storage.recordTranslation(originalWord, sl, tl, translated)
                reverseMap[translated.trim().lowercase()] = originalWord
                replaceRecentWord(originalWord, translated)
                updateLearningBanner(originalWord, translated, tl)
            }
        }
    }

    private fun replaceRecentWord(originalWord: String, translated: String) {
        val ic = currentInputConnection ?: return
        val recent = ic.getTextBeforeCursor(120, 0)?.toString() ?: return
        val idx = recent.lastIndexOf(originalWord)
        if (idx == -1) return

        val tailAfterWord = recent.substring(idx + originalWord.length)
        val totalToDelete = recent.length - idx
        ic.beginBatchEdit()
        ic.deleteSurroundingText(totalToDelete, 0)
        ic.commitText(translated + tailAfterWord, 1)
        ic.endBatchEdit()
    }

    // Core Feature 2: Timeless Instant Backspace Revert (1st tap, multi-word aware, no timer)
    private fun handleSmartBackspace() {
        val ic = currentInputConnection ?: return

        // If user has highlighted text, delete selection normally
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            return
        }

        if (storage.isTranslationEnabled) {
            val before = ic.getTextBeforeCursor(80, 0)?.toString() ?: ""
            if (before.isNotEmpty()) {
                val sl = storage.sourceLang
                var checkEnd = before.length
                var trailingSpace = false
                if (before.endsWith(" ") && before.length >= 2 && isLetterChar(before[before.length - 2])) {
                    checkEnd -= 1
                    trailingSpace = true
                }

                if (checkEnd > 0 && isLetterChar(before[checkEnd - 1])) {
                    // Collect up to 4 word start boundaries backwards (handles "a little", "of course", etc.)
                    val wordStarts = mutableListOf<Int>()
                    var scan = checkEnd
                    repeat(4) {
                        if (scan <= 0) return@repeat
                        while (scan > 0 && isLetterChar(before[scan - 1])) scan--
                        wordStarts.add(scan)
                        if (scan > 0 && before[scan - 1] == ' ') {
                            scan--
                        } else {
                            return@repeat
                        }
                    }

                    // Try longest phrase match first
                    for (i in wordStarts.indices.reversed()) {
                        val st = wordStarts[i]
                        val candidate = before.substring(st, checkEnd).trim()
                        if (candidate.isEmpty() || InstantDictionary.looksLikeLang(candidate, sl)) continue
                        val orig = reverseMap[candidate.lowercase()]
                        if (!orig.isNullOrEmpty()) {
                            val charsToDelete = before.length - st
                            ic.beginBatchEdit()
                            ic.deleteSurroundingText(charsToDelete, 0)
                            ic.commitText(orig, 1)
                            ic.endBatchEdit()
                            tvLearningChip?.text = "↩ تمت الإعادة: $orig"
                            return
                        }
                    }
                }
            }
        }

        // Standard single-character deletion
        ic.deleteSurroundingText(1, 0)
    }

    // Core Feature 3: Paste & Translate from Clipboard
    private fun handlePasteAndTranslate() {
        val ic = currentInputConnection ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = cm.primaryClip
        if (clip == null || clip.itemCount == 0) {
            tvLearningChip?.text = "الحافظة فارغة"
            return
        }
        val text = clip.getItemAt(0).coerceToText(this)?.toString()?.trim() ?: ""
        if (text.isEmpty()) return

        val sl = storage.sourceLang
        val tl = storage.targetLang
        val isSource = InstantDictionary.looksLikeLang(text, sl)
        val fromLang = if (isSource) sl else tl
        val toLang = if (isSource) tl else sl

        tvLearningChip?.text = "جاري ترجمة النص الملصق..."
        imeScope.launch {
            val translated = TranslationEngine.translate(text, fromLang, toLang)
            ic.commitText(translated, 1)
            updateLearningBanner(text.take(18), translated.take(26), toLang)
        }
    }

    // Core Feature 4: Translate Full Sentence in Current Chat Box
    private fun handleTranslateFullSentence() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)?.toString()?.trim()
        val before = ic.getTextBeforeCursor(250, 0)?.toString() ?: ""
        val targetText = if (!selected.isNullOrEmpty()) selected else before.trim()
        if (targetText.isEmpty()) {
            tvLearningChip?.text = "اكتب جملة أولاً للترجمة السياقية"
            return
        }

        val sl = storage.sourceLang
        val tl = storage.targetLang
        val isSource = InstantDictionary.looksLikeLang(targetText, sl)
        val fromLang = if (isSource) sl else tl
        val toLang = if (isSource) tl else sl

        tvLearningChip?.text = "✨ جاري ترجمة الجملة..."
        imeScope.launch {
            val translated = TranslationEngine.translate(targetText, fromLang, toLang)
            if (!selected.isNullOrEmpty()) {
                ic.commitText(translated, 1)
            } else {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(before.length, 0)
                ic.commitText(translated, 1)
                ic.endBatchEdit()
            }
            updateLearningBanner("الجملة", translated, toLang)
        }
    }

    private fun updateLearningBanner(original: String, translated: String, langCode: String) {
        lastOriginalWord = original
        lastTranslatedWord = translated
        lastSpeakLang = langCode
        tvLearningChip?.text = "$original ⇄ $translated"
    }

    private fun getWordBeforeCursor(): String? {
        val before = currentInputConnection?.getTextBeforeCursor(60, 0)?.toString()?.trim() ?: return null
        return before.split(Regex("\\s+")).lastOrNull()
    }

    private fun getWordRegex(lang: String): Regex {
        return when (lang) {
            "ar", "fa", "ur" -> Regex("([\\u0600-\\u06FF]+)$")
            "ru" -> Regex("([\\u0400-\\u04FF]+)$")
            else -> Regex("([a-zA-Z\\u00C0-\\u024F']+)$")
        }
    }

    private fun isLetterChar(ch: Char): Boolean {
        return ch.isLetter() || ch == '\''
    }

    private fun vibrateLight() {
        if (!storage.isHapticEnabled) return
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(14, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(14)
            }
        } catch (_: Exception) {}
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), resources.displayMetrics
        ).toInt()
    }

    private fun dpToPx(dp: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics
        ).toInt()
    }
}
