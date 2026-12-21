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
import android.net.Uri
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.Editable
import android.text.InputType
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
import android.widget.HorizontalScrollView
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
    private lateinit var tvKbSettingsLabel: TextView

    // Setup action pills
    private lateinit var btnEnable: TextView
    private lateinit var btnSwitch: TextView
    private lateinit var btnMic: TextView

    // Appearance segmented bar
    private lateinit var themeSegment: LinearLayout

    // AI Intelligence summary card
    private lateinit var cardAi: View
    private lateinit var icAiCard: ImageView
    private lateinit var tvAiProvider: TextView
    private lateinit var tvAiModel: TextView
    private lateinit var tvAiStatus: TextView
    private lateinit var chevAi: ImageView
    private lateinit var divAiCard: View
    private lateinit var tvAiPersona: TextView
    private lateinit var aiFeaturePills: LinearLayout
    private lateinit var testInput: EditText

    private var palette: AppPalette = ThemePalette.Light
    private lateinit var sounds: KeySounds

    private val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread { if (!isFinishing && !isDestroyed) refreshDashboard() }
    }

    /**
     * Picking a keyboard in Android's picker (a popup over this screen) doesn't pause the app,
     * so onResume never runs: watch the keyboard settings themselves instead.
     */
    private val imeObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (!isFinishing && !isDestroyed) refreshSetupPills()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backupWantsPasswords = savedInstanceState?.getBoolean("backup_wants_passwords") ?: false
        setContentView(R.layout.activity_settings)
        listOf(Settings.Secure.DEFAULT_INPUT_METHOD, Settings.Secure.ENABLED_INPUT_METHODS).forEach {
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(it), false, imeObserver)
        }

        sounds = KeySounds(this)
        KeySound.values().forEach { sounds.prepare(it) }
        getSharedPreferences("settings", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsListener)

        bindViews()
        maybeOpenStickerPicker(intent)

        cardAi.setOnClickListener { showAiSettingsSheet() }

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

        buildThemeSegment()
        applyTheme()
        refreshDashboard()
    }

    override fun onResume() {
        super.onResume()
        applyTheme()
        refreshDashboard()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshSetupPills() // back from the keyboard picker
    }

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(imeObserver)
        getSharedPreferences("settings", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
        sounds.release()
        super.onDestroy()
    }

    /**
     * Android 15+ draws apps edge to edge, so adjustResize no longer shrinks this screen when
     * the keyboard opens and the try box ends up behind it. Pad the scroll view by the
     * keyboard's height ourselves, and bring the try box into view when the keyboard appears.
     */
    private fun keepTryBoxAboveKeyboard() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return // older Android resizes on its own
        var imeWasVisible = false
        screenScroll.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            val imeVisible = insets.isVisible(WindowInsets.Type.ime())
            if (imeVisible && !imeWasVisible && testInput.hasFocus()) v.post { scrollTryBoxIntoView() }
            imeWasVisible = imeVisible
            WindowInsets.CONSUMED
        }
        testInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && imeWasVisible) screenScroll.post { scrollTryBoxIntoView() }
        }
    }

    private fun scrollTryBoxIntoView() {
        val r = android.graphics.Rect()
        testInput.getDrawingRect(r)
        screenScroll.offsetDescendantRectToMyCoords(testInput, r)
        val visibleBottom = screenScroll.scrollY + screenScroll.height - screenScroll.paddingBottom
        val margin = (16 * resources.displayMetrics.density).toInt()
        if (r.bottom + margin > visibleBottom) {
            screenScroll.smoothScrollBy(0, r.bottom + margin - visibleBottom)
        }
    }

    private fun bindViews() {
        screenScroll = findViewById(R.id.screen_scroll)
        brandTitle = findViewById(R.id.tv_brand_title)
        rolePill = findViewById(R.id.tv_role_pill)

        tvStatPrompts = findViewById(R.id.tv_stat_prompts)
        tvStatRewrites = findViewById(R.id.tv_stat_rewrites)
        tvStatMic = findViewById(R.id.tv_stat_mic)
        tvKbStyleValue = findViewById(R.id.tv_kb_style_value)
        tvKbSettingsLabel = findViewById(R.id.tv_kb_settings_label)

        btnEnable = findViewById(R.id.btn_enable)
        btnSwitch = findViewById(R.id.btn_switch)
        btnMic = findViewById(R.id.btn_mic)

        themeSegment = findViewById(R.id.theme_segment)

        cardAi = findViewById(R.id.card_ai)
        icAiCard = findViewById(R.id.ic_ai_card)
        tvAiProvider = findViewById(R.id.tv_ai_provider)
        tvAiModel = findViewById(R.id.tv_ai_model)
        tvAiStatus = findViewById(R.id.tv_ai_status)
        chevAi = findViewById(R.id.chev_ai)
        divAiCard = findViewById(R.id.div_ai_card)
        tvAiPersona = findViewById(R.id.tv_ai_persona)
        aiFeaturePills = findViewById(R.id.ai_feature_pills)
        testInput = findViewById(R.id.edit_test)
        keepTryBoxAboveKeyboard()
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

        // AI Intelligence summary card
        cardAi.background = ThemePalette.selectableRounded(
            this, fill = p.cardBg, pressedFill = p.pillBg, stroke = p.cardBorder, radiusDp = 18f,
        )
        icAiCard.background = ThemePalette.roundedCard(this, fill = p.brandSoft, radiusDp = 12f)
        icAiCard.setColorFilter(p.brandStart)
        tvAiProvider.setTextColor(p.textPrimary)
        tvAiModel.setTextColor(p.textMuted)
        chevAi.setColorFilter(p.textMuted)
        divAiCard.setBackgroundColor(p.divider)
        tvAiPersona.setTextColor(p.textMuted)
        refreshAiCard()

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
        tvKbSettingsLabel.text = if (Prefs.hasCustomKeyboardSettings(this)) "Custom settings" else "Default settings"
        updateHeaderPill()
        refreshSetupPills()
        refreshAiCard()
    }

    private fun refreshAiCard() {
        val p = palette
        val prov = Prefs.provider(this)
        val mdl = Prefs.model(this, prov)
        val hasKey = Prefs.apiKey(this, prov).isNotBlank()
        val role = Prefs.role(this).trim()

        tvAiProvider.text = prov.label
        tvAiModel.text = mdl

        if (hasKey) {
            val readyFill = Color.parseColor(if (p.isDark) "#1A3324" else "#E6F6EC")
            val readyText = Color.parseColor(if (p.isDark) "#4ADE80" else "#1E8E4E")
            tvAiStatus.text = "● Ready"
            tvAiStatus.setTextColor(readyText)
            tvAiStatus.background = ThemePalette.roundedCard(this, fill = readyFill, radiusDp = 12f)
        } else {
            tvAiStatus.text = "Add key"
            tvAiStatus.setTextColor(p.brandStart)
            tvAiStatus.background = ThemePalette.roundedCard(
                this, fill = p.brandSoft, stroke = p.brandBorder, radiusDp = 12f,
            )
        }

        tvAiPersona.text = when {
            role.isNotBlank() -> "Persona: $role"
            !hasKey -> "Tap to add your API key, model & writing persona"
            else -> "Tap to customize model, persona & AI tools"
        }

        aiFeaturePills.removeAllViews()
        val pills = buildList {
            add("Streaming")
            val tp = Prefs.translateProvider(this@SettingsActivity)
            if (tp != null && tp != prov) add("Translate · ${tp.label}")
            if (Prefs.smartVoice(this@SettingsActivity)) add("Smart voice")
            if (Prefs.appAwareTone(this@SettingsActivity)) add("Match app")
            val script = Prefs.aiBanglaScript(this@SettingsActivity)
            if (script != BanglaScript.AUTO) add("Bangla · ${script.label}")
            val customCount = Prefs.customPrompts(this@SettingsActivity).size
            if (customCount > 0) add("$customCount custom button${if (customCount == 1) "" else "s"}")
        }
        val views = pills.map { label ->
            TextView(this).apply {
                text = label
                setTextColor(p.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.pillBg, radiusDp = 10f)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                maxLines = 1
            }
        }
        // Wrap the pills onto a second row when they don't fit on one, instead of cutting one off.
        aiFeaturePills.orientation = LinearLayout.VERTICAL
        aiFeaturePills.post {
            aiFeaturePills.removeAllViews()
            val available = aiFeaturePills.width - aiFeaturePills.paddingLeft - aiFeaturePills.paddingRight
            var row: LinearLayout? = null
            var used = 0
            views.forEach { v ->
                v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                val gap = if (row == null || row!!.childCount == 0) 0 else dp(6)
                if (row == null || (available > 0 && used + gap + v.measuredWidth > available)) {
                    row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    aiFeaturePills.addView(row, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { if (aiFeaturePills.childCount > 0) topMargin = dp(6) })
                    used = 0
                }
                val start = if (row!!.childCount == 0) 0 else dp(6)
                row!!.addView(v, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = start })
                used += start + v.measuredWidth
            }
        }
    }

    private fun refreshSetupPills() {
        val p = palette
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val imeEnabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val defaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        // Android 14+ can say directly which keyboard is in use; the setting is the fallback.
        val current = if (Build.VERSION.SDK_INT >= 34) runCatching { imm.currentInputMethodInfo?.packageName }.getOrNull() else null
        val imeActive = current?.let { it == packageName } ?: defaultIme.startsWith("$packageName/")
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

    // ---------------------------------------------------------------- AI Intelligence Bottom Sheet

    private fun showAiSettingsSheet() {
        val p = palette
        val dialog = createBottomSheetDialog()
        var selectedProvider = Prefs.provider(this)
        val drafts = Provider.values().associateWith { Prefs.apiKey(this, it) to Prefs.model(this, it) }.toMutableMap()

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(28))
        }
        sheet.addView(dragHandle(p))

        // Header
        sheet.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_sparkles)
            setColorFilter(p.onBrand)
            background = ThemePalette.orangeCircle(p)
            setPadding(dp(13), dp(13), dp(13), dp(13))
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12)
            }
        })
        sheet.addView(TextView(this).apply {
            text = "AI Intelligence"
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        })
        sheet.addView(TextView(this).apply {
            text = "Model, API key & writing behavior"
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2); bottomMargin = dp(18) }
        })

        fun divider() = View(this).apply {
            setBackgroundColor(p.divider)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        }
        fun mutedText(t: String) = TextView(this).apply {
            text = t
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        fun applyFocusBorder(container: View, input: EditText) {
            fun style(focused: Boolean) {
                container.background = ThemePalette.roundedCard(
                    this,
                    fill = p.inputBg,
                    stroke = if (focused) p.brandStart else p.cardBorder,
                    radiusDp = 12f,
                    strokeDp = if (focused) 1.5f else 1f,
                )
            }
            style(false)
            input.setOnFocusChangeListener { _, hasFocus -> style(hasFocus) }
        }

        // 1. PROVIDER: a two-column grid of provider cards
        sheet.addView(sheetSectionTitle("PROVIDER", p))
        val providerRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        // Forward references for provider switching
        lateinit var keyLabelView: TextView
        lateinit var apiKeyInput: EditText
        lateinit var ollamaModelRow: LinearLayout
        lateinit var ollamaModelValue: TextView
        lateinit var anthropicModelBox: LinearLayout
        lateinit var anthropicModelInput: EditText
        lateinit var testStatusText: TextView
        var refreshTranslation: () -> Unit = {}

        val providerCards = mutableListOf<Triple<Provider, LinearLayout, ImageView>>()
        fun currentModelText(): String = if (selectedProvider.listsModels) {
            ollamaModelValue.text.toString().trim()
        } else {
            anthropicModelInput.text.toString().trim()
        }

        fun refreshProviderCards() {
            providerCards.forEach { (prov, card, check) ->
                val active = prov == selectedProvider
                card.background = ThemePalette.selectableRounded(
                    this,
                    fill = if (active) p.brandSoft else p.cardBg,
                    pressedFill = p.pillBg,
                    stroke = if (active) p.brandStart else p.cardBorder,
                    radiusDp = 16f,
                    strokeDp = if (active) 1.6f else 1f,
                )
                check.visibility = if (active) View.VISIBLE else View.INVISIBLE
                val header = card.getChildAt(0) as LinearLayout
                val titleTv = header.getChildAt(0) as TextView
                titleTv.setTextColor(if (active) p.brandStart else p.textPrimary)
            }
        }

        fun loadProviderFields(prov: Provider) {
            val (savedKey, savedModel) = drafts[prov] ?: ("" to prov.defaultModel)
            keyLabelView.text = "${prov.label} API key"
            apiKeyInput.hint = prov.keyHint
            apiKeyInput.setText(savedKey)
            val m = savedModel.ifBlank { prov.defaultModel }
            if (prov.listsModels) {
                ollamaModelValue.text = m
                ollamaModelRow.visibility = View.VISIBLE
                anthropicModelBox.visibility = View.GONE
            } else {
                anthropicModelInput.setText(m)
                ollamaModelRow.visibility = View.GONE
                anthropicModelBox.visibility = View.VISIBLE
            }
            refreshTranslation()
            testStatusText.visibility = View.GONE
            refreshProviderCards()
        }

        val providerMeta = Provider.values().map { it to it.tagline }
        var gridRow: LinearLayout? = null
        providerMeta.forEachIndexed { idx, (prov, sub) ->
            val checkIcon = ImageView(this).apply {
                setImageResource(R.drawable.ic_check)
                setColorFilter(p.brandStart)
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
            }
            val titleTv = TextView(this).apply {
                text = prov.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(dp(14), dp(12), dp(12), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (idx % 2 == 1) marginStart = dp(10)
                }
                addView(LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(titleTv)
                    addView(checkIcon)
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = sub
                    setTextColor(p.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(4) }
                })
                setOnClickListener {
                    if (selectedProvider == prov) return@setOnClickListener
                    drafts[selectedProvider] = apiKeyInput.text.toString() to currentModelText()
                    selectedProvider = prov
                    loadProviderFields(prov)
                }
            }
            providerCards += Triple(prov, card, checkIcon)
            if (idx % 2 == 0) {
                gridRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { if (idx > 0) topMargin = dp(10) }
                }
                providerRow.addView(gridRow)
            }
            gridRow!!.addView(card)
        }
        sheet.addView(providerRow)

        // 2. CONNECTION: Model selector + API Key (with show/hide + paste) + Test & Save
        sheet.addView(sheetSectionTitle("CONNECTION", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20) }
        })
        val connCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(12), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        // Tappable model row: picks from the provider's model list
        ollamaModelValue = TextView(this).apply {
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12); marginEnd = dp(4)
            }
        }
        ollamaModelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            background = ThemePalette.selectableRounded(
                this@SettingsActivity, fill = p.inputBg, pressedFill = p.pillBg, stroke = p.cardBorder, radiusDp = 12f,
            )
            setPadding(dp(14), dp(12), dp(10), dp(12))
            addView(TextView(this@SettingsActivity).apply {
                text = "Model"
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
            })
            addView(ollamaModelValue)
            addView(ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(p.textMuted)
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
            })
            setOnClickListener { rowView ->
                rowView.isEnabled = false
                val prev = ollamaModelValue.text.toString()
                ollamaModelValue.text = "Loading…"
                val prov = selectedProvider
                val key = apiKeyInput.text.toString()
                Thread {
                    val result = runCatching { AiClient.listModels(prov, key) }
                    runOnUiThread {
                        rowView.isEnabled = true
                        ollamaModelValue.text = prev
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        result.onSuccess { names ->
                            if (names.isEmpty()) {
                                Toast.makeText(this@SettingsActivity, "No models found", Toast.LENGTH_SHORT).show()
                                return@onSuccess
                            }
                            showModelPickerSheet(names, prev, title = "${prov.label} models") { picked ->
                                ollamaModelValue.text = picked
                                drafts[prov] = apiKeyInput.text.toString() to picked
                            }
                        }.onFailure { e ->
                            Toast.makeText(this@SettingsActivity, "Couldn't load models: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
        }
        connCard.addView(ollamaModelRow)

        // Anthropic editable model input
        anthropicModelInput = EditText(this).apply {
            isSingleLine = true
            background = null
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            hint = Provider.ANTHROPIC.defaultModel
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        anthropicModelBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@SettingsActivity).apply {
                text = "Claude model"
                setTextColor(p.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
            })
            val inputFrame = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(anthropicModelInput)
            }
            applyFocusBorder(inputFrame, anthropicModelInput)
            addView(inputFrame)
        }
        connCard.addView(anthropicModelBox)

        // TRANSLATE: Translate can use its own provider, key and model (built here, shown after CONNECTION).
        fun valueText() = TextView(this).apply {
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12); marginEnd = dp(4)
            }
        }
        fun navRow(label: String, value: TextView, topMarginDp: Int) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            background = ThemePalette.selectableRounded(
                this@SettingsActivity, fill = p.inputBg, pressedFill = p.pillBg, stroke = p.cardBorder, radiusDp = 12f,
            )
            setPadding(dp(14), dp(12), dp(10), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(topMarginDp) }
            addView(TextView(this@SettingsActivity).apply {
                text = label
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
            })
            addView(value)
            addView(ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(p.textMuted)
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
            })
        }
        val translateCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(12), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val tProviderValue = valueText()
        val tModelValue = valueText()
        /** The provider Translate uses right now: its own choice, or the card picked above. */
        fun translateTarget(): Provider = Prefs.translateProvider(this) ?: selectedProvider
        fun translateUsesMain(): Boolean = Prefs.translateProvider(this).let { it == null || it == selectedProvider }
        /** First option in the model list: blank translate model, i.e. the provider's usual model. */
        fun defaultModelOption(): String = if (translateUsesMain()) SAME_AS_MAIN_MODEL
            else "$DEFAULT_PREFIX (${Prefs.model(this, translateTarget())})"

        val tKeyLabel = TextView(this).apply {
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12); bottomMargin = dp(6) }
        }
        var loadingKey = false
        val tKeyInput = EditText(this).apply {
            isSingleLine = true
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(14), dp(11), dp(6), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    if (loadingKey) return
                    val tp = Prefs.translateProvider(this@SettingsActivity) ?: return
                    val key = e?.toString().orEmpty().trim()
                    // Saved straight away; keep the provider card's draft in step so Save can't undo it.
                    Prefs.setApiKey(this@SettingsActivity, tp, key)
                    drafts[tp] = key to (drafts[tp]?.second ?: Prefs.model(this@SettingsActivity, tp))
                }
            })
        }
        val tPaste = TextView(this).apply {
            text = "Paste"
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.selectableRounded(
                this@SettingsActivity, fill = p.brandSoft, pressedFill = p.pillBg, radiusDp = 8f,
            )
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(6) }
            setOnClickListener {
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                    ?.coerceToText(this@SettingsActivity)?.toString()?.trim()
                if (!clip.isNullOrEmpty()) {
                    tKeyInput.setText(clip)
                    tKeyInput.setSelection(clip.length)
                } else {
                    Toast.makeText(this@SettingsActivity, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                }
            }
        }
        var tKeyVisible = false
        val tEyeBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_eye)
            setColorFilter(p.textMuted)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = ThemePalette.softCircle(Color.TRANSPARENT, p.pillBg)
            contentDescription = "Show or hide Translate API key"
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            setOnClickListener {
                tKeyVisible = !tKeyVisible
                val sel = tKeyInput.selectionEnd.coerceAtLeast(0)
                tKeyInput.inputType = if (tKeyVisible) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                tKeyInput.setSelection(sel.coerceAtMost(tKeyInput.text.length))
                setImageResource(if (tKeyVisible) R.drawable.ic_eye_off else R.drawable.ic_eye)
            }
        }
        val tKeyFrame = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(tKeyInput)
            addView(tEyeBtn)
            addView(tPaste)
        }
        applyFocusBorder(tKeyFrame, tKeyInput)

        refreshTranslation = {
            val chosen = Prefs.translateProvider(this)
            tProviderValue.text = chosen?.label ?: SAME_AS_MAIN_PROVIDER
            val target = translateTarget()
            tModelValue.text = Prefs.translateModel(this, target).ifBlank { defaultModelOption() }
            val ownKey = !translateUsesMain()
            tKeyLabel.visibility = if (ownKey) View.VISIBLE else View.GONE
            tKeyFrame.visibility = if (ownKey) View.VISIBLE else View.GONE
            if (ownKey) {
                tKeyLabel.text = "${target.label} API key (used only for Translate)"
                tKeyInput.hint = target.keyHint
                loadingKey = true
                tKeyInput.setText(Prefs.apiKey(this, target))
                loadingKey = false
            }
        }

        translateCard.addView(navRow("Provider", tProviderValue, 0).apply {
            setOnClickListener {
                val options = listOf(SAME_AS_MAIN_PROVIDER) + Provider.values().map { it.label }
                val current = Prefs.translateProvider(this@SettingsActivity)?.label ?: SAME_AS_MAIN_PROVIDER
                showModelPickerSheet(
                    options, current, title = "Translate with",
                    subtitle = "Your other AI buttons keep using the provider above", allowCustom = false,
                ) { picked ->
                    Prefs.setTranslateProvider(this@SettingsActivity, Provider.values().firstOrNull { it.label == picked })
                    refreshTranslation()
                }
            }
        })
        fun pickTranslateModel(target: Provider, names: List<String>) {
            val first = defaultModelOption()
            val current = Prefs.translateModel(this, target).ifBlank { first }
            showModelPickerSheet(listOf(first) + names, current, title = "${target.label} translation model") { picked ->
                Prefs.setTranslateModel(this, target, if (picked == first) "" else picked)
                refreshTranslation()
            }
        }
        translateCard.addView(navRow("Model", tModelValue, 10).apply {
            setOnClickListener { rowView ->
                val target = translateTarget()
                if (!target.listsModels) {
                    pickTranslateModel(target, CLAUDE_MODELS)
                    return@setOnClickListener
                }
                val key = if (translateUsesMain()) apiKeyInput.text.toString() else tKeyInput.text.toString()
                rowView.isEnabled = false
                val prev = tModelValue.text
                tModelValue.text = "Loading…"
                Thread {
                    val result = runCatching { AiClient.listModels(target, key) }
                    runOnUiThread {
                        rowView.isEnabled = true
                        tModelValue.text = prev
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        result.onSuccess { names -> pickTranslateModel(target, names) }.onFailure { e ->
                            Toast.makeText(this@SettingsActivity, "Couldn't load models: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
        })
        translateCard.addView(tKeyLabel)
        translateCard.addView(tKeyFrame)
        translateCard.addView(TextView(this).apply {
            text = "Translate can use a different provider and model from your other AI buttons. " +
                "A larger model translates less common languages more accurately, but replies more slowly."
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        })

        // API key label + masked input + eye toggle + paste
        keyLabelView = TextView(this).apply {
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12); bottomMargin = dp(6) }
        }
        connCard.addView(keyLabelView)

        var keyVisible = false
        apiKeyInput = EditText(this).apply {
            isSingleLine = true
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(14), dp(11), dp(6), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val eyeBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_eye)
            setColorFilter(p.textMuted)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = ThemePalette.softCircle(Color.TRANSPARENT, p.pillBg)
            contentDescription = "Show or hide API key"
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            setOnClickListener {
                keyVisible = !keyVisible
                val sel = apiKeyInput.selectionEnd.coerceAtLeast(0)
                apiKeyInput.inputType = if (keyVisible) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                apiKeyInput.setSelection(sel.coerceAtMost(apiKeyInput.text.length))
                setImageResource(if (keyVisible) R.drawable.ic_eye_off else R.drawable.ic_eye)
            }
        }
        val pasteBtn = TextView(this).apply {
            text = "Paste"
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.selectableRounded(
                this@SettingsActivity, fill = p.brandSoft, pressedFill = p.pillBg, radiusDp = 8f,
            )
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(6) }
            setOnClickListener {
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@SettingsActivity)?.toString()?.trim()
                if (!clip.isNullOrEmpty()) {
                    apiKeyInput.setText(clip)
                    apiKeyInput.setSelection(clip.length)
                } else {
                    Toast.makeText(this@SettingsActivity, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val apiKeyFrame = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(apiKeyInput)
            addView(eyeBtn)
            addView(pasteBtn)
        }
        applyFocusBorder(apiKeyFrame, apiKeyInput)
        connCard.addView(apiKeyFrame)

        testStatusText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        // 3. WRITING PERSONA: "About you" + quick-tap chips
        sheet.addView(connCard)
        sheet.addView(sheetSectionTitle("TRANSLATE", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20) }
        })
        sheet.addView(translateCard)
        sheet.addView(sheetSectionTitle("WRITING PERSONA", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20) }
        })
        val personaCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(12), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        personaCard.addView(TextView(this).apply {
            text = "About you"
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        })
        personaCard.addView(mutedText("Personalises tone across rewrites & replies").apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2); bottomMargin = dp(10) }
        })

        val personaInput = EditText(this).apply {
            setText(Prefs.role(this@SettingsActivity))
            hint = "e.g. Engineer, concise, friendly, no jargon"
            gravity = Gravity.TOP or Gravity.START
            minLines = 2
            maxLines = 4
            background = null
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val personaFrame = LinearLayout(this).apply { addView(personaInput) }
        applyFocusBorder(personaFrame, personaInput)
        personaCard.addView(personaFrame)

        // Quick-tap persona trait chips
        val traits = listOf("Concise", "Friendly", "Formal", "Engineer", "Student", "Casual", "No jargon")
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chipViews = mutableListOf<Pair<String, TextView>>()
        fun refreshChips() {
            val parts = personaInput.text.toString().split(",").map { it.trim().lowercase() }.toSet()
            chipViews.forEach { (trait, tv) ->
                val active = trait.lowercase() in parts
                tv.background = ThemePalette.selectableRounded(
                    this,
                    fill = if (active) p.brandSoft else p.pillBg,
                    pressedFill = p.divider,
                    stroke = if (active) p.brandStart else null,
                    radiusDp = 14f,
                )
                tv.setTextColor(if (active) p.brandStart else p.textMuted)
                tv.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
        }
        traits.forEachIndexed { idx, trait ->
            val tv = TextView(this).apply {
                text = trait
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(11), dp(6), dp(11), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { if (idx > 0) marginStart = dp(6) }
                setOnClickListener {
                    val existing = personaInput.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                    val matchIdx = existing.indexOfFirst { it.equals(trait, ignoreCase = true) }
                    if (matchIdx >= 0) existing.removeAt(matchIdx) else existing.add(trait)
                    val updated = existing.joinToString(", ")
                    personaInput.setText(updated)
                    personaInput.setSelection(updated.length)
                    refreshChips()
                }
            }
            chipViews += trait to tv
            chipRow.addView(tv)
        }
        personaInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refreshChips()
            override fun afterTextChanged(s: Editable?) {}
        })
        refreshChips()
        personaCard.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
            addView(chipRow)
        })
        sheet.addView(personaCard)

        // Primary Save & Secondary Test buttons
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        val testBtn = TextView(this).apply {
            text = "Test"
            gravity = Gravity.CENTER
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.selectableRounded(
                this@SettingsActivity, fill = p.pillBg, pressedFill = p.divider, stroke = p.cardBorder, radiusDp = 22f,
            )
            setPadding(dp(20), dp(12), dp(20), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(8) }
            setOnClickListener { btn ->
                val key = apiKeyInput.text.toString().trim()
                val mdl = currentModelText().ifBlank { selectedProvider.defaultModel }
                if (key.isEmpty()) {
                    testStatusText.text = "Paste your ${selectedProvider.label} API key first"
                    testStatusText.setTextColor(p.brandStart)
                    testStatusText.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                btn.isEnabled = false
                (btn as TextView).text = "Testing…"
                testStatusText.text = "Checking connection to ${selectedProvider.label}…"
                testStatusText.setTextColor(p.textMuted)
                testStatusText.visibility = View.VISIBLE
                val started = android.os.SystemClock.elapsedRealtime()
                val prov = selectedProvider
                Thread {
                    val res = runCatching {
                        AiClient.rewrite(AiClient.Request(prov, key, mdl, ""), RewriteStyle.FIX, "hello")
                    }
                    val ms = android.os.SystemClock.elapsedRealtime() - started
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        btn.isEnabled = true
                        btn.text = "Test"
                        res.onSuccess {
                            val okColor = Color.parseColor(if (p.isDark) "#4ADE80" else "#1E8E4E")
                            testStatusText.text = "Connected · ${ms}ms ✓"
                            testStatusText.setTextColor(okColor)
                        }.onFailure { e ->
                            testStatusText.text = "Failed: ${e.message ?: e.javaClass.simpleName}"
                            testStatusText.setTextColor(p.brandStart)
                        }
                    }
                }.start()
            }
        }
        val saveBtn = TextView(this).apply {
            text = "Save AI Settings"
            gravity = Gravity.CENTER
            setTextColor(p.onBrand)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.orangeGradient(this@SettingsActivity, p, radiusDp = 22f)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val key = apiKeyInput.text.toString()
                val mdl = currentModelText().ifBlank { selectedProvider.defaultModel }
                val role = personaInput.text.toString()
                Prefs.save(this@SettingsActivity, selectedProvider, key, mdl, role)
                drafts[selectedProvider] = key to mdl
                refreshDashboard()
                Toast.makeText(this@SettingsActivity, "Saved — using ${selectedProvider.label}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        actionRow.addView(testBtn)
        actionRow.addView(saveBtn)
        sheet.addView(actionRow)
        sheet.addView(testStatusText)

        // 4. AI BEHAVIOR: Smart voice, App-aware tone, Custom buttons
        sheet.addView(sheetSectionTitle("AI BEHAVIOR", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(22) }
        })
        val behaviorCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(6), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        fun behaviorRow(iconRes: Int, title: String, sub: TextView, trailing: View): LinearLayout =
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
        behaviorCard.addView(behaviorRow(
            R.drawable.ic_mic, "Smart voice cleanup",
            mutedText("Removes \"um\", adds punctuation and applies \"no wait…\" before text goes in"),
            styledSwitch(p, Prefs.smartVoice(this)) {
                Prefs.setSmartVoice(this, it)
                refreshAiCard()
            },
        ))
        behaviorCard.addView(divider())
        behaviorCard.addView(behaviorRow(
            R.drawable.ic_sparkles, "Match the app",
            mutedText("Rewrites sound like chat in WhatsApp, email in Gmail, crisp in Slack"),
            styledSwitch(p, Prefs.appAwareTone(this)) {
                Prefs.setAppAwareTone(this, it)
                refreshAiCard()
            },
        ))
        behaviorCard.addView(divider())
        behaviorCard.addView(behaviorRow(
            R.drawable.ic_globe, "Bangla in AI answers",
            mutedText("The script rewrites, replies and Translate to Bangla come back in"),
            // Nothing on the right (the choices go below). A bare View would take the whole width.
            View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 0) },
        ))
        val scriptChips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        fun paintScriptChips() {
            val current = Prefs.aiBanglaScript(this)
            for (i in 0 until scriptChips.childCount) {
                val chip = scriptChips.getChildAt(i) as TextView
                val on = chip.tag == current
                chip.setTextColor(if (on) p.brandStart else p.textMuted)
                chip.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                chip.background = ThemePalette.roundedCard(
                    this, fill = if (on) p.brandSoft else p.pillBg,
                    stroke = if (on) p.brandBorder else p.pillBg, radiusDp = 14f,
                )
            }
        }
        BanglaScript.values().forEachIndexed { i, script ->
            scriptChips.addView(TextView(this).apply {
                text = script.label
                tag = script
                gravity = Gravity.CENTER
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(8), dp(7), dp(8), dp(7))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { if (i > 0) marginStart = dp(8) }
                setOnClickListener {
                    Prefs.setAiBanglaScript(this@SettingsActivity, script)
                    paintScriptChips()
                    refreshAiCard()
                }
            })
        }
        paintScriptChips()
        behaviorCard.addView(scriptChips)
        behaviorCard.addView(divider())
        behaviorCard.addView(pairListEditor(
            p, title = "Your AI buttons",
            hint = "One-tap buttons on the keyboard's AI bar",
            firstHint = "Button name, e.g. Make it funny",
            secondHint = "What the AI should do, e.g. Rewrite it with a light, funny touch",
            load = { Prefs.customPrompts(this).map { it.label to it.instruction } },
            save = { list ->
                Prefs.setCustomPrompts(this, list.map { CustomPrompt(it.first, it.second) })
                refreshAiCard()
            },
            shown = { (a, b) -> a to b },
        ))
        sheet.addView(behaviorCard)

        loadProviderFields(selectedProvider)
        applyBottomSheetInsets(sheet, dp(28))
        dialog.setContentView(wrapInSheetScroll(sheet))
        dialog.show()
    }

    private fun showModelPickerSheet(
        names: List<String>, current: String, title: String = "Ollama Cloud Models",
        subtitle: String? = null, allowCustom: Boolean = true, onSelect: (String) -> Unit,
    ) {
        val p = palette
        val dialog = createBottomSheetDialog()

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(20))
        }
        sheet.addView(dragHandle(p))
        sheet.addView(TextView(this).apply {
            text = title
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        sheet.addView(TextView(this).apply {
            text = subtitle ?: "${names.count { it != SAME_AS_MAIN_MODEL && !it.startsWith(DEFAULT_PREFIX) }} available models · or type a custom name"
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2); bottomMargin = dp(14) }
        })

        val searchBox = EditText(this).apply {
            hint = "Filter or enter custom model…"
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
        if (allowCustom) sheet.addView(searchBox)

        val listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val listScroll = MaxHeightScrollView(this, (resources.displayMetrics.heightPixels * 0.52f).toInt()).apply {
            isVerticalScrollBarEnabled = false
            addView(listContainer)
        }
        sheet.addView(listScroll)

        fun renderList(query: String) {
            listContainer.removeAllViews()
            val trimmed = query.trim()
            val q = trimmed.lowercase()
            val filtered = if (q.isEmpty()) names else names.filter { it.lowercase().contains(q) }
            if (allowCustom && trimmed.isNotEmpty() && names.none { it.equals(trimmed, ignoreCase = true) }) {
                listContainer.addView(TextView(this).apply {
                    text = "Use custom model \"$trimmed\""
                    setTextColor(p.brandStart)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = ThemePalette.selectableRounded(
                        this@SettingsActivity, fill = p.brandSoft, pressedFill = p.pillBg, stroke = p.brandBorder, radiusDp = 14f,
                    )
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(8) }
                    setOnClickListener {
                        onSelect(trimmed)
                        dialog.dismiss()
                    }
                })
            }
            if (filtered.isEmpty()) {
                if (trimmed.isEmpty()) {
                    listContainer.addView(TextView(this).apply {
                        text = "No matching models"
                        setTextColor(p.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        gravity = Gravity.CENTER
                        setPadding(dp(12), dp(24), dp(12), dp(24))
                    })
                }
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
                        onSelect(name)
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
            numSub.text = if (on) "1–0 row above letters" else "Numbers in 123 layout only"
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
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(10)
                    }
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
            R.drawable.ic_period, "Double-space period", mutedText("Double-tap space for \". \""),
            styledSwitch(p, Prefs.doubleSpacePeriod(this)) { Prefs.setDoubleSpacePeriod(this, it) },
        ))
        typingCard.addView(divider())
        typingCard.addView(typingRow(
            R.drawable.ic_check, "Autocorrect",
            mutedText("Fix typos on space"),
            styledSwitch(p, Prefs.autocorrect(this)) { Prefs.setAutocorrect(this, it) },
        ))
        typingCard.addView(divider())
        typingCard.addView(typingRow(
            R.drawable.ic_suggestions, "Word suggestions",
            mutedText("Suggest words while typing"),
            styledSwitch(p, Prefs.wordSuggestions(this)) { Prefs.setWordSuggestions(this, it) },
        ))
        typingCard.addView(divider())
        typingCard.addView(typingRow(
            R.drawable.ic_suggestions, "Next-word suggestions",
            mutedText("Predict next word"),
            styledSwitch(p, Prefs.nextWordSuggestions(this)) { Prefs.setNextWordSuggestions(this, it) },
        ))
        typingCard.addView(divider())
        // The user's own words (kept after a correction, or typed 5 times, or added here) stay
        // on this phone. The row opens an editor; nothing is deleted from here.
        val dictSub = mutedText("")
        fun updateDictRow() {
            val n = Prefs.learnedWords(this).size
            dictSub.text = if (n == 0) "No words yet" else "$n saved word${if (n == 1) "" else "s"}"
        }
        updateDictRow()
        val dictRow = typingRow(
            R.drawable.ic_dictionary, "My dictionary", dictSub,
            ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(p.textMuted)
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            },
        ).apply {
            background = ThemePalette.selectableRounded(
                this@SettingsActivity, fill = Color.TRANSPARENT, pressedFill = p.pillBg, radiusDp = 12f,
            )
            contentDescription = "My dictionary"
            setOnClickListener { showDictionarySheet(p) { updateDictRow() } }
        }
        typingCard.addView(dictRow)
        typingCard.addView(divider())
        typingCard.addView(typingRow(
            R.drawable.ic_clipboard, "Clipboard history",
            mutedText("Last 25 copies · on-device"),
            styledSwitch(p, Prefs.clipboardHistoryEnabled(this)) { Prefs.setClipboardHistoryEnabled(this, it) },
        ))
        typingCard.addView(divider())
        typingCard.addView(typingRow(
            R.drawable.ic_prompt, "Keyboard tips",
            mutedText("Gestures & shortcuts"),
            ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(p.textMuted)
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            },
        ).apply {
            background = ThemePalette.selectableRounded(
                this@SettingsActivity, fill = Color.TRANSPARENT, pressedFill = p.pillBg, radiusDp = 12f,
            )
            contentDescription = "Keyboard tips"
            setOnClickListener { showKeyboardTipsSheet(p) }
        })
        sheet.addView(typingCard)

        // LANGUAGES: English is always on; the globe switches between the ones turned on
        sheet.addView(sheetSectionTitle("LANGUAGES", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
        })
        sheet.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(4), dp(14), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            KeyboardLanguage.values().forEachIndexed { i, lang ->
                if (i > 0) addView(divider())
                val trailing: View = if (lang == KeyboardLanguage.ENGLISH) {
                    TextView(this@SettingsActivity).apply {
                        text = "On"
                        setTextColor(p.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    }
                } else {
                    styledSwitch(p, lang.code in Prefs.keyboardLanguages(this@SettingsActivity)) {
                        Prefs.setKeyboardLanguageOn(this@SettingsActivity, lang.code, it)
                    }
                }
                addView(typingRow(R.drawable.ic_globe, lang.label, mutedText(lang.about), trailing))
            }
            addView(mutedText("Tap the globe under the keys to switch between the languages that are on.").apply {
                setPadding(0, dp(4), 0, dp(10))
            })
        })

        // TEXT SHORTCUTS: ";mail" + space -> saved text
        sheet.addView(sheetSectionTitle("TEXT SHORTCUTS", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
        })
        sheet.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(6), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            addView(pairListEditor(
                p, title = "Shortcuts",
                hint = "Type ;shortcut + space",
                firstHint = "Shortcut, e.g. mail",
                secondHint = "Expanded text",
                load = { Prefs.snippets(this@SettingsActivity).map { it.key to it.text } },
                save = { list ->
                    Prefs.setSnippets(this@SettingsActivity, list.map { Snippet(it.first.trim().removePrefix(";").lowercase(), it.second) })
                },
                shown = { (a, b) -> ";${a.removePrefix(";").lowercase()}" to b },
                firstIsKey = true,
            ))
        })

        // EMAILS & PASSWORDS: saved emails for email fields, and the password vault
        sheet.addView(sheetSectionTitle("EMAILS & PASSWORDS", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
        })
        sheet.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(6), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            addView(savedEmailsEditor(p))
            addView(settingSwitchRow(p, "Auto-save emails",
                "Save new emails automatically", Prefs.autoSaveEmails(this@SettingsActivity)) {
                Prefs.setAutoSaveEmails(this@SettingsActivity, it)
            })
            addView(View(this@SettingsActivity).apply {
                setBackgroundColor(p.divider)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    topMargin = dp(12)
                }
            })
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, dp(4))
                background = ThemePalette.selectableRounded(this@SettingsActivity, fill = Color.TRANSPARENT, pressedFill = p.pillBg, radiusDp = 10f)
                addView(LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(10)
                    }
                    addView(TextView(this@SettingsActivity).apply {
                        text = "Password vault"
                        setTextColor(p.textPrimary)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    addView(TextView(this@SettingsActivity).apply {
                        text = "Locked logins · on-device"
                        setTextColor(p.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    })
                })
                addView(ImageView(this@SettingsActivity).apply {
                    setImageResource(R.drawable.ic_chevron_right)
                    setColorFilter(p.textMuted)
                    layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
                })
                setOnClickListener { startActivity(Intent(this@SettingsActivity, VaultActivity::class.java)) }
            })
            addView(settingSwitchRow(p, "Offer to save passwords",
                "Ask to save new logins", Prefs.offerSavePasswords(this@SettingsActivity)) {
                Prefs.setOfferSavePasswords(this@SettingsActivity, it)
                if (it) Prefs.clearNeverSaveApps(this@SettingsActivity)
            })
        })

        // KEYBOARD SIZE: height and one-handed mode
        sheet.addView(sheetSectionTitle("KEYBOARD SIZE", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
        })
        sheet.addView(keyboardSizeCard(p))

        // STICKERS & GIFS section
        sheet.addView(sheetSectionTitle("STICKERS & GIFS", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
        })
        sheet.addView(stickerSection(p))

        // BACKUP: one file saved to Google Drive (or anywhere) through Android's save screen
        sheet.addView(sheetSectionTitle("BACKUP", p).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
        })
        sheet.addView(backupCard(p))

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
                text = "Vibrate on tap"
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
            refreshDashboard()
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

    private fun showKeyboardTipsSheet(p: AppPalette) {
        val dialog = createBottomSheetDialog()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(24))
        }
        sheet.addView(dragHandle(p))
        sheet.addView(TextView(this).apply {
            text = "Keyboard tips"
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10); bottomMargin = dp(14) }
        })

        val tips = listOf(
            "✨ Ask" to "Type a custom AI prompt",
            "🎙 Voice" to "Speak to translate",
            "Globe" to "Tap for Bangla · hold to translate",
            "Space" to "Hold and slide to move cursor",
            "Letters" to "Hold for accents (é, ö, ő…)",
            ". key" to "Hold for ? ! and punctuation",
            "123" to "Hold for full number pad",
            "Key icon" to "Fill saved logins from vault",
        )
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        tips.forEachIndexed { idx, (keyLabel, desc) ->
            if (idx > 0) {
                card.addView(View(this).apply {
                    setBackgroundColor(p.divider)
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
                })
            }
            card.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                addView(TextView(this@SettingsActivity).apply {
                    text = keyLabel
                    gravity = Gravity.CENTER
                    setTextColor(p.brandStart)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.brandSoft, radiusDp = 8f)
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                    minWidth = dp(76)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(12) }
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = desc
                    setTextColor(p.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
            })
        }
        sheet.addView(card)
        applyBottomSheetInsets(sheet, dp(24))
        dialog.setContentView(wrapInSheetScroll(sheet))
        dialog.show()
    }

    /**
     * A list of two-part entries (button + instruction, shortcut + text) with Add and remove.
     * [shown] turns an entry into the title and subtitle displayed for it.
     */
    private fun pairListEditor(
        p: AppPalette, title: String, hint: String, firstHint: String, secondHint: String,
        load: () -> List<Pair<String, String>>, save: (List<Pair<String, String>>) -> Unit,
        shown: (Pair<String, String>) -> Pair<String, String>, firstIsKey: Boolean = false,
    ): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
        fun rebuild() {
            box.removeAllViews()
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(this@SettingsActivity).apply {
                        text = title
                        setTextColor(p.textPrimary)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    addView(TextView(this@SettingsActivity).apply {
                        text = hint
                        setTextColor(p.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    })
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = "+ Add"
                    setTextColor(p.brandStart)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = ThemePalette.selectableRounded(this@SettingsActivity, fill = p.brandSoft, pressedFill = p.pillBg, radiusDp = 10f)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    setOnClickListener {
                        showPairDialog(p, title, firstHint, secondHint, firstIsKey) { a, b ->
                            save(load() + (a to b))
                            rebuild()
                        }
                    }
                })
            })
            load().forEachIndexed { i, entry ->
                val (head, sub) = shown(entry)
                box.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.pillBg, radiusDp = 10f)
                    setPadding(dp(12), dp(8), dp(4), dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(8) }
                    addView(LinearLayout(this@SettingsActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        addView(TextView(this@SettingsActivity).apply {
                            text = head
                            setTextColor(p.brandStart)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            typeface = Typeface.DEFAULT_BOLD
                        })
                        addView(TextView(this@SettingsActivity).apply {
                            text = sub.replace('\n', ' ')
                            maxLines = 2
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            setTextColor(p.textMuted)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        })
                    })
                    addView(ImageView(this@SettingsActivity).apply {
                        setImageResource(R.drawable.ic_close)
                        setColorFilter(p.textMuted)
                        setPadding(dp(9), dp(9), dp(9), dp(9))
                        contentDescription = "Remove"
                        background = ThemePalette.softCircle(Color.TRANSPARENT, p.divider)
                        layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                        setOnClickListener {
                            save(load().filterIndexed { j, _ -> j != i })
                            rebuild()
                        }
                    })
                })
            }
        }
        rebuild()
        return box
    }

    private fun settingSwitchRow(p: AppPalette, title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(4))
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(10)
                }
                addView(TextView(this@SettingsActivity).apply {
                    text = title
                    setTextColor(p.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = sub
                    setTextColor(p.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                })
            })
            addView(styledSwitch(p, checked, onChange))
        }

    /** Saved emails: offered as chips in email fields; add or remove them here. */
    private fun savedEmailsEditor(p: AppPalette): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
        fun rebuild() {
            box.removeAllViews()
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(10)
                    }
                    addView(TextView(this@SettingsActivity).apply {
                        text = "Saved emails"
                        setTextColor(p.textPrimary)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    addView(TextView(this@SettingsActivity).apply {
                        text = "Quick-fill chips in email fields"
                        setTextColor(p.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    })
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = "+ Add"
                    setTextColor(p.brandStart)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = ThemePalette.selectableRounded(this@SettingsActivity, fill = p.brandSoft, pressedFill = p.pillBg, radiusDp = 10f)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    setOnClickListener { showAddEmailDialog(p) { rebuild() } }
                })
            })
            Prefs.savedEmails(this).forEach { email ->
                box.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.pillBg, radiusDp = 10f)
                    setPadding(dp(12), dp(4), dp(4), dp(4))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(8) }
                    addView(TextView(this@SettingsActivity).apply {
                        text = email
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setTextColor(p.textPrimary)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    addView(ImageView(this@SettingsActivity).apply {
                        setImageResource(R.drawable.ic_close)
                        setColorFilter(p.textMuted)
                        setPadding(dp(9), dp(9), dp(9), dp(9))
                        contentDescription = "Remove $email"
                        background = ThemePalette.softCircle(Color.TRANSPARENT, p.divider)
                        layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                        setOnClickListener {
                            Prefs.setSavedEmails(this@SettingsActivity, Prefs.savedEmails(this@SettingsActivity) - email)
                            rebuild()
                        }
                    })
                })
            }
        }
        rebuild()
        return box
    }

    private fun showAddEmailDialog(p: AppPalette, onSaved: () -> Unit) {
        val dialog = createBottomSheetDialog()
        val input = EditText(this).apply {
            hint = "you@example.com"
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.inputBg, stroke = p.cardBorder, radiusDp = 12f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val error = TextView(this).apply {
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            visibility = View.GONE
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(24))
            addView(dragHandle(p))
            addView(TextView(this@SettingsActivity).apply {
                text = "Add an email"
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(12), 0, 0)
            })
            addView(input)
            addView(error)
            addView(TextView(this@SettingsActivity).apply {
                text = "Save"
                gravity = Gravity.CENTER
                setTextColor(p.onBrand)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                background = ThemePalette.orangeGradient(this@SettingsActivity, p, radiusDp = 22f)
                setPadding(0, dp(13), 0, dp(13))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(16) }
                setOnClickListener {
                    val email = input.text.toString().trim()
                    val problem = when {
                        !Regex("^[^@\\s]+@[^@\\s]+\\.[a-zA-Z]{2,}$").matches(email) -> "That doesn't look like an email address"
                        !Prefs.addSavedEmail(this@SettingsActivity, email) -> "Already saved"
                        else -> null
                    }
                    if (problem != null) {
                        error.text = problem
                        error.visibility = View.VISIBLE
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                }
            })
        }
        applyBottomSheetInsets(sheet, dp(24))
        dialog.setContentView(wrapInSheetScroll(sheet))
        // Emails can also be saved from the keyboard while this is open: refresh the list either way.
        dialog.setOnDismissListener { onSaved() }
        dialog.show()
    }

    /** Asks for the two parts of a new entry; [onSave] gets them trimmed and non-empty. */
    private fun showPairDialog(
        p: AppPalette, title: String, firstHint: String, secondHint: String, firstIsKey: Boolean,
        onSave: (String, String) -> Unit,
    ) {
        val dialog = createBottomSheetDialog()
        fun field(hintText: String, multiLine: Boolean) = EditText(this).apply {
            hint = hintText
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.inputBg, stroke = p.cardBorder, radiusDp = 12f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            if (multiLine) {
                minLines = 2
                maxLines = 5
                gravity = Gravity.TOP or Gravity.START
            } else {
                isSingleLine = true
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val first = field(firstHint, multiLine = false)
        val second = field(secondHint, multiLine = true)
        val error = TextView(this).apply {
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            visibility = View.GONE
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(24))
            addView(dragHandle(p))
            addView(TextView(this@SettingsActivity).apply {
                text = "Add to ${title.lowercase()}"
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(12), 0, 0)
            })
            addView(first)
            addView(second)
            addView(error)
            addView(TextView(this@SettingsActivity).apply {
                text = "Save"
                gravity = Gravity.CENTER
                setTextColor(p.onBrand)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                background = ThemePalette.orangeGradient(this@SettingsActivity, p, radiusDp = 22f)
                setPadding(0, dp(13), 0, dp(13))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(16) }
                setOnClickListener {
                    val a = first.text.toString().trim().let { if (firstIsKey) it.removePrefix(";") else it }
                    val b = second.text.toString().trim()
                    val problem = when {
                        a.isEmpty() || b.isEmpty() -> "Fill in both boxes"
                        firstIsKey && !a.all { it.isLetterOrDigit() } -> "Use only letters and numbers in the shortcut"
                        else -> null
                    }
                    if (problem != null) {
                        error.text = problem
                        error.visibility = View.VISIBLE
                        return@setOnClickListener
                    }
                    onSave(a, b)
                    dialog.dismiss()
                }
            })
        }
        applyBottomSheetInsets(sheet, dp(24))
        dialog.setContentView(wrapInSheetScroll(sheet))
        dialog.show()
    }

    /** Key height slider and one-handed mode (Off / Left / Right). */
    private fun keyboardSizeCard(p: AppPalette): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val value = TextView(this).apply {
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
        }
        fun heightWord(v: Int) = when {
            v < 92 -> "Short · $v%"
            v <= 108 -> "Normal · $v%"
            else -> "Tall · $v%"
        }
        val start = Prefs.keyboardHeight(this)
        value.text = heightWord(start)
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@SettingsActivity).apply {
                text = "Keyboard height"
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(value)
        })
        card.addView(SeekBar(this).apply {
            max = 50 // 80%..130%
            progress = start - 80
            progressTintList = ColorStateList.valueOf(p.brandStart)
            thumbTintList = ColorStateList.valueOf(p.brandStart)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, v: Int, fromUser: Boolean) {
                    value.text = heightWord(80 + v)
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {
                    Prefs.setKeyboardHeight(this@SettingsActivity, 80 + bar.progress)
                }
            })
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6); bottomMargin = dp(12) }
        })

        // Letter size: key letters, symbols, icons and suggestions.
        val sizeValue = TextView(this).apply {
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
        }
        fun sizeWord(v: Int) = when {
            v < 92 -> "Small · $v%"
            v <= 108 -> "Normal · $v%"
            v <= 128 -> "Large · $v%"
            else -> "Extra large · $v%"
        }
        val sample = TextView(this).apply {
            text = "Aa"
            setTextColor(p.textPrimary)
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT
            layoutParams = LinearLayout.LayoutParams(dp(56), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        fun showSize(v: Int) {
            sizeValue.text = sizeWord(v)
            sample.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f * v / 100f)
        }
        val sizeStart = Prefs.keyLabelSize(this)
        showSize(sizeStart)
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@SettingsActivity).apply {
                text = "Key letter size"
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(sizeValue)
        })
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2); bottomMargin = dp(12) }
            addView(SeekBar(this@SettingsActivity).apply {
                max = 70 // 80%..150%
                progress = sizeStart - 80
                progressTintList = ColorStateList.valueOf(p.brandStart)
                thumbTintList = ColorStateList.valueOf(p.brandStart)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, v: Int, fromUser: Boolean) = showSize(80 + v)
                    override fun onStartTrackingTouch(bar: SeekBar) {}
                    override fun onStopTrackingTouch(bar: SeekBar) {
                        Prefs.setKeyLabelSize(this@SettingsActivity, 80 + bar.progress)
                    }
                })
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(sample)
        })

        // Letter bubble above the pressed key.
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(10)
                }
                addView(TextView(this@SettingsActivity).apply {
                    text = "Key press pop-up"
                    setTextColor(p.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = "Show letter bubble on tap"
                    setTextColor(p.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                })
            })
            addView(styledSwitch(p, Prefs.keyPreview(this@SettingsActivity)) { on ->
                Prefs.setKeyPreview(this@SettingsActivity, on)
            })
        })

        card.addView(TextView(this).apply {
            text = "One-handed mode"
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        })
        val segment = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.pillBg, radiusDp = 20f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val options = listOf(OneHanded.OFF to "Off", OneHanded.LEFT to "Left", OneHanded.RIGHT to "Right")
        val tabs = mutableListOf<Pair<OneHanded, TextView>>()
        fun refresh() {
            val current = Prefs.oneHanded(this)
            tabs.forEach { (mode, tv) ->
                val on = mode == current
                tv.background = if (on) ThemePalette.orangeGradient(this, p, radiusDp = 16f) else null
                tv.setTextColor(if (on) p.onBrand else p.textMuted)
                tv.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
        }
        options.forEach { (mode, label) ->
            val tv = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(9), 0, dp(9))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    Prefs.setOneHanded(this@SettingsActivity, mode)
                    refresh()
                }
            }
            tabs += mode to tv
            segment.addView(tv)
        }
        card.addView(segment)
        refresh()
        return card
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
        private const val REQ_STICKER_FOLDER = 3
        private const val REQ_BACKUP_UNLOCK = 10
        private const val REQ_BACKUP_SAVE = 11
        private const val REQ_RESTORE_OPEN = 12
        private const val REQ_RESTORE_UNLOCK = 13
        private val BACKUP_REQUESTS = setOf(REQ_BACKUP_UNLOCK, REQ_BACKUP_SAVE, REQ_RESTORE_OPEN, REQ_RESTORE_UNLOCK)
        /** Where WhatsApp keeps received stickers: the folder picker opens here if it exists. */
        private const val WHATSAPP_STICKERS = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Stickers"
        private const val SAME_AS_MAIN_MODEL = "Same as main model"
        private const val SAME_AS_MAIN_PROVIDER = "Same as main provider"
        private const val DEFAULT_PREFIX = "Default"
        /** Claude models offered for Translate when the provider is Anthropic. */
        private val CLAUDE_MODELS = listOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5")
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

    /** Picks a whole folder (a sticker pack, WhatsApp's sticker folder...) and imports every image in it. */
    private fun openStickerFolderPicker() {
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val docId = "primary:$WHATSAPP_STICKERS"
                putExtra(
                    DocumentsContract.EXTRA_INITIAL_URI,
                    DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", docId),
                )
            }
        }
        @Suppress("DEPRECATION")
        runCatching { startActivityForResult(pick, REQ_STICKER_FOLDER) }
            .onFailure { Toast.makeText(this, "No folder picker on this phone", Toast.LENGTH_SHORT).show() }
    }

    /** The image files directly inside a folder picked with [openStickerFolderPicker]. Blocking. */
    private fun imagesInTree(tree: Uri): List<Uri> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree),
        )
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE)
        return buildList {
            contentResolver.query(children, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val mime = c.getString(1).orEmpty()
                    if (mime.startsWith("image/")) {
                        add(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)))
                    }
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode in BACKUP_REQUESTS) return onBackupResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode != REQ_STICKERS && requestCode != REQ_STICKER_FOLDER) return
        val tree = if (requestCode == REQ_STICKER_FOLDER) data.data ?: return else null
        val picked = buildList {
            data.data?.let { add(it) }
            data.clipData?.let { clip -> for (i in 0 until clip.itemCount) add(clip.getItemAt(i).uri) }
        }.distinct()
        if (tree == null && picked.isEmpty()) return
        if (tree != null) Toast.makeText(this, "Importing…", Toast.LENGTH_SHORT).show()
        Thread {
            val uris = if (tree != null) runCatching { imagesInTree(tree) }.getOrDefault(emptyList()) else picked
            val (saved, dupes) = StickerStore.importAll(this, uris)
            runOnUiThread {
                val msg = when {
                    uris.isEmpty() -> "No images in that folder"
                    saved == 0 && dupes > 0 -> "Already added - nothing new"
                    saved == 0 -> "Couldn't add - only GIF, PNG, WebP and JPEG images work"
                    else -> "Added $saved sticker${if (saved == 1) "" else "s"}" +
                        if (dupes > 0) " ($dupes already there)" else ""
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                refreshStickerGrid?.invoke()
            }
        }.start()
    }

    // ---------------------------------------------------------------- backup

    private var backupStatus: TextView? = null
    private val backupButtons = mutableListOf<TextView>()
    /** A backup or restore is running: the buttons wait. */
    private var backupBusy = false
        set(value) {
            field = value
            backupButtons.forEach { it.isEnabled = !value; it.alpha = if (value) 0.5f else 1f }
        }
    /** The user asked for passwords in the backup: never quietly make one without them. */
    private var backupWantsPasswords = false
    private var restoreSummary: String? = null

    /**
     * The passphrase and logins between the steps of a backup or restore (unlock, file picker).
     * Kept outside the activity so they survive it being rebuilt (rotation, split screen), and
     * never written to saved state, which can end up on disk. Cleared as soon as they are used.
     */
    private object BackupSession {
        @Volatile var passphrase: String? = null
        @Volatile var entries: List<VaultEntry>? = null
        @Volatile var restoreEntries: List<VaultEntry>? = null
        fun clear() { passphrase = null; entries = null; restoreEntries = null }
    }

    private fun setBackupStatus(text: String) {
        backupStatus?.text = text
    }

    private fun alive() = !isFinishing && !isDestroyed

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("backup_wants_passwords", backupWantsPasswords)
    }

    private fun lastBackupText(): String {
        val at = Prefs.lastBackupAt(this)
        return if (at == 0L) "No backup yet" else "Last backup: ${relativeTime(at)}"
    }

    private fun backupCard(p: AppPalette): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
        setPadding(dp(14), dp(12), dp(14), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }
        addView(TextView(this@SettingsActivity).apply {
            text = "Back up to Google Drive"
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        })
        addView(TextView(this@SettingsActivity).apply {
            text = "Stickers, GIFs, emails, shortcuts, dictionary and passwords in one file. " +
                "Pick Drive in the save screen. API keys stay on the phone."
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        })
        addView(TextView(this@SettingsActivity).apply {
            text = restoreSummary ?: lastBackupText()
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(8), 0, 0)
            backupStatus = this
        })
        backupButtons.clear()
        addView(LinearLayout(this@SettingsActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            addView(backupButton(p, "Back up", filled = true) { if (!backupBusy) showBackupSheet(p) }.also { backupButtons += it },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            addView(backupButton(p, "Restore", filled = false) { if (!backupBusy) openRestoreFile() }.also { backupButtons += it },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
            backupBusy = backupBusy // grey out the new buttons if a job is still running
        })
    }

    private fun backupButton(p: AppPalette, label: String, filled: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(12), 0, dp(12))
        if (filled) {
            setTextColor(p.onBrand)
            background = ThemePalette.orangeGradient(this@SettingsActivity, p, radiusDp = 22f)
        } else {
            setTextColor(p.brandStart)
            background = ThemePalette.selectableRounded(this@SettingsActivity, fill = p.brandSoft, pressedFill = p.pillBg, radiusDp = 22f)
        }
        setOnClickListener { onClick() }
    }

    private fun passphraseField(p: AppPalette, hintText: String) = EditText(this).apply {
        hint = hintText
        isSingleLine = true
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        setTextColor(p.textPrimary)
        setHintTextColor(p.textMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.inputBg, stroke = p.cardBorder, radiusDp = 12f)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) }
    }

    private fun sheetTitle(p: AppPalette, text: String, sub: String): List<View> = listOf(
        TextView(this).apply {
            this.text = text
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(12), 0, 0)
        },
        TextView(this).apply {
            this.text = sub
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(4), 0, 0)
        },
    )

    /** Step 1 of a backup: passwords in or out, and the passphrase that locks them. */
    private fun showBackupSheet(p: AppPalette) {
        val dialog = createBottomSheetDialog()
        val vaultLocked = Vault.hasData(this) && !Vault.deviceSecure(this)
        val hasVault = Vault.hasData(this) && !vaultLocked
        val pass1 = passphraseField(p, "Backup passphrase (8+ characters)")
        val pass2 = passphraseField(p, "Type it again")
        val error = TextView(this).apply {
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            visibility = View.GONE
        }
        var include = hasVault
        val passBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(pass1)
            addView(pass2)
            addView(TextView(this@SettingsActivity).apply {
                text = "You'll need this passphrase to restore your passwords. Nobody can recover it if it's lost."
                setTextColor(p.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(6), 0, 0)
            })
            visibility = if (include) View.VISIBLE else View.GONE
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(24))
            addView(dragHandle(p))
            sheetTitle(p, "Back up", "Next, choose Google Drive (or another place) in the save screen.").forEach { addView(it) }
            if (hasVault) {
                addView(settingSwitchRow(p, "Include passwords", "Locked with a passphrase you choose", include) {
                    include = it
                    passBox.visibility = if (it) View.VISIBLE else View.GONE
                })
                addView(passBox)
            } else {
                addView(TextView(this@SettingsActivity).apply {
                    text = if (vaultLocked) {
                        "Your vault can't be opened without a screen lock, so passwords can't be in this backup."
                    } else {
                        "Your vault is empty, so no passwords will be in this backup."
                    }
                    setTextColor(p.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setPadding(0, dp(10), 0, 0)
                })
            }
            addView(error)
            addView(backupButton(p, "Next", filled = true) {
                val a = pass1.text.toString()
                val problem = when {
                    !include -> null
                    a.length < 8 -> "Use at least 8 characters"
                    a != pass2.text.toString() -> "The two passphrases are different"
                    else -> null
                }
                if (problem != null) {
                    error.text = problem
                    error.visibility = View.VISIBLE
                    return@backupButton
                }
                dialog.dismiss()
                BackupSession.clear()
                BackupSession.passphrase = if (include) a else null
                backupWantsPasswords = include
                if (include) {
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(this@SettingsActivity, VaultUnlockActivity::class.java), REQ_BACKUP_UNLOCK)
                } else {
                    pickBackupPlace()
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(16) }
            })
        }
        applyBottomSheetInsets(sheet, dp(24))
        dialog.setContentView(wrapInSheetScroll(sheet))
        dialog.show()
    }

    private fun pickBackupPlace() {
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, "QuickType-backup-$day.zip")
        }
        @Suppress("DEPRECATION")
        runCatching { startActivityForResult(intent, REQ_BACKUP_SAVE) }
            .onFailure {
                BackupSession.clear()
                backupWantsPasswords = false
                setBackupStatus("No app to save files with")
            }
    }

    private fun openRestoreFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        }
        @Suppress("DEPRECATION")
        runCatching { startActivityForResult(intent, REQ_RESTORE_OPEN) }
            .onFailure { setBackupStatus("No app to open files with") }
    }

    private fun onBackupResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK) {
            if (requestCode == REQ_RESTORE_UNLOCK) setBackupStatus("Passwords not restored: the vault wasn't unlocked")
            BackupSession.clear()
            backupWantsPasswords = false
            return
        }
        when (requestCode) {
            REQ_BACKUP_UNLOCK -> {
                BackupSession.entries = Vault.unlockedEntries().orEmpty()
                pickBackupPlace()
            }
            REQ_BACKUP_SAVE -> {
                val uri = data?.data
                val pass = BackupSession.passphrase
                val entries = BackupSession.entries
                val wanted = backupWantsPasswords
                BackupSession.clear()
                backupWantsPasswords = false
                if (uri == null) return
                if (wanted && (pass == null || entries == null)) {
                    // QuickType was closed in between and the unlocked logins are gone.
                    runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, uri) }
                    setBackupStatus("Backup stopped: passwords weren't ready. Tap Back up again")
                    return
                }
                backupBusy = true
                setBackupStatus("Backing up...")
                Thread {
                    val result = runCatching { Backup.write(this, uri, if (wanted) entries else null, if (wanted) pass else null) }
                    runOnUiThread {
                        backupBusy = false
                        if (!alive()) return@runOnUiThread
                        restoreSummary = null
                        result.onSuccess {
                            Prefs.setLastBackupAt(this, System.currentTimeMillis())
                            val pw = if (wanted) ", ${entries.orEmpty().size} passwords" else ""
                            setBackupStatus("Backed up: ${StickerStore.count(this)} stickers and GIFs$pw")
                        }.onFailure { setBackupStatus("Backup failed: ${it.message ?: it.javaClass.simpleName}") }
                    }
                }.start()
            }
            REQ_RESTORE_OPEN -> {
                val uri = data?.data ?: return
                backupBusy = true
                setBackupStatus("Restoring...")
                Thread {
                    val result = runCatching { Backup.read(this, uri) }
                    runOnUiThread {
                        backupBusy = false
                        if (!alive()) return@runOnUiThread
                        result.onSuccess { r ->
                            refreshStickerGrid?.invoke()
                            restoreSummary = if (r.stickers + r.emails + r.shortcuts + r.words == 0) {
                                "Everything in this backup is already on this phone"
                            } else {
                                "Restored ${r.stickers} stickers and GIFs, ${r.emails} emails, " +
                                    "${r.shortcuts} shortcuts and ${r.words} words"
                            }
                            setBackupStatus(restoreSummary!!)
                            if (r.vault != null) showRestorePasswordsSheet(palette, r.vault, r.vaultCount)
                        }.onFailure { setBackupStatus("Restore failed: ${it.message ?: it.javaClass.simpleName}") }
                    }
                }.start()
            }
            REQ_RESTORE_UNLOCK -> {
                val entries = BackupSession.restoreEntries
                BackupSession.clear()
                if (entries == null) {
                    setBackupStatus("Passwords not restored: QuickType was closed in between. Tap Restore again")
                    return
                }
                backupBusy = true
                Thread {
                    val result = runCatching { Vault.mergeAll(this, entries) }
                    runOnUiThread {
                        backupBusy = false
                        if (!alive()) return@runOnUiThread
                        val base = restoreSummary ?: "Restored"
                        restoreSummary = result.fold(
                            onSuccess = { n -> if (n == 0) "$base. Passwords: all already saved" else "$base. Passwords added or updated: $n" },
                            onFailure = { "$base. Couldn't restore passwords: ${it.javaClass.simpleName}" },
                        )
                        setBackupStatus(restoreSummary!!)
                    }
                }.start()
            }
        }
    }

    /** Restore, step 2: the passphrase that opens the backup's passwords. */
    private fun showRestorePasswordsSheet(p: AppPalette, vault: org.json.JSONObject, count: Int) {
        val dialog = createBottomSheetDialog()
        val pass = passphraseField(p, "Backup passphrase")
        val error = TextView(this).apply {
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            visibility = View.GONE
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(24))
            addView(dragHandle(p))
            sheetTitle(p, "Restore passwords", "This backup has $count password${if (count == 1) "" else "s"}. Type the passphrase you chose when you made it.").forEach { addView(it) }
            addView(pass)
            addView(error)
            val open = backupButton(p, "Restore passwords", filled = true) {}
            open.setOnClickListener {
                if (!Vault.deviceSecure(this@SettingsActivity)) {
                    error.text = "Set a screen lock in Android settings first: the vault needs one"
                    error.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                val text = pass.text.toString()
                open.isEnabled = false
                open.text = "Checking..."
                Thread {
                    val result = runCatching { Backup.decryptVault(vault, text) }
                    runOnUiThread {
                        open.isEnabled = true
                        open.text = "Restore passwords"
                        if (!alive()) return@runOnUiThread
                        result.onSuccess { list ->
                            dialog.dismiss()
                            BackupSession.restoreEntries = list
                            @Suppress("DEPRECATION")
                            startActivityForResult(Intent(this@SettingsActivity, VaultUnlockActivity::class.java), REQ_RESTORE_UNLOCK)
                        }.onFailure {
                            error.text = if (it is Backup.WrongPassphrase) "That passphrase doesn't open this backup" else "Couldn't read the passwords"
                            error.visibility = View.VISIBLE
                        }
                    }
                }.start()
            }
            addView(open.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(16) }
            })
            addView(backupButton(p, "Skip passwords", filled = false) { dialog.dismiss() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            })
        }
        applyBottomSheetInsets(sheet, dp(24))
        dialog.setContentView(wrapInSheetScroll(sheet))
        dialog.show()
    }

    /** Decodes sticker thumbnails off the UI thread, two at a time, and keeps recent ones. */
    private val thumbExecutor by lazy { java.util.concurrent.Executors.newFixedThreadPool(2) }
    private val thumbCache = android.util.LruCache<String, android.graphics.Bitmap>(240)

    private fun loadThumb(file: java.io.File, sizePx: Int, into: ImageView) {
        val key = file.path + "@" + sizePx
        into.tag = key
        thumbCache.get(key)?.let { return into.setImageBitmap(it) }
        into.setImageDrawable(null)
        thumbExecutor.execute {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.path, opts)
            opts.inSampleSize = maxOf(1, maxOf(opts.outWidth, opts.outHeight) / (sizePx * 2))
            opts.inJustDecodeBounds = false
            val bmp = android.graphics.BitmapFactory.decodeFile(file.path, opts) ?: return@execute
            thumbCache.put(key, bmp)
            runOnUiThread { if (into.tag == key) into.setImageBitmap(bmp) }
        }
    }

    /** A rounded sticker tile. */
    private fun stickerTile(p: AppPalette, sizePx: Int): ImageView = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(5), dp(5), dp(5), dp(5))
        background = ThemePalette.selectableRounded(
            this@SettingsActivity, fill = p.inputBg, pressedFill = p.pillBg, radiusDp = 12f,
        )
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(0, sizePx, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
    }

    /**
     * Section of the Keyboard Settings sheet: a compact summary (count, one row of previews,
     * add buttons). The full list, where stickers are deleted, opens in its own sheet.
     */
    private fun stickerSection(p: AppPalette): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.cardBg, stroke = p.cardBorder, radiusDp = 16f)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }

        // Header: icon, title + count, Manage
        val subtitle = TextView(this).apply {
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        val manage = TextView(this).apply {
            text = "Manage"
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.selectableRounded(
                this@SettingsActivity, fill = p.brandSoft, pressedFill = p.pillBg, radiusDp = 16f,
            )
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener { showManageStickersSheet(p) }
        }
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(iconBadge(R.drawable.ic_sticker, p))
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@SettingsActivity).apply {
                    text = "Your stickers"
                    setTextColor(p.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                })
                addView(subtitle)
            })
            addView(manage)
        })

        // One row of previews; the last tile says how many more there are.
        val previewCount = 5
        val tileSize = dp(52)
        val previews = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        val empty = TextView(this).apply {
            text = "Available under the emoji key"
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        card.addView(previews)
        card.addView(empty)

        // Add buttons, side by side
        fun button(label: String, filled: Boolean, onClick: () -> Unit) = TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(if (filled) p.onBrand else p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            background = if (filled) {
                ThemePalette.orangeGradient(this@SettingsActivity, p, radiusDp = 20f)
            } else {
                ThemePalette.selectableRounded(
                    this@SettingsActivity, fill = p.brandSoft, pressedFill = p.pillBg, stroke = p.brandBorder, radiusDp = 20f,
                )
            }
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { onClick() }
        }
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            addView(button("+  Add images", filled = true) { openStickerPicker() },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
            addView(button("Import a folder", filled = false) { openStickerFolderPicker() },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
        })

        fun refresh() {
            val stickers = StickerStore.list(this, gifs = false)
            val gifs = StickerStore.list(this, gifs = true)
            val all = stickers + gifs
            subtitle.text = when {
                all.isEmpty() -> "None yet"
                gifs.isEmpty() -> "${stickers.size} saved"
                stickers.isEmpty() -> "${gifs.size} GIFs saved"
                else -> "${stickers.size} stickers · ${gifs.size} GIFs"
            }
            manage.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
            empty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
            previews.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
            previews.removeAllViews()
            if (all.isEmpty()) return
            val extra = all.size - previewCount
            val shown = if (extra > 0) all.take(previewCount - 1) else all
            shown.forEach { file ->
                previews.addView(stickerTile(p, tileSize).apply {
                    contentDescription = "Sticker"
                    loadThumb(file, tileSize, this)
                    setOnClickListener { showManageStickersSheet(p) }
                })
            }
            if (extra > 0) {
                previews.addView(TextView(this).apply {
                    text = "+${extra + 1}"
                    gravity = Gravity.CENTER
                    setTextColor(p.brandStart)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = ThemePalette.selectableRounded(
                        this@SettingsActivity, fill = p.brandSoft, pressedFill = p.pillBg, radiusDp = 12f,
                    )
                    contentDescription = "Show all stickers"
                    layoutParams = LinearLayout.LayoutParams(0, tileSize, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
                    setOnClickListener { showManageStickersSheet(p) }
                })
            }
            repeat(previewCount - previews.childCount) {
                previews.addView(View(this), LinearLayout.LayoutParams(0, tileSize, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
        }
        refresh()
        refreshStickerGrid = {
            refresh()
            refreshManageSheet?.invoke()
        }
        return card
    }

    private var refreshManageSheet: (() -> Unit)? = null

    /** All saved stickers and GIFs, in tabs. Tap one to delete it. */
    private fun showManageStickersSheet(p: AppPalette) {
        val dialog = createBottomSheetDialog()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(16), dp(12), dp(16), dp(20))
        }
        sheet.addView(dragHandle(p))
        sheet.addView(TextView(this).apply {
            text = "Your stickers"
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        sheet.addView(TextView(this).apply {
            text = "Tap one to delete it"
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2); bottomMargin = dp(12) }
        })

        // Stickers / GIFs tabs
        var showGifs = false
        val segment = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.pillBg, radiusDp = 20f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val tabs = listOf(false, true).map { gifs ->
            TextView(this).apply {
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(8), 0, dp(8))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }.also { segment.addView(it) } to gifs
        }
        sheet.addView(segment)

        val columns = 5
        val tileSize = ((resources.displayMetrics.widthPixels - dp(32)) / columns) - dp(6)
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        val gridScroll = MaxHeightScrollView(this, (resources.displayMetrics.heightPixels * 0.62f).toInt()).apply {
            isVerticalScrollBarEnabled = false
            addView(grid)
        }
        sheet.addView(gridScroll)

        fun refresh() {
            val stickers = StickerStore.list(this, gifs = false)
            val gifs = StickerStore.list(this, gifs = true)
            tabs.forEach { (tv, isGifs) ->
                val on = isGifs == showGifs
                tv.text = if (isGifs) "GIFs · ${gifs.size}" else "Stickers · ${stickers.size}"
                tv.background = if (on) ThemePalette.orangeGradient(this, p, radiusDp = 16f) else null
                tv.setTextColor(if (on) p.onBrand else p.textMuted)
                tv.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            val files = if (showGifs) gifs else stickers
            grid.removeAllViews()
            if (files.isEmpty()) {
                grid.addView(TextView(this).apply {
                    text = if (showGifs) "No GIFs yet" else "No stickers yet"
                    setTextColor(p.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(30), 0, dp(30))
                })
                return
            }
            files.chunked(columns).forEach { rowFiles ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                rowFiles.forEach { file ->
                    row.addView(stickerTile(p, tileSize).apply {
                        contentDescription = if (showGifs) "GIF" else "Sticker"
                        loadThumb(file, tileSize, this)
                        setOnClickListener {
                            showDeleteStickerSheet(file, p) {
                                StickerStore.delete(file)
                                refreshStickerGrid?.invoke()
                            }
                        }
                    })
                }
                repeat(columns - rowFiles.size) {
                    row.addView(View(this), LinearLayout.LayoutParams(0, tileSize, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
                }
                grid.addView(row)
            }
        }
        tabs.forEach { (tv, isGifs) ->
            tv.setOnClickListener {
                if (showGifs != isGifs) {
                    showGifs = isGifs
                    refresh()
                    gridScroll.scrollTo(0, 0)
                }
            }
        }
        refresh()
        refreshManageSheet = ::refresh

        applyBottomSheetInsets(sheet, dp(20))
        dialog.setOnDismissListener { refreshManageSheet = null }
        dialog.setContentView(sheet)
        dialog.show()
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

    /**
     * The user's own words: add, edit, remove one at a time (with Undo), or forget them all
     * after a confirmation. [onChanged] runs after every change.
     */
    private fun showDictionarySheet(p: AppPalette, onChanged: () -> Unit) {
        val dialog = createBottomSheetDialog()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(18), dp(12), dp(18), dp(20))
        }
        sheet.addView(dragHandle(p))
        sheet.addView(TextView(this).apply {
            text = "My dictionary"
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        sheet.addView(TextView(this).apply {
            text = "Your words are never autocorrected and are suggested while you type. " +
                "Words you keep typing are added by themselves."
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2); bottomMargin = dp(12) }
        })

        // Add / edit box
        var editing: String? = null // the word being edited, or null when adding
        val input = EditText(this).apply {
            hint = "Add a word"
            setSingleLine()
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.inputBg, stroke = p.cardBorder, radiusDp = 12f)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val saveBtn = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(p.onBrand)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.orangeGradient(this@SettingsActivity, p, radiusDp = 12f)
            setPadding(dp(16), dp(11), dp(16), dp(11))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }
        val cancelEdit = TextView(this).apply {
            text = "Cancel"
            gravity = Gravity.CENTER
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(10), dp(11), dp(4), dp(11))
            visibility = View.GONE
        }
        sheet.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(input)
            addView(saveBtn)
            addView(cancelEdit)
        })
        val message = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            visibility = View.GONE
            setPadding(dp(4), dp(6), dp(4), 0)
        }
        sheet.addView(message)

        // Undo bar for the last removal
        val undoBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ThemePalette.roundedCard(this@SettingsActivity, fill = p.pillBg, radiusDp = 12f)
            setPadding(dp(14), dp(8), dp(8), dp(8))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val undoText = TextView(this).apply {
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val undoBtn = TextView(this).apply {
            text = "Undo"
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        undoBar.addView(undoText)
        undoBar.addView(undoBtn)
        sheet.addView(undoBar)

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val listScroll = MaxHeightScrollView(this, (resources.displayMetrics.heightPixels * 0.42f).toInt()).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        sheet.addView(listScroll)

        val forgetAll = TextView(this).apply {
            text = "Forget all words"
            gravity = Gravity.CENTER
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = ThemePalette.selectableRounded(
                this@SettingsActivity, fill = p.pillBg, pressedFill = p.divider, radiusDp = 20f,
            )
            setPadding(dp(16), dp(10), dp(16), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        sheet.addView(forgetAll)

        fun showMessage(text: String?, error: Boolean = false) {
            message.visibility = if (text == null) View.GONE else View.VISIBLE
            message.text = text.orEmpty()
            message.setTextColor(if (error) p.brandStart else p.textMuted)
        }

        fun setMode(word: String?) {
            editing = word
            saveBtn.text = if (word == null) "Add" else "Save"
            cancelEdit.visibility = if (word == null) View.GONE else View.VISIBLE
            input.hint = if (word == null) "Add a word" else "Edit word"
            input.setText(word.orEmpty())
            input.setSelection(input.text.length)
            showMessage(null)
        }

        lateinit var refresh: () -> Unit
        val hideUndo = Runnable { undoBar.visibility = View.GONE }

        refresh = {
            val words = Prefs.learnedWords(this).sorted()
            list.removeAllViews()
            if (words.isEmpty()) {
                list.addView(TextView(this).apply {
                    text = "No words yet"
                    setTextColor(p.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(18), 0, dp(18))
                })
            }
            words.forEachIndexed { i, w ->
                if (i > 0) list.addView(View(this).apply {
                    setBackgroundColor(p.divider)
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
                })
                list.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(6), dp(2), 0, dp(2))
                    addView(TextView(this@SettingsActivity).apply {
                        text = w
                        setTextColor(p.textPrimary)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    fun iconButton(res: Int, desc: String, onClick: () -> Unit) = ImageView(this@SettingsActivity).apply {
                        setImageResource(res)
                        setColorFilter(p.textMuted)
                        contentDescription = desc
                        setPadding(dp(11), dp(11), dp(11), dp(11))
                        background = ThemePalette.selectableRounded(
                            this@SettingsActivity, fill = Color.TRANSPARENT, pressedFill = p.pillBg, radiusDp = 20f,
                        )
                        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                        setOnClickListener { onClick() }
                    }
                    addView(iconButton(R.drawable.ic_pencil, "Edit $w") {
                        setMode(w)
                        input.requestFocus()
                        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                            ?.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                    })
                    addView(iconButton(R.drawable.ic_close, "Remove $w") {
                        Prefs.removeLearnedWord(this@SettingsActivity, w)
                        if (editing == w) setMode(null)
                        undoText.text = "Removed \"$w\""
                        undoBtn.setOnClickListener {
                            Prefs.addLearnedWord(this@SettingsActivity, w)
                            undoBar.visibility = View.GONE
                            refresh()
                            onChanged()
                        }
                        undoBar.visibility = View.VISIBLE
                        undoBar.removeCallbacks(hideUndo)
                        undoBar.postDelayed(hideUndo, 6000)
                        refresh()
                        onChanged()
                    })
                })
            }
            forgetAll.visibility = if (words.size > 1) View.VISIBLE else View.GONE
        }

        fun save() {
            val word = input.text.toString().trim()
            val key = word.lowercase()
            when {
                word.isEmpty() -> return
                word.length > 30 -> return showMessage("That's too long for one word", error = true)
                !word.all { it.isLetter() || it == '\'' } || word.startsWith('\'') ->
                    return showMessage("Use letters only (an apostrophe is fine), one word at a time", error = true)
            }
            val old = editing
            if (key != old && key in Prefs.learnedWords(this)) {
                return showMessage("\"$key\" is already in your dictionary", error = true)
            }
            if (old != null && old != key) Prefs.removeLearnedWord(this, old)
            Prefs.addLearnedWord(this, key)
            setMode(null)
            showMessage(if (old == null) "Added \"$key\"" else "Saved \"$key\"")
            refresh()
            onChanged()
        }
        saveBtn.setOnClickListener { save() }
        cancelEdit.setOnClickListener { setMode(null) }
        input.setOnEditorActionListener { _, _, _ -> save(); true }
        forgetAll.setOnClickListener {
            val n = Prefs.learnedWords(this).size
            confirmSheet(
                p,
                title = "Forget all $n words?",
                message = "Every word in your dictionary will be removed from this phone. This can't be undone.",
                confirmLabel = "Forget all",
            ) {
                Prefs.clearLearnedWords(this)
                setMode(null)
                undoBar.visibility = View.GONE
                refresh()
                onChanged()
            }
        }

        setMode(null)
        refresh()
        applyBottomSheetInsets(sheet, dp(20))
        dialog.setContentView(wrapInSheetScroll(sheet))
        dialog.show()
    }

    /** A small sheet asking to confirm something that can't be undone. */
    private fun confirmSheet(p: AppPalette, title: String, message: String, confirmLabel: String, onConfirm: () -> Unit) {
        val dialog = createBottomSheetDialog()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.topRounded(this@SettingsActivity, p.sheetBg, radiusDp = 28f)
            setPadding(dp(20), dp(12), dp(20), dp(24))
        }
        sheet.addView(dragHandle(p))
        sheet.addView(TextView(this).apply {
            text = title
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        })
        sheet.addView(TextView(this).apply {
            text = message
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4); bottomMargin = dp(18) }
        })
        sheet.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(TextView(this@SettingsActivity).apply {
                text = "Keep"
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
            addView(TextView(this@SettingsActivity).apply {
                text = confirmLabel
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
        })
        applyBottomSheetInsets(sheet, dp(24))
        dialog.setContentView(sheet)
        dialog.show()
    }
}
