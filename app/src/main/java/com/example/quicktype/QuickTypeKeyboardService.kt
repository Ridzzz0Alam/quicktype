package com.example.quicktype

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.InputMethodManager
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Custom AI keyboard styled after the Design/ screenshots:
 *  - Rounded top container supporting Light & Dark modes
 *  - Top header with prompt/status text, circular orange Mic button, and AI bar toggle
 *  - Clean orange-accented AI rewrite strip (Polish | Formal | Friendly | Shorter | Fix typos | Undo)
 *  - Optional dedicated Number Row (1–0)
 *  - Three keycap styles: Default, Mechanical (orange-rimmed), Backlit (orange underglow)
 *  - Inline AI Response preview card with Retry & orange Insert button (Design/09.jpg)
 *  - Interactive Voice Input overlay with organic orange orb + stop square (Design/04 & 16.jpg)
 */
class QuickTypeKeyboardService : InputMethodService() {

    private enum class Shift { OFF, ON, LOCKED }

    /** A piece of text at an absolute position [start, start + text.length) in one field. */
    private data class Span(val field: String, val start: Int, val text: String) {
        val end get() = start + text.length
    }

    /** An AI result waiting in the review panel: from a toolbar style, voice translate, or a typed prompt. */
    private class PendingRewrite(
        val style: RewriteStyle?,
        val prompt: String?,
        val source: Span,
        val rewritten: String,
        /** Text typed in the "Type here…" bar that was rewritten; the result is inserted at the cursor. */
        val barText: String? = null,
        /** Translate / Voice Translate: the language label picked on the keyboard. */
        val language: String? = null,
        /** Translate / Voice Translate: BCP-47 code for TTS and chip highlight. */
        val languageCode: String? = null,
        /** One of the user's own toolbar buttons. */
        val custom: CustomPrompt? = null,
        /** Reply only: the copied message being answered. */
        val replyTo: String? = null,
        /** In-memory WAV clip from Voice Translate (cleared on insert/close; lets user switch language or Retry). */
        val voiceWav: ByteArray? = null,
        /** Captured speech transcript when Voice Translate runs on a text-only LLM provider. */
        val voiceTranscript: String? = null,
    ) {
        val isVoiceTranslate get() = voiceWav != null || voiceTranscript != null
        val isTranslatable get() = style == RewriteStyle.TRANSLATE || isVoiceTranslate
        val label get() = when {
            custom != null -> custom.label
            isVoiceTranslate && language != null -> "Voice to $language"
            style == RewriteStyle.TRANSLATE && language != null -> "Translate to $language"
            else -> style?.plainLabel ?: "Prompt"
        }
        /** Tone check only describes the text; there is nothing to insert. */
        val insertable get() = style != RewriteStyle.TONE
    }

    private val main = Handler(Looper.getMainLooper())

    private lateinit var rootView: LinearLayout
    private lateinit var keysContainer: KeyTouchLayout
    private lateinit var toolbarScroll: View
    private lateinit var toolbar: LinearLayout
    private lateinit var btnAskAi: TextView
    private lateinit var status: TextView
    private lateinit var btnHeaderMic: ImageView

    // Inline AI Response overlay (Design/09.jpg)
    private lateinit var aiPanel: View
    private lateinit var aiHeader: TextView
    private lateinit var aiClose: ImageView
    private lateinit var aiLangScroll: View
    private lateinit var aiLangChips: LinearLayout
    private lateinit var aiBox: View
    private lateinit var aiText: TextView
    private lateinit var aiSpeakBtn: TextView
    private lateinit var aiRetryBtn: View
    private lateinit var aiRetryIcon: ImageView
    private lateinit var aiRetryText: TextView
    private lateinit var aiInsertBtn: View
    private lateinit var aiInsertIcon: ImageView
    private lateinit var aiInsertText: TextView
    private var pendingRewrite: PendingRewrite? = null

    // "Type here…" prompt bar: while active, keys type into the prompt instead of the app.
    private lateinit var headerBar: View
    private lateinit var btnPromptClose: ImageView
    private lateinit var btnPromptSend: ImageView
    private var promptMode = false

    // Emoji / clipboard / stickers panel
    private lateinit var mediaHost: android.widget.FrameLayout
    private var mediaPanel: MediaPanel? = null
    private val clipboard by lazy { getSystemService(ClipboardManager::class.java) }
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { recordClip() }
    private var lastKeyWasSpace = false
    private val promptBuffer = StringBuilder()

    // Autocorrect & word suggestions (all offline, see WordEngine), one engine per word list:
    // English (with Banglish) and each other language, loaded the first time it's typed.
    private val engines = HashMap<String, WordEngine>()
    private val words: WordEngine?
        get() {
            val code = if (lang == KeyboardLanguage.ENGLISH || lang == KeyboardLanguage.BANGLA) "en" else lang.code
            return engines.getOrPut(code) { WordEngine(this, code).also { it.setLearned(Prefs.learnedWords(this)) } }
        }
    private lateinit var suggestionStrip: LinearLayout
    /** True while the suggestion strip is displaying active word / prediction / shortcut slots. */
    private var stripHasWordContent = false
    /** The text box is empty: the strip offers words to start with ([starterWords]). */
    private var boxEmpty = false
        set(value) {
            if (field == value) return
            field = value
            if (!stripHasWordContent && statusMessage == null) refreshIdleStrip()
        }
    /** Proofread fixes on offer: [span] is the text as it is now, [original] as it was before the first fix. */
    private class Proof(var span: Span, val original: String, var fixes: List<Proofread.Fix>)
    private var proof: Proof? = null

    /** What the current backspace hold deleted so far (null: not holding), and the Undo offer after it. */
    private var holdDeleted: StringBuilder? = null
    private class DeleteUndo(val field: String, val text: String, val cursor: Int)
    private var deleteUndo: DeleteUndo? = null
    private val dropDeleteUndo = Runnable {
        deleteUndo = null
        if (!stripHasWordContent && statusMessage == null) refreshIdleStrip()
    }

    /** The word backspace brought back after an autocorrect: kept as typed, and learned once it's finished. */
    private var keepWord: String? = null

    /** The word being typed is the first one in the box, so it counts as a starter word. */
    private var wordStartsBox = false
    /** Auto-clearing transient status shown in the suggestion strip (e.g. "Polishing…", errors). */
    private var statusMessage: String? = null
    private var statusSticky = false
    private val clearStatusRunnable = Runnable { clearStatus() }
    /** Recently copied text offered as a one-tap smart paste / quick reply chip when idle. */
    private var recentClipText: String? = null
    private var recentClipAt = 0L
    private var dismissedClipText: String? = null
    /** Reply ideas: the copied message they are for, and the ideas (null while they load). */
    private var ideasFor: String? = null
    private var ideas: List<String>? = null
    private var ideasGen = 0
    /** The word being typed right before the cursor. */
    private val currentWord = StringBuilder()
    /** Where the cursor will be once the app has applied our edits; -1 = unknown. */
    private var expectedCursor = -1
    private var lastSyncedCursor = -1
    private var fieldAllowsWords = false
    /** An email field (by type, or a hint that says "email"): saved emails show in the strip. */
    private var isEmailField = false
    /** A username-ish box (email, or a hint with user / login / phone): remembered for "Save login?". */
    private var isLoginNameField = false
    /** A web address box: like email boxes, it gets a period key next to the space bar. */
    private var isUrlField = false
    private var fieldPackage = ""
    private var loginFieldId = 0
    /** What the email / username or password box holds, read shortly after typing stops. */
    private var capturedText: String? = null
    /** The password in this box came from the vault: don't offer to save it again. */
    private var passwordFromVault = false
    /** The last username typed in [loginUserApp], and when. */
    private var loginUser = ""
    private var loginUserApp = ""
    private var loginUserAt = 0L

    /** "Save login for Instagram?": waits up to [OFFER_MS] for the user to answer. */
    private data class LoginOffer(
        val app: String, val appName: String, val username: String, val password: String,
        val update: Boolean, val at: Long,
    )
    private var loginOffer: LoginOffer? = null

    /**
     * Reads email / username / password boxes off the main thread after each change (a read
     * asks the app and can stall). Only the newest read runs; [fieldGen] drops results that
     * arrive after the box changed.
     */
    private val fieldReader = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val readSeq = java.util.concurrent.atomic.AtomicInteger()
    private var fieldGen = 0

    /** The vault list over the keys (in [mediaHost]), while open. */
    private var vaultPanel: View? = null
    private var noLearning = false
    private var autocorrectOn = true
    private var suggestionsOn = true
    private var nextWordOn = true
    /** The last finished word of the sentence: gives autocorrect context and next-word guesses. */
    private var contextWord: String? = null
    private class Correction(val original: String, val corrected: String, val separator: String)
    /** Set right after autocorrect, so backspace can undo it. */
    private var lastCorrection: Correction? = null
    /** The word just ended by [previousSeparator], so backspace can go back into it. */
    private var previousWord: String? = null
    private var previousSeparator: String? = null
    /** A suggestion was picked and added a space after the word. */
    private var autoSpace = false
    private var lastAnalysis: WordEngine.Result? = null

    // Phonetic Bangla: letters collect in romanBuf; the field shows its Bangla (shownBn) as
    // composing text until space, punctuation or a tapped suggestion ends the word.
    /** The language the letter keys type now; the globe goes through [languageCycle]. */
    private var lang = KeyboardLanguage.ENGLISH
    private var languageCycle = listOf(KeyboardLanguage.ENGLISH)
    private val bangla: Boolean get() = lang == KeyboardLanguage.BANGLA
    private var phonetic: BanglaPhonetic? = null
    private val romanBuf = StringBuilder()
    private var shownBn = ""
    private var bnCands: List<String> = emptyList()
    /** The Bangla word just finished with a space, for next-word guesses. */
    private var bnContext: String? = null
    private val suggestGen = java.util.concurrent.atomic.AtomicInteger()
    private val suggestExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    // Voice Input overlay (Design/04 & 16.jpg)
    private lateinit var voicePanel: View
    private lateinit var voiceHeader: TextView
    private lateinit var voiceCancel: ImageView
    private lateinit var voiceOrb: VoiceOrbView
    private lateinit var voiceStatus: TextView
    private lateinit var voicePartial: TextView
    private lateinit var voiceLangScroll: View
    private lateinit var voiceLangChips: LinearLayout

    // Settings read when the keyboard opens (never per keystroke)
    private var customPrompts: List<CustomPrompt> = emptyList()
    private var snippets: Map<String, String> = emptyMap()
    private var heightPercent = 100
    /** Key letter size in percent of normal (Keyboard Settings). */
    private var labelScale = 1f
    private var oneHanded = OneHanded.OFF
    private lateinit var keysWrapper: LinearLayout
    private lateinit var btnKbTranslate: ImageView
    private lateinit var btnHideKeyboard: ImageView
    private var sideColumn: LinearLayout? = null
    /** ";" was just typed at the start of a word: the next word may be a text shortcut. */
    private var shortcutStart = false
    private var wordIsShortcut = false

    private var palette: AppPalette = ThemePalette.Light
    private var keyStyle: KeyStyle = KeyStyle.DEFAULT
    private var showNumberRow = false

    private var shift = Shift.OFF
    private val letterKeys = mutableListOf<Pair<TextView, Char>>()
    private var shiftKeyView: ImageView? = null
    private var lastShiftTap = 0L
    private var symbols = false
    /** The second symbols page (#+=); only counts while [symbols] is on. */
    private var moreSymbols = false
    /** The big number pad: opens by itself in number / phone fields, or by holding "123". */
    private var numpad = false
    private var isPasswordField = false
    private var busy = false

    /** Absolute selection in the current field, kept up to date by onUpdateSelection. */
    private var selStart = -1
    private var selEnd = -1

    /** For Undo: what was there before, and where the rewritten text now sits. */
    private var lastOriginal: String? = null
    private var lastResult: Span? = null

    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    // Voice Translate (record raw WAV for audio-capable LLMs, or dictate + translate on text-only LLMs)
    private var voiceRecorder: VoiceAudioRecorder? = null
    private var liveDictating = false
    private var livePendingLang: LiveLanguage? = null
    private lateinit var liveAloudBtn: TextView
    private var speechAloud: SpeechAloud? = null
    /** Bumped for each voice-translate session, so callbacks from an old one are ignored. */
    private var liveGen = 0
    private val hideVoiceLater = Runnable { if (!listening && voiceRecorder == null && !liveDictating) hideVoicePanel() }

    private lateinit var sounds: KeySounds
    private var soundStyle = KeySound.CLASSIC
    private var soundVolume = 0.6f
    private var hapticEnabled = true
    private var hapticIntensity = 70

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate() {
        super.onCreate()
        sounds = KeySounds(this)
        engines["en"] = WordEngine(this, "en") // start loading the English words now
        speechAloud = SpeechAloud(this)
        clipboard?.addPrimaryClipChangedListener(clipListener)
    }

    override fun onCreateInputView(): View {
        val root = layoutInflater.inflate(R.layout.keyboard_view, null)
        rootView = root.findViewById(R.id.keyboard_root)
        keysContainer = root.findViewById(R.id.keys)
        keysWrapper = root.findViewById(R.id.keys_wrapper)
        btnKbTranslate = root.findViewById(R.id.btn_kb_translate)
        btnHideKeyboard = root.findViewById(R.id.btn_hide_keyboard)
        // Globe: tap switches English <-> Bangla (like swiping the space bar); hold for the Translate languages.
        btnKbTranslate.setOnClickListener {
            performKeyHaptic(it)
            click(KeyKind.STANDARD)
            if (languageCycle.size < 2) return@setOnClickListener setStatus("Only English is on: add a language in Keyboard Settings")
            nextLanguage()
        }
        btnKbTranslate.setOnLongClickListener {
            performKeyHaptic(it)
            if (busy) return@setOnLongClickListener true
            dismissAiPanel()
            hideMediaPanel()
            exitPromptMode() // the languages show in the AI bar, which the prompt bar hides
            showLanguagePicker(!pickingLanguage)
            true
        }
        btnHideKeyboard.setOnClickListener {
            performKeyHaptic(it)
            click(KeyKind.STANDARD)
            requestHideSelf(0)
        }
        sideColumn = null
        mediaHost = root.findViewById(R.id.media_panel_host)
        mediaPanel?.release()
        mediaPanel = null
        keysContainer.listener = object : KeyTouchLayout.Listener {
            override fun onKeyDown(key: View, action: KeyAction) {
                performKeyHaptic(key)
                if (action.repeats) holdDelete.start() else click(action.kind)
            }
            override fun onKeyUp(key: View, action: KeyAction, commit: Boolean) {
                if (action.repeats) holdDelete.stop() else if (commit) action.onCommit()
            }
        }
        toolbarScroll = root.findViewById(R.id.toolbar_scroll)
        toolbar = root.findViewById(R.id.toolbar)
        btnAskAi = root.findViewById(R.id.btn_ask_ai)
        suggestionStrip = root.findViewById(R.id.suggestion_strip)
        status = root.findViewById(R.id.status)
        btnHeaderMic = root.findViewById(R.id.btn_header_mic)

        aiPanel = root.findViewById(R.id.ai_response_panel)
        aiHeader = root.findViewById(R.id.ai_response_header)
        aiClose = root.findViewById(R.id.btn_ai_close)
        aiLangScroll = root.findViewById(R.id.ai_lang_scroll)
        aiLangChips = root.findViewById(R.id.ai_lang_chips)
        aiBox = root.findViewById(R.id.ai_response_box)
        aiText = root.findViewById(R.id.ai_response_text)
        aiSpeakBtn = root.findViewById(R.id.btn_ai_speak)
        aiRetryBtn = root.findViewById(R.id.btn_ai_retry)
        aiRetryIcon = root.findViewById(R.id.ic_ai_retry)
        aiRetryText = root.findViewById(R.id.tv_ai_retry)
        aiInsertBtn = root.findViewById(R.id.btn_ai_insert)
        aiInsertIcon = root.findViewById(R.id.ic_ai_insert)
        aiInsertText = root.findViewById(R.id.tv_ai_insert)

        voicePanel = root.findViewById(R.id.voice_panel)
        voiceHeader = root.findViewById(R.id.voice_header)
        voiceCancel = root.findViewById(R.id.voice_cancel)
        voiceOrb = root.findViewById(R.id.voice_orb)
        voiceStatus = root.findViewById(R.id.voice_status)
        voicePartial = root.findViewById(R.id.voice_partial)
        voiceLangScroll = root.findViewById(R.id.voice_lang_scroll)
        voiceLangChips = root.findViewById(R.id.voice_lang_chips)

        headerBar = root.findViewById(R.id.header_bar)
        btnPromptClose = root.findViewById(R.id.btn_prompt_close)
        btnPromptSend = root.findViewById(R.id.btn_prompt_send)
        btnAskAi.setOnClickListener {
            performKeyHaptic(it)
            enterPromptMode()
        }
        btnAskAi.setOnLongClickListener {
            performKeyHaptic(it)
            openSettings()
            true
        }
        btnPromptClose.setOnClickListener { exitPromptMode() }
        btnPromptSend.setOnClickListener { submitPrompt() }

        btnHeaderMic.setOnClickListener { startVoice() }

        aiClose.setOnClickListener {
            dismissAiPanel()
            setStatus("")
        }
        aiSpeakBtn.setOnClickListener { speakPendingRewrite() }
        aiRetryBtn.setOnClickListener { retryPendingRewrite() }
        aiInsertBtn.setOnClickListener { insertPendingRewrite() }

        voiceCancel.setOnClickListener { cancelVoice() }
        voiceOrb.setOnClickListener {
            if (voiceRecorder != null || liveDictating) stopLive() else finishVoice()
        }
        liveAloudBtn = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = View.GONE
            setOnClickListener { toggleLiveAloud() }
        }
        (voiceCancel.parent as android.view.ViewGroup).let { row ->
            row.addView(liveAloudBtn, row.indexOfChild(voiceCancel))
            (voiceCancel.layoutParams as LinearLayout.LayoutParams).marginStart = dp(6)
        }

        refreshSettingsAndTheme()
        return root
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // A password box restarting (an app toggling "show password", say) keeps the note that its
        // password came from the vault. Browsers restart one view for every box on a page, so
        // otherwise a restart counts as leaving the box.
        val samePasswordBox = restarting && isPasswordField && isPassword(info) &&
            info.packageName == fieldPackage && info.fieldId == loginFieldId
        val keepVaultNote = samePasswordBox && passwordFromVault
        leaveField()
        fieldGen++
        loginFieldId = info.fieldId
        isPasswordField = isPassword(info)
        fieldAllowsWords = allowsWordFeatures(info)
        isEmailField = isEmail(info)
        isUrlField = info.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            info.inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_URI
        isLoginNameField = isEmailField || run {
            val hint = "${info.hintText ?: ""} ${info.label ?: ""}".lowercase()
            listOf("user", "login", "phone", "mobile").any { it in hint }
        }
        fieldPackage = info.packageName.orEmpty()
        capturedText = null
        passwordFromVault = keepVaultNote
        // Field type only, never the text: shows why a field has no autocorrect/suggestions.
        android.util.Log.d(
            "QuickTypeField",
            "${info.packageName} type=0x${Integer.toHexString(info.inputType)} " +
                "opts=0x${Integer.toHexString(info.imeOptions)} words=$fieldAllowsWords",
        )
        noLearning = (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        pickingLanguage = false
        selStart = info.initialSelStart
        selEnd = info.initialSelEnd
        resetWordTracking()
        expectedCursor = if (selStart >= 0 && selStart == selEnd) selEnd else -1
        lastSyncedCursor = expectedCursor
        if (lastResult?.field != fieldKey()) {
            lastOriginal = null
            lastResult = null
        }
        if (proof?.span?.field != fieldKey()) proof = null
        deleteUndo = null
        dismissAiPanel()
        hideMediaPanel()
        exitPromptMode(clear = true)
        symbols = false
        numpad = when (info.inputType and android.text.InputType.TYPE_MASK_CLASS) {
            android.text.InputType.TYPE_CLASS_NUMBER,
            android.text.InputType.TYPE_CLASS_PHONE,
            android.text.InputType.TYPE_CLASS_DATETIME -> true
            else -> false
        }
        shift = Shift.OFF
        updateAutoShift()
        refreshSettingsAndTheme()
        checkFreshClipboard()
        updateToolbarEnabled()
        clearStatus()
        pendingNote?.let { pendingNote = null; setStatus(it) }
        checkBoxEmpty()
        refreshIdleStrip()
        // Back from the fingerprint prompt the keyboard opened: show the logins.
        if (Vault.keyboardWantsList) {
            Vault.keyboardWantsList = false
            if (Vault.unlockedEntries() != null) main.post { showVaultPanel() }
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        leaveField()
        main.removeCallbacks(clearStatusRunnable)
        statusMessage = null
        statusSticky = false
        if (::keysContainer.isInitialized) keysContainer.cancelAll()
        boxEmpty = false
        proof = null
        main.removeCallbacks(dropDeleteUndo)
        resetWordTracking()
        exitPromptMode(clear = true)
        holdDelete.stop()
        cancelVoice()
        dismissAiPanel()
        hideMediaPanel()
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int,
        newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // Email, username and password boxes: read the text in the background.
        if (isLoginNameField || isPasswordField) readFieldInBackground()
        selStart = newSelStart
        selEnd = newSelEnd
        // Asking the app for caps mode is a blocking call; while typing fast, selection
        // updates arrive in bursts, so only check once the burst has been handled.
        main.removeCallbacks(selectionCheck)
        main.post(selectionCheck)
    }

    private val selectionCheck = Runnable {
        // In the middle of a word that we're typing, caps can't turn on: skip the blocking
        // getCursorCapsMode call. It can stall for a long time when the app is busy.
        checkDeleteUndo()
        checkWordSync() // forgets the word if the cursor went somewhere else
        if (!(inTrackedWord() && shift == Shift.OFF)) updateAutoShift()
        checkBoxEmpty()
    }

    /** Asks the app for text only when the cursor is at the very start, so not while typing. */
    private fun checkBoxEmpty() {
        boxEmpty = !promptMode && fieldAllowsWords && selStart == 0 && selEnd == 0 && expectedCursor <= 0 &&
            currentWord.isEmpty() && romanBuf.isEmpty() &&
            currentInputConnection?.getTextAfterCursor(1, 0)?.isEmpty() == true
    }

    /**
     * The cursor is inside the word we're typing (the app may not have caught up with the
     * last few letters yet), so we know what's before it without asking the app.
     */
    private fun inTrackedWord(): Boolean {
        if (promptMode || currentWord.isEmpty() || selStart != selEnd || expectedCursor < 0) return false
        return selEnd in (expectedCursor - currentWord.length)..expectedCursor
    }

    override fun onDestroy() {
        loginOffer = null // holds a typed password
        capturedText = null
        fieldReader.shutdownNow()
        clipboard?.removePrimaryClipChangedListener(clipListener)
        suggestExecutor.shutdownNow()
        mediaPanel?.release()
        holdDelete.stop()
        voiceRecorder?.cancel()
        voiceRecorder = null
        recognizer?.destroy()
        recognizer = null
        unmuteVoiceBeep()
        speechAloud?.release()
        speechAloud = null
        sounds.release()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- theming & setup

    private fun refreshSettingsAndTheme() {
        palette = ThemePalette.resolve(this)
        keyStyle = Prefs.keyStyle(this)
        showNumberRow = Prefs.showNumberRow(this)
        soundStyle = Prefs.keySound(this)
        soundVolume = Prefs.keySoundVolume(this) / 100f
        hapticEnabled = Prefs.hapticEnabled(this)
        hapticIntensity = Prefs.hapticIntensity(this)
        sounds.prepare(soundStyle)
        autocorrectOn = Prefs.autocorrect(this)
        suggestionsOn = Prefs.wordSuggestions(this)
        nextWordOn = Prefs.nextWordSuggestions(this)
        Prefs.learnedWords(this).let { learned -> engines.values.forEach { it.setLearned(learned) } }
        customPrompts = Prefs.customPrompts(this)
        snippets = Prefs.snippets(this).associate { it.key to it.text }
        heightPercent = Prefs.keyboardHeight(this)
        labelScale = Prefs.keyLabelSize(this) / 100f
        oneHanded = Prefs.oneHanded(this)
        languageCycle = Prefs.languageCycle(this)
        lang = Prefs.currentLanguage(this)
        if (bangla) ensurePhonetic()

        if (!::rootView.isInitialized) return
        val p = palette

        rootView.background = ThemePalette.topRounded(this, p.kbBg, radiusDp = 18f)
        status.setTextColor(p.kbMutedText)

        btnHeaderMic.background = ThemePalette.orangeCircle(p)
        btnHeaderMic.setColorFilter(p.onBrand)

        keysContainer.popupFill = p.kbKey
        keysContainer.popupStroke = if (p.isDark) p.brandBorder else p.cardBorder
        keysContainer.popupText = p.kbKeyText
        keysContainer.popupSelectedFill = p.brandStart
        keysContainer.popupSelectedText = p.onBrand
        keysContainer.previewEnabled = Prefs.keyPreview(this)
        keysContainer.previewTextSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 30f * labelScale, resources.displayMetrics,
        )
        keysContainer.previewHost = rootView

        btnAskAi.background = ThemePalette.selectableRounded(
            this,
            fill = p.brandSoft,
            pressedFill = p.kbKeyPressed,
            stroke = p.brandBorder,
            radiusDp = 16f,
        )
        btnAskAi.setTextColor(p.brandStart)

        btnPromptSend.background = ThemePalette.orangeCircle(p)
        btnPromptSend.setColorFilter(p.onBrand)
        btnPromptClose.background = ThemePalette.softCircle(p.pillBg, p.kbKeyPressed)
        btnPromptClose.setColorFilter(p.kbMutedText)
        if (promptMode) showPromptBar()

        // Style inline AI Response card (Design/09.jpg)
        aiPanel.setBackgroundColor(p.kbBg)
        aiHeader.setTextColor(p.kbMutedText)
        aiClose.background = ThemePalette.softCircle(p.pillBg, p.kbKeyPressed)
        aiClose.setColorFilter(p.kbMutedText)
        aiBox.background = ThemePalette.roundedCard(
            this,
            fill = if (p.isDark) p.cardBg else p.screenBg,
            stroke = p.brandBorder,
            radiusDp = 16f,
            strokeDp = 1.4f,
        )
        aiText.setTextColor(p.textPrimary)
        aiSpeakBtn.background = ThemePalette.selectableRounded(this, fill = p.pillBg, pressedFill = p.kbKeyPressed, radiusDp = 20f)
        aiSpeakBtn.setTextColor(p.textPrimary)
        aiRetryBtn.background = ThemePalette.selectableRounded(this, fill = p.pillBg, pressedFill = p.kbKeyPressed, radiusDp = 20f)
        aiRetryIcon.setColorFilter(p.textMuted)
        aiRetryText.setTextColor(p.textMuted)
        aiInsertBtn.background = ThemePalette.orangeGradient(this, p, radiusDp = 20f)

        // Style Voice Input overlay (Design/04 & 16.jpg)
        voicePanel.setBackgroundColor(p.kbBg)
        voiceHeader.setTextColor(p.kbMutedText)
        voiceCancel.background = ThemePalette.softCircle(p.pillBg, p.kbKeyPressed)
        voiceCancel.setColorFilter(p.kbMutedText)
        voiceStatus.setTextColor(p.textPrimary)
        voicePartial.setTextColor(p.kbMutedText)

        btnHideKeyboard.background = ThemePalette.softCircle(android.graphics.Color.TRANSPARENT, p.kbKeyPressed)
        btnHideKeyboard.setColorFilter(p.kbKeyText)
        btnKbTranslate.background = ThemePalette.softCircle(android.graphics.Color.TRANSPARENT, p.kbKeyPressed)
        tintGlobe()

        buildToolbar()
        buildKeys()
        applyOneHanded()
        updateToolbarEnabled()
        if (!stripHasWordContent) refreshIdleStrip()
    }

    // ---------------------------------------------------------------- views

    /** True while the toolbar shows the Translate language choices instead of the AI buttons. */
    private var pickingLanguage = false

    private fun canUndo(): Boolean =
        lastOriginal != null && lastResult != null && lastResult?.field == fieldKey()

    private fun buildToolbar() {
        toolbar.removeAllViews()
        val p = palette
        if (pickingLanguage) {
            toolbar.addView(makeToolbarItem("Back") { showLanguagePicker(false) })
            toolbar.addView(toolbarDivider(p))
            toolbar.addView(TextView(this).apply {
                text = "Translate to:"
                setTextColor(p.kbMutedText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(dp(8), 0, dp(4), 0)
            })
            TRANSLATE_LANGUAGES.forEach { (label, aiName) ->
                toolbar.addView(makeToolbarItem(label) {
                    showLanguagePicker(false)
                    rewrite(RewriteStyle.TRANSLATE, language = label to aiName)
                })
            }
            return
        }
        // Contextual Undo appears first only right after an AI rewrite/insert, keeping the bar compact.
        val items = mutableListOf<Triple<String, Boolean, () -> Unit>>()
        if (canUndo()) {
            items += Triple("Undo", false) { undo() }
        }
        RewriteStyle.values().forEach { style ->
            items += Triple(style.label, false, when (style) {
                RewriteStyle.TRANSLATE -> { { showLanguagePicker(true) } }
                RewriteStyle.REPLY -> { { replyToClipboard() } }
                else -> { { rewrite(style) } }
            })
            if (style == RewriteStyle.POLISH) items += Triple("🔎 Proofread", false) { startProofread() }
            // The user's buttons go right after the most used ones, where they are easy to reach.
            if (style == RewriteStyle.TRANSLATE) items += Triple("🎙 Voice translate", false) { startLive() }
            if (style == RewriteStyle.TONE) customPrompts.forEach { c -> items += Triple(c.label, false) { rewrite(null, custom = c) } }
        }
        items += Triple(if (oneHanded == OneHanded.OFF) "✋ One-hand" else "📱 Full width", true) { toggleOneHanded() }
        items.forEachIndexed { idx, (label, alwaysEnabled, onClick) ->
            if (idx > 0) toolbar.addView(toolbarDivider(p))
            toolbar.addView(makeToolbarItem(label, onClick).apply {
                if (alwaysEnabled) tag = TOOLBAR_ALWAYS_ENABLED
            })
        }
        updateToolbarEnabled()
    }

    private fun openSettings() {
        hideMediaPanel()
        startActivity(
            Intent(this, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }

    private fun showLanguagePicker(show: Boolean) {
        if (pickingLanguage == show) return
        pickingLanguage = show
        if (!::toolbar.isInitialized) return
        buildToolbar()
        toolbarScroll.post { toolbarScroll.scrollTo(0, 0) }
    }

    private fun toolbarDivider(p: AppPalette): View = View(this).apply {
        setBackgroundColor(p.divider)
        layoutParams = LinearLayout.LayoutParams(dp(1), dp(16)).apply {
            setMargins(dp(2), 0, dp(2), 0)
        }
    }

    private fun makeToolbarItem(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(palette.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = ThemePalette.selectableRounded(
                this@QuickTypeKeyboardService,
                fill = android.graphics.Color.TRANSPARENT,
                pressedFill = palette.kbKeyPressed,
                radiusDp = 12f,
            )
            setPadding(dp(10), dp(5), dp(10), dp(5))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                performKeyHaptic(it)
                onClick()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(1), 0, dp(1), 0) }
        }

    private fun updateToolbarEnabled() {
        if (!::toolbar.isInitialized) return
        val enabled = !isPasswordField && !busy
        if (::btnAskAi.isInitialized) {
            btnAskAi.isEnabled = enabled
            btnAskAi.alpha = if (enabled) 1f else 0.4f
        }
        for (i in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(i)
            val ok = enabled || child.tag == TOOLBAR_ALWAYS_ENABLED
            child.isEnabled = ok
            child.alpha = if (ok) 1f else 0.4f
        }
    }

    private fun toggleOneHanded() {
        oneHanded = if (oneHanded == OneHanded.OFF) OneHanded.RIGHT else OneHanded.OFF
        Prefs.setOneHanded(this, oneHanded)
        applyOneHanded()
        buildToolbar()
    }

    /** One-handed: the keys shrink to one side, with buttons on the other to switch side or leave. */
    private fun applyOneHanded() {
        if (!::keysWrapper.isInitialized) return
        val p = palette
        keysWrapper.orientation = LinearLayout.HORIZONTAL
        keysWrapper.removeAllViews()
        if (oneHanded == OneHanded.OFF) {
            keysWrapper.addView(keysContainer, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            return
        }
        fun sideButton(icon: Int, mirrored: Boolean, desc: String, onClick: () -> Unit) = ImageView(this).apply {
            setImageResource(icon)
            setColorFilter(p.brandStart)
            scaleType = ImageView.ScaleType.CENTER
            scaleX = if (mirrored) -1f else 1f
            contentDescription = desc
            background = ThemePalette.softCircle(p.pillBg, p.kbKeyPressed)
            setOnClickListener {
                performKeyHaptic(it)
                click(KeyKind.STANDARD)
                onClick()
            }
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { setMargins(0, dp(8), 0, dp(8)) }
        }
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(sideButton(R.drawable.ic_move_side, mirrored = oneHanded == OneHanded.RIGHT, "Move keys to the other side") {
                oneHanded = if (oneHanded == OneHanded.RIGHT) OneHanded.LEFT else OneHanded.RIGHT
                Prefs.setOneHanded(this@QuickTypeKeyboardService, oneHanded)
                applyOneHanded()
            })
            addView(sideButton(R.drawable.ic_full_width, mirrored = false, "Full-width keyboard") { toggleOneHanded() })
        }
        sideColumn = side
        val keysLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.84f)
        val sideLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.16f)
        if (oneHanded == OneHanded.LEFT) {
            keysWrapper.addView(keysContainer, keysLp)
            keysWrapper.addView(side, sideLp)
        } else {
            keysWrapper.addView(side, sideLp)
            keysWrapper.addView(keysContainer, keysLp)
        }
    }

    private fun buildKeys() {
        if (!::keysContainer.isInitialized) return
        keysContainer.removeAllViews()
        letterKeys.clear()
        shiftKeyView = null

        val keyH = (if (showNumberRow) dp(42) else dp(46)) * heightPercent / 100
        if (numpad) return buildNumpad(dp(48) * heightPercent / 100)

        // Optional dedicated Number Row (Design/03.jpg)
        if (showNumberRow && !symbols) {
            val numRow = newRow()
            "1234567890".forEach { c -> numRow.addView(charKey(c, keyH)) }
            keysContainer.addView(numRow)
        }

        val rows = if (symbols) {
            if (moreSymbols) SYMBOL_ROWS_MORE else SYMBOL_ROWS
        } else {
            lang.rows
        }

        // Rows 1 and 2
        for (r in 0..1) {
            val row = newRow()
            // A shorter middle row sits indented, as on paper keyboards; a full one (ñ, ö ä) doesn't.
            if (r == 1 && !symbols && rows[1].length < rows[0].length) row.setPadding(dp(16), 0, dp(16), 0)
            rows[r].forEachIndexed { i, c ->
                val digit = if (r == 0 && !symbols && !showNumberRow) "1234567890".getOrNull(i) else null
                row.addView(charKey(c, keyH, digit = digit))
            }
            // Eleven keys (German, Spanish): smaller gaps, so the keys themselves stay wide enough.
            if (rows[r].length > 10) {
                for (i in 0 until row.childCount) {
                    (row.getChildAt(i).layoutParams as LinearLayout.LayoutParams).setMargins(dp(2), dp(4), dp(2), dp(4))
                }
            }
            keysContainer.addView(row)
        }

        // Row 3: shift + chars + backspace. On the symbols pages a page switch (#+= / 123) takes
        // the place of shift, and the five punctuation keys are wider, as on an iPhone.
        val row3 = newRow()
        val bnTyping = banglaTyping()
        if (symbols) {
            row3.addView(makeTextKey(if (moreSymbols) "123" else "#+=", 1.5f, keyH, special = true) {
                moreSymbols = !moreSymbols
                buildKeys()
            }.apply { contentDescription = if (moreSymbols) "Numbers" else "More symbols" })
            if (bnTyping) {
                row3.addView(makeTextKey("।", 1.4f, keyH, alternates = { BANGLA_PERIOD_ALTERNATES }) { commit("।") })
            } else {
                val marks = if (lang == KeyboardLanguage.SPANISH) SPANISH_PERIOD_ALTERNATES else PERIOD_ALTERNATES
                row3.addView(makeTextKey(".", 1.4f, keyH, alternates = { marks }) { commit(".") })
            }
        } else {
            val shiftBtn = makeIconKey(
                iconRes = if (shift == Shift.OFF) R.drawable.ic_shift else R.drawable.ic_shift_filled,
                weight = 1.5f,
                heightPx = keyH,
                special = true,
                tint = if (shift == Shift.OFF) palette.kbKeyText else palette.brandStart,
            ) { onShiftTap() }
            shiftKeyView = shiftBtn
            row3.addView(shiftBtn)
        }
        rows[2].forEach { c -> row3.addView(charKey(c, keyH, if (symbols) 1.4f else 1f)) }
        row3.addView(makeRepeatIconKey(R.drawable.ic_backspace, 1.5f, keyH) {
            click(KeyKind.DELETE)
            backspace()
        })
        keysContainer.addView(row3)

        // Row 4: 123/ABC, emoji, wide space, orange Enter. Email and web address boxes also get
        // @ (or /) and a period beside the space bar, for typing ".com" without the 123 page.
        val addressKeys = !symbols && (isEmailField || isUrlField)
        val row4 = newRow()
        row4.addView(makeTextKey(
            if (symbols) "ABC" else "123", 1.5f, keyH, special = true,
            onHold = if (symbols) null else { -> openNumpad(true) },
        ) {
            symbols = !symbols
            moreSymbols = false
            buildKeys()
        })
        row4.addView(makeIconKey(
            R.drawable.ic_emoji, 1f, keyH, special = true,
            onHold = { openVault() }, // works in every box, also logins the app doesn't label
        ) { showMediaPanel() }.apply {
            contentDescription = "Emoji, clipboard and stickers. Hold for passwords"
        })
        if (addressKeys) {
            val mark = if (isEmailField) "@" else "/"
            row4.addView(makeTextKey(mark, 1f, keyH) { commit(mark) })
        }
        row4.addView(makeTextKey(
            if (lang == KeyboardLanguage.BANGLA && !bnTyping) KeyboardLanguage.ENGLISH.spaceLabel else lang.spaceLabel,
            if (addressKeys) 3.4f else 5.4f, keyH, sound = KeyKind.SPACE,
            onSlide = { steps -> moveCursor(steps) },
            slideNeedsHold = true,
        ) { typeSpace() }.apply {
            setTextColor(palette.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * labelScale)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        if (addressKeys) {
            row4.addView(makeTextKey(".", 1f, keyH, alternates = { PERIOD_ALTERNATES }) { commit(".") })
        }
        row4.addView(makeIconKey(
            iconRes = R.drawable.ic_enter,
            weight = 1.8f,
            heightPx = keyH,
            special = true,
            tint = palette.onBrand,
            sound = KeyKind.RETURN,
        ) { enter() }.apply {
            background = ThemePalette.orangeGradient(this@QuickTypeKeyboardService, palette, radiusDp = 8f)
        })
        keysContainer.addView(row4)
    }

    private fun openNumpad(open: Boolean) {
        numpad = open
        symbols = false
        resetWordTracking()
        buildKeys()
    }

    /**
     * The number pad: a phone-style grid with big digits.
     *   1 2 3 -     (hold - for + * / # ( ) =)
     *   4 5 6 ,
     *   7 8 9 delete
     *   ABC 0 . enter   (hold . for : % and the other marks)
     */
    private fun buildNumpad(keyH: Int) {
        fun digitKey(c: Char) = makeTextKey(c.toString(), 1f, keyH) { commit(c.toString()) }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f * labelScale)
        }
        listOf("123", "456", "789").forEachIndexed { i, digits ->
            val row = newRow()
            digits.forEach { row.addView(digitKey(it)) }
            when (i) {
                0 -> row.addView(makeTextKey("-", 1f, keyH, special = true, alternates = { NUMPAD_DASH_ALTERNATES }) {
                    commit("-")
                }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f * labelScale) })
                1 -> row.addView(makeTextKey(",", 1f, keyH, special = true) { commit(",") }.apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f * labelScale)
                })
                else -> row.addView(makeRepeatIconKey(R.drawable.ic_backspace, 1f, keyH) {
                    click(KeyKind.DELETE)
                    backspace()
                })
            }
            keysContainer.addView(row)
        }
        val row4 = newRow()
        row4.addView(makeTextKey("ABC", 1f, keyH, special = true) { openNumpad(false) })
        row4.addView(digitKey('0'))
        row4.addView(makeTextKey(".", 1f, keyH, alternates = { NUMPAD_DOT_ALTERNATES }) { commit(".") }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f * labelScale)
        })
        row4.addView(makeIconKey(
            iconRes = R.drawable.ic_enter,
            weight = 1f,
            heightPx = keyH,
            special = true,
            tint = palette.onBrand,
            sound = KeyKind.RETURN,
        ) { enter() }.apply {
            background = ThemePalette.orangeGradient(this@QuickTypeKeyboardService, palette, radiusDp = 8f)
        })
        keysContainer.addView(row4)
    }

    /** Padding inside icon keys: less padding = bigger icon, following the letter size. */
    private fun iconPad(): Int = (11f * resources.displayMetrics.density / labelScale).toInt()

    private fun charKey(c: Char, heightPx: Int, weight: Float = 1f, digit: Char? = null): View {
        val marks = ACCENTS[c] ?: if (symbols) SYMBOL_ALTERNATES[c] else null
        // Hold a top-row letter for its number. German and Spanish need their accents first (é, ü).
        val accents = when {
            digit == null -> marks
            lang == KeyboardLanguage.GERMAN || lang == KeyboardLanguage.SPANISH -> marks.orEmpty() + digit.toString()
            else -> listOf(digit.toString()) + marks.orEmpty()
        }
        val key = makeTextKey(
            charLabel(c), weight, heightPx,
            alternates = accents?.let { list ->
                // Kotlin's uppercase of ß is "SS"; the key should give the capital letter.
                { if (shift != Shift.OFF) list.map { if (it == "ß") "ẞ" else it.uppercase() } else list }
            },
        ) {
            if (c.isLetter() && banglaTyping()) typeBangla(charLabel(c)) else commit(charLabel(c))
            if (shift == Shift.ON) setShift(Shift.OFF)
        }
        if (digit != null) key.foreground = CornerHint(digit.toString(), palette.kbMutedText, resources.displayMetrics)
        if (c.isLetter()) letterKeys += key to c
        return key
    }

    private fun charLabel(c: Char): String =
        if (shift != Shift.OFF && c.isLetter()) c.uppercaseChar().toString() else c.toString()

    private fun newRow() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false // labels differ in size, but the keys must sit level
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    private fun keyLayoutParams(weight: Float, heightPx: Int) =
        LinearLayout.LayoutParams(0, heightPx, weight).apply {
            setMargins(dp(3), dp(4), dp(3), dp(4))
        }

    private fun makeTextKey(
        label: String, weight: Float, heightPx: Int,
        special: Boolean = false, sound: KeyKind = KeyKind.STANDARD,
        alternates: (() -> List<String>)? = null,
        onSlide: ((Int) -> Unit)? = null,
        slideNeedsHold: Boolean = false,
        onHold: (() -> Unit)? = null,
        preview: Boolean = label.length == 1,
        onClick: () -> Unit,
    ): TextView = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(palette.kbKeyText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (label.length > 1) 14f else 20f) * labelScale)
        background = ThemePalette.keyDrawable(this@QuickTypeKeyboardService, palette, keyStyle, special)
        isClickable = true
        isSoundEffectsEnabled = false
        layoutParams = keyLayoutParams(weight, heightPx)
        KeyTouchLayout.setAction(
            this,
            KeyAction(
                sound,
                alternates = alternates,
                onAlternate = if (alternates != null) { alt -> typeAlternate(alt) } else null,
                onSlide = onSlide,
                slideNeedsHold = slideNeedsHold,
                onHold = onHold,
                preview = preview,
                onCommit = onClick,
            ),
        )
        setOnClickListener { // accessibility (TalkBack) only; touches go through KeyTouchLayout
            performKeyHaptic(it)
            click(sound)
            onClick()
        }
    }

    private fun makeIconKey(
        iconRes: Int, weight: Float, heightPx: Int,
        special: Boolean = true, tint: Int = palette.kbKeyText,
        sound: KeyKind = KeyKind.STANDARD, onHold: (() -> Unit)? = null, onClick: () -> Unit,
    ): ImageView = ImageView(this).apply {
        setImageResource(iconRes)
        setColorFilter(tint)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = iconPad()
        setPadding(pad, pad, pad, pad)
        background = ThemePalette.keyDrawable(this@QuickTypeKeyboardService, palette, keyStyle, special)
        isClickable = true
        isSoundEffectsEnabled = false
        layoutParams = keyLayoutParams(weight, heightPx)
        KeyTouchLayout.setAction(this, KeyAction(sound, onHold = onHold, onCommit = onClick))
        setOnClickListener { // accessibility (TalkBack) only; touches go through KeyTouchLayout
            performKeyHaptic(it)
            click(sound)
            onClick()
        }
    }

    /** Backspace held down: letters first, then whole words. */
    private val holdDelete by lazy {
        HoldToDelete(
            main,
            deleteLetter = { click(KeyKind.DELETE); backspace() },
            deleteWord = { click(KeyKind.DELETE); backspaceWord() },
            onStart = ::holdDeleteStarted,
            onWordsDeleted = ::holdDeleteEnded,
        )
    }

    /** Backspace: [holdDelete] runs it on press and while held; [action] is for accessibility. */
    private fun makeRepeatIconKey(iconRes: Int, weight: Float, heightPx: Int, action: () -> Unit): ImageView =
        ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(palette.kbKeyText)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = iconPad()
            val side = if (weight < 1.5f) minOf(pad, dp(5)) else pad // narrow key: keep the icon full size
            setPadding(side, pad, side, pad)
            background = ThemePalette.keyDrawable(this@QuickTypeKeyboardService, palette, keyStyle, special = true)
            isClickable = true
            isSoundEffectsEnabled = false
            layoutParams = keyLayoutParams(weight, heightPx)
            KeyTouchLayout.setAction(this, KeyAction(KeyKind.DELETE, repeats = true, onCommit = action))
            setOnClickListener { action() } // accessibility only
        }

    private fun click(kind: KeyKind) = sounds.play(soundStyle, kind, soundVolume)

    private fun performKeyHaptic(view: View) {
        if (!hapticEnabled || hapticIntensity <= 0) return
        val vibrator = this.vibrator
        if (vibrator != null && hasVibrator) {
            val amplitude = ((hapticIntensity / 100f) * 200f).toInt().coerceIn(20, 255)
            val duration = (8L + (hapticIntensity / 100f * 14f).toLong()).coerceIn(8L, 22L)
            runCatching {
                vibrator.vibrate(VibrationEffect.createOneShot(duration, amplitude))
            }.onFailure {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
        } else {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    // Looked up once - this runs on every key press.
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as? Vibrator
        }
    }
    private val hasVibrator by lazy { vibrator?.hasVibrator() == true }

    /**
     * A light pulse when the mic opens ([open]) or closes, in place of the speech service's beep.
     * Follows the Haptic feedback switch, like the keys.
     */
    private fun voicePulse(open: Boolean) {
        if (!hapticEnabled || hapticIntensity <= 0 || !hasVibrator) return
        val v = vibrator ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                v.vibrate(VibrationEffect.createPredefined(if (open) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK))
            } else {
                v.vibrate(VibrationEffect.createOneShot(if (open) 16L else 10L, if (open) 140 else 90))
            }
        }
    }

    // ---------------------------------------------------------------- quiet speech service

    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    /** Streams muted by [muteVoiceBeep], unmuted again by [unmuteVoiceBeep]. */
    private val beepMutedStreams = ArrayList<Int>()
    private val unmuteBeepRunnable = Runnable { unmuteVoiceBeep() }

    /**
     * Android's speech service beeps when it starts and stops listening, and has no switch for
     * it. So the streams it beeps on are muted for a moment around those points (for at most
     * [holdMs]). A stream already playing (music, a podcast) is left alone, so nothing dips.
     */
    private fun muteVoiceBeep(holdMs: Long = BEEP_MUTE_MAX_MS) {
        main.removeCallbacks(unmuteBeepRunnable)
        val am = audioManager
        if (am != null && beepMutedStreams.isEmpty()) {
            for (stream in BEEP_STREAMS) {
                if (stream == AudioManager.STREAM_MUSIC && am.isMusicActive) continue
                if (am.isStreamMute(stream)) continue
                // Refused in Do Not Disturb on some phones: then the beep just plays.
                runCatching {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                    beepMutedStreams += stream
                }
            }
        }
        main.postDelayed(unmuteBeepRunnable, holdMs)
    }

    /** Unmutes after the beep had time to play ([afterMs]), or at once. */
    private fun unmuteVoiceBeep(afterMs: Long = 0L) {
        main.removeCallbacks(unmuteBeepRunnable)
        if (afterMs > 0) {
            main.postDelayed(unmuteBeepRunnable, afterMs)
            return
        }
        val am = audioManager
        beepMutedStreams.forEach { stream -> runCatching { am?.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0) } }
        beepMutedStreams.clear()
    }

    // ---------------------------------------------------------------- shift

    private fun onShiftTap() {
        val now = SystemClock.uptimeMillis()
        val doubleTap = now - lastShiftTap < DOUBLE_TAP_MS
        val next = when {
            shift == Shift.LOCKED -> Shift.OFF
            doubleTap -> Shift.LOCKED
            shift == Shift.ON -> Shift.OFF
            else -> Shift.ON
        }
        lastShiftTap = if (next == Shift.LOCKED || shift == Shift.LOCKED) 0L else now
        setShift(next)
    }

    private fun setShift(value: Shift) {
        if (shift == value) return
        shift = value
        shiftKeyView?.let { v ->
            if (shift == Shift.OFF) {
                v.setImageResource(R.drawable.ic_shift)
                v.setColorFilter(palette.kbKeyText)
            } else {
                v.setImageResource(R.drawable.ic_shift_filled)
                v.setColorFilter(palette.brandStart)
            }
        }
        letterKeys.forEach { (view, c) -> view.text = charLabel(c) }
        refreshStarters() // capitals or not
    }

    private fun updateAutoShift() {
        if (promptMode || shift == Shift.LOCKED || selStart != selEnd) return
        if (banglaTyping()) return // Bangla has no capitals; Shift picks letters (T ট, D ড...)
        val info = currentInputEditorInfo ?: return
        val ic = currentInputConnection ?: return
        if (info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return
        val caps = ic.getCursorCapsMode(info.inputType) != 0
        setShift(if (caps) Shift.ON else Shift.OFF)
    }

    // ---------------------------------------------------------------- typing

    /** An accent (or punctuation) picked from a held key. */
    private fun typeAlternate(text: String) {
        click(KeyKind.STANDARD)
        commit(text)
        if (shift == Shift.ON) setShift(Shift.OFF)
    }

    /** Space; a second space right after a word turns into ". " when the setting is on. */
    private fun typeSpace() {
        if (romanBuf.isNotEmpty()) {
            val word = finishBangla(sep = " ")
            lastKeyWasSpace = true
            bnContext = word
            showBanglaPredictions()
            return
        }
        val again = lastKeyWasSpace
        val afterPick = autoSpace
        if (again && Prefs.doubleSpacePeriod(this)) {
            if (promptMode) {
                val n = promptBuffer.length
                if (n >= 2 && promptBuffer[n - 1] == ' ' && endsSentence(promptBuffer[n - 2])) {
                    promptBuffer.setLength(n - 1)
                    commit(if (banglaTyping()) "। " else ". ")
                    return
                }
            } else {
                val ic = currentInputConnection
                val before = ic?.getTextBeforeCursor(2, 0)
                if (ic != null && before != null && before.length == 2 && before[1] == ' ' && endsSentence(before[0])) {
                    resetWordTracking()
                    ic.beginBatchEdit()
                    ic.deleteSurroundingText(1, 0)
                    ic.commitText(if (banglaTyping()) "। " else ". ", 1)
                    ic.endBatchEdit()
                    noteEdit(1)
                    lastKeyWasSpace = false
                    return
                }
            }
        }
        if (afterPick) {
            // The picked suggestion already added this space.
            autoSpace = false
            lastKeyWasSpace = true
            return
        }
        commit(" ")
        lastKeyWasSpace = true
    }

    private fun endsSentence(c: Char) = c.isLetterOrDigit() || c == ')' || c == '"' || c == '\'' ||
        Character.getType(c).let { it == Character.COMBINING_SPACING_MARK.toInt() || it == Character.NON_SPACING_MARK.toInt() } // Bangla vowel signs

    /** Slide on the space bar: move the cursor [steps] characters (negative = left). */
    private fun moveCursor(steps: Int) {
        lastKeyWasSpace = false
        resetWordTracking()
        if (promptMode) return
        expectedCursor = -1
        val code = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(Math.abs(steps)) { sendDownUpKeyEvents(code) }
    }

    /** Types [text], keeping track of the word being typed for autocorrect and suggestions. */
    private fun commit(text: String) {
        if (romanBuf.isNotEmpty()) finishBangla()
        bnContext = null
        lastKeyWasSpace = false
        val hadAutoSpace = autoSpace
        autoSpace = false
        lastCorrection = null
        if (text.length == 1 && isWordChar(text[0])) {
            previousWord = null
            if (currentWord.isEmpty()) wordIsShortcut = shortcutStart && snippets.isNotEmpty()
            shortcutStart = false
            if (currentWord.isEmpty()) wordStartsBox = boxEmpty && !promptMode
            rawCommit(text)
            currentWord.append(text)
            refreshSuggestions()
            return
        }
        // ";" at the start of a word begins a text shortcut (";mail").
        val startsShortcut = text == ";" && currentWord.isEmpty()
        if (text.length == 1 && text[0] in WORD_SEPARATORS) {
            // "word |" (space added by a picked suggestion) + "," -> "word,"
            if (hadAutoSpace && text[0] != ' ' && removeAutoSpace()) {
                resetWordTracking()
                rawCommit(text)
                return
            }
            finishWord(text)
            shortcutStart = startsShortcut
            return
        }
        resetWordTracking()
        rawCommit(text)
    }

    /** Puts [text] into the field (or the prompt bar) as it is. */
    private fun rawCommit(text: String) {
        if (promptMode) {
            promptBuffer.append(text)
            showPromptBar()
            return
        }
        val ic = currentInputConnection ?: return
        if (selStart != selEnd) expectedCursor = -1 else noteEdit(text.length)
        ic.commitText(text, 1)
        textEdited()
    }

    private fun backspace() {
        lastKeyWasSpace = false
        autoSpace = false
        bnContext = null
        if (romanBuf.isNotEmpty()) {
            holdDeleted?.setLength(0) // the word is respelled as letters go: only what's before it can come back
            // Inside a Bangla word: take back the last English letter typed.
            romanBuf.setLength(romanBuf.length - 1)
            if (romanBuf.isEmpty()) {
                showBangla("")
                if (!promptMode) currentInputConnection?.finishComposingText()
                bnCands = emptyList()
                hideSuggestions()
            } else {
                updateBangla()
            }
            return
        }
        val undo = lastCorrection
        lastCorrection = null
        val resume = previousWord
        previousWord = null
        // Backspace right after autocorrect puts back what was typed, and remembers that word.
        if (undo != null && currentWord.isEmpty() &&
            replaceBeforeCursor(undo.corrected + undo.separator, undo.original)
        ) {
            keepWord = undo.original
            holdDeleted?.setLength(0)
            contextWord = null
            currentWord.append(undo.original)
            refreshSuggestions()
            return
        }
        val deleted: String
        if (promptMode) {
            if (promptBuffer.isEmpty()) return showPromptBar()
            val n = lastCharLength(promptBuffer)
            deleted = promptBuffer.substring(promptBuffer.length - n)
            promptBuffer.setLength(promptBuffer.length - n)
            showPromptBar()
        } else {
            val ic = currentInputConnection ?: return
            if (selStart >= 0 && selStart != selEnd) {
                resetWordTracking()
                expectedCursor = -1
                holdDeleted?.setLength(0)
                ic.commitText("", 1)
                return
            }
            // Inside the word we're typing we know the last character (a letter or digit),
            // so no need to ask the app, which blocks while it's busy.
            if (inTrackedWord()) {
                ic.deleteSurroundingText(1, 0)
                noteEdit(-1)
                holdDeleted?.insert(0, currentWord.last())
                currentWord.setLength(currentWord.length - 1)
                refreshSuggestions()
                return
            }
            // Delete a whole character: emoji and flags are several code units long.
            val before = ic.getTextBeforeCursor(16, 0)
            val n = if (before.isNullOrEmpty()) 1 else lastCharLength(before)
            deleted = before?.takeLast(n)?.toString().orEmpty()
            holdDeleted?.insert(0, deleted)
            ic.deleteSurroundingText(n, 0)
            if (!before.isNullOrEmpty()) noteEdit(-n)
        }
        if (currentWord.isNotEmpty()) {
            currentWord.setLength(maxOf(0, currentWord.length - deleted.length))
            refreshSuggestions()
        } else if (resume != null && deleted.isNotEmpty() && deleted == previousSeparator) {
            contextWord = null
            currentWord.append(resume) // back at the end of the previous word
            refreshSuggestions()
        } else {
            contextWord = null // deleting into earlier text: no next-word guesses
            hideSuggestions()
        }
    }

    /** Deletes the word before the cursor and the spaces after it. */
    private fun backspaceWord() {
        if (!promptMode && selStart >= 0 && selStart != selEnd) return backspace()
        if (romanBuf.isNotEmpty()) finishBangla() // the Bangla word in progress goes as a whole
        lastKeyWasSpace = false
        val ic = currentInputConnection
        val before = if (promptMode) promptBuffer else ic?.getTextBeforeCursor(HoldToDelete.LOOK_BACK, 0)
        if (before.isNullOrEmpty()) return backspace() // nothing there, or the app doesn't say
        val n = HoldToDelete.wordLength(before)
        resetWordTracking()
        if (promptMode) {
            promptBuffer.setLength(promptBuffer.length - n)
            showPromptBar()
        } else {
            holdDeleted?.insert(0, before.substring(before.length - n))
            ic?.deleteSurroundingText(n, 0)
            noteEdit(-n)
        }
    }

    private fun holdDeleteStarted() {
        textEdited()
        holdDeleted = if (promptMode || isPasswordField) null else StringBuilder()
    }

    /** Whole words went: offer to bring them back for a few seconds. */
    private fun holdDeleteEnded() {
        val text = holdDeleted?.toString().orEmpty()
        holdDeleted = null
        if (text.isBlank()) return
        deleteUndo = DeleteUndo(fieldKey(), text, expectedCursor)
        main.removeCallbacks(dropDeleteUndo)
        main.postDelayed(dropDeleteUndo, DELETE_UNDO_MS)
        if (!stripHasWordContent && statusMessage == null) refreshIdleStrip()
    }

    private fun undoDelete() {
        val undo = deleteUndo ?: return
        textEdited()
        if (undo.field != fieldKey()) return
        resetWordTracking()
        rawCommit(undo.text)
    }

    /** The cursor was moved away from where the text was deleted: Undo would put it in the wrong place. */
    private fun checkDeleteUndo() {
        val undo = deleteUndo ?: return
        if (undo.cursor < 0 || (selStart == selEnd && selEnd >= undo.cursor && expectedCursor == undo.cursor &&
                (selEnd == undo.cursor || lastSyncedCursor != undo.cursor))
        ) return // there, or the app is still catching up with the deletes
        main.removeCallbacks(dropDeleteUndo)
        dropDeleteUndo.run()
    }

    /** The user typed or deleted something: offers about the old text no longer fit. */
    private fun textEdited() {
        if (deleteUndo == null && proof == null) return
        main.removeCallbacks(dropDeleteUndo)
        deleteUndo = null
        proof = null
        if (!stripHasWordContent && statusMessage == null) refreshIdleStrip()
    }

    // ---------------------------------------------------------------- proofread

    /** Asks the AI for a corrected text and offers each change above the keys, to tap one by one. */
    private fun startProofread() {
        if (busy) return
        exitPromptMode()
        if (isPasswordField) return setStatus("AI is off in password fields")
        val source = selectedSpan() ?: wholeFieldSpan() ?: return setStatus("Couldn't read the text in this field")
        if (source.text.isBlank()) return setStatus("Type something first")
        val req = aiRequest() ?: return setStatus("Add your API key in the QuickType app first")
        dismissAiPanel()
        hideMediaPanel()
        textEdited()
        resetWordTracking()
        val gen = ++aiGen
        setBusy(true)
        setStatus("Proofreading…")
        Thread {
            val result = runCatching { Proofread.fixes(source.text, AiClient.proofread(req, source.text)) }
            main.post {
                if (gen != aiGen) return@post // cancelled
                setBusy(false)
                result.onSuccess { fixes ->
                    when {
                        source.field != fieldKey() -> setStatus("You left the text field - result discarded")
                        fixes == null -> setStatus("The AI's answer didn't fit, try again")
                        fixes.isEmpty() -> setStatus("No mistakes found")
                        locate(source) == null -> setStatus("The text changed, tap Proofread again")
                        else -> {
                            resetWordTracking()
                            proof = Proof(source, source.text, fixes)
                            clearStatus()
                            refreshIdleStrip()
                        }
                    }
                }.onFailure { e -> setStatus("Error: ${e.message ?: e.javaClass.simpleName}") }
            }
        }.start()
    }

    /** Each fix as "wrong right" (the wrong word crossed out), then Fix all and close. */
    private fun showProofStrip(pr: Proof) {
        val p = palette
        fun short(s: String) = s.replace('\n', ' ').let { if (it.length > 28) it.take(27) + "…" else it }
        val chips = mutableListOf<View>()
        if (pr.fixes.size > 1) chips += stripChip("Fix all ${pr.fixes.size}", accent = true) { applyFixes(pr, pr.fixes) }
        pr.fixes.forEach { fix ->
            val old = short(fix.old)
            chips += stripChip("", accent = false) { applyFixes(pr, listOf(fix)) }.apply {
                text = android.text.SpannableString("$old  ${short(fix.new)}").apply {
                    setSpan(android.text.style.StrikethroughSpan(), 0, old.length, 0)
                    setSpan(android.text.style.ForegroundColorSpan(p.kbMutedText), 0, old.length, 0)
                    setSpan(android.text.style.StyleSpan(Typeface.BOLD), old.length, length, 0)
                }
                contentDescription = "Change ${fix.old} to ${fix.new}"
            }
        }
        showChipRow(chips)
        suggestionStrip.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(p.kbMutedText)
            contentDescription = "Close proofreading"
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = ThemePalette.softCircle(android.graphics.Color.TRANSPARENT, p.kbKeyPressed)
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginStart = dp(4) }
            setOnClickListener {
                performKeyHaptic(it)
                proof = null
                refreshIdleStrip()
            }
        })
    }

    private fun applyFixes(pr: Proof, chosen: List<Proofread.Fix>) {
        val at = locate(pr.span)
        if (at == null) {
            proof = null
            return setStatus("The text changed, tap Proofread again")
        }
        val now = Proofread.apply(pr.span.text, chosen)
        // Only the part that changes is replaced, so the rest of the text keeps its formatting.
        val from = chosen.minOf { it.start }
        val to = chosen.maxOf { it.end }
        replaceRange(at + from, at + to, now.substring(from, to + now.length - pr.span.text.length))
        currentInputConnection?.setSelection(at + now.length, at + now.length)
        pr.fixes = pr.fixes.filter { it !in chosen }.map { f ->
            f.copy(start = f.start + chosen.filter { it.start < f.start }.sumOf { it.new.length - it.old.length })
        }
        pr.span = Span(pr.span.field, at, now)
        lastOriginal = pr.original
        lastResult = pr.span
        buildToolbar()
        if (pr.fixes.isEmpty()) {
            proof = null
            setStatus("All fixed")
        } else {
            refreshIdleStrip()
        }
    }

    // ---------------------------------------------------------------- autocorrect & suggestions

    private fun isWordChar(c: Char) = c.isLetterOrDigit() || (c == '\'' && currentWord.isNotEmpty())

    private fun wordFeaturesActive() = (promptMode || fieldAllowsWords) && (autocorrectOn || suggestionsOn)

    /**
     * Autocorrect and suggestions work in every text field except passwords, email addresses
     * and web addresses. The "no suggestions" flag is ignored on purpose: many apps (chat apps,
     * search boxes, web pages) set it only to hide the spell-check underline, and other
     * keyboards still suggest and correct there.
     */
    private fun allowsWordFeatures(info: EditorInfo): Boolean {
        if (info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        if (isPassword(info)) return false
        return when (info.inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI -> false
            else -> true
        }
    }

    /**
     * The keyboard lost track of the word (an app moved the cursor its own way, or the user
     * tapped into the text): pick up the word before the cursor again, so suggestions come back.
     */
    private fun resumeWordAtCursor() {
        if (promptMode || !fieldAllowsWords || !wordFeaturesActive() || currentWord.isNotEmpty()) return
        val ic = currentInputConnection ?: return
        val after = ic.getTextAfterCursor(1, 0)
        if (!after.isNullOrEmpty() && after[0].isLetterOrDigit()) return // inside a word: leave it
        val word = wordBeforeCursor()
        if (word.isEmpty()) return
        currentWord.append(word)
        refreshSuggestions()
    }

    /** A word just ended with [sep]: fix it if it's a typo, then type [sep]. */
    private fun finishWord(sep: String) {
        // Lost track of the word (see checkWordSync): read it back from the field.
        // Skipped right after a word was just finished ("end." + space).
        if (currentWord.isEmpty() && previousWord == null && !wordIsShortcut && autocorrectOn &&
            fieldAllowsWords && !promptMode && !banglaTyping()
        ) {
            currentWord.append(wordBeforeCursor())
        }
        val typed = currentWord.toString()
        val analysis = lastAnalysis?.takeIf { it.typed == typed }
        val shortcut = if (wordIsShortcut) snippets[typed.lowercase()] else null
        val prev = contextWord
        val starts = wordStartsBox
        val keep = typed.isNotEmpty() && typed == keepWord
        resetWordTracking()
        if (keep) learnWord(typed)
        // ";mail" + space -> the saved text
        if (shortcut != null && replaceBeforeCursor(";$typed", shortcut + sep)) return
        if (typed.isNotEmpty() && !keep && autocorrectOn && (promptMode || fieldAllowsWords)) {
            val fix = (analysis ?: words?.analyze(typed, deep = false, prev = prev))?.autocorrect
            if (fix != null && fix != typed && replaceBeforeCursor(typed, fix + sep)) {
                lastCorrection = Correction(typed, fix, sep)
                if (starts) countStarter(fix)
                wordDone(fix, sep)
                return
            }
        }
        rawCommit(sep)
        if (typed.isEmpty()) return
        if (starts) countStarter(typed)
        previousWord = typed
        previousSeparator = sep
        when {
            // Typed faster than the full check: run it now and fix the word a moment later.
            analysis == null && !keep && autocorrectOn && (promptMode || fieldAllowsWords) -> lateCorrect(typed, sep, prev)
            else -> noteWordKept(typed)
        }
        wordDone(typed, sep)
    }

    /**
     * [word] was just finished with [sep]. A space keeps the sentence going: remember the word
     * and guess the next one. Anything else (".", ",", Enter...) starts over.
     */
    private fun wordDone(word: String, sep: String) {
        contextWord = if (sep == " " && word.isNotEmpty()) word else null
        showPredictions()
    }

    /** Next-word guesses for after [contextWord], in the suggestion strip; hidden if there are none. */
    private fun showPredictions() {
        val prev = contextWord
        val engine = words
        if (prev == null || engine == null || !suggestionsOn || !nextWordOn || !wordFeaturesActive() ||
            currentWord.isNotEmpty()
        ) {
            if (currentWord.isEmpty()) hideSuggestions()
            return
        }
        val guesses = engine.predict(prev).map { w ->
            if (shift != Shift.OFF) w.replaceFirstChar { it.uppercaseChar() } else w
        }
        if (guesses.isEmpty()) return hideSuggestions()
        showWordSlots(guesses.map { w -> w to { pickPrediction(w) } }, highlightFirst = false)
    }

    /** A tapped next-word guess: type it and a space, then guess the word after it. */
    private fun pickPrediction(word: String) {
        if (currentWord.isNotEmpty()) return
        val starts = boxEmpty && !promptMode
        resetWordTracking()
        rawCommit("$word ")
        if (starts) countStarter(word)
        if (shift == Shift.ON) setShift(Shift.OFF)
        previousWord = word
        previousSeparator = " "
        lastKeyWasSpace = true
        autoSpace = true
        contextWord = word
        showPredictions()
    }

    /**
     * Words to start a message with, for an empty box: the ones the user starts with most
     * (from the second time on), filled up with common ones.
     */
    private fun starterWords(): List<String> {
        val own = Prefs.starterWords(this, lang.code)
        val all = (own.map { words?.properForm(it) ?: it } + STARTERS[lang].orEmpty()).distinctBy { it.lowercase() }.take(3)
        return if (shift == Shift.OFF || lang == KeyboardLanguage.BANGLA) all
        else all.map { w -> w.replaceFirstChar { it.uppercaseChar() } }
    }

    private fun startersWanted(): Boolean =
        boxEmpty && !promptMode && suggestionsOn && nextWordOn && fieldAllowsWords && !aiReviewOpen()

    /** Redraws the strip if it may be showing (or should show) the starter words. */
    private fun refreshStarters() {
        if (boxEmpty && !stripHasWordContent && statusMessage == null) refreshIdleStrip()
    }

    /** Counts [word] as one the user starts with. Only real words, and only on this phone. */
    private fun countStarter(word: String) {
        if (noLearning || isPasswordField || isLoginNameField || !fieldAllowsWords) return
        if (lang != KeyboardLanguage.BANGLA && words?.isKnown(word) != true) return
        Prefs.countStarter(this, lang.code, word)
    }

    /**
     * The full check of [typed] wasn't ready when [sep] was typed. Runs it in the background
     * and, if it finds a fix, applies it, as long as the text is still "typed + sep" followed
     * only by the word being typed now.
     */
    private fun lateCorrect(typed: String, sep: String, prev: String?) {
        val engine = words ?: return
        runCatching {
            suggestExecutor.execute {
                val fix = engine.analyze(typed, deep = true, prev = prev).autocorrect
                main.post {
                    if (fix == null || fix == typed) return@post noteWordKept(typed)
                    if (lastCorrection != null || !(promptMode || fieldAllowsWords)) return@post
                    val next = currentWord.toString()
                    if (previousWord != null && previousWord != typed) return@post
                    if (replaceBeforeCursor(typed + sep + next, fix + sep + next) && next.isEmpty()) {
                        lastCorrection = Correction(typed, fix, sep)
                        previousWord = null
                    }
                }
            }
        }
    }

    /**
     * [word] was typed and left as it is. A word that isn't in the dictionary becomes one of
     * the user's own words (suggested, never corrected) once it has been typed [LEARN_AFTER] times.
     */
    private fun noteWordKept(word: String) {
        if (noLearning || isPasswordField || !(promptMode || fieldAllowsWords)) return
        if (word.length < 2 || !word.all { it.isLetter() || it == '\'' }) return
        if (words?.isKnown(word) != false) return
        if (Prefs.countTypedWord(this, word) >= LEARN_AFTER) learnWord(word)
    }

    /**
     * Replaces [old], right before the cursor, with [new]. Checks the text first, so nothing
     * is changed if the field isn't what we think it is (the user moved the cursor, etc.).
     */
    private fun replaceBeforeCursor(old: String, new: String): Boolean {
        if (promptMode) {
            if (!promptBuffer.endsWith(old)) return false
            promptBuffer.setLength(promptBuffer.length - old.length)
            promptBuffer.append(new)
            showPromptBar()
            return true
        }
        val ic = currentInputConnection ?: return false
        if (selStart != selEnd) return false
        val before = ic.getTextBeforeCursor(old.length + 1, 0)?.toString() ?: return false
        if (!before.endsWith(old)) return false
        if (before.length > old.length && before[0].isLetterOrDigit()) return false // part of a longer word
        ic.beginBatchEdit()
        ic.deleteSurroundingText(old.length, 0)
        ic.commitText(new, 1)
        ic.endBatchEdit()
        noteEdit(new.length - old.length)
        return true
    }

    private fun removeAutoSpace(): Boolean {
        if (promptMode) {
            if (!promptBuffer.endsWith(" ")) return false
            promptBuffer.setLength(promptBuffer.length - 1)
            return true
        }
        val ic = currentInputConnection ?: return false
        ic.deleteSurroundingText(1, 0)
        noteEdit(-1)
        return true
    }

    private fun noteEdit(delta: Int) {
        if (expectedCursor >= 0) expectedCursor += delta
        if (delta > 0) boxEmpty = false
    }

    /**
     * Runs after each burst of cursor updates. If the cursor isn't where our own typing put
     * it (the user tapped elsewhere, the app cleared the box after sending...), forget the word.
     */
    private fun checkWordSync() {
        if (promptMode) return
        if (selStart != selEnd || selEnd < 0) {
            resetWordTracking()
            expectedCursor = -1
            return
        }
        val pos = selEnd
        val exp = expectedCursor
        when {
            exp < 0 -> {
                expectedCursor = pos
                lastSyncedCursor = pos
            }
            pos == exp -> lastSyncedCursor = pos
            // Our last edits are still on their way to the app.
            lastSyncedCursor >= 0 && pos in minOf(lastSyncedCursor, exp)..maxOf(lastSyncedCursor, exp) -> Unit
            // Some apps (WhatsApp, Samsung's) report cursor moves in their own way. Before
            // forgetting the word, check whether the text still ends with it.
            romanBuf.isNotEmpty() && textEndsWithShownBangla() -> {
                expectedCursor = pos
                lastSyncedCursor = pos
            }
            currentWord.isNotEmpty() && textEndsWithCurrentWord() -> {
                expectedCursor = pos
                lastSyncedCursor = pos
            }
            else -> {
                resetWordTracking()
                expectedCursor = pos
                lastSyncedCursor = pos
                resumeWordAtCursor()
            }
        }
    }

    private fun textEndsWithShownBangla(): Boolean {
        val shown = shownBn
        if (shown.isEmpty()) return false
        return currentInputConnection?.getTextBeforeCursor(shown.length, 0)?.toString() == shown
    }

    private fun textEndsWithCurrentWord(): Boolean {
        val word = currentWord.toString()
        val before = currentInputConnection?.getTextBeforeCursor(word.length + 1, 0)?.toString() ?: return false
        if (!before.endsWith(word)) return false
        return before.length == word.length || !isWordChar(before[0])
    }

    /**
     * The word right before the cursor, read from the field, for when the keyboard lost track
     * of it (the cursor was moved into the text, or the app reported an odd cursor move).
     */
    private fun wordBeforeCursor(): String {
        if (promptMode) return ""
        val ic = currentInputConnection ?: return ""
        if (selStart != selEnd) return ""
        val before = ic.getTextBeforeCursor(MAX_RECOVER_WORD + 1, 0)?.toString() ?: return ""
        var i = before.length
        while (i > 0 && (before[i - 1].isLetter() || before[i - 1] == '\'')) i--
        if (i == 0 && before.length > MAX_RECOVER_WORD) return "" // longer than any word
        if (i > 0 && (before[i - 1].isLetterOrDigit() || before[i - 1] in "@#/_\\-")) return "" // usernames, tags, links
        val word = before.substring(i).trimStart('\'')
        return if (word.length >= 2) word else ""
    }

    private fun resetWordTracking() {
        if (romanBuf.isNotEmpty()) finishBangla()
        bnContext = null
        contextWord = null
        currentWord.setLength(0)
        wordIsShortcut = false
        wordStartsBox = false
        shortcutStart = false
        lastCorrection = null
        keepWord = null
        previousWord = null
        autoSpace = false
        lastAnalysis = null
        suggestGen.incrementAndGet()
        hideSuggestions()
    }

    // ---------------------------------------------------------------- phonetic Bangla

    /** Letters turn into Bangla here: Bangla mode is on and the field takes words. */
    private fun banglaTyping(): Boolean = bangla && (promptMode || fieldAllowsWords)

    private fun ensurePhonetic(): BanglaPhonetic =
        phonetic ?: BanglaPhonetic(this).also {
            it.setPicks(Prefs.banglaPicks(this))
            phonetic = it
        }

    /** The globe in the bottom bar is orange while a language other than English is on. */
    private fun tintGlobe() {
        if (!::btnKbTranslate.isInitialized) return
        val p = palette
        btnKbTranslate.setColorFilter(if (lang != KeyboardLanguage.ENGLISH) p.brandStart else p.kbKeyText)
        btnKbTranslate.contentDescription = "Switch to " + languageAfter(lang).label
    }

    private fun languageAfter(current: KeyboardLanguage): KeyboardLanguage {
        val i = languageCycle.indexOf(current)
        return languageCycle[(i + 1) % languageCycle.size]
    }

    /** Tapping the globe: the next language that is on (English, Bangla, German...). */
    private fun nextLanguage() {
        resetWordTracking()
        lang = languageAfter(lang)
        Prefs.setCurrentLanguage(this, lang)
        if (bangla) ensurePhonetic()
        tintGlobe()
        if (shift != Shift.LOCKED) setShift(Shift.OFF)
        updateAutoShift()
        buildKeys()
        if (bangla && !promptMode && !fieldAllowsWords) setStatus("Bangla works in text fields; this one stays English")
    }

    /** A letter typed in Bangla mode: add it to the word and show the word in Bangla. */
    private fun typeBangla(letter: String) {
        lastKeyWasSpace = false
        if (romanBuf.isEmpty()) {
            if (currentWord.isNotEmpty()) resetWordTracking()
            autoSpace = false
            lastCorrection = null
            previousWord = null
            bnContext = null
        }
        romanBuf.append(letter)
        updateBangla()
    }

    private fun updateBangla() {
        val engine = ensurePhonetic()
        val roman = romanBuf.toString()
        bnCands = engine.candidates(roman)
        if (shownBn.isEmpty()) wordStartsBox = boxEmpty && !promptMode
        textEdited()
        showBangla(bnCands.firstOrNull() ?: roman)
        showBanglaSlots()
        // Longer words that start this way ("bhalob" -> ভালোবাসা): slower, so in the background.
        val gen = suggestGen.incrementAndGet()
        runCatching {
            suggestExecutor.execute {
                if (suggestGen.get() != gen) return@execute
                val more = engine.completions(roman)
                if (more.isEmpty()) return@execute
                main.post {
                    if (suggestGen.get() != gen || romanBuf.toString() != roman) return@post
                    bnCands = (bnCands + more).distinct()
                    showBanglaSlots()
                }
            }
        }
    }

    /** Replaces the Bangla word in progress with [text] (composing text, so the app underlines it). */
    private fun showBangla(text: String) {
        if (text == shownBn) return
        if (promptMode) {
            if (promptBuffer.endsWith(shownBn)) promptBuffer.setLength(promptBuffer.length - shownBn.length)
            promptBuffer.append(text)
            showPromptBar()
        } else {
            val ic = currentInputConnection ?: return
            if (selStart != selEnd) expectedCursor = -1 else noteEdit(text.length - shownBn.length)
            ic.setComposingText(text, 1)
        }
        shownBn = text
    }

    /** As typed (English) | what space puts in | another Bangla spelling. */
    private fun showBanglaSlots() {
        if (!suggestionsOn || romanBuf.isEmpty()) return
        val roman = romanBuf.toString()
        val best = shownBn
        val items = mutableListOf<Pair<String, () -> Unit>>(
            roman to { pickBangla(roman) },
            best to { pickBangla(best) },
        )
        bnCands.firstOrNull { it != best && it != roman }?.let { w -> items += w to { pickBangla(w) } }
        showWordSlots(items, highlightFirst = false, highlight = best)
    }

    /** A tapped Bangla suggestion (or the English letters as typed): put it in with a space. */
    private fun pickBangla(word: String) {
        if (romanBuf.isEmpty()) return
        val w = finishBangla(word, " ") ?: return
        lastKeyWasSpace = true
        autoSpace = true
        bnContext = w
        showBanglaPredictions()
    }

    /**
     * Ends the Bangla word in progress with [choice] (default: the word shown) and then [sep].
     * Returns the word put in, or null if no word was in progress.
     */
    private fun finishBangla(choice: String? = null, sep: String = ""): String? {
        if (romanBuf.isEmpty()) return null
        val roman = romanBuf.toString()
        val word = choice ?: shownBn
        val wasFirst = bnCands.firstOrNull()
        showBangla(word)
        romanBuf.setLength(0)
        shownBn = ""
        bnCands = emptyList()
        if (!promptMode) currentInputConnection?.finishComposingText()
        // A different spelling picked on purpose comes first for these letters next time.
        if (choice != null && choice != roman && choice != wasFirst && !noLearning && !isPasswordField) {
            Prefs.setBanglaPick(this, roman, choice)
            phonetic?.setPicks(Prefs.banglaPicks(this))
        }
        if (wordStartsBox && word != roman) countStarter(word)
        wordStartsBox = false
        if (sep.isNotEmpty()) rawCommit(sep)
        return word
    }

    /** Next-word guesses after the Bangla word [bnContext]. */
    private fun showBanglaPredictions() {
        val prev = bnContext
        val engine = phonetic
        if (prev == null || engine == null || !suggestionsOn || !nextWordOn || !banglaTyping()) return hideSuggestions()
        val guesses = engine.predict(prev)
        if (guesses.isEmpty()) return hideSuggestions()
        showWordSlots(guesses.map { w -> w to { pickBanglaPrediction(w) } }, highlightFirst = false)
    }

    private fun pickBanglaPrediction(word: String) {
        if (romanBuf.isNotEmpty()) return
        val starts = boxEmpty && !promptMode
        rawCommit("$word ")
        if (starts) countStarter(word)
        lastKeyWasSpace = true
        autoSpace = true
        bnContext = word
        showBanglaPredictions()
    }

    private fun learnWord(word: String) {
        if (noLearning || isPasswordField || word.isBlank()) return
        Prefs.addLearnedWord(this, word)
        Prefs.learnedWords(this).let { learned -> engines.values.forEach { it.setLearned(learned) } }
    }

    /** Works out suggestions for the current word on a background thread, then shows them. */
    private fun refreshSuggestions() {
        val typed = currentWord.toString()
        val engine = words
        val prev = contextWord
        val gen = suggestGen.incrementAndGet()
        if (wordIsShortcut && typed.isNotEmpty()) {
            val matches = snippets.entries.filter { it.key.startsWith(typed.lowercase()) }.take(3)
            if (matches.isNotEmpty()) return showShortcutSuggestions(typed, matches)
        }
        if (typed.isEmpty() || engine == null || !wordFeaturesActive()) {
            if (typed.isEmpty() && prev != null) showPredictions() else hideSuggestions()
            return
        }
        runCatching {
            suggestExecutor.execute {
                if (suggestGen.get() != gen) return@execute // already typed more
                val found = engine.analyze(typed, deep = true, prev = prev)
                main.post {
                    if (suggestGen.get() != gen) return@post
                    val result = if (typed == keepWord) WordEngine.Result(typed, found.suggestions, null) else found
                    lastAnalysis = result
                    if (suggestionsOn) showSuggestions(result)
                }
            }
        }
    }

    private fun showSuggestions(r: WordEngine.Result) {
        // The word as typed (in quotes when space will change it) | best | next
        val typedLabel = if (r.autocorrect != null) "\u201C${r.typed}\u201D" else r.typed
        val items = mutableListOf<Pair<String, () -> Unit>>(typedLabel to { pickSuggestion(r.typed, keepTyped = true) })
        r.suggestions.take(2).forEach { w -> items += w to { pickSuggestion(w, keepTyped = false) } }
        showWordSlots(items, highlightFirst = false, highlight = r.autocorrect?.takeIf { it == r.suggestions.firstOrNull() })
    }

    /**
     * Three word slots in the dedicated suggestion strip (Row 2, always shown alongside Row 1's AI
     * bar). [highlight] or, with [highlightFirst], the first word is shown in orange as the one
     * space will use.
     */
    private fun showWordSlots(items: List<Pair<String, () -> Unit>>, highlightFirst: Boolean, highlight: String? = null) {
        if (!::suggestionStrip.isInitialized) return
        if (aiReviewOpen()) return hideSuggestions() // tapping a word would change text under the card
        if (proof != null && !promptMode) return hideSuggestions() // the fixes stay until the user types or closes them
        if (statusMessage != null && !statusSticky) {
            main.removeCallbacks(clearStatusRunnable)
            statusMessage = null
        }
        val strip = suggestionStrip
        val p = palette
        strip.removeAllViews()
        fun slot(label: String, primary: Boolean, onClick: (() -> Unit)?) {
            if (strip.childCount > 0) strip.addView(toolbarDivider(p))
            strip.addView(TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(if (primary) p.brandStart else p.kbKeyText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * labelScale.coerceAtMost(1.3f))
                typeface = if (primary) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setPadding(dp(6), 0, dp(6), 0)
                if (onClick != null) {
                    background = ThemePalette.selectableRounded(
                        this@QuickTypeKeyboardService,
                        fill = if (primary) p.brandSoft else android.graphics.Color.TRANSPARENT,
                        pressedFill = p.kbKeyPressed,
                        radiusDp = 10f,
                    )
                    setOnClickListener {
                        performKeyHaptic(it)
                        click(KeyKind.STANDARD)
                        onClick()
                    }
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    setMargins(dp(3), dp(1), dp(3), dp(1))
                }
            })
        }
        items.take(3).forEachIndexed { i, (label, onClick) ->
            slot(label, (highlightFirst && i == 0) || (highlight != null && label == highlight), onClick)
        }
        repeat(3 - minOf(3, items.size)) { slot("", false, null) }

        stripHasWordContent = true
        strip.visibility = View.VISIBLE
    }

    /** While typing ";ma": the matching shortcuts, tap one to put its text in. */
    private fun showShortcutSuggestions(typed: String, matches: List<Map.Entry<String, String>>) {
        if (!::suggestionStrip.isInitialized) return
        if (aiReviewOpen()) return hideSuggestions() // tapping a word would change text under the card
        if (proof != null && !promptMode) return hideSuggestions() // the fixes stay until the user types or closes them
        if (statusMessage != null && !statusSticky) {
            main.removeCallbacks(clearStatusRunnable)
            statusMessage = null
        }
        val p = palette
        suggestionStrip.removeAllViews()
        matches.forEachIndexed { i, (key, text) ->
            if (i > 0) suggestionStrip.addView(toolbarDivider(p))
            suggestionStrip.addView(TextView(this).apply {
                this.text = ";$key · ${text.replace('\n', ' ')}"
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(p.brandStart)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f * labelScale.coerceAtMost(1.3f))
                setPadding(dp(6), 0, dp(6), 0)
                background = ThemePalette.selectableRounded(
                    this@QuickTypeKeyboardService, fill = p.brandSoft, pressedFill = p.kbKeyPressed, radiusDp = 10f,
                )
                setOnClickListener {
                    performKeyHaptic(it)
                    click(KeyKind.STANDARD)
                    resetWordTracking()
                    if (replaceBeforeCursor(";$typed", "$text ")) {
                        lastKeyWasSpace = true
                        autoSpace = true
                    }
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    setMargins(dp(3), dp(1), dp(3), dp(1))
                }
            })
        }
        stripHasWordContent = true
        suggestionStrip.visibility = View.VISIBLE
    }

    private fun hideSuggestions() {
        stripHasWordContent = false
        refreshIdleStrip()
    }

    private fun suggestionsRowWanted(): Boolean = fieldAllowsWords && (suggestionsOn || nextWordOn)

    private fun freshClipText(): String? {
        if (!Prefs.clipboardHistoryEnabled(this) || isPasswordField) return null
        val text = recentClipText ?: return null
        if (text == dismissedClipText) return null
        if (SystemClock.elapsedRealtime() - recentClipAt > RECENT_CLIP_MS) return null
        if (looksLikeSecret(text)) return null
        return text
    }

    /**
     * True for copied text that is probably a password or key: one word with no spaces that
     * mixes at least three of lowercase, uppercase, digits and symbols ("Xk9#pQ2m", API keys).
     * Older Android versions don't mark copied passwords as sensitive, so check the text itself.
     * Links, emails and plain number codes (one-time codes) are still offered.
     */
    private fun looksLikeSecret(text: String): Boolean {
        val t = text.trim()
        if (t.length < 8 || t.any { it.isWhitespace() }) return false
        if (t.startsWith("http://") || t.startsWith("https://") || t.startsWith("www.")) return false
        if (Regex("^[^@\\s]+@[^@\\s]+\\.[a-zA-Z]{2,}$").matches(t)) return false
        val kinds = listOf(
            t.any { it.isLowerCase() },
            t.any { it.isUpperCase() },
            t.any { it.isDigit() },
            t.any { !it.isLetterOrDigit() },
        ).count { it }
        return kinds >= 3 || (t.length >= 20 && kinds >= 2)
    }

    /**
     * Renders Row 2 when no word/prediction/shortcut slots are showing:
     * 1. Active transient status message (auto-clears when not busy),
     * 2. Recent clipboard smart-paste (+ one-tap Reply for message-like text),
     * 3. Words to start with, while the text box is empty,
     * 4. Clean fixed-height quiet space (so keys never jump) or GONE when suggestions are off.
     */
    private fun refreshIdleStrip() {
        if (!::suggestionStrip.isInitialized) return
        val strip = suggestionStrip
        val p = palette

        val msg = statusMessage
        if (msg != null) {
            stripHasWordContent = false
            strip.removeAllViews()
            strip.addView(TextView(this).apply {
                text = msg
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(if (statusSticky) p.brandStart else p.kbMutedText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = if (statusSticky) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
                setPadding(dp(8), 0, dp(8), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT,
                )
            })
            strip.visibility = View.VISIBLE
            return
        }

        if (stripHasWordContent) return

        if (!aiReviewOpen() && !promptMode) {
            proof?.let { return showProofStrip(it) }
            if (deleteUndo != null) return showChipRow(listOf(stripChip("Undo delete", accent = true) { undoDelete() }))
            val offer = loginOffer
            if (offer != null && SystemClock.elapsedRealtime() - offer.at >= OFFER_MS) loginOffer = null
            // In a password box (Confirm password, say) the fill / strong password chips come first;
            // the offer shows in the next box or the next time the keyboard opens.
            if (offer != null && loginOffer != null && !isPasswordField) return showLoginOffer(offer)
            if (isPasswordField) return showPasswordStrip()
            if (isEmailField) return showEmailStrip()
            if (isLoginNameField) return showLoginNameStrip()
        }

        val clip = if (aiReviewOpen()) null else freshClipText()
        if (clip != null && clip == ideasFor) {
            showReplyIdeas(clip)
            return
        }
        if (clip != null) {
            strip.removeAllViews()
            val singleLine = clip.replace('\n', ' ').trim()
            val canQuickReply = singleLine.length >= 8 && singleLine.any { it.isLetter() } && singleLine.contains(' ')
            strip.addView(TextView(this).apply {
                text = "📋 $singleLine"
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(p.kbKeyText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(dp(10), 0, dp(10), 0)
                background = ThemePalette.selectableRounded(
                    this@QuickTypeKeyboardService, fill = p.pillBg, pressedFill = p.kbKeyPressed, radiusDp = 12f,
                )
                layoutParams = LinearLayout.LayoutParams(0, dp(26), 1f)
                setOnClickListener {
                    performKeyHaptic(it)
                    click(KeyKind.STANDARD)
                    dismissedClipText = clip
                    commit(clip)
                    refreshIdleStrip()
                }
            })
            if (canQuickReply) {
                strip.addView(TextView(this).apply {
                    text = "Ideas"
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setTextColor(p.brandStart)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(10), 0, dp(10), 0)
                    contentDescription = "Suggest short replies"
                    background = ThemePalette.selectableRounded(
                        this@QuickTypeKeyboardService, fill = p.brandSoft, pressedFill = p.kbKeyPressed, radiusDp = 12f,
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, dp(26),
                    ).apply { marginStart = dp(6) }
                    setOnClickListener {
                        performKeyHaptic(it)
                        fetchReplyIdeas(clip)
                    }
                })
                strip.addView(TextView(this).apply {
                    text = "✨ Reply"
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setTextColor(p.brandStart)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(10), 0, dp(10), 0)
                    background = ThemePalette.selectableRounded(
                        this@QuickTypeKeyboardService, fill = p.brandSoft, pressedFill = p.kbKeyPressed, radiusDp = 12f,
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, dp(26),
                    ).apply { marginStart = dp(6) }
                    setOnClickListener {
                        performKeyHaptic(it)
                        dismissedClipText = clip
                        refreshIdleStrip()
                        replyToClipboard(message = clip)
                    }
                })
            }
            strip.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(p.kbMutedText)
                contentDescription = "Dismiss clipboard suggestion"
                setPadding(dp(6), dp(6), dp(6), dp(6))
                background = ThemePalette.softCircle(android.graphics.Color.TRANSPARENT, p.kbKeyPressed)
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginStart = dp(4) }
                setOnClickListener {
                    performKeyHaptic(it)
                    dismissedClipText = clip
                    refreshIdleStrip()
                }
            })
            strip.visibility = View.VISIBLE
            return
        }

        if (startersWanted()) {
            showWordSlots(
                starterWords().map { w -> w to { if (banglaTyping()) pickBanglaPrediction(w) else pickPrediction(w) } },
                highlightFirst = false,
            )
            stripHasWordContent = false // still idle: a copied text or login offer may take its place
            return
        }

        strip.removeAllViews()
        strip.visibility = if (suggestionsRowWanted()) View.VISIBLE else View.GONE
    }

    /** Asks the AI for 2-3 short replies to [clip]; they show in the suggestion row when they arrive. */
    private fun fetchReplyIdeas(clip: String) {
        if (isPasswordField) return setStatus("AI is off in password fields")
        val req = aiRequest() ?: return setStatus("Add your API key in the QuickType app first")
        val gen = ++ideasGen
        ideasFor = clip
        ideas = null
        refreshIdleStrip()
        Thread {
            val result = runCatching { AiClient.replyIdeas(req, clip) }
            main.post {
                if (gen != ideasGen) return@post // dismissed, or asked again
                result.onSuccess { list ->
                    if (list.isEmpty()) {
                        ideasFor = null
                        setStatus("The AI returned no ideas")
                    } else {
                        ideas = list
                        refreshIdleStrip()
                    }
                }.onFailure { e ->
                    ideasFor = null
                    setStatus("Error: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }.start()
    }

    /** Row 2 with reply ideas for [clip] (or "Thinking…" while they load), plus a close button. */
    private fun showReplyIdeas(clip: String) {
        val strip = suggestionStrip
        val p = palette
        strip.removeAllViews()
        val list = ideas
        if (list == null) {
            strip.addView(TextView(this).apply {
                text = "Thinking of replies…"
                gravity = Gravity.CENTER
                maxLines = 1
                setTextColor(p.kbMutedText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            })
        } else {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            list.forEachIndexed { i, idea ->
                row.addView(TextView(this).apply {
                    text = idea
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setTextColor(p.kbKeyText)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setPadding(dp(12), 0, dp(12), 0)
                    background = ThemePalette.selectableRounded(
                        this@QuickTypeKeyboardService, fill = p.pillBg, pressedFill = p.kbKeyPressed, radiusDp = 12f,
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, dp(26),
                    ).apply { if (i > 0) marginStart = dp(6) }
                    setOnClickListener {
                        performKeyHaptic(it)
                        click(KeyKind.STANDARD)
                        insertReplyIdea(clip, idea)
                    }
                })
            }
            strip.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(row)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            })
        }
        strip.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(p.kbMutedText)
            contentDescription = "Dismiss reply ideas"
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = ThemePalette.softCircle(android.graphics.Color.TRANSPARENT, p.kbKeyPressed)
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginStart = dp(4) }
            setOnClickListener {
                performKeyHaptic(it)
                ideasGen++
                ideasFor = null
                dismissedClipText = clip
                refreshIdleStrip()
            }
        })
        strip.visibility = View.VISIBLE
    }

    /** Puts a tapped reply idea in at the cursor (Undo takes it out again). */
    private fun insertReplyIdea(clip: String, idea: String) {
        ideasFor = null
        dismissedClipText = clip
        if (romanBuf.isNotEmpty()) finishBangla()
        if (currentWord.isNotEmpty()) noteWordKept(currentWord.toString())
        resetWordTracking()
        val before = currentInputConnection?.getTextBeforeCursor(1, 0)
        val gap = if (!before.isNullOrEmpty() && !before[0].isWhitespace()) " " else ""
        val inserted = "$gap$idea"
        refreshSelection()
        if (selStart >= 0) {
            val at = minOf(selStart, selEnd)
            replaceRange(at, maxOf(selStart, selEnd), inserted)
            lastOriginal = ""
            lastResult = Span(fieldKey(), at, inserted)
            buildToolbar()
        } else {
            commit(inserted)
        }
        Prefs.recordRewrite(this, "Reply idea", clip, idea)
        refreshIdleStrip()
    }

    /** A tapped suggestion replaces the word being typed and adds a space. */
    private fun pickSuggestion(word: String, keepTyped: Boolean) {
        val typed = currentWord.toString()
        if (typed.isEmpty()) return
        val wouldChange = lastAnalysis?.takeIf { it.typed == typed }?.autocorrect != null
        resetWordTracking()
        if (keepTyped) {
            if (wouldChange || words?.isKnown(typed) == false) learnWord(typed)
            rawCommit(" ")
        } else if (!replaceBeforeCursor(typed, "$word ")) {
            return
        }
        lastKeyWasSpace = true
        autoSpace = true
        contextWord = if (keepTyped) typed else word
        showPredictions()
    }

    /** Length (in UTF-16 units) of the last user-visible character of [text]. */
    private fun lastCharLength(text: CharSequence): Int {
        val n = text.length
        if (n == 0) return 0
        val last = text[n - 1]
        // Plain letters, digits and punctuation: the common, fast case.
        if (!Character.isSurrogate(last) && last != '\uFE0F' && last != '\u20E3' && last != '\u200D') return 1
        val it = android.icu.text.BreakIterator.getCharacterInstance()
        it.setText(text.toString())
        val start = it.preceding(n)
        return if (start == android.icu.text.BreakIterator.DONE) 1 else n - start
    }

    private fun enter() {
        lastKeyWasSpace = false
        if (currentWord.isNotEmpty()) {
            if (currentWord.toString() == keepWord) learnWord(currentWord.toString()) else noteWordKept(currentWord.toString())
            if (wordStartsBox) countStarter(currentWord.toString())
        }
        resetWordTracking() // no autocorrect on Enter: it often sends the message straight away
        if (promptMode) return submitPrompt()
        if (isLoginNameField || isPasswordField) captureNow() // Enter often submits the sign-in
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            expectedCursor = -1
            ic.performEditorAction(action)
        } else {
            noteEdit(1)
            ic.commitText("\n", 1)
        }
    }

    // ---------------------------------------------------------------- AI & inline response card

    /**
     * Rewrite with a toolbar style. If text was typed in the "Type here…" bar, that text is
     * rewritten and the result goes in at the cursor; otherwise the selection or whole field is.
     */
    private fun rewrite(
        style: RewriteStyle?, fromBar: String? = null, language: Pair<String, String>? = null,
        custom: CustomPrompt? = null,
    ) {
        if (busy) return
        if (style == RewriteStyle.TRANSLATE && language == null) return showLanguagePicker(true)
        val barText = fromBar ?: promptBuffer.toString().trim().takeIf { promptMode && it.isNotEmpty() }
        exitPromptMode()
        if (isPasswordField) return setStatus("AI is off in password fields")

        val provider = Prefs.provider(this)
        val apiKey = Prefs.apiKey(this, provider)
        if (apiKey.isBlank()) return setStatus("Add your API key in the QuickType app first")

        val source: Span
        if (barText != null) {
            refreshSelection()
            if (selStart < 0) return setStatus("Couldn't read this text field")
            source = selectedSpan() ?: Span(fieldKey(), minOf(selStart, selEnd), "") // replace selection, or insert at cursor
        } else {
            source = selectedSpan() ?: wholeFieldSpan()
                ?: return setStatus("Couldn't read the text in this field")
            if (source.text.isBlank()) return setStatus("Type something first")
        }
        val input = barText ?: source.text
        val target = language?.second ?: "English"
        val langCode = language?.first?.let { lbl -> LIVE_LANGUAGES.firstOrNull { it.label == lbl }?.code }
        runAi(
            working = if (style == RewriteStyle.TONE) "Checking the tone…" else "Rewriting…",
            make = { out -> PendingRewrite(style, null, source, out, barText, language?.first, langCode, custom) },
        ) { req ->
            if (style == RewriteStyle.TONE) AiClient.toneCheck(req, input)
            else AiClient.rewrite(req, style, input, target, custom?.instruction)
        }
    }

    /** Bumped to cancel the AI call in flight (panel closed, field left, a new call started). */
    private var aiGen = 0

    /**
     * What the AI should know about where the text goes, built fresh for every call.
     * When [forTranslation] is true, succeeds as long as the effective translation provider has a key.
     */
    private fun aiRequest(onPartial: ((String) -> Unit)? = null, forTranslation: Boolean = false): AiClient.Request? {
        val provider = Prefs.provider(this)
        val translateProv = Prefs.translateProvider(this)
        val effectiveProv = if (forTranslation && translateProv != null) translateProv else provider
        val effectiveKey = Prefs.apiKey(this, effectiveProv)
        if (effectiveKey.isBlank()) return null
        val app = if (Prefs.appAwareTone(this)) AppKind.of(currentInputEditorInfo?.packageName) else null
        val tp = translateProv ?: provider
        // Each provider only ever gets its own key (blank if unset: then only translation works).
        val mainKey = Prefs.apiKey(this, provider)
        return AiClient.Request(
            provider, mainKey, Prefs.model(this, provider), Prefs.role(this), app, onPartial,
            translation = AiClient.Target(
                tp, Prefs.apiKey(this, tp), Prefs.translateModel(this, tp).ifBlank { Prefs.model(this, tp) },
            ),
            script = Prefs.aiBanglaScript(this),
        )
    }

    /**
     * Runs [call] in the background. The answer streams into the review panel as it arrives
     * and is shown, ready to insert, when it is complete.
     */
    private fun runAi(
        working: String,
        make: (String) -> PendingRewrite,
        forTranslation: Boolean = false,
        call: (AiClient.Request) -> String,
    ) {
        val gen = ++aiGen
        val field = fieldKey()
        val req = aiRequest(
            onPartial = { partial -> main.post { if (gen == aiGen && busy) showStreaming(make(partial)) } },
            forTranslation = forTranslation,
        ) ?: return setStatus("Add your API key in the QuickType app first")
        setBusy(true)
        setStatus(working)
        Thread {
            val result = runCatching { call(req) }
            main.post {
                if (gen != aiGen) return@post // cancelled
                setBusy(false)
                result.onSuccess { out ->
                    when {
                        out.isBlank() -> failAi("The AI returned nothing")
                        field != fieldKey() -> failAi("You left the text field - result discarded")
                        else -> showAiResponsePanel(make(out))
                    }
                }.onFailure { e -> failAi("Error: ${e.message ?: e.javaClass.simpleName}") }
            }
        }.start()
    }

    private fun failAi(message: String) {
        dismissAiPanel()
        setStatus(message)
    }

    /** Copied a message? Writes a reply to it; text typed in the prompt bar says what to answer. */
    private fun replyToClipboard(message: String? = null, guideText: String? = null) {
        if (busy) return
        val guide = guideText ?: promptBuffer.toString().trim().takeIf { promptMode }.orEmpty()
        exitPromptMode()
        if (isPasswordField) return setStatus("AI is off in password fields")
        val msg = (message ?: recentCopiedText())?.trim()
        if (msg.isNullOrEmpty()) return setStatus("Copy the message you want to answer, then tap Reply")
        // The reply replaces the selection, or whatever is in the box (a draft is improved into it).
        val source = selectedSpan() ?: wholeFieldSpan() ?: return setStatus("Couldn't read this text field")
        // Copied their own text from this box: that's not a message to answer.
        if (source.text.isNotBlank() && msg == source.text.trim()) {
            return setStatus("That's your own text - copy the message you're answering")
        }
        runAi(
            working = "Writing a reply…",
            make = { out -> PendingRewrite(RewriteStyle.REPLY, guide, source, out, replyTo = msg) },
        ) { req -> AiClient.reply(req, msg, guide, source.text) }
    }

    /**
     * Text copied in the last [REPLY_CLIP_MS], or null. Older copies (and the saved clipboard
     * history) are left out: answering something copied long ago, often in another language,
     * made Reply look like it translated the user's text.
     */
    private fun recentCopiedText(): String? {
        val clip = runCatching { clipboard?.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount == 0) return null
        val age = System.currentTimeMillis() - (clip.description?.timestamp ?: 0L)
        if (age !in 0..REPLY_CLIP_MS) return null
        return clip.getItemAt(0)?.coerceToText(this)?.toString()?.takeIf { it.isNotBlank() }
    }

    // ---------------------------------------------------------------- emoji / clipboard / stickers

    private val mediaHostCallbacks = object : MediaPanel.Host {
        override val palette: AppPalette get() = this@QuickTypeKeyboardService.palette
        override fun typeText(text: String) = commit(text)
        override fun backspace() {
            click(KeyKind.DELETE)
            this@QuickTypeKeyboardService.backspace()
        }
        override fun backspaceWord() {
            click(KeyKind.DELETE)
            this@QuickTypeKeyboardService.backspaceWord()
        }
        override fun holdDeleteStarted() = this@QuickTypeKeyboardService.holdDeleteStarted()
        override fun holdDeleteEnded() = this@QuickTypeKeyboardService.holdDeleteEnded()
        override fun closePanel() = hideMediaPanel()
        override fun replyTo(text: String) {
            hideMediaPanel()
            replyToClipboard(message = text)
        }
        override fun sendSticker(file: java.io.File) = this@QuickTypeKeyboardService.sendSticker(file)
        override fun addStickers() {
            hideMediaPanel()
            startActivity(
                Intent(this@QuickTypeKeyboardService, SettingsActivity::class.java)
                    .putExtra(SettingsActivity.EXTRA_ADD_STICKERS, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
        }
        override fun tapFeedback(view: View) {
            performKeyHaptic(view)
            click(KeyKind.STANDARD)
        }
    }

    private fun showMediaPanel() {
        if (!::mediaHost.isInitialized) return
        dismissAiPanel()
        if (listening) cancelVoice()
        val panel = mediaPanel ?: MediaPanel(this, mediaHostCallbacks).also {
            mediaPanel = it
            mediaHost.addView(it, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            ))
        }
        keysContainer.cancelAll()
        // Exactly the height of the letter keys, so the keyboard doesn't jump in size.
        val keysHeight = (keysContainer.parent as View).height
        if (keysHeight > 0) {
            mediaHost.layoutParams = mediaHost.layoutParams.apply { height = keysHeight }
        }
        removeVaultPanel()
        panel.visibility = View.VISIBLE
        panel.show()
        mediaHost.visibility = View.VISIBLE
    }

    private fun hideMediaPanel() {
        if (!::mediaHost.isInitialized || mediaHost.visibility != View.VISIBLE) return
        mediaHost.visibility = View.GONE
        removeVaultPanel()
        mediaPanel?.onHidden()
    }

    /** Saves copied text to the clipboard history (only on this phone, and never secrets). */
    private fun recordClip() {
        if (!Prefs.clipboardHistoryEnabled(this) || isPasswordField) return
        val clip = runCatching { clipboard?.primaryClip }.getOrNull() ?: return
        val extras = clip.description?.extras
        // Password managers mark what they copy as sensitive (Android 13+ key; checked by name).
        if (extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        Prefs.addClipboardItem(this, text)
        recentClipText = text
        recentClipAt = SystemClock.elapsedRealtime()
        dismissedClipText = null
        mediaPanel?.onClipboardChanged()
        if (!stripHasWordContent && statusMessage == null) refreshIdleStrip()
    }

    /** Picks up a clip copied right before the keyboard opened (within [RECENT_CLIP_MS]). */
    private fun checkFreshClipboard() {
        if (!Prefs.clipboardHistoryEnabled(this) || isPasswordField) return
        val clip = runCatching { clipboard?.primaryClip }.getOrNull() ?: return
        val desc = clip.description ?: return
        if (desc.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return
        if (clip.itemCount == 0) return
        val age = System.currentTimeMillis() - desc.timestamp
        if (age !in 0..RECENT_CLIP_MS) return
        val text = clip.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty()
        if (text.isNotEmpty() && text != dismissedClipText) {
            recentClipText = text
            recentClipAt = SystemClock.elapsedRealtime() - age
        }
    }

    /** Sends a saved sticker / GIF into the app, if the app accepts images here. */
    private fun sendSticker(file: java.io.File) {
        exitPromptMode()
        resetWordTracking()
        expectedCursor = -1
        val info = currentInputEditorInfo ?: return
        val accepted = info.contentMimeTypes.orEmpty()
        fun accepts(mime: String) = accepted.any { ClipDescription.compareMimeTypes(mime, it) }
        val mime = StickerStore.mimeOf(file) ?: return
        android.util.Log.i(StickerProvider.TAG, "send ${file.name} ($mime, ${file.length()} bytes) to ${info.packageName} accepts=${accepted.joinToString()}")
        if (accepted.isEmpty()) return setStatus("This app doesn't accept stickers or GIFs here")
        Thread {
            var send: java.io.File? = file
            var sendMime = mime
            var flattened = false
            if (mime == "image/webp" && accepts(StickerStore.WA_STICKER_MIME)) {
                // WhatsApp's own sticker type: it shows the sticker (animated ones move) instead of a photo.
                sendMime = StickerStore.WA_STICKER_MIME
            } else if (!accepts(mime)) {
                // A WebP or JPEG can still go as PNG, but only its first frame; a GIF can't.
                if (mime != "image/gif" && accepts("image/png")) {
                    flattened = StickerStore.isAnimated(file)
                    send = StickerStore.pngCopy(this, file)
                    sendMime = "image/png"
                } else {
                    send = null
                }
            }
            main.post {
                if (send == null) {
                    android.util.Log.i(StickerProvider.TAG, "not sent: app doesn't take $mime")
                    setStatus(if (mime == "image/gif") "This app doesn't accept GIFs here" else "This app doesn't accept this sticker type")
                    return@post
                }
                val ic = currentInputConnection ?: run {
                    android.util.Log.w(StickerProvider.TAG, "not sent: no input connection")
                    return@post
                }
                val content = InputContentInfo(
                    StickerStore.uriFor(this, send),
                    ClipDescription(send.name, arrayOf(sendMime)),
                    null,
                )
                val ok = runCatching {
                    ic.commitContent(content, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
                }.onFailure { android.util.Log.w(StickerProvider.TAG, "commitContent threw", it) }.getOrDefault(false)
                android.util.Log.i(StickerProvider.TAG, "commitContent ${send.name} as $sendMime -> ${if (ok) "accepted" else "REJECTED"}")
                if (ok) Prefs.recordStickerUse(this, file.name)
                setStatus(when {
                    !ok -> "Couldn't send it here"
                    flattened -> "This app only takes still images, so it was sent without the animation"
                    else -> ""
                })
            }
        }.start()
    }

    // ---------------------------------------------------------------- "Ask AI" prompt bar

    private fun enterPromptMode() {
        if (isPasswordField) return setStatus("AI is off in password fields")
        if (busy) return
        dismissAiPanel()
        hideMediaPanel()
        if (listening) cancelVoice()
        promptMode = true
        symbols = false
        buildKeys()
        setShift(if (promptBuffer.isEmpty()) Shift.ON else Shift.OFF)
        showPromptBar()
        refreshStarters() // they belong to the text box, not the prompt
    }

    /** Leave the prompt bar. Keeps the typed prompt (for coming back) unless [clear]. */
    private fun exitPromptMode(clear: Boolean = false) {
        if (clear) promptBuffer.setLength(0)
        if (!promptMode) return
        promptMode = false
        if (!::headerBar.isInitialized) return
        headerBar.background = null
        status.visibility = View.GONE
        btnPromptClose.visibility = View.GONE
        btnPromptSend.visibility = View.GONE
        btnAskAi.visibility = View.VISIBLE
        toolbarScroll.visibility = View.VISIBLE
        btnHeaderMic.visibility = View.VISIBLE
        setShift(Shift.OFF)
        updateAutoShift()
        refreshStarters()
    }

    /** Draws Row 1 as an active prompt input: orange outline, the prompt so far and a cursor. */
    private fun showPromptBar() {
        if (!::headerBar.isInitialized) return
        val p = palette
        headerBar.background = ThemePalette.roundedCard(
            this, fill = p.kbKey, stroke = p.brandStart, radiusDp = 18f, strokeDp = 1.4f,
        )
        btnAskAi.visibility = View.GONE
        toolbarScroll.visibility = View.GONE
        btnHeaderMic.visibility = View.GONE
        status.visibility = View.VISIBLE
        btnPromptClose.visibility = View.VISIBLE
        btnPromptSend.visibility = View.VISIBLE
        if (promptBuffer.isEmpty()) {
            status.ellipsize = android.text.TextUtils.TruncateAt.END
            val hint = "Ask AI… e.g. \"make it polite\""
            status.text = android.text.SpannableString("▍$hint").apply {
                setSpan(android.text.style.ForegroundColorSpan(p.brandStart), 0, 1, 0)
                setSpan(android.text.style.ForegroundColorSpan(p.kbMutedText), 1, length, 0)
            }
        } else {
            status.ellipsize = android.text.TextUtils.TruncateAt.START // long prompts: show the end
            status.text = android.text.SpannableString("$promptBuffer▍").apply {
                setSpan(android.text.style.ForegroundColorSpan(p.kbKeyText), 0, length - 1, 0)
                setSpan(android.text.style.ForegroundColorSpan(p.brandStart), length - 1, length, 0)
            }
        }
    }

    private fun submitPrompt() {
        val prompt = promptBuffer.toString().trim()
        if (prompt.isEmpty()) return showPromptBar()
        exitPromptMode()
        runPrompt(prompt)
    }

    /**
     * Run a typed prompt. With text selected (or anything in the field) the prompt is applied
     * to it; in an empty field the AI writes new text, inserted at the cursor.
     */
    private fun runPrompt(prompt: String) {
        if (busy) return
        if (isPasswordField) return setStatus("AI is off in password fields")
        val provider = Prefs.provider(this)
        val apiKey = Prefs.apiKey(this, provider)
        if (apiKey.isBlank()) return setStatus("Add your API key in the QuickType app first")

        val source = selectedSpan() ?: wholeFieldSpan()?.takeIf { it.text.isNotBlank() }
            ?: run {
                refreshSelection()
                if (selStart < 0) return setStatus("Couldn't read this text field")
                Span(fieldKey(), minOf(selStart, selEnd), "") // empty field: insert new text at the cursor
            }

        runAi(
            working = if (source.text.isEmpty()) "Writing…" else "Applying your prompt…",
            make = { out -> PendingRewrite(null, prompt, source, out) },
        ) { req -> AiClient.prompt(req, prompt, source.text) }
    }

    private fun showAiResponsePanel(pending: PendingRewrite) {
        pendingRewrite = pending
        aiHeader.text = if (pending.insertable) "AI RESPONSE · ${pending.label.uppercase()}" else "TONE CHECK"
        aiText.text = pending.rewritten
        showInsertOrSoften(pending)
        updateAiTranslationControls(pending, streaming = false)
        setPanelButtonsEnabled(true)
        hideMediaPanel()
        aiPanel.visibility = View.VISIBLE
        hideSuggestions() // no word taps while the review card is open
        setStatus(if (pending.insertable) "Review & tap Insert" else "How your message comes across")
        if (pending.isVoiceTranslate && Prefs.liveSpeakAloud(this)) {
            speechAloud?.speak(pending.rewritten, pending.languageCode ?: Prefs.liveLanguage(this))
        }
    }

    /** The answer so far, while it streams in: shown, but not insertable yet. */
    private fun showStreaming(partial: PendingRewrite) {
        pendingRewrite = null
        aiHeader.text = if (partial.insertable) "AI RESPONSE · ${partial.label.uppercase()} · WRITING…" else "TONE CHECK…"
        aiText.text = partial.rewritten
        showInsertOrSoften(partial)
        updateAiTranslationControls(partial, streaming = true)
        setPanelButtonsEnabled(false)
        if (aiPanel.visibility != View.VISIBLE) {
            hideMediaPanel()
            aiPanel.visibility = View.VISIBLE
            hideSuggestions() // no word taps while the review card is open
        }
    }

    /** The main card button: Insert for a rewrite, Soften for a tone check (which has nothing to insert). */
    private fun showInsertOrSoften(pending: PendingRewrite) {
        aiInsertBtn.visibility = View.VISIBLE
        aiInsertText.text = if (pending.insertable) "Insert" else "Soften"
        if (pending.insertable) {
            aiInsertIcon.setImageResource(R.drawable.ic_arrow_up)
            aiInsertIcon.clearColorFilter()
        } else {
            aiInsertIcon.setImageResource(R.drawable.ic_sparkles)
            aiInsertIcon.setColorFilter(getColor(R.color.on_brand)) // orange icon on the orange button
        }
    }

    private fun updateAiTranslationControls(pending: PendingRewrite, streaming: Boolean) {
        if (pending.isTranslatable) {
            val activeCode = pending.languageCode ?: Prefs.liveLanguage(this)
            populateLanguageChips(aiLangChips, activeCode, enabled = !streaming) { picked ->
                switchPendingLanguage(picked)
            }
            aiLangScroll.visibility = View.VISIBLE
            aiSpeakBtn.visibility = View.VISIBLE
            aiSpeakBtn.isEnabled = !streaming
            aiSpeakBtn.alpha = if (streaming) 0.4f else 1f
        } else {
            aiLangScroll.visibility = View.GONE
            aiSpeakBtn.visibility = View.GONE
        }
    }

    private fun speakPendingRewrite() {
        val pending = pendingRewrite ?: return
        val code = pending.languageCode ?: Prefs.liveLanguage(this)
        speechAloud?.speak(pending.rewritten, code)
    }

    /** Switches the target language right on the Review Card and re-translates the same clip/text. */
    private fun switchPendingLanguage(lang: LiveLanguage) {
        val pending = pendingRewrite ?: return
        Prefs.setLiveLanguage(this, lang.code)
        if (pending.languageCode == lang.code) return
        speechAloud?.stop()
        when {
            pending.voiceWav != null -> {
                val wav = pending.voiceWav
                val src = pending.source
                dismissAiPanel()
                translateVoiceWav(wav, lang, src)
            }
            pending.voiceTranscript != null -> {
                val spoken = pending.voiceTranscript
                val src = pending.source
                dismissAiPanel()
                translateVoiceText(spoken, lang, src)
            }
            pending.style == RewriteStyle.TRANSLATE -> {
                dismissAiPanel()
                rewrite(RewriteStyle.TRANSLATE, pending.barText, lang.label to lang.aiName)
            }
        }
    }

    private fun setPanelButtonsEnabled(on: Boolean) {
        listOf(aiInsertBtn, aiRetryBtn).forEach {
            it.isEnabled = on
            it.alpha = if (on) 1f else 0.4f
        }
    }

    /** Closes the review panel and cancels the AI call behind it, if it is still running. */
    private fun dismissAiPanel() {
        speechAloud?.stop()
        pendingRewrite = null
        if (busy) {
            aiGen++
            setBusy(false)
        }
        if (::aiPanel.isInitialized && aiPanel.visibility == View.VISIBLE) {
            aiPanel.visibility = View.GONE
            // Bring back the suggestions that were held back while the card was open.
            if (currentWord.isNotEmpty() || contextWord != null) refreshSuggestions() else refreshStarters()
        }
    }

    /** True while the AI review card is showing. */
    private fun aiReviewOpen(): Boolean = ::aiPanel.isInitialized && aiPanel.visibility == View.VISIBLE

    private fun retryPendingRewrite() {
        val pending = pendingRewrite ?: return
        val lang = liveLanguageByCode(pending.languageCode ?: Prefs.liveLanguage(this))
        dismissAiPanel()
        when {
            pending.voiceWav != null -> translateVoiceWav(pending.voiceWav, lang, pending.source)
            pending.voiceTranscript != null -> translateVoiceText(pending.voiceTranscript, lang, pending.source)
            pending.style == RewriteStyle.REPLY -> replyToClipboard(pending.replyTo, pending.prompt.orEmpty())
            pending.style != null || pending.custom != null -> rewrite(
                pending.style, pending.barText,
                TRANSLATE_LANGUAGES.firstOrNull { it.first == pending.language }
                    ?: pending.language?.let { l -> LIVE_LANGUAGES.firstOrNull { it.label == l }?.let { it.label to it.aiName } },
                pending.custom,
            )
            pending.prompt != null -> runPrompt(pending.prompt)
        }
    }

    private fun insertPendingRewrite() {
        val pending = pendingRewrite ?: return // still writing
        if (!pending.insertable) {
            // Tone check: rewrite the same text so it lands more gently, for review as usual.
            dismissAiPanel()
            return rewrite(null, pending.barText, custom = SOFTEN)
        }
        if (pending.source.field != fieldKey()) {
            dismissAiPanel()
            return setStatus("You left the text field - rewrite discarded")
        }
        if (pending.isVoiceTranslate && pending.source.text.isEmpty()) {
            val before = currentInputConnection?.getTextBeforeCursor(1, 0)
            val gap = if (!before.isNullOrEmpty() && !before[0].isWhitespace()) " " else ""
            val inserted = "$gap${pending.rewritten} "
            refreshSelection()
            val at = if (selStart >= 0) minOf(selStart, selEnd) else -1
            if (at >= 0) {
                replaceRange(at, maxOf(selStart, selEnd), inserted)
                lastOriginal = ""
                lastResult = Span(pending.source.field, at, inserted)
            } else {
                commit(inserted)
                lastOriginal = null
                lastResult = null
            }
            Prefs.recordMicSession(
                this,
                pending.voiceTranscript ?: "Voice to ${pending.language ?: "Translate"}",
                pending.rewritten,
            )
            dismissAiPanel()
            buildToolbar()
            setStatus("Inserted · tap Undo to restore")
            return
        }
        val at = locate(pending.source)
        if (at == null) {
            dismissAiPanel()
            return setStatus("Text changed while rewriting - try again")
        }
        replaceRange(at, at + pending.source.text.length, pending.rewritten)
        lastOriginal = pending.source.text
        lastResult = Span(pending.source.field, at, pending.rewritten)
        if (pending.isVoiceTranslate) {
            Prefs.recordMicSession(
                this,
                pending.voiceTranscript ?: "Voice to ${pending.language ?: "Translate"}",
                pending.rewritten,
            )
        } else {
            Prefs.recordRewrite(this, pending.label, pending.barText ?: pending.source.text, pending.rewritten)
        }
        if (pending.barText != null || pending.style == RewriteStyle.REPLY || pending.prompt != null) {
            promptBuffer.setLength(0) // used; the bar starts empty next time
        }
        dismissAiPanel()
        buildToolbar()
        setStatus("Inserted · tap Undo to restore")
    }

    private fun undo() {
        val original = lastOriginal
        val result = lastResult
        if (original == null || result == null) return setStatus("Nothing to undo")
        if (result.field != fieldKey()) return setStatus("Nothing to undo in this field")
        val at = locate(result) ?: return setStatus("Couldn't find the rewritten text to undo")
        replaceRange(at, at + result.text.length, original)
        lastOriginal = null
        lastResult = null
        buildToolbar()
        setStatus("Restored")
    }

    private fun selectedSpan(): Span? {
        refreshSelection()
        if (selStart < 0 || selStart == selEnd) return null
        val ic = currentInputConnection ?: return null
        val text = ic.getSelectedText(0)?.toString() ?: return null
        if (text.isEmpty()) return null
        return Span(fieldKey(), minOf(selStart, selEnd), text)
    }

    private fun wholeFieldSpan(): Span? {
        val ic = currentInputConnection ?: return null
        if (selStart < 0) return null
        val before = ic.getTextBeforeCursor(MAX_CHARS, 0)?.toString() ?: return null
        val selected = ic.getSelectedText(0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(MAX_CHARS, 0)?.toString().orEmpty()
        return Span(fieldKey(), minOf(selStart, selEnd) - before.length, before + selected + after)
    }

    private fun locate(span: Span): Int? {
        refreshSelection()
        if (readRange(span.start, span.end) == span.text) return span.start
        val window = wholeFieldSpan() ?: return null
        val first = window.text.indexOf(span.text)
        if (first < 0 || window.text.indexOf(span.text, first + 1) >= 0) return null
        return window.start + first
    }

    private fun readRange(start: Int, end: Int): String? {
        val ic = currentInputConnection ?: return null
        if (start < 0 || selStart < 0) return null
        val curStart = minOf(selStart, selEnd)
        val curEnd = maxOf(selStart, selEnd)
        val before = ic.getTextBeforeCursor(maxOf(0, curStart - start), 0)?.toString() ?: return null
        val selected = if (curStart == curEnd) "" else ic.getSelectedText(0)?.toString() ?: return null
        val after = ic.getTextAfterCursor(maxOf(0, end - curEnd), 0)?.toString() ?: return null
        val window = before + selected + after
        val windowStart = curStart - before.length
        val s = start - windowStart
        val e = end - windowStart
        if (s < 0 || e > window.length || s > e) return null
        return window.substring(s, e)
    }

    private fun replaceRange(start: Int, end: Int, text: String) {
        val ic = currentInputConnection ?: return
        resetWordTracking()
        expectedCursor = -1
        ic.beginBatchEdit()
        ic.setSelection(start, end)
        ic.commitText(text, 1)
        ic.endBatchEdit()
    }

    private fun refreshSelection() {
        val ic = currentInputConnection ?: return
        val et = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return
        if (et.selectionStart < 0) return
        selStart = et.startOffset + et.selectionStart
        selEnd = et.startOffset + et.selectionEnd
    }

    private fun fieldKey(): String {
        val info = currentInputEditorInfo ?: return ""
        return "${info.packageName}:${info.fieldId}:${info.fieldName}"
    }

    private fun setBusy(value: Boolean) {
        busy = value
        updateToolbarEnabled()
    }

    private fun setStatus(text: String) {
        main.removeCallbacks(clearStatusRunnable)
        if (text.isBlank()) {
            clearStatus()
            return
        }
        statusMessage = text
        statusSticky = busy
        refreshIdleStrip()
        if (!statusSticky) {
            main.postDelayed(clearStatusRunnable, STATUS_AUTO_CLEAR_MS)
        }
    }

    private fun clearStatus() {
        main.removeCallbacks(clearStatusRunnable)
        val hadStatus = statusMessage != null
        statusMessage = null
        statusSticky = false
        if (!hadStatus) return
        if (currentWord.isNotEmpty() || contextWord != null) {
            refreshSuggestions()
        } else {
            refreshIdleStrip()
        }
    }

    // ---------------------------------------------------------------- voice

    private fun startVoice() {
        if (voiceRecorder != null || liveDictating) return stopLive()
        if (listening) return finishVoice()
        dismissAiPanel()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return setStatus("Allow the microphone in the QuickType app first")
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            return setStatus("No speech recognition on this phone")
        }
        val sr = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also { recognizer = it }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                voiceStatus.text = "Listening…"
                voicePartial.text = "Tap to stop recording"
                voicePulse(open = true)
                unmuteVoiceBeep(BEEP_TAIL_MS)
            }
            override fun onBeginningOfSpeech() {
                voiceStatus.text = "Listening…"
            }
            override fun onRmsChanged(rmsdB: Float) = voiceOrb.setRms(rmsdB)
            override fun onPartialResults(partialResults: Bundle?) {
                val heard = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!heard.isNullOrBlank()) voicePartial.text = heard
            }
            override fun onEndOfSpeech() {
                micClosed()
                showProcessing()
            }
            override fun onResults(results: Bundle?) {
                micClosed()
                unmuteVoiceBeep(BEEP_TAIL_MS)
                val heard = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                hideVoicePanel()
                if (!heard.isNullOrBlank()) {
                    val req = if (Prefs.smartVoice(this@QuickTypeKeyboardService) && !promptMode && !isPasswordField) aiRequest() else null
                    if (req == null) {
                        insertDictation(heard)
                        Prefs.recordMicSession(this@QuickTypeKeyboardService, heard)
                    } else {
                        cleanUpDictation(req, heard)
                    }
                }
            }
            override fun onError(error: Int) {
                micClosed()
                unmuteVoiceBeep(BEEP_TAIL_MS)
                listening = false
                voiceOrb.processing = true
                voiceStatus.text = voiceError(error)
                main.postDelayed(hideVoiceLater, 1400)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        showVoicePanel()
        micOpen = true
        muteVoiceBeep()
        sr.startListening(intent)
    }

    /** True from starting the speech service until the mic closes (for one closing pulse). */
    private var micOpen = false

    /** The mic closed: one pulse, and quiet for the speech service's closing beep. */
    private fun micClosed() {
        if (!micOpen) return
        micOpen = false
        voicePulse(open = false)
        muteVoiceBeep()
    }

    /** Puts dictated text in, with a space before it if it lands right after a word. */
    private fun insertDictation(text: String) {
        val before = if (promptMode) promptBuffer.takeLast(1)
        else currentInputConnection?.getTextBeforeCursor(1, 0)
        val gap = if (!before.isNullOrEmpty() && !before[0].isWhitespace()) " " else ""
        commit("$gap$text ")
    }

    /** Smart voice cleanup: the AI tidies the dictation first; if that fails, it goes in as heard. */
    private fun cleanUpDictation(req: AiClient.Request, heard: String) {
        if (busy) return insertDictation(heard)
        val gen = ++aiGen
        val field = fieldKey()
        setBusy(true)
        setStatus("Cleaning up what you said…")
        Thread {
            val cleaned = runCatching { AiClient.cleanDictation(req, heard) }.getOrNull()?.takeIf { it.isNotBlank() }
            main.post {
                if (gen != aiGen) return@post
                setBusy(false)
                if (field != fieldKey()) return@post setStatus("You left the text field - dictation discarded")
                insertDictation(cleaned ?: heard)
                Prefs.recordMicSession(this@QuickTypeKeyboardService, heard, cleaned.orEmpty())
                setStatus(if (cleaned == null) "Couldn't clean it up - inserted as heard" else "")
            }
        }.start()
    }

    private fun finishVoice() {
        if (!listening) return hideVoicePanel()
        micClosed()
        recognizer?.stopListening()
        showProcessing()
    }

    private fun cancelVoice() {
        liveGen++
        livePendingLang = null
        micClosed() // mutes first, so cancelling can't beep
        voiceRecorder?.let {
            voiceRecorder = null
            it.cancel()
        }
        if (liveDictating) {
            liveDictating = false
            recognizer?.cancel()
        }
        if (listening) recognizer?.cancel()
        // Also after Stop then Cancel, when the mic had already closed: no result will come to unmute.
        if (beepMutedStreams.isNotEmpty()) unmuteVoiceBeep(BEEP_TAIL_MS)
        hideVoicePanel()
    }

    /** Scales the voice orb with keyboard height so the overlay never clips on compact heights. */
    private fun voiceOrbDp(forLiveTranslate: Boolean): Int {
        val base = if (forLiveTranslate) {
            if (showNumberRow) 104 else 86
        } else {
            if (showNumberRow) 128 else 112
        }
        val scaled = (base * heightPercent / 100f).toInt()
        return if (forLiveTranslate) scaled.coerceIn(68, 112) else scaled.coerceIn(88, 132)
    }

    private fun setVoiceOrbSize(dpSize: Int) {
        val px = dp(dpSize)
        val lp = voiceOrb.layoutParams
        if (lp.width != px || lp.height != px) {
            lp.width = px
            lp.height = px
            voiceOrb.layoutParams = lp
        }
    }

    private fun showVoicePanel() {
        listening = true
        main.removeCallbacks(hideVoiceLater)
        setVoiceOrbSize(voiceOrbDp(forLiveTranslate = false))
        voiceStatus.text = "Listening…"
        voicePartial.text = "Tap to stop recording"
        voiceHeader.text = "VOICE INPUT"
        liveAloudBtn.visibility = View.GONE
        voiceLangScroll.visibility = View.GONE
        hideMediaPanel()
        voicePanel.visibility = View.VISIBLE
        voiceOrb.start()
        setStatus("Voice input active")
    }

    private fun showProcessing() {
        voiceOrb.processing = true
        voiceStatus.text = "Processing…"
    }

    private fun hideVoicePanel() {
        listening = false
        liveDictating = false
        if (!::voicePanel.isInitialized) return
        voiceOrb.stop()
        voicePanel.visibility = View.GONE
        voiceLangScroll.visibility = View.GONE
        setStatus("")
    }

    private fun voiceError(code: Int) = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "No connection for voice typing"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow the microphone in the QuickType app"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Voice typing is busy - try again"
        else -> "Voice typing failed (code $code)"
    }

    // ---------------------------------------------------------------- voice translate

    /**
     * Starts Voice Translate using the user's current LLM (or separate Translate provider):
     * - Gemini, OpenAI (GPT), and OpenRouter: records raw 16 kHz mono WAV in memory and sends
     *   the audio directly to the LLM to transcribe & translate (any spoken language / Banglish).
     * - Ollama Cloud, Anthropic, OpenCode: captures speech via Android SpeechRecognizer and
     *   translates with the user's active LLM key.
     * Results stream into the Review Card where the user can Insert, Retry, Speak aloud, or
     * tap another language chip to re-translate the exact same recording.
     */
    private fun startLive() {
        if (voiceRecorder != null || liveDictating) return stopLive()
        if (listening || busy) return
        if (isPasswordField) return setStatus("AI is off in password fields")
        if (promptMode) return setStatus("Voice translate types into the text field - close the prompt bar first")
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return setStatus("Allow the microphone in the QuickType app first")
        }
        val effectiveProv = Prefs.translateProvider(this) ?: Prefs.provider(this)
        if (Prefs.apiKey(this, effectiveProv).isBlank()) {
            return setStatus("Add your ${effectiveProv.label} API key in the QuickType app first")
        }
        val lang = liveLanguageByCode(Prefs.liveLanguage(this))
        dismissAiPanel()
        hideMediaPanel()
        main.removeCallbacks(hideVoiceLater)
        livePendingLang = null
        setVoiceOrbSize(voiceOrbDp(forLiveTranslate = true))
        voiceHeader.text = "VOICE TRANSLATE"
        liveAloudBtn.visibility = View.VISIBLE
        refreshLiveAloudBtn()
        // Picking a language only changes where the recording goes; keep talking, tap the orb when done.
        fun showVoiceChips(code: String) {
            populateLanguageChips(voiceLangChips, code, enabled = true) { picked ->
                Prefs.setLiveLanguage(this, picked.code)
                livePendingLang = picked
                showVoiceChips(picked.code)
                setStatus("Voice translate to ${picked.label}")
            }
        }
        showVoiceChips(lang.code)
        voiceLangScroll.visibility = View.VISIBLE
        voicePanel.visibility = View.VISIBLE
        voiceOrb.start()

        if (effectiveProv.supportsAudioInput) {
            startRawAudioTranslate(lang)
        } else {
            startDictatedTranslate(lang)
        }
    }

    /** Records raw 16 kHz mono WAV in memory and sends it straight to the LLM when stopped. */
    private fun startRawAudioTranslate(initialLang: LiveLanguage) {
        val gen = ++liveGen
        voiceOrb.processing = true
        voiceStatus.text = "Opening mic…"
        voicePartial.text = "Speak any language · tap the orb when done"
        setStatus("Recording voice, translating to ${initialLang.label}")
        val rec = VoiceAudioRecorder(object : VoiceAudioRecorder.Listener {
            override fun onReady() {
                if (gen != liveGen) return
                voicePulse(open = true)
                voiceOrb.processing = false
                voiceStatus.text = "Recording · 0:00"
                voicePartial.text = "Speak any language · tap the orb when done"
            }
            override fun onLevel(rmsDb: Float) {
                if (gen == liveGen) voiceOrb.setRms(rmsDb)
            }
            override fun onElapsed(seconds: Int) {
                if (gen != liveGen || voiceRecorder == null) return
                voiceStatus.text = "Recording · ${seconds / 60}:${"%02d".format(seconds % 60)}"
            }
            override fun onRecorded(wav: ByteArray) {
                if (gen != liveGen) return
                voiceRecorder = null
                val target = livePendingLang ?: liveLanguageByCode(Prefs.liveLanguage(this@QuickTypeKeyboardService))
                livePendingLang = null
                hideVoicePanel()
                translateVoiceWav(wav, target)
            }
            override fun onError(message: String) {
                if (gen != liveGen) return
                voiceRecorder = null
                livePendingLang = null
                voiceOrb.processing = true
                voiceStatus.text = "Recording stopped"
                voicePartial.text = message
                main.postDelayed(hideVoiceLater, 2200)
            }
        })
        voiceRecorder = rec
        rec.start()
    }

    /** Fallback for text-only providers (Ollama, Anthropic, OpenCode): dictate then translate with LLM. */
    private fun startDictatedTranslate(initialLang: LiveLanguage) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            hideVoicePanel()
            return setStatus("No speech recognition on this phone")
        }
        val gen = ++liveGen
        liveDictating = true
        voiceOrb.processing = false
        voiceStatus.text = "Listening…"
        voicePartial.text = "Speak now · tap the orb when done"
        setStatus("Voice translate to ${initialLang.label}")
        val sr = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also { recognizer = it }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (gen != liveGen) return
                voiceStatus.text = "Listening…"
                voicePulse(open = true)
                unmuteVoiceBeep(BEEP_TAIL_MS)
            }
            override fun onBeginningOfSpeech() {
                if (gen == liveGen) voiceStatus.text = "Listening…"
            }
            override fun onRmsChanged(rmsdB: Float) {
                if (gen == liveGen) voiceOrb.setRms(rmsdB)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (gen != liveGen) return
                val heard = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!heard.isNullOrBlank()) voicePartial.text = heard
            }
            override fun onEndOfSpeech() {
                micClosed()
                if (gen == liveGen) showProcessing()
            }
            override fun onResults(results: Bundle?) {
                micClosed()
                unmuteVoiceBeep(BEEP_TAIL_MS)
                if (gen != liveGen) return
                liveDictating = false
                val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                val target = livePendingLang ?: liveLanguageByCode(Prefs.liveLanguage(this@QuickTypeKeyboardService))
                livePendingLang = null
                hideVoicePanel()
                if (!heard.isNullOrBlank()) {
                    translateVoiceText(heard, target)
                } else {
                    setStatus("Didn't catch that")
                }
            }
            override fun onError(error: Int) {
                micClosed()
                unmuteVoiceBeep(BEEP_TAIL_MS)
                if (gen != liveGen) return
                liveDictating = false
                livePendingLang = null
                voiceOrb.processing = true
                voiceStatus.text = voiceError(error)
                main.postDelayed(hideVoiceLater, 1600)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        micOpen = true
        muteVoiceBeep()
        sr.startListening(intent)
    }

    /** Stops active Voice Translate recording and translates into [targetLang] (or the saved choice). */
    private fun stopLive(targetLang: LiveLanguage? = null) {
        if (targetLang != null) livePendingLang = targetLang
        val target = livePendingLang ?: liveLanguageByCode(Prefs.liveLanguage(this))
        voiceOrb.processing = true
        voiceStatus.text = "Translating to ${target.label}…"
        voiceRecorder?.let {
            voicePulse(open = false)
            it.stop()
        }
        if (liveDictating) {
            micClosed()
            recognizer?.stopListening()
        }
    }

    private fun currentVoiceInsertSpan(): Span {
        refreshSelection()
        return selectedSpan() ?: Span(fieldKey(), if (selStart >= 0) minOf(selStart, selEnd) else -1, "")
    }

    /** Sends an in-memory WAV clip to the LLM and streams the translation into the Review Card. */
    private fun translateVoiceWav(wav: ByteArray, lang: LiveLanguage, existingSource: Span? = null) {
        val source = existingSource ?: currentVoiceInsertSpan()
        runAi(
            working = "Translating voice to ${lang.label}…",
            make = { out ->
                PendingRewrite(
                    style = RewriteStyle.TRANSLATE,
                    prompt = null,
                    source = source,
                    rewritten = out,
                    language = lang.label,
                    languageCode = lang.code,
                    voiceWav = wav,
                )
            },
            forTranslation = true,
        ) { req -> AiClient.translateAudio(req, wav, lang.aiName) }
    }

    /** Translates captured speech text using the active LLM and streams into the Review Card. */
    private fun translateVoiceText(spoken: String, lang: LiveLanguage, existingSource: Span? = null) {
        val source = existingSource ?: currentVoiceInsertSpan()
        runAi(
            working = "Translating to ${lang.label}…",
            make = { out ->
                PendingRewrite(
                    style = RewriteStyle.TRANSLATE,
                    prompt = null,
                    source = source,
                    rewritten = out,
                    language = lang.label,
                    languageCode = lang.code,
                    voiceTranscript = spoken,
                )
            },
            forTranslation = true,
        ) { req -> AiClient.rewrite(req, RewriteStyle.TRANSLATE, spoken, lang.aiName) }
    }

    /** Populates a horizontal row of language chips with [selectedCode] highlighted in brand orange. */
    private fun populateLanguageChips(
        container: LinearLayout,
        selectedCode: String,
        enabled: Boolean,
        onPick: (LiveLanguage) -> Unit,
    ) {
        container.removeAllViews()
        val p = palette
        var selectedChip: View? = null
        LIVE_LANGUAGES.forEachIndexed { idx, lang ->
            val selected = lang.code == selectedCode
            val chip = TextView(this).apply {
                text = lang.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (selected) p.onBrand else p.textPrimary)
                background = if (selected) {
                    ThemePalette.orangeGradient(this@QuickTypeKeyboardService, p, radiusDp = 14f)
                } else {
                    ThemePalette.selectableRounded(
                        this@QuickTypeKeyboardService,
                        fill = p.pillBg,
                        pressedFill = p.kbKeyPressed,
                        radiusDp = 14f,
                    )
                }
                setPadding(dp(12), dp(6), dp(12), dp(6))
                isEnabled = enabled
                alpha = if (enabled) 1f else 0.5f
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { if (idx > 0) marginStart = dp(6) }
                setOnClickListener {
                    performKeyHaptic(it)
                    onPick(lang)
                }
            }
            if (selected) selectedChip = chip
            container.addView(chip)
        }
        val scroller = container.parent as? HorizontalScrollView
        val targetView = selectedChip
        if (scroller != null && targetView != null) {
            scroller.post {
                val target = targetView.left - (scroller.width - targetView.width) / 2
                scroller.scrollTo(target.coerceAtLeast(0), 0)
            }
        }
    }

    private fun toggleLiveAloud() {
        val on = !Prefs.liveSpeakAloud(this)
        Prefs.setLiveSpeakAloud(this, on)
        if (!on) speechAloud?.stop()
        refreshLiveAloudBtn()
    }

    private fun refreshLiveAloudBtn() {
        val on = Prefs.liveSpeakAloud(this)
        liveAloudBtn.text = if (on) "🔊 Aloud" else "🔈 Silent"
        liveAloudBtn.setTextColor(if (on) palette.brandStart else palette.kbMutedText)
        liveAloudBtn.background = ThemePalette.selectableRounded(
            this, fill = if (on) palette.brandSoft else palette.pillBg, pressedFill = palette.kbKeyPressed, radiusDp = 12f,
        )
    }

    // ---------------------------------------------------------------- emails and vault

    private fun isEmail(info: EditorInfo): Boolean {
        if (info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        when (info.inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> return true
        }
        if (isPassword(info)) return false
        val hint = "${info.hintText ?: ""} ${info.label ?: ""}".lowercase()
        return "email" in hint || "e-mail" in hint
    }

    private fun stripChip(text: String, accent: Boolean, onClick: () -> Unit) = TextView(this).apply {
        val p = palette
        this.text = text
        gravity = Gravity.CENTER
        maxLines = 1
        setTextColor(if (accent) p.brandStart else p.kbKeyText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        if (accent) typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(12), 0, dp(12), 0)
        background = ThemePalette.selectableRounded(
            this@QuickTypeKeyboardService, fill = if (accent) p.brandSoft else p.pillBg, pressedFill = p.kbKeyPressed, radiusDp = 12f,
        )
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(26)).apply {
            marginEnd = dp(6)
        }
        setOnClickListener {
            performKeyHaptic(it)
            click(KeyKind.STANDARD)
            onClick()
        }
    }

    /** A row of chips that scrolls sideways, filling the strip. */
    private fun showChipRow(chips: List<View>) {
        val strip = suggestionStrip
        strip.removeAllViews()
        strip.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(this@QuickTypeKeyboardService).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), 0, dp(4), 0)
                chips.forEach { addView(it) }
            })
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        })
        strip.visibility = View.VISIBLE
    }

    /** Email field: saved emails (tap to fill), Save (keeps what is typed), and the vault. */
    private fun showEmailStrip() {
        val chips = mutableListOf<View>()
        Prefs.savedEmails(this).forEach { email -> chips += stripChip(email, accent = false) { fillEmail(email) } }
        chips += stripChip("+ Save email", accent = true) { saveTypedEmail() }
        chips += stripChip("Passwords", accent = true) { openVault() }
        showChipRow(chips)
    }

    /** Username or phone box: the vault, and what was just copied (this row replaces the clipboard one). */
    private fun showLoginNameStrip() {
        val fill = if (Vault.hasLoginFor(this, fieldPackage)) "Fill ${appName(fieldPackage)} login" else "Passwords"
        val chips = mutableListOf<View>(stripChip(fill, accent = true) { openVault() })
        freshClipText()?.let { clip ->
            val line = clip.replace('\n', ' ').trim()
            chips += stripChip("Paste " + if (line.length > 24) line.take(24) + "…" else line, accent = false) {
                dismissedClipText = clip
                commit(clip)
                refreshIdleStrip()
            }
        }
        showChipRow(chips)
    }

    /** Password field: fill from the vault, make a strong password, and a reminder that AI is off. */
    private fun showPasswordStrip() {
        val fill = if (Vault.hasLoginFor(this, fieldPackage)) "Fill ${appName(fieldPackage)} login" else "Fill from vault"
        showChipRow(listOf(
            stripChip(fill, accent = true) { openVault() },
            stripChip("Strong password", accent = false) { typeStrongPassword() },
            TextView(this).apply {
                text = "AI is off in password fields"
                setTextColor(palette.kbMutedText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), 0, dp(6), 0)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(26))
            },
        ))
    }

    /** Sign-up helper: types a strong random password; leaving the box then offers to save it. */
    private fun typeStrongPassword() {
        val ic = currentInputConnection ?: return
        val pw = Vault.generatePassword()
        resetWordTracking()
        passwordFromVault = false
        commitAndCapture(ic, pw)
        setStatus("Strong password typed. You'll be asked to save it")
    }

    /** Reads the email / username or password box (shortly after typing pauses, and on leaving it). */
    private fun readFieldInBackground() {
        val ic = currentInputConnection ?: return
        val seq = readSeq.incrementAndGet()
        val gen = fieldGen
        fieldReader.execute {
            if (seq != readSeq.get()) return@execute // a newer change is queued: read that instead
            val before = runCatching { ic.getTextBeforeCursor(200, 0) }.getOrNull() ?: return@execute
            val after = runCatching { ic.getTextAfterCursor(200, 0) }.getOrNull() ?: return@execute
            main.post {
                // The box changed meanwhile, or a newer reading is there or on its way.
                if (gen != fieldGen || seq != readSeq.get()) return@post
                capturedText = before.toString() + after.toString()
                capturedCursor = before.length
            }
        }
    }

    /** Reads the box now, on the main thread: only after a tap (Enter, a filled login), never per key. */
    private fun captureField() {
        if (!isLoginNameField && !isPasswordField) return
        val ic = currentInputConnection
        val before = runCatching { ic?.getTextBeforeCursor(200, 0) }.getOrNull()
        val after = runCatching { ic?.getTextAfterCursor(200, 0) }.getOrNull()
        if (before == null || after == null) return // the box is gone: keep the last reading ([captureIsCurrent] checks it)
        capturedText = before.toString() + after.toString()
        capturedCursor = before.length
    }

    /** Where the cursor was when [capturedText] was read. */
    private var capturedCursor = -1

    /**
     * True if [capturedText] still matches the box: the cursor hasn't moved since it was read
     * (typing, deleting or pasting would have moved it). A stale reading could be half-typed.
     */
    private fun captureIsCurrent(): Boolean {
        val text = capturedText ?: return false
        return selStart == selEnd && selEnd == capturedCursor && capturedCursor <= text.length
    }

    /**
     * Reads the box on Enter. The app may not have reported the cursor for the last letters yet,
     * so the reading's own cursor counts as the current one.
     */
    private fun captureNow() {
        if (!isLoginNameField && !isPasswordField) return
        // With text selected, the reading would miss the selected part.
        if (!runCatching { currentInputConnection?.getSelectedText(0) }.getOrNull().isNullOrEmpty()) return
        val before = capturedText
        capturedText = null
        captureField()
        val text = capturedText
        if (text == null) { // couldn't be read: keep the last reading
            capturedText = before
            return
        }
        readSeq.incrementAndGet() // a slower background reading is older than this one
        capturedCursor = capturedCursor.coerceAtMost(text.length)
        selStart = capturedCursor
        selEnd = capturedCursor
    }

    /**
     * Types [text] (over the last [replacing] characters) and notes what an email, username or
     * password box now holds. That is worked out from what was there before: right after typing,
     * browsers can still answer with the old text. If the app changes it (a length limit, say),
     * the cursor it reports won't match and the box is read again.
     */
    private fun commitAndCapture(ic: InputConnection, text: String, replacing: Int = 0) {
        val capture = isLoginNameField || isPasswordField
        val before = if (capture) runCatching { ic.getTextBeforeCursor(200, 0) }.getOrNull() else null
        val after = if (capture) runCatching { ic.getTextAfterCursor(200, 0) }.getOrNull() else null
        ic.beginBatchEdit()
        if (replacing > 0) ic.deleteSurroundingText(replacing, 0)
        ic.commitText(text, 1)
        ic.endBatchEdit()
        expectedCursor = -1
        if (before == null || after == null) return
        readSeq.incrementAndGet()
        val head = before.dropLast(replacing).toString() + text
        capturedText = head + after
        capturedCursor = head.length
        selStart = head.length
        selEnd = head.length
    }

    /** A message for the next box (the one leaving can't show it any more). */
    private var pendingNote: String? = null

    /**
     * The user is leaving a box: save a new email, or offer to save the password just typed.
     * Runs when the keyboard closes or moves to another box.
     */
    private fun leaveField() {
        // The box may be gone already, so nothing is read here: the last reading counts if
        // nothing was typed since it; otherwise it may be half-typed and is dropped.
        val text = capturedText?.takeIf { captureIsCurrent() }
        capturedText = null
        if (text == null) return
        val name = text.trim()
        if (isLoginNameField && name.isNotEmpty()) {
            loginUser = name
            loginUserApp = fieldPackage
            loginUserAt = SystemClock.elapsedRealtime()
        }
        if (isEmailField && EMAIL_REGEX.matches(name) && Prefs.autoSaveEmails(this)) {
            if (Prefs.addSavedEmail(this, name)) pendingNote = "Saved $name to your emails"
        }
        if (isPasswordField && text.isNotEmpty() && !passwordFromVault && offerAllowed()) {
            val user = if (loginUserApp == fieldPackage && SystemClock.elapsedRealtime() - loginUserAt < OFFER_MS) loginUser else ""
            when (Vault.known(this, fieldPackage, user, text)) {
                Vault.Known.SAME -> Unit
                Vault.Known.OTHER_PASSWORD -> loginOffer = LoginOffer(fieldPackage, appName(fieldPackage), user, text, true, SystemClock.elapsedRealtime())
                Vault.Known.NEW -> loginOffer = LoginOffer(fieldPackage, appName(fieldPackage), user, text, false, SystemClock.elapsedRealtime())
            }
        }
    }

    private fun offerAllowed(): Boolean =
        Prefs.offerSavePasswords(this) && Vault.deviceSecure(this) &&
            fieldPackage.isNotEmpty() && fieldPackage != packageName && fieldPackage !in Prefs.neverSaveApps(this)

    /** "Instagram" for com.instagram.android: the app's own name, or a tidy guess from the package. */
    private fun appName(pkg: String): String {
        runCatching {
            val label = packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            if (label.isNotBlank() && label != pkg) return label
        }
        val skip = setOf("com", "org", "net", "android", "app", "apps", "mobile", "www", "client", "main")
        val part = pkg.split('.').filter { it.lowercase() !in skip && it.length > 1 }.firstOrNull() ?: pkg
        return part.replaceFirstChar { it.uppercase() }
    }

    /** The card in the strip: "Save login for Instagram?" with Save, Never and close. */
    private fun showLoginOffer(offer: LoginOffer) {
        val p = palette
        val strip = suggestionStrip
        strip.removeAllViews()
        strip.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_key)
            setColorFilter(p.brandStart)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginStart = dp(4) }
        })
        strip.addView(TextView(this).apply {
            val who = if (offer.username.isNotEmpty()) " (${offer.username})" else ""
            text = if (offer.update) "Update password for ${offer.appName}$who?" else "Save login for ${offer.appName}$who?"
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(p.kbKeyText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(6), 0, dp(4), 0)
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        })
        strip.addView(stripChip(if (offer.update) "Update" else "Save", accent = true) { acceptLoginOffer(offer) })
        if (!offer.update) strip.addView(stripChip("Never", accent = false) {
            Prefs.addNeverSaveApp(this, offer.app)
            loginOffer = null
            setStatus("Won't ask for ${offer.appName} again. Undo it in the app: Password vault")
        })
        strip.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(p.kbMutedText)
            contentDescription = "Not now"
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = ThemePalette.softCircle(android.graphics.Color.TRANSPARENT, p.kbKeyPressed)
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            setOnClickListener {
                performKeyHaptic(it)
                loginOffer = null
                refreshIdleStrip()
            }
        })
        strip.visibility = View.VISIBLE
    }

    private fun acceptLoginOffer(offer: LoginOffer) {
        loginOffer = null
        val entry = VaultEntry(title = offer.appName, username = offer.username, password = offer.password, app = offer.app)
        if (Vault.unlockedEntries() != null) {
            try {
                Vault.addOrUpdate(this, entry)
                setStatus("Saved to your vault")
                return
            } catch (e: android.security.keystore.UserNotAuthenticatedException) {
                // the unlock ran out: ask again below
            } catch (e: Exception) {
                setStatus("Could not save: ${e.javaClass.simpleName}")
                return
            }
        }
        Vault.pendingSave = entry
        startActivity(Intent(this, VaultUnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Puts [email] in, replacing what was typed before the cursor if the email starts with it. */
    private fun fillEmail(email: String) {
        val ic = currentInputConnection ?: return
        resetWordTracking()
        val before = ic.getTextBeforeCursor(200, 0)?.toString().orEmpty()
        val typed = before.takeLastWhile { !it.isWhitespace() }
        val replacing = if (email.startsWith(typed, ignoreCase = true)) typed.length else 0
        commitAndCapture(ic, email, replacing)
    }

    private fun saveTypedEmail() {
        val ic = currentInputConnection ?: return
        val text = (ic.getTextBeforeCursor(200, 0)?.toString().orEmpty() +
            ic.getTextAfterCursor(200, 0)?.toString().orEmpty()).trim()
        if (!EMAIL_REGEX.matches(text)) return setStatus("Type the email first, then tap Save")
        if (Prefs.addSavedEmail(this, text)) setStatus("Saved $text") else setStatus("Already saved")
    }

    /** Shows the logins, or asks for fingerprint / screen lock first. */
    private fun openVault() {
        if (promptMode) exitPromptMode()
        if (Vault.unlockedEntries() != null) return showVaultPanel()
        if (!Vault.deviceSecure(this)) return setStatus("Set a screen lock in Android settings to use the vault")
        Vault.keyboardWantsList = true
        startActivity(
            Intent(this, VaultUnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun removeVaultPanel() {
        vaultPanel?.let { mediaHost.removeView(it) }
        vaultPanel = null
    }

    /** The logins over the keys: tap Username or Password to type it into the field. */
    private fun showVaultPanel() {
        if (!::mediaHost.isInitialized) return
        val entries = Vault.unlockedEntries() ?: return openVault()
        dismissAiPanel()
        if (listening) cancelVoice()
        keysContainer.cancelAll()
        removeVaultPanel()
        mediaPanel?.visibility = View.GONE
        val p = palette
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (entries.isEmpty()) {
            rows.addView(TextView(this).apply {
                text = "No logins saved yet. Tap Manage to add one."
                setTextColor(p.kbMutedText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(8), dp(16), dp(8), 0)
            })
        }
        // Logins saved from this app come first.
        entries.sortedWith(compareBy({ it.app != fieldPackage }, { it.title.lowercase() })).forEach { e ->
            rows.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ThemePalette.roundedCard(this@QuickTypeKeyboardService, fill = p.kbKey, radiusDp = 12f)
                setPadding(dp(12), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
                addView(LinearLayout(this@QuickTypeKeyboardService).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(this@QuickTypeKeyboardService).apply {
                        text = e.title
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setTextColor(p.kbKeyText)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    if (e.username.isNotBlank()) addView(TextView(this@QuickTypeKeyboardService).apply {
                        text = e.username
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setTextColor(p.kbMutedText)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    })
                })
                if (e.username.isNotBlank()) addView(stripChip("Username", accent = false) { typeSecret(e.username, close = false) })
                addView(stripChip("Password", accent = true) { typeSecret(e.password, close = true) })
            })
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.kbBg)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            addView(LinearLayout(this@QuickTypeKeyboardService).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@QuickTypeKeyboardService).apply {
                    text = "PASSWORDS"
                    setTextColor(p.kbMutedText)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    letterSpacing = 0.1f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(stripChip("Manage", accent = false) {
                    hideMediaPanel()
                    startActivity(Intent(this@QuickTypeKeyboardService, VaultActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                })
                addView(stripChip("Lock", accent = false) {
                    Vault.lock()
                    hideMediaPanel()
                })
                addView(ImageView(this@QuickTypeKeyboardService).apply {
                    setImageResource(R.drawable.ic_close)
                    setColorFilter(p.kbKeyText)
                    contentDescription = "Close passwords"
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    background = ThemePalette.softCircle(android.graphics.Color.TRANSPARENT, p.kbKeyPressed)
                    layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
                    setOnClickListener {
                        performKeyHaptic(it)
                        hideMediaPanel()
                    }
                })
            })
            addView(android.widget.ScrollView(this@QuickTypeKeyboardService).apply {
                addView(rows)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            })
        }
        val keysHeight = (keysContainer.parent as View).height
        if (keysHeight > 0) mediaHost.layoutParams = mediaHost.layoutParams.apply { height = keysHeight }
        mediaHost.addView(panel, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        vaultPanel = panel
        mediaHost.visibility = View.VISIBLE
    }

    /** Types a username or password exactly as saved: no autocorrect, learning or clipboard. */
    private fun typeSecret(text: String, close: Boolean) {
        val ic = currentInputConnection ?: return
        resetWordTracking()
        if (isPasswordField) {
            passwordFromVault = true
            loginOffer = null // an offer for a half-typed password from before the vault opened
        }
        commitAndCapture(ic, text)
        if (close) hideMediaPanel()
    }

    // ---------------------------------------------------------------- helpers

    private fun isPassword(info: EditorInfo): Boolean {
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        return (cls == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )) || (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val MAX_CHARS = 10_000
        /** How long a "Save login?" offer (and the username before it) stays. */
        const val OFFER_MS = 5 * 60 * 1000L
        val EMAIL_REGEX = Regex("^[^@\\s]+@[^@\\s]+\\.[a-zA-Z]{2,}$")
        /** Characters that end a word (and trigger autocorrect). */
        const val WORD_SEPARATORS = " .,?!;:)\"।"
        const val DOUBLE_TAP_MS = 300L
        const val DELETE_UNDO_MS = 6_000L
        /** An unknown word typed this many times is added to the user's words. */
        const val LEARN_AFTER = 5
        private const val MAX_RECOVER_WORD = 30
        private const val RECENT_CLIP_MS = 120_000L
        /** The tone card's Soften button. */
        private val SOFTEN = CustomPrompt(
            "Softer",
            "Make it softer and kinder so it can't come across as harsh, rude or cold," +
                " while keeping what it says and staying natural (not overly sweet or formal).",
        )
        /** Reply answers only a message copied this recently (15 minutes). */
        private const val REPLY_CLIP_MS = 15 * 60_000L
        private const val STATUS_AUTO_CLEAR_MS = 2_600L
        private const val TOOLBAR_ALWAYS_ENABLED = "always_enabled"

        /** Common first words, shown in an empty box until the user's own are known. */
        val STARTERS = mapOf(
            KeyboardLanguage.ENGLISH to listOf("I", "the", "I'm"),
            KeyboardLanguage.BANGLA to listOf("আমি", "তুমি", "কি"),
            KeyboardLanguage.GERMAN to listOf("ich", "das", "ja"),
            KeyboardLanguage.SPANISH to listOf("hola", "no", "sí"),
        )
        /** Held-key accents, most common first (Hungarian ő/ű included). */
        val ACCENTS: Map<Char, List<String>> = mapOf(
            'a' to listOf("á", "à", "â", "ä", "ã", "å", "æ", "ā"),
            'c' to listOf("ç", "ć", "č"),
            'e' to listOf("é", "è", "ê", "ë", "ē", "ę", "ė"),
            'i' to listOf("í", "ì", "î", "ï", "ī", "į"),
            'l' to listOf("ł"),
            'n' to listOf("ñ", "ń"),
            'o' to listOf("ó", "ö", "ő", "ò", "ô", "õ", "ø", "œ"),
            's' to listOf("ß", "ś", "š"),
            'u' to listOf("ú", "ü", "ű", "ù", "û", "ū"),
            'y' to listOf("ý", "ÿ"),
            'z' to listOf("ž", "ź", "ż"),
        )
        /** The iPhone's 123 and #+= pages. The period key is added in code (it is । in Bangla). */
        val SYMBOL_ROWS = listOf("1234567890", "-/:;()$&@\"", ",?!'")
        val SYMBOL_ROWS_MORE = listOf("[]{}#%^*+=", "_\\|~<>€£¥•", ",?!'")
        /** Held-key extras on the symbols pages. */
        val SYMBOL_ALTERNATES: Map<Char, List<String>> = mapOf(
            '0' to listOf("°"),
            '-' to listOf("_", "–", "—", "•"),
            '/' to listOf("\\"),
            '$' to listOf("৳", "€", "£", "¥", "₹", "¢"),
            '&' to listOf("§"),
            '"' to listOf("“", "”", "„", "«", "»"),
            '?' to listOf("¿"),
            '!' to listOf("¡"),
            '\'' to listOf("`", "‘", "’"),
            '%' to listOf("‰"),
            '=' to listOf("≠", "≈"),
        )
        val PERIOD_ALTERNATES = listOf("?", "!", ",", "'", "\"", "-", ":", ";", "…")
        val NUMPAD_DASH_ALTERNATES = listOf("+", "*", "/", "#", "(", ")", "=")
        val NUMPAD_DOT_ALTERNATES = listOf(":", "%", "$", "৳", "@")
        /** Streams the speech service's start and stop beeps play on (it differs between phones). */
        val BEEP_STREAMS = intArrayOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_SYSTEM)
        /** Never keep the streams muted longer than this, even if the speech service stalls. */
        const val BEEP_MUTE_MAX_MS = 3000L
        /** How long a beep may still be playing after the speech service reports the event. */
        const val BEEP_TAIL_MS = 700L
        val SPANISH_PERIOD_ALTERNATES = listOf("?", "!", "¿", "¡", ",", "'", "\"", "-", ":", ";", "…")
        val BANGLA_PERIOD_ALTERNATES = listOf(".", "?", "!", ",", "'", "\"", "-", ":", ";", "৳")
    }
}
