package com.sabriga3far.typetolearn

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.sabriga3far.typetolearn.accessibility.ChatReaderAccessibilityService
import com.sabriga3far.typetolearn.data.InstantDictionary
import com.sabriga3far.typetolearn.data.StorageManager
import com.sabriga3far.typetolearn.engine.AudioPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

class MainActivity : AppCompatActivity() {

    private lateinit var storage: StorageManager
    private lateinit var audioPlayer: AudioPlayer
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var panelHome: LinearLayout
    private lateinit var panelIgnore: LinearLayout
    private lateinit var panelWords: LinearLayout
    private lateinit var tabHome: TextView
    private lateinit var tabIgnore: TextView
    private lateinit var tabWords: TextView

    companion object {
        const val EXTRA_REQUEST_MIC = "extra_request_mic_permission"
    }

    private lateinit var tvSetupStatus: TextView
    private lateinit var setupCard: LinearLayout
    private lateinit var btnMicPermission: Button
    private lateinit var btnAccessibilitySetup: Button
    private var closeAfterMicGrant = false
    private lateinit var tvOfflineStats: TextView
    private lateinit var ignoreListContainer: LinearLayout
    private lateinit var wordsListContainer: LinearLayout
    private lateinit var etWordSearch: EditText

    private val micPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        updateMicPermissionButton()
        if (granted) {
            Toast.makeText(this, "✓ تم تفعيل الكتابة بالصوت بنجاح", Toast.LENGTH_SHORT).show()
            if (closeAfterMicGrant) {
                closeAfterMicGrant = false
                finish()
            }
        } else {
            closeAfterMicGrant = false
            Toast.makeText(this, "يلزم منح إذن الميكروفون للكتابة بالصوت", Toast.LENGTH_LONG).show()
        }
    }

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { os ->
                    os.write(storage.exportBackupJson().toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "✓ تم تصدير القاموس بنجاح", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(this, "تعذر حفظ الملف", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                val json = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                if (storage.importBackupJson(json)) {
                    refreshStats()
                    renderIgnoreList()
                    renderWordsList(etWordSearch.text.toString())
                    Toast.makeText(this, "✓ تم استيراد كلماتك بنجاح", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "ملف JSON غير صالح", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                Toast.makeText(this, "تعذر قراءة الملف", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        storage = StorageManager(this)
        audioPlayer = AudioPlayer(this)

        panelHome = findViewById(R.id.panelHome)
        panelIgnore = findViewById(R.id.panelIgnore)
        panelWords = findViewById(R.id.panelWords)
        tabHome = findViewById(R.id.tabHome)
        tabIgnore = findViewById(R.id.tabIgnore)
        tabWords = findViewById(R.id.tabWords)
        tvSetupStatus = findViewById(R.id.tvSetupStatus)
        setupCard = findViewById(R.id.setupCard)
        btnMicPermission = findViewById(R.id.btnMicPermission)
        btnAccessibilitySetup = findViewById(R.id.btnAccessibilitySetup)
        tvOfflineStats = findViewById(R.id.tvOfflineStats)
        ignoreListContainer = findViewById(R.id.ignoreListContainer)
        wordsListContainer = findViewById(R.id.wordsListContainer)
        etWordSearch = findViewById(R.id.etWordSearch)

        setupTabs()
        setupKeyboardOnboarding()
        setupLanguageSpinners()
        setupPreferences()
        setupIgnoreSection()
        setupWordsSection()
        setupSupportButton()
        handleMicRequestIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            handleMicRequestIntent(intent)
        }
    }

    private fun handleMicRequestIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_REQUEST_MIC, false) == true) {
            intent.removeExtra(EXTRA_REQUEST_MIC)
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                closeAfterMicGrant = true
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateKeyboardStatus()
        updateMicPermissionButton()
        updateAccessibilityButton()
        refreshStats()
        renderWordsList(etWordSearch.text.toString())
    }

    override fun onDestroy() {
        super.onDestroy()
        audioPlayer.release()
        uiScope.cancel()
    }

    private fun setupTabs() {
        fun selectTab(activeTab: TextView, activePanel: View) {
            listOf(tabHome, tabIgnore, tabWords).forEach {
                it.background = null
                it.setTextColor(Color.parseColor("#94A3B8"))
            }
            listOf(panelHome, panelIgnore, panelWords).forEach { it.visibility = View.GONE }

            activeTab.setBackgroundResource(R.drawable.bg_pill_active)
            activeTab.setTextColor(Color.parseColor("#38BDF8"))
            activePanel.visibility = View.VISIBLE
        }

        tabHome.setOnClickListener { selectTab(tabHome, panelHome) }
        tabIgnore.setOnClickListener {
            renderIgnoreList()
            selectTab(tabIgnore, panelIgnore)
        }
        tabWords.setOnClickListener {
            renderWordsList(etWordSearch.text.toString())
            selectTab(tabWords, panelWords)
        }
    }

    private fun setupKeyboardOnboarding() {
        findViewById<Button>(R.id.btnEnableKeyboard).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<Button>(R.id.btnSelectKeyboard).setOnClickListener {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
        btnMicPermission.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "✅ إذن الميكروفون مفعّل بالفعل", Toast.LENGTH_SHORT).show()
            } else {
                closeAfterMicGrant = false
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        btnAccessibilitySetup.setOnClickListener {
            if (ChatReaderAccessibilityService.isServiceEnabled(this)) {
                Toast.makeText(this, "✅ قراءة وترجمة المحادثات مفعّلة بالفعل", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "فعّل خيار (Type to Learn — قارئ المحادثات)", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        updateMicPermissionButton()
        updateAccessibilityButton()
    }

    private fun updateAccessibilityButton() {
        val enabled = ChatReaderAccessibilityService.isServiceEnabled(this)
        if (enabled) {
            btnAccessibilitySetup.text = "✅ قراءة وترجمة المحادثات مفعّلة"
            btnAccessibilitySetup.setBackgroundResource(R.drawable.bg_pill_active)
            btnAccessibilitySetup.setTextColor(Color.parseColor("#4ADE80"))
        } else {
            btnAccessibilitySetup.text = "💬 تفعيل قراءة وترجمة المحادثات (واتساب وغيره)"
            btnAccessibilitySetup.setBackgroundResource(R.drawable.bg_pill_inactive)
            btnAccessibilitySetup.setTextColor(Color.parseColor("#38BDF8"))
        }
    }

    private fun updateMicPermissionButton() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            btnMicPermission.text = "✅ إذن الكتابة بالصوت مفعّل"
            btnMicPermission.setBackgroundResource(R.drawable.bg_pill_active)
            btnMicPermission.setTextColor(Color.parseColor("#4ADE80"))
        } else {
            btnMicPermission.text = "🎤 تفعيل إذن الكتابة بالصوت (الميكروفون)"
            btnMicPermission.setBackgroundResource(R.drawable.bg_pill_inactive)
            btnMicPermission.setTextColor(Color.parseColor("#38BDF8"))
        }
    }

    private fun updateKeyboardStatus() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val defaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        val isSelected = defaultIme.contains(packageName)

        when {
            enabled && isSelected -> {
                tvSetupStatus.text = "✅ لوحة المفاتيح مفعّلة ومختارة وجاهزة للكتابة!"
                setupCard.setBackgroundResource(R.drawable.bg_card_active)
            }
            enabled -> {
                tvSetupStatus.text = "⚡ الكيبورد مفعّل — اضغط (2. اختيار الكيبورد) للبدء"
                setupCard.setBackgroundResource(R.drawable.bg_card)
            }
            else -> {
                tvSetupStatus.text = "إعداد لوحة المفاتيح (خطوتان فقط)"
                setupCard.setBackgroundResource(R.drawable.bg_card)
            }
        }
    }

    private fun setupLanguageSpinners() {
        val spinnerSource = findViewById<Spinner>(R.id.spinnerSourceLang)
        val spinnerTarget = findViewById<Spinner>(R.id.spinnerTargetLang)
        val btnSwap = findViewById<Button>(R.id.btnSwapLangs)

        val labels = InstantDictionary.supportedLanguages.map { it.second }
        val codes = InstantDictionary.supportedLanguages.map { it.first }

        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spinnerSource.adapter = adapter
        spinnerTarget.adapter = adapter

        spinnerSource.setSelection(codes.indexOf(storage.sourceLang).coerceAtLeast(0))
        spinnerTarget.setSelection(codes.indexOf(storage.targetLang).coerceAtLeast(1))

        spinnerSource.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                (view as? TextView)?.setTextColor(Color.parseColor("#F8FAFC"))
                storage.sourceLang = codes[pos]
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spinnerTarget.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                (view as? TextView)?.setTextColor(Color.parseColor("#F8FAFC"))
                storage.targetLang = codes[pos]
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnSwap.setOnClickListener {
            val s = spinnerSource.selectedItemPosition
            val t = spinnerTarget.selectedItemPosition
            spinnerSource.setSelection(t)
            spinnerTarget.setSelection(s)
        }
    }

    private fun setupPreferences() {
        val switchTranslate = findViewById<SwitchCompat>(R.id.switchTranslationEnabled)
        val switchHaptic = findViewById<SwitchCompat>(R.id.switchHaptic)

        switchTranslate.isChecked = storage.isTranslationEnabled
        switchHaptic.isChecked = storage.isHapticEnabled

        switchTranslate.setOnCheckedChangeListener { _, isChecked ->
            storage.isTranslationEnabled = isChecked
        }
        switchHaptic.setOnCheckedChangeListener { _, isChecked ->
            storage.isHapticEnabled = isChecked
        }
    }

    private fun setupIgnoreSection() {
        val input = findViewById<EditText>(R.id.etIgnoreInput)
        val addBtn = findViewById<Button>(R.id.btnAddIgnore)

        addBtn.setOnClickListener {
            val word = input.text.toString().trim()
            if (word.isEmpty()) return@setOnClickListener
            val list = storage.getIgnoreList()
            if (list.none { it.equals(word, ignoreCase = true) }) {
                list.add(word)
                storage.saveIgnoreList(list)
                renderIgnoreList()
            }
            input.setText("")
        }
        renderIgnoreList()
    }

    private fun renderIgnoreList() {
        ignoreListContainer.removeAllViews()
        val list = storage.getIgnoreList()
        if (list.isEmpty()) {
            ignoreListContainer.addView(createEmptyText("لا توجد كلمات مستثناة بعد."))
            return
        }
        list.forEach { word ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_input)
                setPadding(24, 16, 24, 16)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 12 }
            }
            val tv = TextView(this).apply {
                text = word
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val delBtn = TextView(this).apply {
                text = "✕"
                setTextColor(Color.parseColor("#F87171"))
                textSize = 16f
                setPadding(20, 6, 12, 6)
                setOnClickListener {
                    val updated = storage.getIgnoreList().filterNot { it == word }
                    storage.saveIgnoreList(updated)
                    renderIgnoreList()
                }
            }
            row.addView(tv)
            row.addView(delBtn)
            ignoreListContainer.addView(row)
        }
    }

    private fun setupWordsSection() {
        findViewById<Button>(R.id.btnExportJson).setOnClickListener {
            exportLauncher.launch("type-to-learn-backup.json")
        }
        findViewById<Button>(R.id.btnImportJson).setOnClickListener {
            importLauncher.launch(arrayOf("application/json", "*/*"))
        }
        etWordSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderWordsList(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        renderWordsList("")
    }

    private fun renderWordsList(query: String) {
        wordsListContainer.removeAllViews()
        val q = query.trim().lowercase()
        val entries = storage.getWordHistory().values
            .filter { q.isEmpty() || it.original.lowercase().contains(q) || it.translated.lowercase().contains(q) }
            .sortedByDescending { it.lastUsed }

        if (entries.isEmpty()) {
            wordsListContainer.addView(createEmptyText("لا توجد كلمات محفوظة بعد.\nابدأ بالكتابة بالكيبورد لتظهر كلماتك هنا."))
            return
        }

        entries.take(80).forEach { entry ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_input)
                setPadding(24, 16, 24, 16)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 12 }
            }

            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvTrans = TextView(this).apply {
                text = entry.translated
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 15f
            }
            val tvOrig = TextView(this).apply {
                text = "${entry.original}   (×${entry.count})"
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 12.5f
            }
            col.addView(tvTrans)
            col.addView(tvOrig)

            val speakBtn = TextView(this).apply {
                text = "🔊"
                textSize = 18f
                setPadding(20, 10, 12, 10)
                setOnClickListener {
                    audioPlayer.speak(entry.translated, entry.tl, uiScope)
                }
            }

            row.addView(col)
            row.addView(speakBtn)
            wordsListContainer.addView(row)
        }
    }

    private fun setupSupportButton() {
        val btn = findViewById<Button>(R.id.btnSupportInstaPay)
        btn.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("InstaPay", "sabrigaafar@instapay"))
            Toast.makeText(this, "✓ تم نسخ sabrigaafar@instapay", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshStats() {
        val count = storage.getTranslationCache().size
        tvOfflineStats.text = "الكلمات المحفوظة أوفلاين: $count كلمة"
    }

    private fun createEmptyText(msg: String): TextView {
        return TextView(this).apply {
            text = msg
            setTextColor(Color.parseColor("#64748B"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(16, 40, 16, 40)
        }
    }
}
