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
    private const val KEY_CLIP_ITEMS = "clipboard_history"
    private const val KEY_RECENT_EMOJI = "recent_emoji"
    private const val MAX_CLIPS = 25
    private const val MAX_CLIP_CHARS = 4000
    private const val MAX_RECENT_EMOJI = 32
    private const val KEY_HAPTIC_INTENSITY = "haptic_intensity"
    private const val KEY_THEME_MODE = "theme_mode"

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

    fun save(ctx: Context, provider: Provider, apiKey: String, model: String, role: String) {
        sp(ctx).edit()
            .putString(KEY_PROVIDER, provider.name)
            .putString(keyName(provider), apiKey.trim())
            .putString(modelName(provider), model.trim())
            .putString(KEY_ROLE, role.trim())
            .apply()
    }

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

    fun doubleSpacePeriod(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_DOUBLE_SPACE, true)

    fun setDoubleSpacePeriod(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(KEY_DOUBLE_SPACE, on).apply()

    // ---- autocorrect & word suggestions

    fun autocorrect(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_AUTOCORRECT, true)

    fun setAutocorrect(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(KEY_AUTOCORRECT, on).apply()

    fun wordSuggestions(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_SUGGESTIONS, true)

    fun setWordSuggestions(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(KEY_SUGGESTIONS, on).apply()

    /** Words the user kept (undid a correction or tapped the typed word): never corrected. */
    fun learnedWords(ctx: Context): Set<String> = sp(ctx).getStringSet(KEY_LEARNED, null).orEmpty()

    fun addLearnedWord(ctx: Context, word: String) {
        val updated = learnedWords(ctx).toMutableSet()
        if (!updated.add(word.lowercase())) return
        sp(ctx).edit().putStringSet(KEY_LEARNED, updated).apply()
    }

    fun clearLearnedWords(ctx: Context) = sp(ctx).edit().remove(KEY_LEARNED).apply()

    // ---- clipboard history (kept only on the phone)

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

    // ---- recently used emoji

    fun recentEmoji(ctx: Context): List<String> = readList(ctx, KEY_RECENT_EMOJI)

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
