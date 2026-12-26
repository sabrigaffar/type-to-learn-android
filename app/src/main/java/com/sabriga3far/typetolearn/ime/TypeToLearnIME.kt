package com.sabriga3far.typetolearn.ime

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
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
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.provider.Settings
import com.sabriga3far.typetolearn.MainActivity
import com.sabriga3far.typetolearn.accessibility.ChatReaderAccessibilityService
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

class TypeToLearnIME : InputMethodService() {

    private enum class LayoutMode { ARABIC, ENGLISH, ENGLISH_SHIFT, ENGLISH_CAPS, SYMBOLS_1, SYMBOLS_2 }

    private data class KeySpec(
        val id: String,
        val label: String = id,
        val hint: String? = null,
        val weight: Float = 1f,
        val isSpecial: Boolean = false,
        val isAction: Boolean = false,
        val iconRes: Int? = null
    )

    private lateinit var storage: StorageManager
    private lateinit var audioPlayer: AudioPlayer
    private val imeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var currentMode = LayoutMode.ARABIC
    private var lastLetterMode = LayoutMode.ARABIC
    private var isEmojiOpen = false
    private var selectedEmojiCategory = 0

    private var rootView: View? = null
    private var keysContainer: LinearLayout? = null
    private var emojiPanel: LinearLayout? = null
    private var emojiCategoryBar: LinearLayout? = null
    private var emojiGridContainer: LinearLayout? = null
    private var btnEmojiBack: TextView? = null
    private var btnEmojiSpace: TextView? = null
    private var btnToggleTranslate: TextView? = null
    private var tvLearningChip: TextView? = null
    private var btnMic: ImageView? = null
    private var voicePanel: LinearLayout? = null
    private var voiceDraftScroll: ScrollView? = null
    private var tvVoiceDraft: TextView? = null
    private var btnVoiceCancel: TextView? = null
    private var btnVoiceToggleListen: TextView? = null
    private var btnVoiceConfirm: TextView? = null

    // Interactive Continuous Voice Dictation & Review state
    private var speechRecognizer: SpeechRecognizer? = null
    private var isVoicePanelOpen = false
    private var keepVoiceListening = false
    private var isVoiceListening = false
    private var isConfirmingVoice = false
    private var voiceSessionToken = 0
    private var consecutiveVoiceErrors = 0
    private var lastVoiceActivityMs = 0L
    private val voiceMaxIdleMs = 90_000L // Keep mic alive up to 90s of continuous silence
    private val voiceDraft = StringBuilder()
    private var voiceCursorPos = 0
    private var voicePartialText = ""

    private val voiceRestartRunnable = Runnable {
        if (isVoicePanelOpen && keepVoiceListening && !isVoiceListening) {
            startRecognizerSession(recreate = false)
        }
    }

    private val voiceRecreateRestartRunnable = Runnable {
        if (isVoicePanelOpen && keepVoiceListening && !isVoiceListening) {
            startRecognizerSession(recreate = true)
        }
    }

    private var lastTranslatedWord: String? = null
    private var lastSpeakLang: String = "en"
    private var lastShiftClickTime: Long = 0L

    private val reverseMap = mutableMapOf<String, String>()
    private val uiHandler = Handler(Looper.getMainLooper())
    private var isBackspaceHeld = false

    // Floating Popups: Key Preview, Long-Press Alternates Strip & Chat Reader Translation Popup
    private var previewPopup: PopupWindow? = null
    private var previewTextView: TextView? = null
    private var alternatesPopup: PopupWindow? = null
    private var chatReaderPopup: PopupWindow? = null
    private var chatMessages: List<String> = emptyList()
    private var chatMessageIndex: Int = 0
    private var chatShowOriginal: Boolean = false
    private var chatCurrentOriginal: String = ""
    private var chatCurrentLang: String = "en"
    private var chatPopupRequestId: Int = 0

    private val repeatBackspaceRunnable = object : Runnable {
        override fun run() {
            if (isBackspaceHeld) {
                if (isVoicePanelOpen) {
                    deleteCharInVoiceDraft()
                } else {
                    currentInputConnection?.deleteSurroundingText(1, 0)
                }
                uiHandler.postDelayed(this, 65)
            }
        }
    }

    // Long-press alternates (Arabic numbers, hamzas, lam-alef, punctuation & tashkeel; English numbers & punctuation)
    private val arabicAlternates: Map<String, List<String>> = mapOf(
        "ض" to listOf("١", "1"),
        "ص" to listOf("٢", "2"),
        "ث" to listOf("٣", "3"),
        "ق" to listOf("٤", "4"),
        "ف" to listOf("٥", "5", "ڤ"),
        "غ" to listOf("٦", "6"),
        "ع" to listOf("٧", "7"),
        "ه" to listOf("٨", "8", "ة"),
        "خ" to listOf("٩", "9"),
        "ح" to listOf("٠", "0"),
        "ج" to listOf("چ"),
        "ب" to listOf("پ"),
        "ا" to listOf("أ", "إ", "آ", "ٱ", "ء"),
        "ل" to listOf("لا", "لأ", "لإ", "لآ"),
        "ي" to listOf("ئ", "ى"),
        "ت" to listOf("ة"),
        "و" to listOf("ؤ"),
        "ك" to listOf("گ"),
        "د" to listOf("ذ"),
        "ط" to listOf("ظ"),
        "." to listOf("،", "؟", "!", ":", "؛", "ـ", "َ", "ُ", "ِ", "ّ", "ْ", "ً")
    )

    private val englishAlternates: Map<String, List<String>> = mapOf(
        "q" to listOf("1"), "Q" to listOf("1"),
        "w" to listOf("2"), "W" to listOf("2"),
        "e" to listOf("3"), "E" to listOf("3"),
        "r" to listOf("4"), "R" to listOf("4"),
        "t" to listOf("5"), "T" to listOf("5"),
        "y" to listOf("6"), "Y" to listOf("6"),
        "u" to listOf("7"), "U" to listOf("7"),
        "i" to listOf("8"), "I" to listOf("8"),
        "o" to listOf("9"), "O" to listOf("9"),
        "p" to listOf("0"), "P" to listOf("0"),
        "." to listOf(",", "?", "!", ":", ";", "-", "_", "@", "/")
    )

    private val emojiCategories: List<Pair<String, List<String>>> = listOf(
        "😊" to listOf(
            "😀", "😃", "😄", "😁", "😆", "😅", "🤣", "😂",
            "🙂", "😉", "😊", "😇", "🥰", "😍", "🤩", "😘",
            "😋", "😜", "🤪", "🤨", "🧐", "🤓", "😎", "🥳",
            "😏", "😒", "😞", "😔", "😟", "😕", "😢", "😭",
            "😤", "😠", "😡", "🤯", "😳", "😱", "😴", "🤔"
        ),
        "❤️" to listOf(
            "👍", "👎", "👏", "🙌", "🤝", "🙏", "✌️", "🤞",
            "👌", "💪", "👋", "🤚", "✋", "🫶", "❤️", "🧡",
            "💛", "💚", "💙", "💜", "🖤", "🤍", "💔", "❤️‍🔥",
            "💕", "💖", "💗", "💯", "💢", "💥", "💫", "💬"
        ),
        "🔥" to listOf(
            "🔥", "✨", "⭐", "🌟", "⚡", "🎉", "🎊", "🎈",
            "🎁", "🏆", "🥇", "🎯", "🚀", "💡", "📱", "💻",
            "⌨️", "🖥️", "📌", "📝", "📚", "📖", "🔔", "🔒",
            "🔑", "☕", "🍵", "🍕", "🍔", "🍓", "🌹", "🌙"
        ),
        "✅" to listOf(
            "✅", "❌", "⭕", "❗", "❓", "‼️", "⚠️", "🚫",
            "➡️", "⬅️", "⬆️", "⬇️", "🔄", "🔁", "➕", "➖",
            "✔️", "☑️", "🟢", "🔵", "🟡", "🔴", "🟠", "🟣",
            "🕐", "📅", "📍", "🏷️", "💎", "👑", "🌍", "🇪🇬"
        )
    )

    override fun onCreate() {
        super.onCreate()
        storage = StorageManager(this)
        audioPlayer = AudioPlayer(this)
        refreshReverseMap()
        currentMode = if (storage.sourceLang == "ar") LayoutMode.ARABIC else LayoutMode.ENGLISH
        lastLetterMode = currentMode
    }

    override fun onDestroy() {
        super.onDestroy()
        closeVoicePanel()
        dismissPopups()
        audioPlayer.release()
        imeScope.cancel()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        dismissPopups()
        refreshReverseMap()
        updateToolbarState()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        closeVoicePanel()
        dismissPopups()
    }

    private fun refreshReverseMap() {
        reverseMap.clear()
        reverseMap.putAll(storage.getReverseLookupMap())
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.keyboard_view, null)
        rootView = view
        keysContainer = view.findViewById(R.id.keysContainer)
        emojiPanel = view.findViewById(R.id.emojiPanel)
        emojiCategoryBar = view.findViewById(R.id.emojiCategoryBar)
        emojiGridContainer = view.findViewById(R.id.emojiGridContainer)
        btnEmojiBack = view.findViewById(R.id.btnEmojiBack)
        btnEmojiSpace = view.findViewById(R.id.btnEmojiSpace)
        btnToggleTranslate = view.findViewById(R.id.btnToggleTranslate)
        tvLearningChip = view.findViewById(R.id.tvLearningChip)

        // Toggle instant translation ON/OFF
        btnToggleTranslate?.setOnClickListener {
            vibrateLight()
            storage.isTranslationEnabled = !storage.isTranslationEnabled
            updateToolbarState()
            tvLearningChip?.text = if (storage.isTranslationEnabled) "الترجمة مفعّلة ✓" else "الترجمة متوقفة ⏸"
        }

        // Tap learning chip -> speak last translated word
        tvLearningChip?.setOnClickListener {
            vibrateLight()
            val word = lastTranslatedWord
            if (!word.isNullOrEmpty()) {
                audioPlayer.speak(word, lastSpeakLang, imeScope)
            }
        }

        // Read & Translate Last Chat Message Button
        view.findViewById<ImageView>(R.id.btnReadChat)?.setOnClickListener {
            vibrateLight()
            if (chatReaderPopup?.isShowing == true) {
                dismissChatReaderPopup()
            } else {
                openChatReaderPopup()
            }
        }

        // Audio button
        view.findViewById<ImageView>(R.id.btnSpeak)?.setOnClickListener {
            vibrateLight()
            val toSpeak = lastTranslatedWord ?: getWordBeforeCursor()
            if (!toSpeak.isNullOrEmpty()) {
                audioPlayer.speak(toSpeak, lastSpeakLang, imeScope)
            }
        }

        // Paste & Translate clipboard automatically
        view.findViewById<ImageView>(R.id.btnPasteTranslate)?.setOnClickListener {
            vibrateLight()
            handlePasteAndTranslate()
        }

        // Translate entire sentence before cursor
        view.findViewById<ImageView>(R.id.btnSentenceTranslate)?.setOnClickListener {
            vibrateLight()
            handleTranslateFullSentence()
        }

        // Prominent Voice Dictation Panel Views
        btnMic = view.findViewById(R.id.btnMic)
        voicePanel = view.findViewById(R.id.voicePanel)
        voiceDraftScroll = view.findViewById(R.id.voiceDraftScroll)
        tvVoiceDraft = view.findViewById(R.id.tvVoiceDraft)
        btnVoiceCancel = view.findViewById(R.id.btnVoiceCancel)
        btnVoiceToggleListen = view.findViewById(R.id.btnVoiceToggleListen)
        btnVoiceConfirm = view.findViewById(R.id.btnVoiceConfirm)

        // Tap anywhere inside voice draft to reposition cursor for manual editing
        tvVoiceDraft?.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val tv = v as TextView
                val layout = tv.layout
                if (layout != null && voiceDraft.isNotEmpty()) {
                    val x = (event.x - tv.totalPaddingLeft + tv.scrollX).coerceAtLeast(0f)
                    val y = (event.y - tv.totalPaddingTop + tv.scrollY).coerceAtLeast(0f)
                    val offset = tv.getOffsetForPosition(x, y)
                    // Account for the 1-char visual cursor '|' rendered at voiceCursorPos
                    val adjusted = if (offset > voiceCursorPos) offset - 1 else offset
                    voiceCursorPos = adjusted.coerceIn(0, voiceDraft.length)
                    if (keepVoiceListening || isVoiceListening) {
                        pauseVoiceListening()
                    }
                    renderVoiceDraft()
                }
            }
            true
        }

        // Toolbar Mic Button: opens voice panel & starts continuous dictation (or toggles pause/resume)
        btnMic?.setOnClickListener {
            vibrateLight()
            if (!isVoicePanelOpen) {
                openVoicePanelAndListen()
            } else if (keepVoiceListening || isVoiceListening) {
                pauseVoiceListening()
            } else {
                resumeVoiceListening()
            }
        }

        // Panel Pause/Resume Mic Button
        btnVoiceToggleListen?.setOnClickListener {
            vibrateLight()
            if (keepVoiceListening || isVoiceListening) {
                pauseVoiceListening()
            } else {
                resumeVoiceListening()
            }
        }

        // Panel Cancel Button
        btnVoiceCancel?.setOnClickListener {
            vibrateLight()
            closeVoicePanel()
        }

        // Panel Confirm Button (Translates if ON, or inserts Arabic/text as-is if OFF)
        btnVoiceConfirm?.setOnClickListener {
            vibrateLight()
            confirmVoiceDraft()
        }

        // Quick Settings Shortcut -> opens MainActivity
        view.findViewById<ImageView>(R.id.btnSettings)?.setOnClickListener {
            vibrateLight()
            dismissPopups()
            try {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (_: Exception) {}
        }

        // Emoji panel controls
        btnEmojiBack?.setOnClickListener {
            vibrateLight()
            toggleEmojiPanel(false)
        }
        btnEmojiSpace?.setOnClickListener {
            vibrateLight()
            handleSpaceWithInstantTranslation()
        }
        view.findViewById<ImageView>(R.id.btnEmojiBackspace)?.let { setupBackspaceView(it) }

        setupKeyPreviewPopup()
        updateToolbarState()
        renderKeyboard()
        return view
    }

    private fun setupKeyPreviewPopup() {
        val tv = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_key_preview)
            minWidth = dpToPx(46)
            minHeight = dpToPx(52)
            setPadding(dpToPx(10), dpToPx(4), dpToPx(10), dpToPx(4))
        }
        previewTextView = tv
        previewPopup = PopupWindow(
            tv,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false
        ).apply {
            isTouchable = false
            isClippingEnabled = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
    }

    private fun showKeyPreview(anchor: View, text: String) {
        val popup = previewPopup ?: return
        val tv = previewTextView ?: return
        val root = rootView ?: return
        if (root.windowToken == null) return
        try {
            tv.text = text
            tv.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val loc = IntArray(2)
            anchor.getLocationInWindow(loc)
            val x = loc[0] + (anchor.width - tv.measuredWidth) / 2
            val y = loc[1] - tv.measuredHeight - dpToPx(6)
            if (popup.isShowing) {
                popup.update(x, y, tv.measuredWidth, tv.measuredHeight)
            } else {
                popup.showAtLocation(root, Gravity.NO_GRAVITY, x, y)
            }
        } catch (_: Exception) {}
    }

    private fun hideKeyPreview() {
        try {
            if (previewPopup?.isShowing == true) {
                previewPopup?.dismiss()
            }
        } catch (_: Exception) {}
    }

    private fun showAlternatesStrip(anchor: View, alternates: List<String>) {
        val root = rootView ?: return
        if (root.windowToken == null || alternates.isEmpty()) return
        dismissAlternatesPopup()
        hideKeyPreview()

        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_popup_strip)
            setPadding(dpToPx(6), dpToPx(5), dpToPx(6), dpToPx(5))
        }

        val itemSize = dpToPx(38)
        for (alt in alternates) {
            val btn = TextView(this).apply {
                text = alt
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setBackgroundResource(R.drawable.bg_key_normal)
                layoutParams = LinearLayout.LayoutParams(itemSize, itemSize).apply {
                    marginStart = dpToPx(2)
                    marginEnd = dpToPx(2)
                }
                setOnClickListener {
                    vibrateLight()
                    commitAlternateText(alt)
                    dismissAlternatesPopup()
                }
            }
            strip.addView(btn)
        }

        strip.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )

        val popup = PopupWindow(
            strip,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            isOutsideTouchable = true
            isClippingEnabled = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        alternatesPopup = popup

        try {
            val loc = IntArray(2)
            anchor.getLocationInWindow(loc)
            val screenWidth = resources.displayMetrics.widthPixels
            val rawX = loc[0] + (anchor.width - strip.measuredWidth) / 2
            val clampedX = rawX.coerceIn(dpToPx(8), (screenWidth - strip.measuredWidth - dpToPx(8)).coerceAtLeast(dpToPx(8)))
            val y = loc[1] - strip.measuredHeight - dpToPx(8)
            popup.showAtLocation(root, Gravity.NO_GRAVITY, clampedX, y)
        } catch (_: Exception) {}
    }

    private fun commitAlternateText(alt: String) {
        if (isVoicePanelOpen) {
            insertTextInVoiceDraft(alt, pauseMic = true)
        } else {
            currentInputConnection?.commitText(alt, 1)
        }
        if (currentMode == LayoutMode.ENGLISH_SHIFT) {
            currentMode = LayoutMode.ENGLISH
            renderKeyboard()
        }
    }

    private fun dismissAlternatesPopup() {
        try {
            if (alternatesPopup?.isShowing == true) {
                alternatesPopup?.dismiss()
            }
        } catch (_: Exception) {}
        alternatesPopup = null
    }

    private fun dismissPopups() {
        hideKeyPreview()
        dismissAlternatesPopup()
        dismissChatReaderPopup()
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
        updateVoiceConfirmLabel()
    }

    private fun toggleEmojiPanel(open: Boolean) {
        isEmojiOpen = open
        dismissPopups()
        if (open) {
            keysContainer?.visibility = View.GONE
            emojiPanel?.visibility = View.VISIBLE
            btnEmojiBack?.text = if (lastLetterMode == LayoutMode.ARABIC) "أ ب ج" else "ABC"
            btnEmojiSpace?.text = if (lastLetterMode == LayoutMode.ARABIC) "العربية" else "Space"
            renderEmojiPanel()
        } else {
            emojiPanel?.visibility = View.GONE
            keysContainer?.visibility = View.VISIBLE
        }
    }

    private fun renderEmojiPanel() {
        val catBar = emojiCategoryBar ?: return
        val grid = emojiGridContainer ?: return
        catBar.removeAllViews()
        grid.removeAllViews()

        // Category Tabs
        emojiCategories.forEachIndexed { idx, (icon, _) ->
            val tab = TextView(this).apply {
                text = icon
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setBackgroundResource(if (idx == selectedEmojiCategory) R.drawable.bg_pill_active else R.drawable.bg_toolbar_icon)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginStart = dpToPx(3)
                    marginEnd = dpToPx(3)
                }
                setOnClickListener {
                    vibrateLight()
                    selectedEmojiCategory = idx
                    renderEmojiPanel()
                }
            }
            catBar.addView(tab)
        }

        // 8-column Emoji Grid
        val emojis = emojiCategories[selectedEmojiCategory].second
        val cols = 8
        val cellHeight = dpToPx(40)
        var i = 0
        while (i < emojis.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, cellHeight)
            }
            for (c in 0 until cols) {
                val emojiStr = emojis.getOrNull(i + c)
                val cell = TextView(this).apply {
                    text = emojiStr ?: ""
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                    if (emojiStr != null) {
                        setOnClickListener {
                            vibrateLight()
                            if (isVoicePanelOpen) {
                                insertTextInVoiceDraft(emojiStr, pauseMic = true)
                            } else {
                                currentInputConnection?.commitText(emojiStr, 1)
                            }
                        }
                    }
                }
                row.addView(cell)
            }
            grid.addView(row)
            i += cols
        }
    }

    private fun buildRowsForCurrentMode(): List<List<KeySpec>> {
        val isArabicBase = (currentMode == LayoutMode.ARABIC) ||
            ((currentMode == LayoutMode.SYMBOLS_1 || currentMode == LayoutMode.SYMBOLS_2) && lastLetterMode == LayoutMode.ARABIC)

        return when (currentMode) {
            LayoutMode.ARABIC -> listOf(
                // Row 1: Standard Gboard Arabic with ١-٠ long-press hints
                listOf(
                    KeySpec("ض", hint = "١"), KeySpec("ص", hint = "٢"), KeySpec("ث", hint = "٣"),
                    KeySpec("ق", hint = "٤"), KeySpec("ف", hint = "٥"), KeySpec("غ", hint = "٦"),
                    KeySpec("ع", hint = "٧"), KeySpec("ه", hint = "٨"), KeySpec("خ", hint = "٩"),
                    KeySpec("ح", hint = "٠"), KeySpec("ج")
                ),
                // Row 2: 11 letters
                listOf(
                    KeySpec("ش"), KeySpec("س"), KeySpec("ي"), KeySpec("ب"), KeySpec("ل"),
                    KeySpec("ا", hint = "أ"), KeySpec("ت"), KeySpec("ن"), KeySpec("م"),
                    KeySpec("ك"), KeySpec("ط")
                ),
                // Row 3: Standard Gboard Arabic WITH ذ and د, NO Shift!
                listOf(
                    KeySpec("ذ"), KeySpec("ء"), KeySpec("ؤ"), KeySpec("ر"), KeySpec("ى"),
                    KeySpec("ة"), KeySpec("و"), KeySpec("ز"), KeySpec("ظ"), KeySpec("د"),
                    KeySpec("BACKSPACE", weight = 1.35f, isSpecial = true, iconRes = R.drawable.ic_backspace)
                ),
                // Row 4: Localized bottom bar
                listOf(
                    KeySpec("SYMBOLS", label = "?٣٢١", weight = 1.4f, isSpecial = true),
                    KeySpec("EMOJI", hint = "،", weight = 1.25f, isSpecial = true, iconRes = R.drawable.ic_emoji),
                    KeySpec("GLOBE", weight = 1.2f, isSpecial = true, iconRes = R.drawable.ic_globe),
                    KeySpec("SPACE", label = "العربية", weight = 3.85f),
                    KeySpec(".", label = ".", hint = "؟", weight = 1.05f, isSpecial = true),
                    KeySpec("ENTER", weight = 1.45f, isAction = true, iconRes = R.drawable.ic_enter)
                )
            )

            LayoutMode.ENGLISH, LayoutMode.ENGLISH_SHIFT, LayoutMode.ENGLISH_CAPS -> {
                val upper = currentMode != LayoutMode.ENGLISH
                val shiftIcon = if (upper) R.drawable.ic_shift_filled else R.drawable.ic_shift
                fun k(ch: String, hint: String? = null): KeySpec {
                    val s = if (upper) ch.uppercase() else ch
                    return KeySpec(s, label = s, hint = hint)
                }
                listOf(
                    // Row 1: 10 keys with 1-0 long-press hints
                    listOf(
                        k("q", "1"), k("w", "2"), k("e", "3"), k("r", "4"), k("t", "5"),
                        k("y", "6"), k("u", "7"), k("i", "8"), k("o", "9"), k("p", "0")
                    ),
                    // Row 2: 9 keys + 0.5f side spacers = exact 10f alignment with Row 1!
                    listOf(
                        KeySpec("SPACER", weight = 0.5f),
                        k("a"), k("s"), k("d"), k("f"), k("g"), k("h"), k("j"), k("k"), k("l"),
                        KeySpec("SPACER", weight = 0.5f)
                    ),
                    // Row 3: 1.5f Shift + 7 letters + 1.5f Backspace = 10f exact alignment!
                    listOf(
                        KeySpec("SHIFT", weight = 1.5f, isSpecial = true, iconRes = shiftIcon),
                        k("z"), k("x"), k("c"), k("v"), k("b"), k("n"), k("m"),
                        KeySpec("BACKSPACE", weight = 1.5f, isSpecial = true, iconRes = R.drawable.ic_backspace)
                    ),
                    // Row 4
                    listOf(
                        KeySpec("SYMBOLS", label = "?123", weight = 1.4f, isSpecial = true),
                        KeySpec("EMOJI", hint = ",", weight = 1.25f, isSpecial = true, iconRes = R.drawable.ic_emoji),
                        KeySpec("GLOBE", weight = 1.2f, isSpecial = true, iconRes = R.drawable.ic_globe),
                        KeySpec("SPACE", label = "QWERTY", weight = 3.85f),
                        KeySpec(".", label = ".", hint = "?", weight = 1.05f, isSpecial = true),
                        KeySpec("ENTER", weight = 1.45f, isAction = true, iconRes = R.drawable.ic_enter)
                    )
                )
            }

            LayoutMode.SYMBOLS_1 -> listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { KeySpec(it) },
                listOf("@", "#", "\$", "_", "&", "-", "+", "(", ")", "/").map { KeySpec(it) },
                listOf(
                    KeySpec("SYMBOLS_MORE", label = "=\\<", weight = 1.45f, isSpecial = true),
                    KeySpec("*"), KeySpec("\""), KeySpec("'"), KeySpec(":"), KeySpec(";"),
                    KeySpec("!"), KeySpec(if (isArabicBase) "؟" else "?"),
                    KeySpec("BACKSPACE", weight = 1.45f, isSpecial = true, iconRes = R.drawable.ic_backspace)
                ),
                listOf(
                    KeySpec("ABC", label = if (isArabicBase) "أ ب ج" else "ABC", weight = 1.45f, isSpecial = true),
                    KeySpec(if (isArabicBase) "،" else ",", weight = 1.05f, isSpecial = true),
                    KeySpec("GLOBE", weight = 1.2f, isSpecial = true, iconRes = R.drawable.ic_globe),
                    KeySpec("SPACE", label = if (isArabicBase) "العربية" else "Space", weight = 4.2f),
                    KeySpec(".", weight = 1.05f, isSpecial = true),
                    KeySpec("ENTER", weight = 1.45f, isAction = true, iconRes = R.drawable.ic_enter)
                )
            )

            LayoutMode.SYMBOLS_2 -> listOf(
                listOf("١", "٢", "٣", "٤", "٥", "٦", "٧", "٨", "٩", "٠").map { KeySpec(it) },
                listOf("~", "`", "|", "•", "√", "π", "÷", "×", "{", "}").map { KeySpec(it) },
                listOf(
                    KeySpec("SYMBOLS", label = "123", weight = 1.45f, isSpecial = true),
                    KeySpec("["), KeySpec("]"), KeySpec("<"), KeySpec(">"),
                    KeySpec("%"), KeySpec("^"), KeySpec("="),
                    KeySpec("BACKSPACE", weight = 1.45f, isSpecial = true, iconRes = R.drawable.ic_backspace)
                ),
                listOf(
                    KeySpec("ABC", label = if (isArabicBase) "أ ب ج" else "ABC", weight = 1.45f, isSpecial = true),
                    KeySpec("،", weight = 1.05f, isSpecial = true),
                    KeySpec("GLOBE", weight = 1.2f, isSpecial = true, iconRes = R.drawable.ic_globe),
                    KeySpec("SPACE", label = if (isArabicBase) "العربية" else "Space", weight = 4.2f),
                    KeySpec(".", weight = 1.05f, isSpecial = true),
                    KeySpec("ENTER", weight = 1.45f, isAction = true, iconRes = R.drawable.ic_enter)
                )
            )
        }
    }

    private fun renderKeyboard() {
        val container = keysContainer ?: return
        container.removeAllViews()

        val rows = buildRowsForCurrentMode()
        val keyHeight = dpToPx(46)
        val marginPx = dpToPx(2f)

        for (rowKeys in rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    keyHeight
                ).apply {
                    topMargin = dpToPx(5)
                }
                gravity = Gravity.CENTER
            }

            for (spec in rowKeys) {
                if (spec.id == "SPACER") {
                    val spacer = View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, spec.weight)
                    }
                    rowLayout.addView(spacer)
                    continue
                }

                val keyFrame = FrameLayout(this).apply {
                    setBackgroundResource(
                        when {
                            spec.isAction -> R.drawable.bg_key_action
                            spec.isSpecial -> R.drawable.bg_key_special
                            else -> R.drawable.bg_key_normal
                        }
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, spec.weight).apply {
                        leftMargin = marginPx
                        rightMargin = marginPx
                    }
                    isClickable = true
                }

                if (spec.iconRes != null) {
                    val iconView = ImageView(this).apply {
                        setImageResource(spec.iconRes)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        val pad = when (spec.id) {
                            "GLOBE", "EMOJI" -> dpToPx(7)
                            "ENTER", "BACKSPACE", "SHIFT" -> dpToPx(9)
                            else -> dpToPx(10)
                        }
                        setPadding(pad, pad, pad, pad)
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            Gravity.CENTER
                        )
                    }
                    keyFrame.addView(iconView)
                } else {
                    val mainLabel = TextView(this).apply {
                        text = spec.label
                        gravity = Gravity.CENTER
                        setTextColor(
                            when {
                                spec.isAction -> Color.WHITE
                                spec.id == "SPACE" -> Color.parseColor("#CBD5E1")
                                spec.isSpecial -> Color.parseColor("#CBD5E1")
                                else -> Color.parseColor("#F8FAFC")
                            }
                        )
                        setTextSize(
                            TypedValue.COMPLEX_UNIT_SP,
                            when (spec.id) {
                                "SPACE" -> 13f
                                "SYMBOLS", "ABC", "SYMBOLS_MORE" -> 12f
                                else -> 18.5f
                            }
                        )
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            Gravity.CENTER
                        )
                    }
                    keyFrame.addView(mainLabel)
                }

                // Subtle top-right hint (numbers ١-٠ / 1-0, punctuation ؟ / ?, comma ، / ,)
                if (!spec.hint.isNullOrEmpty()) {
                    val hintView = TextView(this).apply {
                        text = spec.hint
                        setTextColor(Color.parseColor("#94A3B8"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            Gravity.TOP or Gravity.END
                        ).apply {
                            topMargin = dpToPx(2)
                            marginEnd = dpToPx(3)
                        }
                    }
                    keyFrame.addView(hintView)
                }

                // Attach touch/click behaviors
                when (spec.id) {
                    "BACKSPACE" -> setupBackspaceView(keyFrame)
                    "EMOJI" -> setupEmojiKeyTouch(keyFrame, spec.hint)
                    "SPACE", "ENTER", "SHIFT", "SYMBOLS", "SYMBOLS_MORE", "ABC", "GLOBE" -> {
                        keyFrame.setOnClickListener {
                            vibrateLight()
                            handleSpecialKey(spec.id)
                        }
                    }
                    else -> setupCharacterKeyTouch(keyFrame, spec)
                }

                rowLayout.addView(keyFrame)
            }
            container.addView(rowLayout)
        }
    }

    private fun setupEmojiKeyTouch(keyView: View, commaChar: String?) {
        var longPressed = false
        val longPressRunnable = Runnable {
            longPressed = true
            vibrateLight()
            if (!commaChar.isNullOrEmpty()) {
                if (isVoicePanelOpen) {
                    insertTextInVoiceDraft(commaChar, pauseMic = true)
                } else {
                    currentInputConnection?.commitText(commaChar, 1)
                }
            }
        }
        keyView.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    longPressed = false
                    uiHandler.postDelayed(longPressRunnable, 340)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    uiHandler.removeCallbacks(longPressRunnable)
                    if (!longPressed) {
                        vibrateLight()
                        toggleEmojiPanel(true)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    uiHandler.removeCallbacks(longPressRunnable)
                    true
                }
                else -> false
            }
        }
    }

    private fun setupCharacterKeyTouch(keyView: View, spec: KeySpec) {
        val alternates = getAlternatesForKey(spec.id)
        var longPressed = false

        val longPressRunnable = Runnable {
            if (alternates.isNotEmpty()) {
                longPressed = true
                vibrateLight()
                if (alternates.size == 1) {
                    hideKeyPreview()
                    commitAlternateText(alternates[0])
                } else {
                    showAlternatesStrip(keyView, alternates)
                }
            }
        }

        keyView.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    longPressed = false
                    vibrateLight()
                    if (!spec.isSpecial) {
                        showKeyPreview(v, spec.label)
                    }
                    if (alternates.isNotEmpty()) {
                        uiHandler.postDelayed(longPressRunnable, 320)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    uiHandler.removeCallbacks(longPressRunnable)
                    hideKeyPreview()
                    if (!longPressed) {
                        commitCharacterKey(spec.id)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    uiHandler.removeCallbacks(longPressRunnable)
                    hideKeyPreview()
                    true
                }
                else -> false
            }
        }
    }

    private fun getAlternatesForKey(keyId: String): List<String> {
        return when (currentMode) {
            LayoutMode.ARABIC -> arabicAlternates[keyId] ?: emptyList()
            LayoutMode.ENGLISH, LayoutMode.ENGLISH_SHIFT, LayoutMode.ENGLISH_CAPS -> englishAlternates[keyId] ?: emptyList()
            else -> emptyList()
        }
    }

    private fun commitCharacterKey(ch: String) {
        dismissChatReaderPopup()
        if (isVoicePanelOpen) {
            insertTextInVoiceDraft(ch, pauseMic = true)
        } else {
            currentInputConnection?.commitText(ch, 1)
        }
        if (currentMode == LayoutMode.ENGLISH_SHIFT) {
            currentMode = LayoutMode.ENGLISH
            renderKeyboard()
        }
    }

    private fun setupBackspaceView(keyView: View) {
        keyView.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    vibrateLight()
                    handleSmartBackspace()
                    isBackspaceHeld = true
                    uiHandler.postDelayed(repeatBackspaceRunnable, 420)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    isBackspaceHeld = false
                    uiHandler.removeCallbacks(repeatBackspaceRunnable)
                    true
                }
                else -> false
            }
        }
    }

    private fun handleSpecialKey(keyId: String) {
        dismissChatReaderPopup()
        val ic = currentInputConnection ?: return
        when (keyId) {
            "SPACE" -> handleSpaceWithInstantTranslation()
            "ENTER" -> {
                if (isVoicePanelOpen) {
                    confirmVoiceDraft()
                    return
                }
                val action = currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
                if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                    ic.performEditorAction(action)
                } else {
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                }
            }
            "SHIFT" -> {
                val now = System.currentTimeMillis()
                currentMode = when (currentMode) {
                    LayoutMode.ENGLISH -> LayoutMode.ENGLISH_SHIFT
                    LayoutMode.ENGLISH_SHIFT -> {
                        if (now - lastShiftClickTime < 350) LayoutMode.ENGLISH_CAPS else LayoutMode.ENGLISH
                    }
                    LayoutMode.ENGLISH_CAPS -> LayoutMode.ENGLISH
                    else -> LayoutMode.ENGLISH
                }
                lastShiftClickTime = now
                renderKeyboard()
            }
            "SYMBOLS" -> {
                currentMode = LayoutMode.SYMBOLS_1
                renderKeyboard()
            }
            "SYMBOLS_MORE" -> {
                currentMode = LayoutMode.SYMBOLS_2
                renderKeyboard()
            }
            "ABC" -> {
                currentMode = lastLetterMode
                renderKeyboard()
            }
            "GLOBE" -> {
                currentMode = if (currentMode == LayoutMode.ARABIC) {
                    lastLetterMode = LayoutMode.ENGLISH
                    LayoutMode.ENGLISH
                } else {
                    lastLetterMode = LayoutMode.ARABIC
                    LayoutMode.ARABIC
                }
                renderKeyboard()
            }
        }
    }

    // Core Feature 1: Instant non-blocking translation on Space
    private fun handleSpaceWithInstantTranslation() {
        if (isVoicePanelOpen) {
            insertTextInVoiceDraft(" ", pauseMic = true)
            return
        }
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
        if (isVoicePanelOpen) {
            if (keepVoiceListening || isVoiceListening) {
                pauseVoiceListening()
            }
            deleteCharInVoiceDraft()
            return
        }
        val ic = currentInputConnection ?: return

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
                if (before.endsWith(" ") && before.length >= 2 && isLetterChar(before[before.length - 2])) {
                    checkEnd -= 1
                }

                if (checkEnd > 0 && isLetterChar(before[checkEnd - 1])) {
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
                            tvLearningChip?.text = "↩ $orig"
                            return
                        }
                    }
                }
            }
        }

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

        tvLearningChip?.text = "جاري الترجمة..."
        imeScope.launch {
            val translated = TranslationEngine.translate(text, fromLang, toLang)
            ic.commitText(translated, 1)
            updateLearningBanner(text.take(16), translated.take(24), toLang)
        }
    }

    // Core Feature 4: Translate Full Sentence in Current Chat Box
    private fun handleTranslateFullSentence() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)?.toString()?.trim()
        val before = ic.getTextBeforeCursor(250, 0)?.toString() ?: ""
        val targetText = if (!selected.isNullOrEmpty()) selected else before.trim()
        if (targetText.isEmpty()) {
            tvLearningChip?.text = "اكتب جملة أولاً"
            return
        }

        val sl = storage.sourceLang
        val tl = storage.targetLang
        val isSource = InstantDictionary.looksLikeLang(targetText, sl)
        val fromLang = if (isSource) sl else tl
        val toLang = if (isSource) tl else sl

        tvLearningChip?.text = "جاري ترجمة الجملة..."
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


    // Core Feature 5: Prominent Interactive Continuous Voice Dictation + Manual Edit + Confirm
    private fun openVoicePanelAndListen() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            tvLearningChip?.text = "امنح إذن الميكروفون..."
            try {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(MainActivity.EXTRA_REQUEST_MIC, true)
                }
                startActivity(intent)
            } catch (_: Exception) {}
            return
        }

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvLearningChip?.text = "خدمة الصوت غير متاحة على الجهاز"
            return
        }

        if (isEmojiOpen) {
            toggleEmojiPanel(false)
        }
        dismissPopups()

        isVoicePanelOpen = true
        isConfirmingVoice = false
        consecutiveVoiceErrors = 0
        lastVoiceActivityMs = System.currentTimeMillis()
        voiceDraft.setLength(0)
        voiceCursorPos = 0
        voicePartialText = ""

        voicePanel?.visibility = View.VISIBLE
        updateVoiceConfirmLabel()
        renderVoiceDraft()

        keepVoiceListening = true
        startRecognizerSession(recreate = true)
    }

    private fun resumeVoiceListening() {
        if (!isVoicePanelOpen || isConfirmingVoice) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            openVoicePanelAndListen()
            return
        }
        consecutiveVoiceErrors = 0
        lastVoiceActivityMs = System.currentTimeMillis()
        keepVoiceListening = true
        startRecognizerSession(recreate = true)
    }

    private fun pauseVoiceListening(statusOverride: String? = null) {
        voiceSessionToken++
        keepVoiceListening = false
        isVoiceListening = false
        uiHandler.removeCallbacks(voiceRestartRunnable)
        uiHandler.removeCallbacks(voiceRecreateRestartRunnable)

        // Preserve any partial speech already displayed so user doesn't lose words on pause
        if (voicePartialText.isNotBlank()) {
            appendSpokenSegmentToDraft(voicePartialText.trim())
            voicePartialText = ""
        }

        destroySpeechRecognizer()
        updateMicButtonVisual(listening = false, statusOverride = statusOverride)
        renderVoiceDraft()
    }

    private fun closeVoicePanel() {
        voiceSessionToken++
        keepVoiceListening = false
        isVoiceListening = false
        isVoicePanelOpen = false
        isConfirmingVoice = false
        consecutiveVoiceErrors = 0
        uiHandler.removeCallbacks(voiceRestartRunnable)
        uiHandler.removeCallbacks(voiceRecreateRestartRunnable)
        destroySpeechRecognizer()

        voiceDraft.setLength(0)
        voiceCursorPos = 0
        voicePartialText = ""
        voicePanel?.visibility = View.GONE
        updateMicButtonVisual(listening = false)
    }

    private fun destroySpeechRecognizer() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
    }

    private fun buildVoiceIntent(): Intent {
        val translateActive = storage.isTranslationEnabled && storage.sourceLang != storage.targetLang
        val listenLangCode = if (translateActive) {
            storage.sourceLang
        } else {
            if (currentMode == LayoutMode.ARABIC) "ar" else "en"
        }
        val listenLocale = langCodeToSpeechLocale(listenLangCode)

        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, listenLocale)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, listenLocale)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // Generous silence windows so the mic stays open comfortably while thinking
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 60000L)
        }
    }

    private fun startRecognizerSession(recreate: Boolean) {
        if (!isVoicePanelOpen || !keepVoiceListening) return
        uiHandler.removeCallbacks(voiceRestartRunnable)
        uiHandler.removeCallbacks(voiceRecreateRestartRunnable)

        // Auto-pause gracefully only after 90 seconds of total silence to preserve battery
        if (System.currentTimeMillis() - lastVoiceActivityMs > voiceMaxIdleMs) {
            pauseVoiceListening("🎤 متابعة الإملاء")
            return
        }

        val myToken = ++voiceSessionToken

        try {
            if (recreate || speechRecognizer == null) {
                destroySpeechRecognizer()
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
            }
            val recognizer = speechRecognizer ?: return

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (myToken != voiceSessionToken || !isVoicePanelOpen || !keepVoiceListening) return
                    isVoiceListening = true
                    updateMicButtonVisual(listening = true)
                    renderVoiceDraft()
                }

                override fun onBeginningOfSpeech() {
                    if (myToken != voiceSessionToken) return
                    lastVoiceActivityMs = System.currentTimeMillis()
                }

                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    if (myToken != voiceSessionToken) return
                    isVoiceListening = false

                    // Never lose already-displayed partial speech when a segment times out
                    if (voicePartialText.isNotBlank()) {
                        appendSpokenSegmentToDraft(voicePartialText.trim())
                        voicePartialText = ""
                        lastVoiceActivityMs = System.currentTimeMillis()
                    }

                    if (!isVoicePanelOpen) return

                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                            // Normal silence pause while user is thinking: keep listening seamlessly!
                            consecutiveVoiceErrors = 0
                            if (keepVoiceListening) {
                                if (System.currentTimeMillis() - lastVoiceActivityMs > voiceMaxIdleMs) {
                                    pauseVoiceListening("🎤 متابعة الإملاء")
                                } else {
                                    updateMicButtonVisual(listening = true)
                                    uiHandler.postDelayed(voiceRestartRunnable, 350)
                                }
                            }
                        }
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                            pauseVoiceListening("يلزم إذن الميكروفون")
                        }
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                            consecutiveVoiceErrors++
                            if (keepVoiceListening && consecutiveVoiceErrors <= 2) {
                                updateMicButtonVisual(listening = true)
                                uiHandler.postDelayed(voiceRecreateRestartRunnable, 700)
                            } else {
                                pauseVoiceListening("تحقق من الإنترنت — اضغط للمتابعة")
                            }
                        }
                        else -> {
                            // Transient recognizer errors (ERROR_AUDIO, ERROR_CLIENT, ERROR_RECOGNIZER_BUSY, ERROR_SERVER, etc.)
                            // Recreate cleanly after giving Android audio HAL time to release instead of shutting down immediately
                            consecutiveVoiceErrors++
                            if (keepVoiceListening && consecutiveVoiceErrors <= 4) {
                                updateMicButtonVisual(listening = true)
                                uiHandler.postDelayed(voiceRecreateRestartRunnable, 600)
                            } else {
                                pauseVoiceListening("🎤 متابعة الإملاء")
                            }
                        }
                    }
                    renderVoiceDraft()
                }

                override fun onResults(results: Bundle?) {
                    if (myToken != voiceSessionToken) return
                    isVoiceListening = false
                    consecutiveVoiceErrors = 0
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val spokenText = matches?.firstOrNull()?.trim() ?: ""
                    voicePartialText = ""

                    if (!isVoicePanelOpen) return

                    if (spokenText.isNotEmpty()) {
                        lastVoiceActivityMs = System.currentTimeMillis()
                        appendSpokenSegmentToDraft(spokenText)
                    }
                    renderVoiceDraft()

                    // Continuous mode: reuse the active recognizer cleanly without tearing down audio
                    if (keepVoiceListening) {
                        updateMicButtonVisual(listening = true)
                        uiHandler.postDelayed(voiceRestartRunnable, 320)
                    } else {
                        updateMicButtonVisual(listening = false)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (myToken != voiceSessionToken || !isVoicePanelOpen) return
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                    if (!partial.isNullOrEmpty()) {
                        lastVoiceActivityMs = System.currentTimeMillis()
                        voicePartialText = partial
                        renderVoiceDraft()
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            isVoiceListening = true
            updateMicButtonVisual(listening = true)
            recognizer.startListening(buildVoiceIntent())
        } catch (_: Exception) {
            isVoiceListening = false
            consecutiveVoiceErrors++
            if (keepVoiceListening && consecutiveVoiceErrors <= 3) {
                uiHandler.postDelayed(voiceRecreateRestartRunnable, 650)
            } else {
                pauseVoiceListening("تعذر تشغيل الميكروفون")
            }
        }
    }

    private fun appendSpokenSegmentToDraft(segment: String) {
        val clean = segment.trim()
        if (clean.isEmpty()) return

        val pos = voiceCursorPos.coerceIn(0, voiceDraft.length)
        val needLeadingSpace = pos > 0 && !voiceDraft[pos - 1].isWhitespace()
        val needTrailingSpace = pos < voiceDraft.length && !voiceDraft[pos].isWhitespace()

        val toInsert = buildString {
            if (needLeadingSpace) append(' ')
            append(clean)
            if (needTrailingSpace) append(' ')
        }
        voiceDraft.insert(pos, toInsert)
        voiceCursorPos = (pos + toInsert.length).coerceIn(0, voiceDraft.length)
    }

    private fun insertTextInVoiceDraft(text: String, pauseMic: Boolean) {
        if (pauseMic && (keepVoiceListening || isVoiceListening)) {
            pauseVoiceListening()
        }
        val pos = voiceCursorPos.coerceIn(0, voiceDraft.length)
        voiceDraft.insert(pos, text)
        voiceCursorPos = (pos + text.length).coerceIn(0, voiceDraft.length)
        renderVoiceDraft()
    }

    private fun deleteCharInVoiceDraft() {
        val pos = voiceCursorPos.coerceIn(0, voiceDraft.length)
        if (pos <= 0) return
        val delLen = if (pos >= 2 && Character.isLowSurrogate(voiceDraft[pos - 1])) 2 else 1
        val start = (pos - delLen).coerceAtLeast(0)
        voiceDraft.delete(start, pos)
        voiceCursorPos = start
        renderVoiceDraft()
    }

    private fun renderVoiceDraft() {
        val tv = tvVoiceDraft ?: return
        val pos = voiceCursorPos.coerceIn(0, voiceDraft.length)

        if (voiceDraft.isEmpty() && voicePartialText.isEmpty()) {
            val hint = if (keepVoiceListening || isVoiceListening) {
                "تكلّم الآن... سيظهر كلامك هنا للمراجعة والتعديل قبل الترجمة"
            } else {
                "اضغط المايك للإملاء أو اكتب للتعديل، ثم اضغط تأكيد"
            }
            val sb = SpannableStringBuilder(hint)
            sb.setSpan(ForegroundColorSpan(Color.parseColor("#64748B")), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            tv.text = sb
            return
        }

        val sb = SpannableStringBuilder()
        val before = voiceDraft.substring(0, pos)
        val after = voiceDraft.substring(pos)

        sb.append(before)

        if (voicePartialText.isNotEmpty()) {
            val needSpace = before.isNotEmpty() && !before.last().isWhitespace()
            val pStart = sb.length
            if (needSpace) sb.append(" ")
            sb.append(voicePartialText)
            sb.setSpan(
                ForegroundColorSpan(Color.parseColor("#7DD3FC")),
                pStart,
                sb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }

        // Visible cursor indicator so user always knows where edits/dictation go
        val cursorStart = sb.length
        sb.append("|")
        sb.setSpan(
            ForegroundColorSpan(Color.parseColor("#38BDF8")),
            cursorStart,
            cursorStart + 1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        sb.append(after)
        tv.text = sb

        voiceDraftScroll?.post {
            voiceDraftScroll?.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun confirmVoiceDraft() {
        if (!isVoicePanelOpen || isConfirmingVoice) return

        // Stop mic & merge any live partial text before confirming
        voiceSessionToken++
        keepVoiceListening = false
        isVoiceListening = false
        uiHandler.removeCallbacks(voiceRestartRunnable)
        uiHandler.removeCallbacks(voiceRecreateRestartRunnable)
        destroySpeechRecognizer()

        if (voicePartialText.isNotBlank()) {
            appendSpokenSegmentToDraft(voicePartialText.trim())
            voicePartialText = ""
        }

        val finalText = voiceDraft.toString().trim()
        if (finalText.isEmpty()) {
            closeVoicePanel()
            return
        }

        val ic = currentInputConnection
        if (ic == null) {
            closeVoicePanel()
            return
        }

        val translateActive = storage.isTranslationEnabled && storage.sourceLang != storage.targetLang
        if (translateActive) {
            isConfirmingVoice = true
            btnVoiceConfirm?.text = "جاري الترجمة..."
            val sl = storage.sourceLang
            val tl = storage.targetLang

            imeScope.launch {
                val translated = TranslationEngine.translate(finalText, sl, tl)
                val out = if (translated.isNotBlank()) translated else finalText
                currentInputConnection?.commitText("$out ", 1)
                storage.recordTranslation(finalText, sl, tl, out)
                reverseMap[out.trim().lowercase()] = finalText
                updateLearningBanner(finalText.take(18), out.take(26), tl)
                closeVoicePanel()
            }
        } else {
            // Translation is OFF -> insert the reviewed text directly as-is!
            ic.commitText("$finalText ", 1)
            lastTranslatedWord = finalText
            lastSpeakLang = if (InstantDictionary.looksLikeLang(finalText, "ar")) "ar" else "en"
            tvLearningChip?.text = "🎙️ $finalText"
            closeVoicePanel()
        }
    }

    private fun updateVoiceConfirmLabel() {
        if (isConfirmingVoice) return
        val translateActive = storage.isTranslationEnabled && storage.sourceLang != storage.targetLang
        btnVoiceConfirm?.text = if (translateActive) "✓ ترجمة" else "✓ إدراج"
    }

    private fun updateMicButtonVisual(listening: Boolean, statusOverride: String? = null) {
        btnMic?.apply {
            setBackgroundResource(if (listening) R.drawable.bg_mic_active else R.drawable.bg_pill_active)
            setImageResource(if (listening) R.drawable.ic_mic_active else R.drawable.ic_mic)
        }
        btnVoiceToggleListen?.apply {
            if (listening) {
                setBackgroundResource(R.drawable.bg_mic_active)
                setTextColor(Color.WHITE)
                text = "🎙️ يستمع... (إيقاف)"
            } else {
                setBackgroundResource(R.drawable.bg_pill_active)
                setTextColor(Color.parseColor("#38BDF8"))
                text = statusOverride ?: "🎤 متابعة الإملاء"
            }
        }
    }

    private fun langCodeToSpeechLocale(lang: String): String {
        return when (lang) {
            "ar" -> "ar-EG"
            "en" -> "en-US"
            "fr" -> "fr-FR"
            "de" -> "de-DE"
            "es" -> "es-ES"
            "tr" -> "tr-TR"
            "it" -> "it-IT"
            "ru" -> "ru-RU"
            else -> "en-US"
        }
    }


    // Core Feature 6: Floating Conversation Reader & Translator Popup (Closes on tapping ANY empty space!)
    private fun openChatReaderPopup() {
        val root = rootView ?: return
        if (root.windowToken == null) return

        dismissAlternatesPopup()
        hideKeyPreview()
        dismissChatReaderPopup()

        if (isVoicePanelOpen) {
            pauseVoiceListening()
        }

        val popupView = layoutInflater.inflate(R.layout.chat_reader_popup, null)
        val btnPrev = popupView.findViewById<TextView>(R.id.btnChatPrev)
        val btnNext = popupView.findViewById<TextView>(R.id.btnChatNext)
        val tvIndex = popupView.findViewById<TextView>(R.id.tvChatMsgIndex)
        val btnToggleOrig = popupView.findViewById<TextView>(R.id.btnChatToggleOriginal)
        val btnSpeak = popupView.findViewById<ImageView>(R.id.btnChatSpeak)
        val tvTranslated = popupView.findViewById<TextView>(R.id.tvChatTranslated)
        val origDivider = popupView.findViewById<View>(R.id.chatOriginalDivider)
        val tvOriginal = popupView.findViewById<TextView>(R.id.tvChatOriginal)
        val btnEnableAcc = popupView.findViewById<TextView>(R.id.btnEnableAccessibilityFromPopup)
        val scroll = popupView.findViewById<ScrollView>(R.id.chatScroll)

        val maxScrollHeight = dpToPx(150)

        fun updateOriginalVisibility() {
            val show = chatShowOriginal && chatCurrentOriginal.isNotBlank()
            origDivider.visibility = if (show) View.VISIBLE else View.GONE
            tvOriginal.visibility = if (show) View.VISIBLE else View.GONE
            btnToggleOrig.setBackgroundResource(if (chatShowOriginal) R.drawable.bg_pill_active else R.drawable.bg_pill_inactive)
            btnToggleOrig.setTextColor(Color.parseColor(if (chatShowOriginal) "#38BDF8" else "#CBD5E1"))
        }

        fun loadMessageAt(index: Int) {
            if (chatMessages.isEmpty()) return
            val safeIdx = index.coerceIn(0, chatMessages.size - 1)
            chatMessageIndex = safeIdx
            val msg = chatMessages[safeIdx]
            chatCurrentOriginal = msg

            val isLast = safeIdx == chatMessages.size - 1
            tvIndex.text = if (isLast) "آخر رسالة (${safeIdx + 1}/${chatMessages.size})" else "رسالة ${safeIdx + 1}/${chatMessages.size}"
            btnPrev.alpha = if (safeIdx > 0) 1f else 0.35f
            btnNext.alpha = if (safeIdx < chatMessages.size - 1) 1f else 0.35f

            tvOriginal.text = msg
            updateOriginalVisibility()

            val sl = storage.sourceLang
            val tl = storage.targetLang
            val looksSource = isPredominantlyLang(msg, sl)
            val fromLang = if (looksSource) sl else tl
            val toLang = if (looksSource) tl else sl
            chatCurrentLang = fromLang

            val reqId = ++chatPopupRequestId
            tvTranslated.text = "جاري الترجمة..."

            imeScope.launch {
                val translated = TranslationEngine.translate(msg, fromLang, toLang)
                if (reqId != chatPopupRequestId) return@launch
                val displayText = if (translated.isNotBlank()) translated else msg
                tvTranslated.text = displayText
                lastTranslatedWord = msg
                lastSpeakLang = fromLang

                scroll.post {
                    if (scroll.height > maxScrollHeight) {
                        val lp = scroll.layoutParams
                        lp.height = maxScrollHeight
                        scroll.layoutParams = lp
                    }
                    scroll.scrollTo(0, 0)
                }
            }
        }

        btnPrev.setOnClickListener {
            vibrateLight()
            if (chatMessageIndex > 0) loadMessageAt(chatMessageIndex - 1)
        }
        btnNext.setOnClickListener {
            vibrateLight()
            if (chatMessageIndex < chatMessages.size - 1) loadMessageAt(chatMessageIndex + 1)
        }
        btnToggleOrig.setOnClickListener {
            vibrateLight()
            chatShowOriginal = !chatShowOriginal
            updateOriginalVisibility()
        }
        btnSpeak.setOnClickListener {
            vibrateLight()
            if (chatCurrentOriginal.isNotBlank()) {
                audioPlayer.speak(chatCurrentOriginal, chatCurrentLang, imeScope)
            }
        }
        btnEnableAcc.setOnClickListener {
            vibrateLight()
            dismissChatReaderPopup()
            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (_: Exception) {}
        }

        val accEnabled = ChatReaderAccessibilityService.isServiceEnabled(this)
        val captured = if (accEnabled) ChatReaderAccessibilityService.getLatestMessages() else emptyList()

        if (captured.isNotEmpty()) {
            chatMessages = captured
            btnEnableAcc.visibility = View.GONE
            loadMessageAt(chatMessages.size - 1)
        } else if (!accEnabled) {
            btnPrev.visibility = View.GONE
            btnNext.visibility = View.GONE
            btnToggleOrig.visibility = View.GONE
            tvIndex.text = "قارئ المحادثات"
            btnEnableAcc.visibility = View.VISIBLE

            val clipText = getClipboardTextOrNull()
            if (!clipText.isNullOrBlank()) {
                chatMessages = listOf(clipText)
                loadMessageAt(0)
            } else {
                tvTranslated.text = "فعّل (Type to Learn — قارئ المحادثات) مرة واحدة من إعدادات إمكانية الوصول ليترجم آخر رسالة في واتساب بضغطة واحدة بدون نسخ."
            }
        } else {
            val clipText = getClipboardTextOrNull()
            if (!clipText.isNullOrBlank()) {
                chatMessages = listOf(clipText)
                loadMessageAt(0)
            } else {
                btnPrev.visibility = View.GONE
                btnNext.visibility = View.GONE
                tvIndex.text = "قارئ المحادثات"
                tvTranslated.text = "لم أجد رسائل نصية ظاهرة في هذه الشاشة حالياً. افتح محادثة (مثل واتساب) واضغط الزر مرة أخرى."
            }
        }

        val screenWidth = resources.displayMetrics.widthPixels
        val popupWidth = (screenWidth - dpToPx(14)).coerceAtLeast(dpToPx(260))

        val popup = PopupWindow(
            popupView,
            popupWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false
        ).apply {
            isTouchable = true
            isOutsideTouchable = true
            isClippingEnabled = true
            elevation = dpToPx(12).toFloat()
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setTouchInterceptor { _, event ->
                if (event.action == MotionEvent.ACTION_OUTSIDE) {
                    dismissChatReaderPopup()
                    true
                } else {
                    false
                }
            }
        }
        chatReaderPopup = popup

        try {
            val yOffset = root.height.coerceAtLeast(dpToPx(240)) + dpToPx(6)
            popup.showAtLocation(root, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, yOffset)
        } catch (_: Exception) {
            dismissChatReaderPopup()
        }
    }

    private fun isPredominantlyLang(text: String, lang: String): Boolean {
        return when (lang) {
            "ar", "fa", "ur" -> {
                val arCount = text.count { it in '\u0600'..'\u06FF' }
                val latinCount = text.count { it in 'a'..'z' || it in 'A'..'Z' }
                arCount > latinCount
            }
            "ru" -> {
                val ruCount = text.count { it in '\u0400'..'\u04FF' }
                val latinCount = text.count { it in 'a'..'z' || it in 'A'..'Z' }
                ruCount > latinCount
            }
            else -> InstantDictionary.looksLikeLang(text, lang)
        }
    }

    private fun getClipboardTextOrNull(): String? {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
            val clip = cm.primaryClip ?: return null
            if (clip.itemCount == 0) null else clip.getItemAt(0).coerceToText(this)?.toString()?.trim()?.ifEmpty { null }
        } catch (_: Exception) {
            null
        }
    }

    private fun dismissChatReaderPopup() {
        chatPopupRequestId++
        try {
            if (chatReaderPopup?.isShowing == true) {
                chatReaderPopup?.dismiss()
            }
        } catch (_: Exception) {}
        chatReaderPopup = null
    }

    private fun updateLearningBanner(original: String, translated: String, langCode: String) {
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
                vibrator.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(12)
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
