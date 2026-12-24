package com.example.quicktype

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Visual keycap style shown in Keyboard Settings (matching Design/07.jpg). */
enum class KeyStyle(val label: String) {
    DEFAULT("Default"),
    MECHANICAL("Mechanical"),
    BACKLIT("Backlit"),
}

/** One-handed keyboard: which side the keys sit on. */
enum class OneHanded { OFF, LEFT, RIGHT }

/** A text shortcut: typing ";[key]" and space puts in [text]. */
data class Snippet(val key: String, val text: String)

/** App & keyboard appearance mode. */
enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}

/** A recorded voice dictation or AI rewrite entry for the Sessions sheet. */
data class SessionEntry(
    val type: String, // "voice" or "rewrite"
    val badge: String, // e.g. "Voice" or "Polish"
    val original: String,
    val response: String,
    val timestampMs: Long,
)

/**
 * Small wrapper around SharedPreferences for all user settings, keyboard customization,
 * stats counters, and recent session history.
 */
/**
 * A language the keyboard can type, switched with the globe. English is always on.
 * To add one: add it here with its letter rows, plus assets dict_<code>.txt and next_<code>.txt
 * (tools/build_european.py). Bangla is special: it types through BanglaPhonetic instead.
 */
enum class KeyboardLanguage(
    val code: String,
    val label: String,
    val spaceLabel: String,
    val about: String,
    /** The three letter rows, top to bottom. */
    val rows: List<String> = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"),
) {
    ENGLISH("en", "English", "quicktype", "Always on"),
    BANGLA("bn", "Bangla", "বাংলা", "Type Banglish (ami valo achi), get বাংলা (আমি ভালো আছি)"),
    GERMAN("de", "German", "Deutsch", "QWERTZ with ä ö ü, hold s for ß", listOf("qwertzuiopü", "asdfghjklöä", "yxcvbnm")),
    SPANISH("es", "Spanish", "Español", "With ñ, hold a vowel for á é í ó ú", listOf("qwertyuiop", "asdfghjklñ", "zxcvbnm")),
    ;

    companion object {
        fun of(code: String?): KeyboardLanguage = values().firstOrNull { it.code == code } ?: ENGLISH
    }
}

object Prefs {
    private const val FILE = "settings"
    private const val KEY_PROVIDER = "provider"
    private const val KEY_ROLE = "role"

    private const val KEY_SOUND = "key_sound"
    private const val KEY_SOUND_VOLUME = "key_sound_volume"
    private const val KEY_NUMBER_ROW = "show_number_row"
    private const val KEY_STYLE = "key_style"
    private const val KEY_HAPTIC_ENABLED = "haptic_enabled"
    private const val KEY_DOUBLE_SPACE = "double_space_period"
    private const val KEY_CLIP_ENABLED = "clipboard_history_enabled"
    private const val KEY_AUTOCORRECT = "autocorrect"
    private const val KEY_SUGGESTIONS = "word_suggestions"
    private const val KEY_LEARNED = "learned_words"
    private const val COUNTS_FILE = "quicktype_word_counts"
    private const val MAX_COUNTED_WORDS = 2000
    private const val KEY_CLIP_ITEMS = "clipboard_history"
    private const val KEY_RECENT_EMOJI = "recent_emoji"
    private const val MAX_CLIPS = 25
    private const val MAX_CLIP_CHARS = 4000
    private const val MAX_RECENT_EMOJI = 32
    private const val MAX_STICKER_USES = 300
    private const val MAX_BANGLA_PICKS = 500
    private const val KEY_HAPTIC_INTENSITY = "haptic_intensity"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_APP_AWARE = "app_aware_tone"
    private const val KEY_SMART_VOICE = "smart_voice_cleanup"
    private const val KEY_CUSTOM_PROMPTS = "custom_prompts"
    private const val KEY_SNIPPETS = "text_snippets"
    private const val KEY_PINNED_CLIPS = "pinned_clips"
    private const val KEY_KB_HEIGHT = "keyboard_height"
    private const val KEY_LABEL_SIZE = "key_label_size"
    private const val KEY_NEXT_WORD = "next_word_suggestions"
    private const val KEY_KEY_PREVIEW = "key_preview"
    private const val KEY_ONE_HANDED = "one_handed"
    private const val MAX_PINNED = 20

    private const val KEY_STAT_PROMPTS = "stat_prompts_used"
    private const val KEY_STAT_REWRITES = "stat_ai_rewrites"
    private const val KEY_STAT_MIC = "stat_mic_sessions"
    private const val KEY_SESSIONS = "recent_sessions"
    private const val MAX_SESSIONS = 30

    // Anthropic keeps the original key names so earlier settings still load.
    private fun keyName(p: Provider) = if (p == Provider.ANTHROPIC) "api_key" else "api_key_${p.name.lowercase()}"
    private fun modelName(p: Provider) = if (p == Provider.ANTHROPIC) "model" else "model_${p.name.lowercase()}"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- AI settings

    fun provider(ctx: Context): Provider =
        runCatching { Provider.valueOf(sp(ctx).getString(KEY_PROVIDER, "") ?: "") }
            .getOrDefault(Provider.OLLAMA)

    fun apiKey(ctx: Context, p: Provider = provider(ctx)): String = sp(ctx).getString(keyName(p), "") ?: ""

    fun model(ctx: Context, p: Provider = provider(ctx)): String =
        (sp(ctx).getString(modelName(p), "") ?: "").ifBlank { p.defaultModel }

    fun role(ctx: Context): String = sp(ctx).getString(KEY_ROLE, "") ?: ""

    private fun translateModelName(p: Provider) = "translate_model_${p.name.lowercase()}"
    private const val KEY_TRANSLATE_PROVIDER = "translate_provider"

    /** The provider Translate uses; null means the main provider. */
    fun translateProvider(ctx: Context): Provider? =
        runCatching { Provider.valueOf(sp(ctx).getString(KEY_TRANSLATE_PROVIDER, "") ?: "") }.getOrNull()

    fun setTranslateProvider(ctx: Context, p: Provider?) =
        sp(ctx).edit().putString(KEY_TRANSLATE_PROVIDER, p?.name ?: "").apply()

    /** Saves one provider's API key without changing which provider is in use. */
    fun setApiKey(ctx: Context, p: Provider, key: String) =
        sp(ctx).edit().putString(keyName(p), key.trim()).apply()

    fun setProvider(ctx: Context, p: Provider) =
        sp(ctx).edit().putString(KEY_PROVIDER, p.name).apply()

    fun setModel(ctx: Context, p: Provider, model: String) =
        sp(ctx).edit().putString(modelName(p), model.trim()).apply()

    fun setRole(ctx: Context, role: String) =
        sp(ctx).edit().putString(KEY_ROLE, role.trim()).apply()

    /** The model used only by Translate; blank means Translate uses the main model. */
    fun translateModel(ctx: Context, p: Provider = provider(ctx)): String =
        sp(ctx).getString(translateModelName(p), "") ?: ""

    fun setTranslateModel(ctx: Context, p: Provider, model: String) =
        sp(ctx).edit().putString(translateModelName(p), model.trim()).apply()

    // ---------------------------------------------------------------- keyboard settings

    fun keySound(ctx: Context): KeySound =
        runCatching { KeySound.valueOf(sp(ctx).getString(KEY_SOUND, "") ?: "") }
            .getOrDefault(KeySound.CLASSIC)

    fun setKeySound(ctx: Context, sound: KeySound) =
        sp(ctx).edit().putString(KEY_SOUND, sound.name).apply()

    /** 0..100 */
    fun keySoundVolume(ctx: Context): Int = sp(ctx).getInt(KEY_SOUND_VOLUME, 60)

    fun setKeySoundVolume(ctx: Context, volume: Int) =
        sp(ctx).edit().putInt(KEY_SOUND_VOLUME, volume.coerceIn(0, 100)).apply()

    fun showNumberRow(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_NUMBER_ROW, false)

    fun setShowNumberRow(ctx: Context, show: Boolean) =
        sp(ctx).edit().putBoolean(KEY_NUMBER_ROW, show).apply()

    fun keyStyle(ctx: Context): KeyStyle =
        runCatching { KeyStyle.valueOf(sp(ctx).getString(KEY_STYLE, "") ?: "") }
            .getOrDefault(KeyStyle.DEFAULT)

    fun setKeyStyle(ctx: Context, style: KeyStyle) =
        sp(ctx).edit().putString(KEY_STYLE, style.name).apply()

    /**
     * The keyboard languages turned on besides English (codes from [KeyboardLanguage]).
     * The globe switches between English and these. Before this list existed, one "bangla_key"
     * switch did the job, so its value is the starting point.
     */
    fun keyboardLanguages(ctx: Context): Set<String> =
        sp(ctx).getStringSet("kb_languages", null)
            ?: if (sp(ctx).getBoolean("bangla_key", true)) setOf(KeyboardLanguage.BANGLA.code) else emptySet()

    fun setKeyboardLanguageOn(ctx: Context, code: String, on: Boolean) {
        val now = keyboardLanguages(ctx)
        sp(ctx).edit().putStringSet("kb_languages", if (on) now + code else now - code).apply()
    }

    /** English plus the languages turned on, in the order the globe goes through them. */
    fun languageCycle(ctx: Context): List<KeyboardLanguage> {
        val on = keyboardLanguages(ctx)
        return KeyboardLanguage.values().filter { it == KeyboardLanguage.ENGLISH || it.code in on }
    }

    /**
     * The language the keyboard types now (kept between fields and restarts). Falls back to
     * English when that language has been turned off. Older versions only kept "bangla_mode".
     */
    fun currentLanguage(ctx: Context): KeyboardLanguage {
        val code = sp(ctx).getString("kb_current", null)
            ?: if (sp(ctx).getBoolean("bangla_mode", false)) KeyboardLanguage.BANGLA.code else KeyboardLanguage.ENGLISH.code
        return KeyboardLanguage.of(code).takeIf { it == KeyboardLanguage.ENGLISH || it.code in keyboardLanguages(ctx) }
            ?: KeyboardLanguage.ENGLISH
    }

    fun setCurrentLanguage(ctx: Context, lang: KeyboardLanguage) =
        sp(ctx).edit().putString("kb_current", lang.code).apply()

    /** The Bangla word picked for each English-letter spelling, so it comes first next time. */
    fun banglaPicks(ctx: Context): Map<String, String> = runCatching {
        val o = JSONObject(sp(ctx).getString("bangla_picks", null) ?: return emptyMap())
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    fun setBanglaPick(ctx: Context, roman: String, word: String) {
        val picks = LinkedHashMap(banglaPicks(ctx))
        picks.remove(roman)
        picks[roman] = word
        while (picks.size > MAX_BANGLA_PICKS) picks.remove(picks.keys.first())
        sp(ctx).edit().putString("bangla_picks", JSONObject(picks as Map<*, *>).toString()).apply()
    }

    fun doubleSpacePeriod(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_DOUBLE_SPACE, true)

    fun setDoubleSpacePeriod(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(KEY_DOUBLE_SPACE, on).apply()

    // ---- autocorrect & word suggestions

    fun autocorrect(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_AUTOCORRECT, true)

    fun setAutocorrect(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(KEY_AUTOCORRECT, on).apply()

    fun wordSuggestions(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_SUGGESTIONS, true)

    /** After a space, guess the next word in the suggestion strip. */
    fun nextWordSuggestions(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_NEXT_WORD, true)

    fun setNextWordSuggestions(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(KEY_NEXT_WORD, on).apply()

    fun setWordSuggestions(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(KEY_SUGGESTIONS, on).apply()

    /** Words the user kept (undid a correction or tapped the typed word): never corrected. */
    fun learnedWords(ctx: Context): Set<String> = sp(ctx).getStringSet(KEY_LEARNED, null).orEmpty()

    fun addLearnedWord(ctx: Context, word: String) {
        val key = word.lowercase()
        counts(ctx).edit().remove(key).apply()
        val updated = learnedWords(ctx).toMutableSet()
        if (!updated.add(key)) return
        sp(ctx).edit().putStringSet(KEY_LEARNED, updated).apply()
    }

    /** Adds many words in one write (restoring a backup). Returns how many were new. */
    fun addLearnedWords(ctx: Context, words: Collection<String>): Int {
        val updated = learnedWords(ctx).toMutableSet()
        val before = updated.size
        val counts = counts(ctx).edit()
        words.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.forEach { if (updated.add(it)) counts.remove(it) }
        counts.apply()
        sp(ctx).edit().putStringSet(KEY_LEARNED, updated).apply()
        return updated.size - before
    }

    fun removeLearnedWord(ctx: Context, word: String) {
        val updated = learnedWords(ctx).toMutableSet()
        if (!updated.remove(word.lowercase())) return
        sp(ctx).edit().putStringSet(KEY_LEARNED, updated).apply()
    }

    fun clearLearnedWords(ctx: Context) {
        sp(ctx).edit().remove(KEY_LEARNED).apply()
        counts(ctx).edit().clear().apply()
        starters(ctx).edit().clear().apply()
    }

    /** How often each word was the first one in a text box ("en:hello" -> 4), in its own small file. */
    private fun starters(ctx: Context) = ctx.getSharedPreferences("quicktype_starters", Context.MODE_PRIVATE)

    fun countStarter(ctx: Context, language: String, word: String) {
        val key = "$language:${word.lowercase()}"
        val s = starters(ctx)
        val edit = s.edit()
        val all = s.all
        if (key !in all && all.size >= 200) all.forEach { (k, v) -> if ((v as? Int ?: 0) <= 1) edit.remove(k) }
        edit.putInt(key, s.getInt(key, 0) + 1).apply()
    }

    /** The user's most used first words in [language], used at least twice, best first. */
    fun starterWords(ctx: Context, language: String): List<String> =
        starters(ctx).all.entries
            .filter { it.key.startsWith("$language:") && (it.value as? Int ?: 0) >= 2 }
            .sortedWith(compareByDescending<Map.Entry<String, Any?>> { it.value as Int }.thenBy { it.key })
            .take(3).map { it.key.substringAfter(':') }

    /** How often each unknown word was typed, kept in its own small file. */
    private fun counts(ctx: Context) = ctx.getSharedPreferences(COUNTS_FILE, Context.MODE_PRIVATE)

    /** Counts one more use of the unknown [word] and returns its total. */
    fun countTypedWord(ctx: Context, word: String): Int {
        val key = word.lowercase()
        val c = counts(ctx)
        val n = c.getInt(key, 0) + 1
        val edit = c.edit()
        if (n == 1) {
            // Keep the file small: one-off typos and rare words are forgotten first.
            val all = c.all
            if (all.size >= MAX_COUNTED_WORDS) all.forEach { (k, v) -> if ((v as? Int ?: 0) <= 2) edit.remove(k) }
        }
        edit.putInt(key, n).apply()
        return n
    }

    // ---- clipboard history (kept only on the phone)

    // ---- saved emails (offered in email fields)

    fun savedEmails(ctx: Context): List<String> = runCatching {
        val arr = JSONArray(sp(ctx).getString("saved_emails", "[]"))
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())

    fun setSavedEmails(ctx: Context, list: List<String>) =
        sp(ctx).edit().putString("saved_emails", JSONArray(list.distinctBy { it.lowercase() }).toString()).apply()

    /** When the last backup was made (0 = never). */
    fun lastBackupAt(ctx: Context): Long = sp(ctx).getLong("last_backup_at", 0L)
    fun setLastBackupAt(ctx: Context, at: Long) = sp(ctx).edit().putLong("last_backup_at", at).apply()

    /** Save a new email by itself when you leave an email box. */
    fun autoSaveEmails(ctx: Context): Boolean = sp(ctx).getBoolean("auto_save_emails", true)
    fun setAutoSaveEmails(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("auto_save_emails", on).apply()

    /** Offer "Save login?" after a password is typed. */
    fun offerSavePasswords(ctx: Context): Boolean = sp(ctx).getBoolean("offer_save_passwords", true)
    fun setOfferSavePasswords(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("offer_save_passwords", on).apply()

    /** Apps the user said "Never" to for saving logins. */
    fun neverSaveApps(ctx: Context): Set<String> = sp(ctx).getStringSet("never_save_apps", null).orEmpty()
    fun addNeverSaveApp(ctx: Context, app: String) =
        sp(ctx).edit().putStringSet("never_save_apps", neverSaveApps(ctx) + app).apply()
    fun clearNeverSaveApps(ctx: Context) = sp(ctx).edit().remove("never_save_apps").apply()

    /** Adds [email] (first in the list). Returns false if it was already saved. */
    fun addSavedEmail(ctx: Context, email: String): Boolean {
        val list = savedEmails(ctx)
        if (list.any { it.equals(email, ignoreCase = true) }) return false
        setSavedEmails(ctx, listOf(email) + list)
        return true
    }

    fun clipboardHistoryEnabled(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_CLIP_ENABLED, true)

    fun setClipboardHistoryEnabled(ctx: Context, on: Boolean) {
        val e = sp(ctx).edit().putBoolean(KEY_CLIP_ENABLED, on)
        if (!on) e.remove(KEY_CLIP_ITEMS) // turning it off also forgets what was saved
        e.apply()
    }

    /** Newest first. */
    fun clipboardItems(ctx: Context): List<String> = readList(ctx, KEY_CLIP_ITEMS)

    fun addClipboardItem(ctx: Context, text: String) {
        val item = text.take(MAX_CLIP_CHARS)
        val list = clipboardItems(ctx).filter { it != item }.toMutableList()
        list.add(0, item)
        writeList(ctx, KEY_CLIP_ITEMS, list.take(MAX_CLIPS))
    }

    fun removeClipboardItem(ctx: Context, text: String) =
        writeList(ctx, KEY_CLIP_ITEMS, clipboardItems(ctx).filter { it != text })

    fun clearClipboardItems(ctx: Context) = sp(ctx).edit().remove(KEY_CLIP_ITEMS).apply()

    /** Pinned clips stay at the top of Clipboard and are never cleared or trimmed. Newest first. */
    fun pinnedClips(ctx: Context): List<String> = readList(ctx, KEY_PINNED_CLIPS)

    fun pinClip(ctx: Context, text: String) {
        val list = pinnedClips(ctx).filter { it != text }.toMutableList()
        list.add(0, text.take(MAX_CLIP_CHARS))
        writeList(ctx, KEY_PINNED_CLIPS, list.take(MAX_PINNED))
        writeList(ctx, KEY_CLIP_ITEMS, clipboardItems(ctx).filter { it != text })
    }

    /** Unpinning puts the text back in the normal history. */
    fun unpinClip(ctx: Context, text: String) {
        writeList(ctx, KEY_PINNED_CLIPS, pinnedClips(ctx).filter { it != text })
        addClipboardItem(ctx, text)
    }

    // ---- AI extras

    /** Rewrites fit the app being typed in (chat, email, work chat, social). */
    fun appAwareTone(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_APP_AWARE, true)

    fun setAppAwareTone(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(KEY_APP_AWARE, on).apply()

    /** The script the AI writes Bangla in: match the user's text, Bengali script, or Banglish. */
    fun aiBanglaScript(ctx: Context): BanglaScript = BanglaScript.of(sp(ctx).getString("ai_bangla_script", null))

    fun setAiBanglaScript(ctx: Context, script: BanglaScript) =
        sp(ctx).edit().putString("ai_bangla_script", script.key).apply()

    /** Dictation is cleaned up by the AI (fillers, punctuation, "no wait") before it goes in. */
    fun smartVoice(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_SMART_VOICE, true)

    fun setSmartVoice(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(KEY_SMART_VOICE, on).apply()

    /** Live translate also speaks the translation out loud (for talking face to face). */
    fun liveSpeakAloud(ctx: Context): Boolean = sp(ctx).getBoolean("live_speak_aloud", false)

    fun setLiveSpeakAloud(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("live_speak_aloud", on).apply()

    /** Live translate's target language (BCP-47 code). */
    fun liveLanguage(ctx: Context): String = sp(ctx).getString("live_language", "bn") ?: "bn"

    fun setLiveLanguage(ctx: Context, code: String) = sp(ctx).edit().putString("live_language", code).apply()

    /** The user's own toolbar buttons, in toolbar order. */
    fun customPrompts(ctx: Context): List<CustomPrompt> = readPairs(ctx, KEY_CUSTOM_PROMPTS, "label", "instruction")
        .map { (a, b) -> CustomPrompt(a, b) }

    fun setCustomPrompts(ctx: Context, list: List<CustomPrompt>) =
        writePairs(ctx, KEY_CUSTOM_PROMPTS, "label", "instruction", list.map { it.label to it.instruction })

    /** Text shortcuts, keys stored lowercase without the ";". */
    fun snippets(ctx: Context): List<Snippet> = readPairs(ctx, KEY_SNIPPETS, "key", "text")
        .map { (a, b) -> Snippet(a, b) }

    fun setSnippets(ctx: Context, list: List<Snippet>) =
        writePairs(ctx, KEY_SNIPPETS, "key", "text", list.map { it.key.lowercase() to it.text })

    private fun readPairs(ctx: Context, key: String, a: String, b: String): List<Pair<String, String>> {
        val raw = sp(ctx).getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getJSONObject(it).let { o -> o.getString(a) to o.getString(b) } }
        }.getOrDefault(emptyList())
    }

    private fun writePairs(ctx: Context, key: String, a: String, b: String, list: List<Pair<String, String>>) {
        val arr = JSONArray()
        list.forEach { (x, y) -> arr.put(JSONObject().put(a, x).put(b, y)) }
        sp(ctx).edit().putString(key, arr.toString()).apply()
    }

    // ---- keyboard size

    /** Key height in percent of normal (80..130). */
    fun keyboardHeight(ctx: Context): Int = sp(ctx).getInt(KEY_KB_HEIGHT, 100)

    fun setKeyboardHeight(ctx: Context, percent: Int) =
        sp(ctx).edit().putInt(KEY_KB_HEIGHT, percent.coerceIn(80, 130)).apply()

    /** Size of the key letters, symbols, icons and suggestions, in percent of normal (80..150). */
    fun keyLabelSize(ctx: Context): Int = sp(ctx).getInt(KEY_LABEL_SIZE, 100)

    fun setKeyLabelSize(ctx: Context, percent: Int) =
        sp(ctx).edit().putInt(KEY_LABEL_SIZE, percent.coerceIn(80, 150)).apply()

    /** Show the pressed letter in a bubble above the key. */
    fun keyPreview(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_KEY_PREVIEW, true)

    fun setKeyPreview(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(KEY_KEY_PREVIEW, on).apply()

    fun oneHanded(ctx: Context): OneHanded =
        runCatching { OneHanded.valueOf(sp(ctx).getString(KEY_ONE_HANDED, "") ?: "") }.getOrDefault(OneHanded.OFF)

    fun setOneHanded(ctx: Context, mode: OneHanded) = sp(ctx).edit().putString(KEY_ONE_HANDED, mode.name).apply()

    // ---- recently used emoji

    fun recentEmoji(ctx: Context): List<String> = readList(ctx, KEY_RECENT_EMOJI)

    /** How often each sticker/GIF (by file name) was sent: name to (count, last sent ms). */
    fun stickerUses(ctx: Context): Map<String, Pair<Int, Long>> = runCatching {
        val o = JSONObject(sp(ctx).getString("sticker_uses", null) ?: return emptyMap())
        o.keys().asSequence().associateWith { k ->
            val a = o.getJSONArray(k)
            a.getInt(0) to a.getLong(1)
        }
    }.getOrDefault(emptyMap())

    fun recordStickerUse(ctx: Context, name: String) {
        val uses = stickerUses(ctx).toMutableMap()
        val (count, _) = uses[name] ?: (0 to 0L)
        uses[name] = (count + 1) to System.currentTimeMillis()
        // Keep the list small: drop the least used once it grows past the cap.
        val kept = uses.entries.sortedWith(compareByDescending<Map.Entry<String, Pair<Int, Long>>> { it.value.first }
            .thenByDescending { it.value.second }).take(MAX_STICKER_USES)
        val o = JSONObject()
        kept.forEach { (k, v) -> o.put(k, JSONArray().put(v.first).put(v.second)) }
        sp(ctx).edit().putString("sticker_uses", o.toString()).apply()
    }

    /** Sticker/GIF tab view: true = "Most used", false = all, newest first. */
    fun stickersMostUsed(ctx: Context): Boolean = sp(ctx).getBoolean("stickers_most_used", true)
    fun setStickersMostUsed(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("stickers_most_used", on).apply()

    fun addRecentEmoji(ctx: Context, emoji: String) {
        val list = recentEmoji(ctx).filter { it != emoji }.toMutableList()
        list.add(0, emoji)
        writeList(ctx, KEY_RECENT_EMOJI, list.take(MAX_RECENT_EMOJI))
    }

    private fun readList(ctx: Context, key: String): List<String> {
        val raw = sp(ctx).getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }
        }.getOrDefault(emptyList())
    }

    private fun writeList(ctx: Context, key: String, list: List<String>) {
        val arr = org.json.JSONArray()
        list.forEach { arr.put(it) }
        sp(ctx).edit().putString(key, arr.toString()).apply()
    }

    fun hapticEnabled(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_HAPTIC_ENABLED, true)

    fun setHapticEnabled(ctx: Context, enabled: Boolean) =
        sp(ctx).edit().putBoolean(KEY_HAPTIC_ENABLED, enabled).apply()

    /** 0..100 */
    fun hapticIntensity(ctx: Context): Int = sp(ctx).getInt(KEY_HAPTIC_INTENSITY, 70)

    fun setHapticIntensity(ctx: Context, intensity: Int) =
        sp(ctx).edit().putInt(KEY_HAPTIC_INTENSITY, intensity.coerceIn(0, 100)).apply()

    /** True if any option in Keyboard Settings differs from its default value. */
    fun hasCustomKeyboardSettings(ctx: Context): Boolean =
        showNumberRow(ctx) ||
            !doubleSpacePeriod(ctx) ||
            keyboardLanguages(ctx) != setOf(KeyboardLanguage.BANGLA.code) ||
            !autocorrect(ctx) ||
            !wordSuggestions(ctx) ||
            !nextWordSuggestions(ctx) ||
            !clipboardHistoryEnabled(ctx) ||
            snippets(ctx).isNotEmpty() ||
            keyboardHeight(ctx) != 100 ||
            keyLabelSize(ctx) != 100 ||
            !keyPreview(ctx) ||
            oneHanded(ctx) != OneHanded.OFF ||
            keySound(ctx) != KeySound.CLASSIC ||
            keySoundVolume(ctx) != 60 ||
            !hapticEnabled(ctx) ||
            hapticIntensity(ctx) != 70 ||
            keyStyle(ctx) != KeyStyle.DEFAULT

    fun themeMode(ctx: Context): ThemeMode =
        runCatching { ThemeMode.valueOf(sp(ctx).getString(KEY_THEME_MODE, "") ?: "") }
            .getOrDefault(ThemeMode.SYSTEM)

    fun setThemeMode(ctx: Context, mode: ThemeMode) =
        sp(ctx).edit().putString(KEY_THEME_MODE, mode.name).apply()

    // ---------------------------------------------------------------- stats & sessions

    fun promptsUsed(ctx: Context): Int = sp(ctx).getInt(KEY_STAT_PROMPTS, 0)
    fun aiRewrites(ctx: Context): Int = sp(ctx).getInt(KEY_STAT_REWRITES, 0)
    fun micSessionsCount(ctx: Context): Int = sp(ctx).getInt(KEY_STAT_MIC, 0)

    fun recordRewrite(ctx: Context, styleLabel: String, original: String, rewritten: String) {
        val prefs = sp(ctx)
        prefs.edit()
            .putInt(KEY_STAT_REWRITES, prefs.getInt(KEY_STAT_REWRITES, 0) + 1)
            .putInt(KEY_STAT_PROMPTS, prefs.getInt(KEY_STAT_PROMPTS, 0) + 1)
            .apply()
        appendSession(
            ctx,
            SessionEntry(
                type = "rewrite",
                badge = styleLabel.replace("✨ ", ""),
                original = original.take(400),
                response = rewritten.take(600),
                timestampMs = System.currentTimeMillis(),
            ),
        )
    }

    fun recordMicSession(ctx: Context, spoken: String, aiResponse: String = "") {
        val prefs = sp(ctx)
        prefs.edit()
            .putInt(KEY_STAT_MIC, prefs.getInt(KEY_STAT_MIC, 0) + 1)
            .apply()
        appendSession(
            ctx,
            SessionEntry(
                type = "voice",
                badge = "Voice",
                original = spoken.take(400),
                response = aiResponse.take(600),
                timestampMs = System.currentTimeMillis(),
            ),
        )
    }

    fun sessions(ctx: Context): List<SessionEntry> {
        val raw = sp(ctx).getString(KEY_SESSIONS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                SessionEntry(
                    type = o.optString("type", "voice"),
                    badge = o.optString("badge", "Voice"),
                    original = o.optString("original", ""),
                    response = o.optString("response", ""),
                    timestampMs = o.optLong("ts", 0L),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun appendSession(ctx: Context, entry: SessionEntry) {
        val list = (listOf(entry) + sessions(ctx)).take(MAX_SESSIONS)
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(
                JSONObject()
                    .put("type", s.type)
                    .put("badge", s.badge)
                    .put("original", s.original)
                    .put("response", s.response)
                    .put("ts", s.timestampMs)
            )
        }
        sp(ctx).edit().putString(KEY_SESSIONS, arr.toString()).apply()
    }
}
