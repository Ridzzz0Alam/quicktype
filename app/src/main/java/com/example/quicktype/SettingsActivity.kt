package com.example.quicktype

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * Main Dashboard & Settings screen styled directly after Design/07, 10, 11, 15, and 17:
 *  - Serif QuickType brand wordmark + role/model pill
 *  - YOUR STATS 2x2 grid (Prompts Used, AI Rewrites, Mic Sessions, Keyboard Settings)
 *  - Keyboard Settings bottom sheet (Number Row, 6 Sound profiles + Volume, Haptic Feedback + Intensity, 3 Key Styles with live previews)
 *  - Mic Sessions & AI History bottom sheet (recent transcriptions & rewrites with relative timestamps)
 *  - Appearance switcher (System / Light / Dark), AI provider settings, and Try-It box
 */
class SettingsActivity : Activity() {

    private lateinit var screenScroll: ScrollView
    private lateinit var brandTitle: TextView
    private lateinit var rolePill: TextView

    // Stats views
    private lateinit var tvStatPrompts: TextView
    private lateinit var tvStatRewrites: TextView
    private lateinit var tvStatMic: TextView
    private lateinit var tvKbStyleValue: TextView

    // Setup action pills
    private lateinit var btnEnable: TextView
    private lateinit var btnSwitch: TextView
    private lateinit var btnMic: TextView

    // Appearance segmented bar
    private lateinit var themeSegment: LinearLayout

    // AI form
    private lateinit var providerSegment: LinearLayout
    private lateinit var tabOllama: TextView
    private lateinit var tabAnthropic: TextView
    private lateinit var keyLabel: TextView
    private lateinit var apiKey: EditText
    private lateinit var model: EditText
    private lateinit var modelsButton: TextView
    private lateinit var roleInput: EditText
    private lateinit var saveButton: TextView
    private lateinit var testInput: EditText

    private var provider = Provider.OLLAMA
    private var palette: AppPalette = ThemePalette.Light
    private lateinit var sounds: KeySounds

    private val drafts = mutableMapOf<Provider, Pair<String, String>>()
    private val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread { if (!isFinishing && !isDestroyed) refreshDashboard() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        sounds = KeySounds(this)
        KeySound.values().forEach { sounds.prepare(it) }
        getSharedPreferences("settings", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsListener)

        bindViews()
        maybeOpenStickerPicker(intent)

        Provider.values().forEach { drafts[it] = Prefs.apiKey(this, it) to Prefs.model(this, it) }
        provider = Prefs.provider(this)
        roleInput.setText(Prefs.role(this))
        showProvider(provider)

        tabOllama.setOnClickListener { selectProvider(Provider.OLLAMA) }
        tabAnthropic.setOnClickListener { selectProvider(Provider.ANTHROPIC) }
        modelsButton.setOnClickListener { chooseOllamaModel() }

        findViewById<View>(R.id.card_stat_prompts).setOnClickListener { showSessionsSheet(onlyVoice = false) }
        findViewById<View>(R.id.card_stat_rewrites).setOnClickListener { showSessionsSheet(onlyVoice = false) }
        findViewById<View>(R.id.card_stat_mic).setOnClickListener { showSessionsSheet(onlyVoice = true) }
        findViewById<View>(R.id.card_keyboard_settings).setOnClickListener { showKeyboardSettingsSheet() }

        btnEnable.setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        btnSwitch.setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
        btnMic.setOnClickListener {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Microphone already allowed", Toast.LENGTH_SHORT).show()
            } else {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            }
        }
        saveButton.setOnClickListener {
            Prefs.save(this, provider, apiKey.text.toString(), model.text.toString(), roleInput.text.toString())
            drafts[provider] = apiKey.text.toString() to model.text.toString()
            updateHeaderPill()
            Toast.makeText(this, "Saved — using ${provider.label}", Toast.LENGTH_SHORT).show()
        }

        buildThemeSegment()
        applyTheme()
        refreshDashboard()
    }

    override fun onResume() {
        super.onResume()
        applyTheme()
        refreshDashboard()
    }

    override fun onDestroy() {
        getSharedPreferences("settings", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
        sounds.release()
        super.onDestroy()
    }

    private fun bindViews() {
        screenScroll = findViewById(R.id.screen_scroll)
        brandTitle = findViewById(R.id.tv_brand_title)
        rolePill = findViewById(R.id.tv_role_pill)

        tvStatPrompts = findViewById(R.id.tv_stat_prompts)
        tvStatRewrites = findViewById(R.id.tv_stat_rewrites)
        tvStatMic = findViewById(R.id.tv_stat_mic)
        tvKbStyleValue = findViewById(R.id.tv_kb_style_value)

        btnEnable = findViewById(R.id.btn_enable)
        btnSwitch = findViewById(R.id.btn_switch)
        btnMic = findViewById(R.id.btn_mic)

        themeSegment = findViewById(R.id.theme_segment)

        providerSegment = findViewById(R.id.provider_segment)
        tabOllama = findViewById(R.id.tab_ollama)
        tabAnthropic = findViewById(R.id.tab_anthropic)
        keyLabel = findViewById(R.id.label_api_key)
        apiKey = findViewById(R.id.edit_api_key)
        model = findViewById(R.id.edit_model)
        modelsButton = findViewById(R.id.btn_models)
        roleInput = findViewById(R.id.edit_role)
        saveButton = findViewById(R.id.btn_save)
        testInput = findViewById(R.id.edit_test)
        // Let the test box accept stickers/GIFs from the keyboard, so they can be tried here.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            testInput.setOnReceiveContentListener(arrayOf("image/*")) { _, payload ->
                val clip = payload.clip
                val hasImage = (0 until clip.itemCount).any { clip.getItemAt(it).uri != null }
                if (hasImage) {
                    Toast.makeText(this, "Sticker received - it works! Try it in a chat app.", Toast.LENGTH_SHORT).show()
                    null // handled
                } else {
                    payload // plain text: let the box insert it as usual
                }
            }
        }
    }

    // ---------------------------------------------------------------- theming

    private fun applyTheme() {
        palette = ThemePalette.resolve(this)
        val p = palette

        window.statusBarColor = p.screenBg
        window.navigationBarColor = p.screenBg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (p.isDark) 0 else mask, mask)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (p.isDark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }

        screenScroll.setBackgroundColor(p.screenBg)

        // Serif wordmark: "Quick" in textPrimary + "Type" in brand orange
        val title = SpannableString("QuickType").apply {
            setSpan(ForegroundColorSpan(p.textPrimary), 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(p.brandStart), 5, 9, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        brandTitle.text = title

        rolePill.background = ThemePalette.roundedCard(this, fill = p.pillBg, stroke = p.cardBorder, radiusDp = 20f)
        rolePill.setTextColor(p.textMuted)
        updateHeaderPill()

        // Section labels
        listOf(R.id.label_stats, R.id.label_setup, R.id.label_appearance, R.id.label_ai, R.id.label_try).forEach {
            findViewById<TextView>(it).setTextColor(p.textMuted)
        }

        // Stat cards
        listOf(R.id.card_stat_prompts, R.id.card_stat_rewrites, R.id.card_stat_mic, R.id.card_keyboard_settings)
            .forEach { id ->
                findViewById<View>(id).background = ThemePalette.selectableRounded(
                    this, fill = p.cardBg, pressedFill = p.pillBg, stroke = p.cardBorder, radiusDp = 18f,
                )
            }

        listOf(R.id.ic_stat_prompts, R.id.ic_stat_rewrites, R.id.ic_stat_mic, R.id.ic_kb_settings).forEach { id ->
            findViewById<ImageView>(id).apply {
                background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.brandSoft, radiusDp = 10f)
                setColorFilter(p.brandStart)
            }
        }
        listOf(tvStatPrompts, tvStatRewrites, tvStatMic, tvKbStyleValue).forEach { it.setTextColor(p.textPrimary) }
        listOf(
            R.id.tv_stat_prompts_label, R.id.tv_stat_rewrites_label,
            R.id.tv_stat_mic_label, R.id.tv_kb_settings_label,
        ).forEach { findViewById<TextView>(it).setTextColor(p.textMuted) }
        listOf(R.id.chev_prompts, R.id.chev_rewrites, R.id.chev_mic, R.id.chev_kb).forEach {
            findViewById<ImageView>(it).setColorFilter(p.textMuted)
        }

        // Setup card
        findViewById<View>(R.id.card_setup).background =
            ThemePalette.roundedCard(this, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 18f)
        listOf(R.id.tv_setup_enable_title, R.id.tv_setup_switch_title, R.id.tv_setup_mic_title).forEach {
            findViewById<TextView>(it).setTextColor(p.textPrimary)
        }
        listOf(R.id.tv_setup_enable_sub, R.id.tv_setup_switch_sub, R.id.tv_setup_mic_sub).forEach {
            findViewById<TextView>(it).setTextColor(p.textMuted)
        }
        findViewById<View>(R.id.div_setup_1).setBackgroundColor(p.divider)
        findViewById<View>(R.id.div_setup_2).setBackgroundColor(p.divider)

        refreshSetupPills()

        // Appearance segment
        themeSegment.background = ThemePalette.roundedCard(this, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 22f)
        refreshThemeSegment()

        // AI card
        findViewById<View>(R.id.card_ai).background =
            ThemePalette.roundedCard(this, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 18f)
        providerSegment.background =
            ThemePalette.roundedCard(this, fill = p.pillBg, stroke = p.cardBorder, radiusDp = 21f)
        refreshProviderTabs()

        listOf(R.id.label_api_key, R.id.label_model, R.id.label_role).forEach {
            findViewById<TextView>(it).setTextColor(p.textMuted)
        }
        listOf(apiKey, model, roleInput).forEach { et ->
            et.background = ThemePalette.roundedCard(this, fill = p.inputBg, stroke = p.cardBorder, radiusDp = 12f)
            et.setTextColor(p.textPrimary)
            et.setHintTextColor(p.textMuted)
        }
        modelsButton.background = ThemePalette.orangeGradient(this, p, radiusDp = 12f)
        saveButton.background = ThemePalette.orangeGradient(this, p, radiusDp = 24f)

        // Try-it card
        findViewById<View>(R.id.card_try).background =
            ThemePalette.roundedCard(this, fill = p.cardBg, stroke = p.brandBorder, radiusDp = 18f, strokeDp = 1.2f)
        testInput.setTextColor(p.textPrimary)
        testInput.setHintTextColor(p.textMuted)
    }

    private fun refreshDashboard() {
        tvStatPrompts.text = Prefs.promptsUsed(this).toString()
        tvStatRewrites.text = Prefs.aiRewrites(this).toString()
        tvStatMic.text = Prefs.micSessionsCount(this).toString()
        tvKbStyleValue.text = Prefs.keyStyle(this).label
        updateHeaderPill()
        refreshSetupPills()
    }

    private fun refreshSetupPills() {
        val p = palette
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val imeEnabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val defaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        val imeActive = defaultIme.startsWith("$packageName/")
        val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        fun stylePill(btn: TextView, done: Boolean, doneText: String, actionText: String) {
            btn.text = if (done) doneText else actionText
            if (done) {
                btn.background = ThemePalette.selectableRounded(
                    this, fill = p.brandSoft, pressedFill = p.pillBg, stroke = p.brandBorder, radiusDp = 18f,
                )
                btn.setTextColor(p.brandStart)
            } else {
                btn.background = ThemePalette.orangeGradient(this, p, radiusDp = 18f)
                btn.setTextColor(p.onBrand)
            }
        }
        stylePill(btnEnable, imeEnabled, "Enabled ✓", "Enable")
        stylePill(btnSwitch, imeActive, "Active ✓", "Switch")
        stylePill(btnMic, micGranted, "Allowed ✓", "Allow")
    }

    private fun updateHeaderPill() {
        val role = Prefs.role(this).trim()
        val p = Prefs.provider(this)
        val summary = if (role.isNotBlank()) {
            val shortRole = role.split(",", ".").first().trim().take(24)
            "$shortRole  ·  ${p.label}"
        } else {
            "${p.label}  ·  ${Prefs.model(this, p)}"
        }
        rolePill.text = summary
    }

    private fun buildThemeSegment() {
        themeSegment.removeAllViews()
        ThemeMode.values().forEach { mode ->
            val tv = TextView(this).apply {
                tag = mode
                text = mode.label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.DEFAULT_BOLD
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener {
                    Prefs.setThemeMode(this@SettingsActivity, mode)
                    applyTheme()
                }
            }
            themeSegment.addView(tv)
        }
    }

    private fun refreshThemeSegment() {
        val current = Prefs.themeMode(this)
        val p = palette
        for (i in 0 until themeSegment.childCount) {
            val tv = themeSegment.getChildAt(i) as TextView
            val selected = tv.tag == current
            tv.background = if (selected) ThemePalette.orangeGradient(this, p, radiusDp = 18f) else null
            tv.setTextColor(if (selected) p.onBrand else p.textMuted)
        }
    }

    // ---------------------------------------------------------------- AI provider form

    private fun selectProvider(next: Provider) {
        if (provider == next) return
        drafts[provider] = apiKey.text.toString() to model.text.toString()
        provider = next
        showProvider(provider)
        refreshProviderTabs()
    }

    private fun refreshProviderTabs() {
        val p = palette
        val ollamaSelected = provider == Provider.OLLAMA
        tabOllama.background = if (ollamaSelected) ThemePalette.orangeGradient(this, p, radiusDp = 18f) else null
        tabOllama.setTextColor(if (ollamaSelected) p.onBrand else p.textMuted)
        tabAnthropic.background = if (!ollamaSelected) ThemePalette.orangeGradient(this, p, radiusDp = 18f) else null
        tabAnthropic.setTextColor(if (!ollamaSelected) p.onBrand else p.textMuted)
    }

    private fun showProvider(p: Provider) {
        val (key, mdl) = drafts[p] ?: ("" to p.defaultModel)
        keyLabel.text = "${p.label} API key"
        apiKey.hint = p.keyHint
        apiKey.setText(key)
        model.setText(mdl.ifBlank { p.defaultModel })
        modelsButton.visibility = if (p == Provider.OLLAMA) View.VISIBLE else View.GONE
    }

    private fun chooseOllamaModel() {
        modelsButton.isEnabled = false
        modelsButton.text = "…"
        Thread {
            val result = runCatching { AiClient.listOllamaModels() }
            runOnUiThread {
                modelsButton.isEnabled = true
                modelsButton.text = "Models"
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { names ->
                    if (names.isEmpty()) {
                        Toast.makeText(this, "No models found", Toast.LENGTH_SHORT).show()
                        return@onSuccess
                    }
                    showModelPickerSheet(names)
                }.onFailure { e ->
                    Toast.makeText(this, "Couldn't load models: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun showModelPickerSheet(names: List<String>) {
        val p = palette
        val dialog = createBottomSheetDialog()
        val current = model.text.toString().trim()

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(20))
        }
        sheet.addView(dragHandle(p))
        sheet.addView(TextView(this).apply {
            text = "Ollama Cloud Models"
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        sheet.addView(TextView(this).apply {
            text = "${names.size} available models"
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2); bottomMargin = dp(14) }
        })

        val searchBox = EditText(this).apply {
            hint = "Filter models…"
            isSingleLine = true
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.inputBg, stroke = p.cardBorder, radiusDp = 12f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        sheet.addView(searchBox)

        val listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val listScroll = MaxHeightScrollView(this, (resources.displayMetrics.heightPixels * 0.52f).toInt()).apply {
            isVerticalScrollBarEnabled = false
            addView(listContainer)
        }
        sheet.addView(listScroll)

        fun renderList(query: String) {
            listContainer.removeAllViews()
            val q = query.trim().lowercase()
            val filtered = if (q.isEmpty()) names else names.filter { it.lowercase().contains(q) }
            if (filtered.isEmpty()) {
                listContainer.addView(TextView(this).apply {
                    text = "No matching models"
                    setTextColor(p.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(24), dp(12), dp(24))
                })
                return
            }
            filtered.forEach { name ->
                val selected = name == current
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    isFocusable = true
                    background = ThemePalette.selectableRounded(
                        this@SettingsActivity,
                        fill = if (selected) p.brandSoft else p.cardBg,
                        pressedFill = p.pillBg,
                        stroke = if (selected) p.brandStart else p.cardBorder,
                        radiusDp = 14f,
                        strokeDp = if (selected) 1.5f else 1f,
                    )
                    setPadding(dp(14), dp(13), dp(14), dp(13))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                    setOnClickListener {
                        model.setText(name)
                        dialog.dismiss()
                    }
                }
                row.addView(TextView(this).apply {
                    text = name
                    setTextColor(if (selected) p.brandStart else p.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (selected) {
                    row.addView(ImageView(this).apply {
                        setImageResource(R.drawable.ic_check)
                        setColorFilter(p.brandStart)
                        layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(8) }
                    })
                }
                listContainer.addView(row)
            }
        }
        renderList("")
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderList(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        applyBottomSheetInsets(sheet, dp(20))
        dialog.setContentView(sheet)
        dialog.show()
    }

    // ---------------------------------------------------------------- Keyboard Settings Bottom Sheet (Design/07 & 11)

    private fun showKeyboardSettingsSheet() {
        val p = palette
        val dialog = createBottomSheetDialog()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(28))
        }

        // Top drag handle
        sheet.addView(dragHandle(p))

        // Header: Orange circle icon + Title + Subtitle (matching Design/07 & 11)
        val headerIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_sliders)
            setColorFilter(p.onBrand)
            background = ThemePalette.orangeCircle(p)
            setPadding(dp(13), dp(13), dp(13), dp(13))
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12)
            }
        }
        sheet.addView(headerIcon)
        sheet.addView(TextView(this).apply {
            text = "Keyboard Settings"
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        sheet.addView(TextView(this).apply {
            text = "Customize your typing experience"
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2); bottomMargin = dp(18) }
        })

        // 1. NUMBER ROW section (Design/07.jpg)
        sheet.addView(sheetSectionTitle("NUMBER ROW", p))
        val numberRowCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val hashBadge = iconBadge(R.drawable.ic_number_row, p)
        val numSub = TextView(this).apply {
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        fun updateNumSub(on: Boolean) {
            numSub.text = if (on) "Dedicated 1–0 row above letters" else "Numbers live on the 123 keyboard only"
        }
        updateNumSub(Prefs.showNumberRow(this))

        val numTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@SettingsActivity).apply {
                text = "Show number row"
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
            })
            addView(numSub)
        }
        val numSwitch = styledSwitch(p, Prefs.showNumberRow(this)) { checked ->
            Prefs.setShowNumberRow(this, checked)
            updateNumSub(checked)
        }
        numberRowCard.addView(hashBadge)
        numberRowCard.addView(numTexts)
        numberRowCard.addView(numSwitch)
        sheet.addView(numberRowCard)

        // TYPING section: double-space period + autocorrect + suggestions + clipboard
        sheet.addView(sheetSectionTitle("TYPING", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
        })
        val typingCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        fun typingRow(iconRes: Int, title: String, sub: TextView, trailing: View): LinearLayout =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
                addView(iconBadge(iconRes, p))
                addView(LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(this@SettingsActivity).apply {
                        text = title
                        setTextColor(p.textPrimary)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    addView(sub)
                })
                addView(trailing)
            }
        fun mutedText(t: String) = TextView(this).apply {
            text = t
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        fun divider() = View(this).apply {
            setBackgroundColor(p.divider)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        }
        typingCard.addView(typingRow(
            R.drawable.ic_period, "Double-space period", mutedText("Tap space twice to type \". \""),
            styledSwitch(p, Prefs.doubleSpacePeriod(this)) { Prefs.setDoubleSpacePeriod(this, it) },
        ))
        typingCard.addView(divider())
        typingCard.addView(typingRow(
            R.drawable.ic_check, "Autocorrect",
            mutedText("Fixes typos when you press space. Backspace right after it to undo."),
            styledSwitch(p, Prefs.autocorrect(this)) { Prefs.setAutocorrect(this, it) },
        ))
        typingCard.addView(divider())
        typingCard.addView(typingRow(
            R.drawable.ic_suggestions, "Word suggestions",
            mutedText("Shows words above the keys while you type; tap one to use it"),
            styledSwitch(p, Prefs.wordSuggestions(this)) { Prefs.setWordSuggestions(this, it) },
        ))
        typingCard.addView(divider())
        // Words kept by undoing a correction are remembered (only on this phone); this forgets them.
        val learnedCount = Prefs.learnedWords(this).size
        if (learnedCount > 0) {
            typingCard.addView(TextView(this).apply {
                text = "Remembering $learnedCount word${if (learnedCount == 1) "" else "s"} you kept · Tap to forget"
                setTextColor(p.brandStart)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = ThemePalette.selectableRounded(
                    this@SettingsActivity, fill = p.brandSoft, pressedFill = p.pillBg, radiusDp = 10f,
                )
                setPadding(dp(12), dp(9), dp(12), dp(9))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8); bottomMargin = dp(8) }
                setOnClickListener {
                    Prefs.clearLearnedWords(this@SettingsActivity)
                    text = "Learned words forgotten"
                    setTextColor(p.textMuted)
                    background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.pillBg, radiusDp = 10f)
                    isClickable = false
                }
            })
            typingCard.addView(divider())
        }
        typingCard.addView(typingRow(
            R.drawable.ic_clipboard, "Clipboard history",
            mutedText("Keeps your last 25 copied texts, only on this phone"),
            styledSwitch(p, Prefs.clipboardHistoryEnabled(this)) { Prefs.setClipboardHistoryEnabled(this, it) },
        ))
        typingCard.addView(divider())
        typingCard.addView(mutedText(
            "Tips: tap 🌐 Translate on the keyboard and pick a language; hold a letter for accents (é, ö, ő…), hold . for ? ! and more, slide on the space bar to move the cursor."
        ).apply { setPadding(0, dp(10), 0, dp(8)) })
        sheet.addView(typingCard)

        // STICKERS & GIFS section
        sheet.addView(sheetSectionTitle("STICKERS & GIFS", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
        })
        sheet.addView(stickerSection(p))

        // 2. SOUND section (3x2 grid matching Design/07.jpg)
        val soundHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20); bottomMargin = dp(8) }
        }
        soundHeaderRow.addView(sheetSectionTitle("SOUND", p).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        soundHeaderRow.addView(TextView(this).apply {
            text = "Tap to preview"
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        })
        sheet.addView(soundHeaderRow)

        val soundTiles = mutableListOf<Triple<KeySound, LinearLayout, ImageView>>()
        val soundGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val soundValues = KeySound.values()

        val volSeek = SeekBar(this).apply {
            max = 100
            progress = Prefs.keySoundVolume(this@SettingsActivity)
            progressTintList = ColorStateList.valueOf(p.brandStart)
            thumbTintList = ColorStateList.valueOf(p.brandStart)
        }
        val volValueText = TextView(this).apply {
            text = "${volSeek.progress}%"
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
        }

        fun refreshSoundTiles() {
            val current = Prefs.keySound(this)
            soundTiles.forEach { (sound, tile, icon) ->
                val selected = sound == current
                tile.background = ThemePalette.roundedCard(
                    this,
                    fill = p.cardBg,
                    stroke = if (selected) p.brandStart else p.cardBorder,
                    radiusDp = 14f,
                    strokeDp = if (selected) 1.6f else 1f,
                )
                icon.background = ThemePalette.roundedCard(
                    this,
                    fill = if (selected) p.brandSoft else p.pillBg,
                    radiusDp = 10f,
                )
                icon.setColorFilter(if (selected) p.brandStart else p.textMuted)
                val label = tile.getChildAt(1) as TextView
                label.setTextColor(if (selected) p.textPrimary else p.textMuted)
                label.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            val on = current != KeySound.OFF
            volSeek.isEnabled = on
            volSeek.alpha = if (on) 1f else 0.4f
        }

        for (rowIdx in 0 until (soundValues.size + 2) / 3) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (rowIdx > 0) topMargin = dp(8) }
            }
            for (colIdx in 0 until 3) {
                val idx = rowIdx * 3 + colIdx
                if (idx >= soundValues.size) {
                    // Keep tiles in a short last row the same width as the rest
                    row.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(8) }
                    })
                    continue
                }
                val sound = soundValues[idx]
                val icon = ImageView(this).apply {
                    setImageResource(sound.iconRes)
                    setPadding(dp(9), dp(9), dp(9), dp(9))
                    layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
                }
                val label = TextView(this).apply {
                    text = sound.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(8) }
                }
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    isClickable = true
                    isFocusable = true
                    setPadding(dp(8), dp(14), dp(8), dp(12))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIdx > 0) marginStart = dp(8)
                    }
                    addView(icon)
                    addView(label)
                    setOnClickListener {
                        Prefs.setKeySound(this@SettingsActivity, sound)
                        refreshSoundTiles()
                        sounds.play(sound, KeyKind.STANDARD, volSeek.progress / 100f)
                    }
                }
                soundTiles += Triple(sound, tile, icon)
                row.addView(tile)
            }
            soundGrid.addView(row)
        }
        sheet.addView(soundGrid)

        // Volume slider card under sound grid
        val volCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 14f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val volTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@SettingsActivity).apply {
                text = "Key volume"
                setTextColor(p.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(volValueText)
        }
        volSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                volValueText.text = "$value%"
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {
                Prefs.setKeySoundVolume(this@SettingsActivity, bar.progress)
                sounds.play(Prefs.keySound(this@SettingsActivity), KeyKind.STANDARD, bar.progress / 100f)
            }
        })
        volCard.addView(volTop)
        volCard.addView(volSeek)
        sheet.addView(volCard)
        refreshSoundTiles()

        // 3. HAPTIC FEEDBACK section (exact match to Design/11.jpg)
        sheet.addView(sheetSectionTitle("HAPTIC FEEDBACK", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20); bottomMargin = dp(8) }
        })
        val hapticCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(14), dp(14), dp(12))
        }
        val hapticTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val hapticIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_haptic)
            setColorFilter(p.brandStart)
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.brandSoft, radiusDp = 10f)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) }
        }
        val hapticTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@SettingsActivity).apply {
                text = "Haptic on keypress"
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
            })
            addView(TextView(this@SettingsActivity).apply {
                text = "Vibration on every key tap"
                setTextColor(p.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            })
        }
        val intensityLabel = TextView(this).apply {
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
        }
        fun intensityWord(v: Int) = when {
            v < 34 -> "Light"
            v < 70 -> "Medium"
            else -> "Strong"
        }
        val hapticSeek = SeekBar(this).apply {
            max = 100
            progress = Prefs.hapticIntensity(this@SettingsActivity)
            progressTintList = ColorStateList.valueOf(p.brandStart)
            thumbTintList = ColorStateList.valueOf(p.brandStart)
        }
        intensityLabel.text = intensityWord(hapticSeek.progress)

        fun updateHapticEnabled(on: Boolean) {
            hapticSeek.isEnabled = on
            hapticSeek.alpha = if (on) 1f else 0.4f
        }
        updateHapticEnabled(Prefs.hapticEnabled(this))

        val hapticSwitch = styledSwitch(p, Prefs.hapticEnabled(this)) { checked ->
            Prefs.setHapticEnabled(this, checked)
            updateHapticEnabled(checked)
            if (checked) previewHaptic(hapticSeek.progress)
        }
        hapticTop.addView(hapticIcon)
        hapticTop.addView(hapticTexts)
        hapticTop.addView(hapticSwitch)
        hapticCard.addView(hapticTop)

        hapticCard.addView(View(this).apply {
            setBackgroundColor(p.divider)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(12); bottomMargin = dp(10)
            }
        })
        hapticCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@SettingsActivity).apply {
                text = "Intensity"
                setTextColor(p.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(intensityLabel)
        })
        hapticSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                intensityLabel.text = intensityWord(value)
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {
                Prefs.setHapticIntensity(this@SettingsActivity, bar.progress)
                if (Prefs.hapticEnabled(this@SettingsActivity)) previewHaptic(bar.progress)
            }
        })
        hapticCard.addView(hapticSeek)
        sheet.addView(hapticCard)

        // 4. KEY STYLE section (Default, Mechanical, Backlit with live mini previews like Design/07.jpg)
        sheet.addView(sheetSectionTitle("KEY STYLE", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20); bottomMargin = dp(10) }
        })

        val styleCards = mutableListOf<Pair<KeyStyle, LinearLayout>>()
        fun refreshStyleCards() {
            val current = Prefs.keyStyle(this)
            styleCards.forEach { (style, card) ->
                val selected = style == current
                card.background = ThemePalette.roundedCard(
                    this,
                    fill = p.cardBg,
                    stroke = if (selected) p.brandStart else p.cardBorder,
                    radiusDp = 16f,
                    strokeDp = if (selected) 1.8f else 1f,
                )
                val tv = card.getChildAt(1) as TextView
                tv.setTextColor(if (selected) p.brandStart else p.textPrimary)
                tv.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            tvKbStyleValue.text = current.label
        }

        fun buildStyleCard(style: KeyStyle, marginStartDp: Int = 0): LinearLayout {
            val preview = KeyStylePreviewView(this).apply {
                configure(style, p)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(84))
            }
            val title = TextView(this).apply {
                text = style.label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(marginStartDp)
                }
                addView(preview)
                addView(title)
                setOnClickListener {
                    Prefs.setKeyStyle(this@SettingsActivity, style)
                    refreshStyleCards()
                }
            }.also { styleCards += style to it }
        }

        val styleRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(buildStyleCard(KeyStyle.DEFAULT, 0))
            addView(buildStyleCard(KeyStyle.MECHANICAL, 10))
        }
        val styleRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            addView(buildStyleCard(KeyStyle.BACKLIT, 0))
            addView(View(this@SettingsActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f).apply { marginStart = dp(10) }
            })
        }
        sheet.addView(styleRow1)
        sheet.addView(styleRow2)
        refreshStyleCards()

        applyBottomSheetInsets(sheet, dp(28))
        val scroll = wrapInSheetScroll(sheet)
        dialog.setOnDismissListener { refreshStickerGrid = null }
        dialog.setContentView(scroll)
        dialog.show()
    }

    // ---------------------------------------------------------------- Mic Sessions & History Sheet (Design/10.jpg)

    private fun showSessionsSheet(onlyVoice: Boolean) {
        val p = palette
        val dialog = createBottomSheetDialog()
        val all = Prefs.sessions(this)
        val items = if (onlyVoice) all.filter { it.type == "voice" } else all

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(28))
        }

        sheet.addView(dragHandle(p))

        // Header badge + title (matching Design/10.jpg)
        val badgeIcon = ImageView(this).apply {
            setImageResource(if (onlyVoice) R.drawable.ic_mic else R.drawable.ic_sparkles)
            setColorFilter(p.onBrand)
            background = ThemePalette.orangeCircle(p)
            setPadding(dp(13), dp(13), dp(13), dp(13))
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12)
            }
        }
        sheet.addView(badgeIcon)
        sheet.addView(TextView(this).apply {
            text = if (onlyVoice) "Mic Sessions" else "AI & Voice History"
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        val countLabel = if (items.size == 1) "1 session" else "${items.size} sessions"
        sheet.addView(TextView(this).apply {
            text = "Last 30 days · $countLabel"
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2); bottomMargin = dp(18) }
        })

        if (items.isEmpty()) {
            sheet.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 18f)
                setPadding(dp(20), dp(28), dp(20), dp(28))
                addView(TextView(this@SettingsActivity).apply {
                    text = if (onlyVoice) "No voice sessions yet" else "No activity yet"
                    setTextColor(p.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = if (onlyVoice) {
                        "Tap the orange mic button on your keyboard to dictate hands-free."
                    } else {
                        "Use ✨ Polish or the mic on your keyboard to see recent sessions here."
                    }
                    setTextColor(p.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6) }
                })
            })
        } else {
            items.forEach { entry ->
                sheet.addView(buildSessionCard(entry, p))
            }
        }

        applyBottomSheetInsets(sheet, dp(28))
        val scroll = wrapInSheetScroll(sheet)
        dialog.setContentView(scroll)
        dialog.show()
    }

    private fun buildSessionCard(entry: SessionEntry, p: AppPalette): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 18f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        // Top row: orange badge pill + relative time
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = TextView(this).apply {
            val prefix = if (entry.type == "voice") "🎤 " else "✨ "
            text = "$prefix${entry.badge}"
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.brandSoft, radiusDp = 12f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        val timeText = TextView(this).apply {
            text = relativeTime(entry.timestampMs)
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topRow.addView(badge)
        topRow.addView(timeText)
        card.addView(topRow)

        // YOU SAID
        card.addView(TextView(this).apply {
            text = if (entry.type == "voice") "YOU SAID" else "ORIGINAL"
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        })
        card.addView(TextView(this).apply {
            text = entry.original
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(0f, 1.2f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })

        // AI RESPONDED (when present, exact match to Design/10.jpg)
        if (entry.response.isNotBlank()) {
            card.addView(TextView(this).apply {
                text = "AI RESPONDED"
                setTextColor(p.brandStart)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.08f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            })
            card.addView(TextView(this).apply {
                text = entry.response
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setLineSpacing(0f, 1.2f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            })
        }

        // Copy action pill
        val textToCopy = entry.response.ifBlank { entry.original }
        card.addView(TextView(this).apply {
            text = "Copy text"
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.selectableRounded(
                this@SettingsActivity, fill = p.pillBg, pressedFill = p.brandSoft, radiusDp = 12f,
            )
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            setOnClickListener {
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("QuickType", textToCopy))
                Toast.makeText(this@SettingsActivity, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            }
        })

        return card
    }

    // ---------------------------------------------------------------- helpers

    private class MaxHeightScrollView(ctx: android.content.Context, private val maxHeightPx: Int) : ScrollView(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val capped = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, capped)
        }
    }

    private fun wrapInSheetScroll(sheet: View): ScrollView {
        val maxH = (resources.displayMetrics.heightPixels * 0.85f).toInt()
        return MaxHeightScrollView(this, maxH).apply {
            isVerticalScrollBarEnabled = false
            addView(sheet)
        }
    }

    private fun applyBottomSheetInsets(sheet: View, baseBottomPx: Int) {
        val baseLeft = sheet.paddingLeft
        val baseTop = sheet.paddingTop
        val baseRight = sheet.paddingRight
        sheet.setOnApplyWindowInsetsListener { v, insets ->
            val bottomInset = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.ime()).bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetBottom
            }
            v.setPadding(baseLeft, baseTop, baseRight, baseBottomPx + bottomInset)
            insets
        }
    }

    private fun iconBadge(iconRes: Int, p: AppPalette): ImageView = ImageView(this).apply {
        setImageResource(iconRes)
        setColorFilter(p.brandStart)
        background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.brandSoft, radiusDp = 10f)
        setPadding(dp(8), dp(8), dp(8), dp(8))
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) }
    }

    private fun createBottomSheetDialog(): Dialog =
        Dialog(this, R.style.BottomSheetDialogTheme).apply {
            val p = palette
            window?.apply {
                setGravity(Gravity.BOTTOM)
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                navigationBarColor = p.sheetBg
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val mask = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    decorView.post {
                        insetsController?.setSystemBarsAppearance(if (p.isDark) 0 else mask, mask)
                    }
                }
            }
            setCanceledOnTouchOutside(true)
        }

    private fun dragHandle(p: AppPalette): View = View(this).apply {
        background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.divider, radiusDp = 4f)
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(4)
        }
    }

    private fun sheetSectionTitle(label: String, p: AppPalette): TextView = TextView(this).apply {
        text = label
        setTextColor(p.textMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.1f
    }

    private fun styledSwitch(p: AppPalette, checked: Boolean, onChange: (Boolean) -> Unit): Switch =
        Switch(this).apply {
            isChecked = checked
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(p.brandStart, p.divider),
            )
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }

    private fun previewHaptic(intensity: Int) {
        if (intensity <= 0) return
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator != null && vibrator.hasVibrator()) {
            val amp = ((intensity / 100f) * 200f).toInt().coerceIn(20, 255)
            val dur = (8L + (intensity / 100f * 14f).toLong()).coerceIn(8L, 22L)
            runCatching { vibrator.vibrate(VibrationEffect.createOneShot(dur, amp)) }
        }
    }

    private fun relativeTime(ts: Long): String {
        if (ts <= 0L) return ""
        val diffMin = ((System.currentTimeMillis() - ts) / 60_000L).coerceAtLeast(0L)
        return when {
            diffMin < 1L -> "Just now"
            diffMin < 60L -> "${diffMin}m ago"
            diffMin < 1440L -> "${diffMin / 60}h ago"
            else -> "${diffMin / 1440}d ago"
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            val ok = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            Toast.makeText(this, if (ok) "Microphone allowed" else "Microphone denied", Toast.LENGTH_SHORT).show()
            refreshDashboard()
        }
    }

    companion object {
        /** Set by the keyboard's "+" sticker tile: open the photo picker right away. */
        const val EXTRA_ADD_STICKERS = "add_stickers"
        private const val REQ_MIC = 1
        private const val REQ_STICKERS = 2
    }

    // ---------------------------------------------------------------- stickers & GIFs

    /** Redraws the sticker grid in the Keyboard Settings sheet while it is open. */
    private var refreshStickerGrid: (() -> Unit)? = null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        maybeOpenStickerPicker(intent)
    }

    private fun maybeOpenStickerPicker(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_ADD_STICKERS, false) != true) return
        intent.removeExtra(EXTRA_ADD_STICKERS)
        openStickerPicker()
    }

    private fun openStickerPicker() {
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/gif", "image/png", "image/webp", "image/jpeg"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        @Suppress("DEPRECATION")
        runCatching { startActivityForResult(pick, REQ_STICKERS) }
            .onFailure { Toast.makeText(this, "No photo picker on this phone", Toast.LENGTH_SHORT).show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_STICKERS || resultCode != RESULT_OK || data == null) return
        val uris = buildList {
            data.data?.let { add(it) }
            data.clipData?.let { clip -> for (i in 0 until clip.itemCount) add(clip.getItemAt(i).uri) }
        }.distinct()
        if (uris.isEmpty()) return
        Thread {
            val saved = uris.count { StickerStore.import(this, it) }
            runOnUiThread {
                val msg = when (saved) {
                    0 -> "Couldn't add - only GIF, PNG, WebP and JPEG images work"
                    1 -> "Added 1 sticker"
                    else -> "Added $saved stickers"
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                refreshStickerGrid?.invoke()
            }
        }.start()
    }

    /** Section of the Keyboard Settings sheet: add stickers/GIFs, tap one to delete it. */
    private fun stickerSection(p: AppPalette): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val info = TextView(this).apply {
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        }
        val addBtn = TextView(this).apply {
            text = "+  Add from phone"
            gravity = Gravity.CENTER
            setTextColor(p.onBrand)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.orangeGradient(this@SettingsActivity, p, radiusDp = 22f)
            setPadding(dp(16), dp(11), dp(16), dp(11))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10); bottomMargin = dp(10) }
            setOnClickListener { openStickerPicker() }
        }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(info)
        card.addView(addBtn)
        card.addView(grid)

        fun refresh() {
            val files = StickerStore.list(this, gifs = false) + StickerStore.list(this, gifs = true)
            info.text = if (files.isEmpty()) {
                "Add your own stickers and GIFs to the keyboard (😀 key → Stickers / GIF). You can also share any " +
                    "image or GIF to \"Save to QuickType\" from another app."
            } else {
                "${files.size} saved · tap one to delete it. Share images to \"Save to QuickType\" to add more."
            }
            grid.removeAllViews()
            val size = dp(64)
            files.chunked(4).forEach { rowFiles ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                rowFiles.forEach { file ->
                    val iv = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setPadding(dp(4), dp(4), dp(4), dp(4))
                        background = ThemePalette.selectableRounded(
                            this@SettingsActivity, fill = p.inputBg, pressedFill = p.pillBg, radiusDp = 12f,
                        )
                        clipToOutline = true
                        layoutParams = LinearLayout.LayoutParams(0, size, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
                        contentDescription = "Sticker"
                        setOnClickListener {
                            showDeleteStickerSheet(file, p) {
                                StickerStore.delete(file)
                                refresh()
                            }
                        }
                    }
                    row.addView(iv)
                    Thread {
                        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeFile(file.path, opts)
                        opts.inSampleSize = maxOf(1, maxOf(opts.outWidth, opts.outHeight) / (size * 2))
                        opts.inJustDecodeBounds = false
                        val bmp = android.graphics.BitmapFactory.decodeFile(file.path, opts)
                        if (bmp != null) runOnUiThread { iv.setImageBitmap(bmp) }
                    }.start()
                }
                repeat(4 - rowFiles.size) {
                    row.addView(View(this), LinearLayout.LayoutParams(0, size, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
                }
                grid.addView(row)
            }
        }
        refresh()
        refreshStickerGrid = ::refresh
        return card
    }

    private fun showDeleteStickerSheet(file: java.io.File, p: AppPalette, onConfirm: () -> Unit) {
        val dialog = createBottomSheetDialog()
        val kind = if (StickerStore.isGif(file)) "GIF" else "sticker"
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(24))
        }
        sheet.addView(dragHandle(p))

        val previewSize = dp(88)
        val preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(previewSize, previewSize).apply { topMargin = dp(14) }
        }
        Thread {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.path, opts)
            opts.inSampleSize = maxOf(1, maxOf(opts.outWidth, opts.outHeight) / (previewSize * 2))
            opts.inJustDecodeBounds = false
            val bmp = android.graphics.BitmapFactory.decodeFile(file.path, opts)
            if (bmp != null) runOnUiThread { preview.setImageBitmap(bmp) }
        }.start()
        sheet.addView(preview)

        sheet.addView(TextView(this).apply {
            text = "Delete this $kind?"
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        })
        sheet.addView(TextView(this).apply {
            text = "It will be removed from your QuickType keyboard."
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4); bottomMargin = dp(18) }
        })

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        buttons.addView(TextView(this).apply {
            text = "Cancel"
            gravity = Gravity.CENTER
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.selectableRounded(
                this@SettingsActivity, fill = p.pillBg, pressedFill = p.divider, radiusDp = 22f,
            )
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
            setOnClickListener { dialog.dismiss() }
        })
        buttons.addView(TextView(this).apply {
            text = "Delete"
            gravity = Gravity.CENTER
            setTextColor(p.onBrand)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.orangeGradient(this@SettingsActivity, p, radiusDp = 22f)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) }
            setOnClickListener {
                onConfirm()
                dialog.dismiss()
            }
        })
        sheet.addView(buttons)
        applyBottomSheetInsets(sheet, dp(24))
        dialog.setContentView(sheet)
        dialog.show()
    }
}
