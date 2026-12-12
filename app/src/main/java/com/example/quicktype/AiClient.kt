package com.example.quicktype

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The rewrite buttons shown on the keyboard toolbar. Add your own here. */
enum class RewriteStyle(val label: String, val instruction: String) {
    POLISH("✨ Polish", "Improve clarity, grammar and flow while keeping the original tone."),
    TRANSLATE("🌐 Translate", ""), // instruction built from the chosen language in AiClient.rewrite
    REPLY("💬 Reply", ""), // writes a reply to a copied message: AiClient.reply
    FORMAL("Formal", "Make it professional, clear and polite."),
    FRIENDLY("Friendly", "Make it warm, casual and friendly."),
    SHORTER("Shorter", "Make it as concise as possible without losing meaning."),
    FIX("Fix typos", "Only fix spelling, grammar and punctuation. Change nothing else."),
    ELABORATE("Elaborate", "Expand it into fuller, natural sentences: add helpful detail, but no new facts."),
    BULLETS("Bullets", "Turn it into a clean, short bullet list (one point per line, starting with \"• \")."),
    EMOJIFY("Emojify", "Keep the words, and add a few fitting emoji where they feel natural."),
    CONTINUE("Continue", "Return the text exactly as it is, followed by one or two sentences that naturally continue it."),
    TONE("Tone check", ""), // describes how the text sounds instead of rewriting it: AiClient.toneCheck
}

/** A one-tap toolbar button the user made in the QuickType app: a label and what the AI should do. */
data class CustomPrompt(val label: String, val instruction: String)

/**
 * The kind of app the user is typing in, worked out from its package name, so rewrites can
 * fit it (a chat message isn't an email). Only the package name is used: nothing is read
 * from the app.
 */
enum class AppKind(val hint: String) {
    CHAT("It is a chat message: keep it natural and conversational, no email-style greeting or sign-off."),
    EMAIL("It is an email: clear paragraphs are fine, and a greeting and sign-off if the text already has or needs them."),
    WORK_CHAT("It is a work chat message: crisp, friendly and professional, no email-style greeting or sign-off."),
    SOCIAL("It is a social media post or comment: short, natural and engaging."),
    ;

    companion object {
        private val BY_PACKAGE = mapOf(
            "com.whatsapp" to CHAT, "com.whatsapp.w4b" to CHAT, "org.telegram.messenger" to CHAT,
            "org.thoughtcrime.securesms" to CHAT, "com.facebook.orca" to CHAT, "com.viber.voip" to CHAT,
            "com.google.android.apps.messaging" to CHAT, "com.samsung.android.messaging" to CHAT,
            "com.discord" to CHAT, "com.snapchat.android" to CHAT, "com.instagram.android" to CHAT,
            "com.google.android.gm" to EMAIL, "com.microsoft.office.outlook" to EMAIL,
            "com.samsung.android.email.provider" to EMAIL, "ch.protonmail.android" to EMAIL,
            "com.yahoo.mobile.client.android.mail" to EMAIL, "com.fsck.k9" to EMAIL,
            "com.Slack" to WORK_CHAT, "com.microsoft.teams" to WORK_CHAT, "com.google.android.apps.dynamite" to WORK_CHAT,
            "com.linkedin.android" to SOCIAL, "com.twitter.android" to SOCIAL, "com.facebook.katana" to SOCIAL,
            "com.reddit.frontpage" to SOCIAL, "com.zhiliaoapp.musically" to SOCIAL, "com.instagram.barcelona" to SOCIAL,
        )

        fun of(packageName: String?): AppKind? = packageName?.let { BY_PACKAGE[it] }
    }
}

/** Languages offered by the Translate button: label shown on the keyboard -> name given to the AI. */
val TRANSLATE_LANGUAGES: List<Pair<String, String>> = listOf(
    "Hungarian" to "Hungarian",
    "Arabic" to "Arabic (Modern Standard Arabic in Arabic script, unless the text is clearly in a dialect)",
    "Bangla" to "Bengali (Bangla), written in Bengali script",
    "German" to "German",
    "Spanish" to "Spanish",
    "Finnish" to "Finnish",
)

/**
 * Where rewrites are sent. GPT, Gemini, OpenRouter and OpenCode all speak the OpenAI
 * Chat Completions format, so they share one client: [chatUrl] and [modelsUrl] are set for those.
 */
enum class Provider(
    val label: String,
    val tagline: String,
    val defaultModel: String,
    val keyHint: String,
    val chatUrl: String? = null,
    val modelsUrl: String? = null,
) {
    OLLAMA("Ollama Cloud", "Fast · Open cloud models", "gpt-oss:20b", "Paste your Ollama key"),
    ANTHROPIC("Anthropic", "Claude · Nuanced tone", "claude-haiku-5-5", "sk-ant-..."),
    OPENAI(
        "GPT", "OpenAI · GPT models", "gpt-6.2-astra", "sk-...",
        "https://api.openai.com/v1/chat/completions", "https://api.openai.com/v1/models",
    ),
    GEMINI(
        "Gemini", "Google · Strong multilingual", "gemini-3.8-flash", "Paste your Gemini key",
        "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        "https://generativelanguage.googleapis.com/v1beta/openai/models",
    ),
    OPENROUTER(
        "OpenRouter", "Hundreds of models", "openrouter/auto", "sk-or-...",
        "https://openrouter.ai/api/v1/chat/completions", "https://openrouter.ai/api/v1/models",
    ),
    OPENCODE(
        "OpenCode", "OpenCode · Open models", "glm-5.3", "Paste your OpenCode key",
        "https://opencode.ai/inference/openai/v1/chat/completions", "https://opencode.ai/inference/v1/models",
    );

    /** Whether the user picks from a fetched model list (otherwise the model name is typed). */
    val listsModels get() = this != ANTHROPIC
}

/**
 * Calls the AI provider directly with the user's own key.
 * Fine for a personal app; if you ever share the app, move these calls
 * to a small server of your own so the key isn't on the phone.
 *
 * All functions are blocking - call them from a background thread.
 */
object AiClient {
    private const val ANTHROPIC_URL = "https://api.anthropic.com/v1/messages"
    private const val ANTHROPIC_VERSION = "2023-06-01"
    private const val OLLAMA_BASE = "https://ollama.com/api"
    private const val USER_AGENT = "QuickType-Android"

    /** A provider, key and model to send a request to. */
    class Target(val provider: Provider, val apiKey: String, val model: String)

    /** Who is asking and for what: the same for every call made from one keyboard action. */
    class Request(
        val provider: Provider,
        val apiKey: String,
        val model: String,
        val role: String,
        /** The app being typed in, or null when unknown or when the user turned this off. */
        val app: AppKind? = null,
        /** Called on the network thread with the answer so far, as it streams in. */
        val onPartial: ((String) -> Unit)? = null,
        /** Where Translate goes, when it differs from the main provider or model; null = same as above. */
        val translation: Target? = null,
    ) {
        /** This request sent to the Translate provider and model instead of the main ones. */
        fun forTranslation(): Request {
            val t = translation ?: return this
            if (t.apiKey.isBlank()) throw IOException("Add your ${t.provider.label} API key for Translate in AI settings")
            if (t.provider == provider && t.apiKey == apiKey && t.model == model) return this
            return Request(t.provider, t.apiKey, t.model, role, app, onPartial)
        }

        val about get() = if (role.isNotBlank()) " The writer describes themselves as: $role." else ""
        val appHint get() = app?.let { " ${it.hint}" }.orEmpty()
    }

    /** Rewrites [text] with a toolbar style, or with [instruction] for a custom button. */
    fun rewrite(
        req: Request, style: RewriteStyle?, text: String,
        translateTo: String = "English", instruction: String? = null,
    ): String {
        val system = when (style) {
            RewriteStyle.TRANSLATE ->
                "You are an expert translator. Translate the message someone typed on their phone keyboard" +
                    " into $translateTo, the way a native speaker would naturally write it." +
                    " The message may be casual, contain typos or slang, or mix languages, including other" +
                    " languages typed in Latin letters (such as Hindi, Urdu or Bangla written in English letters):" +
                    " work out what the writer means first, then translate that meaning." +
                    " Translate the meaning, not word for word: use the natural phrasing and idioms of" +
                    " $translateTo rather than literal ones, with correct grammar, spelling and punctuation." +
                    " Match the original's tone and formality (casual stays casual, polite stays polite)," +
                    " and pick the formal or informal 'you' to match it." +
                    " Keep names, numbers, links, emoji and line breaks as they are, and add nothing that is not in the original (no extra emoji, greetings or sign-offs)." +
                    " If it is already in $translateTo, just fix any mistakes." +
                    req.about +
                    " Reply with ONLY the translation - no quotes, no notes, no preamble, no explanation."
            // Fixing typos must not change the style, so the app hint is left out.
            RewriteStyle.FIX ->
                "You rewrite text that someone typed on their phone keyboard. " + style.instruction + req.about +
                    " Keep the same language as the input." +
                    " Reply with ONLY the corrected text - no quotes, no preamble, no explanation."
            else ->
                "You rewrite text that someone typed on their phone keyboard. " +
                    (instruction ?: style?.instruction.orEmpty()) + req.about + req.appHint +
                    " Keep the same language as the input and keep the meaning." +
                    " Reply with ONLY the rewritten text - no quotes, no preamble, no explanation."
        }
        return complete(if (style == RewriteStyle.TRANSLATE) req.forTranslation() else req, system, text)
    }

    /** Says in a sentence or two how [text] is likely to come across, with one tip if needed. */
    fun toneCheck(req: Request, text: String): String {
        val system = "Someone typed this message on their phone and wants to know how it will come across" +
            " before sending it." + req.about + req.appHint +
            " In at most two short sentences, say how it sounds (for example friendly, blunt, formal, unclear)" +
            " and, only if it could land badly, one concrete tip. Answer in the same language as the message." +
            " No preamble."
        return complete(req, system, text)
    }

    /**
     * Writes a reply to [message] (copied from another app). [guide] is what the user wants to say,
     * if they typed it; [draft] is what is already in their text box.
     */
    fun reply(req: Request, message: String, guide: String, draft: String): String {
        val system = "You write a reply for someone on their phone. They copied the message they are answering." +
            req.about + req.appHint +
            " Reply in the same language as the message, sound like a real person and keep it short unless" +
            " the message needs more. Reply with ONLY the reply text - no quotes, no preamble, no explanation."
        val user = buildString {
            append("Message I received:\n").append(message)
            if (guide.isNotBlank()) append("\n\nWhat I want to say: ").append(guide)
            if (draft.isNotBlank()) append("\n\nMy draft so far (improve it into the reply):\n").append(draft)
        }
        return complete(req, system, user)
    }

    /**
     * Cleans up dictated text: fillers out, punctuation in, spoken corrections applied
     * ("Tuesday, no wait, Wednesday" -> "Wednesday"). Never answers or adds anything.
     */
    fun cleanDictation(req: Request, spoken: String): String {
        val system = "You clean up text that someone dictated with their voice on their phone." +
            " Remove filler words (um, uh, like, you know) and false starts, add punctuation and capitals," +
            " and apply spoken self-corrections (\"Tuesday, no wait, Wednesday\" becomes \"Wednesday\")." +
            " Keep their words, meaning and language; do not answer it, summarise it or add anything." +
            " Reply with ONLY the cleaned text."
        return complete(req, system, spoken)
    }

    /**
     * A free-form prompt typed in the keyboard's "Type here…" bar.
     * With [text]: apply the instruction to it. Without: write new text from the prompt.
     */
    fun prompt(req: Request, instruction: String, text: String): String {
        val tail = " Reply with ONLY the text to put in their text box - no quotes, no preamble, no explanation."
        return if (text.isNotBlank()) {
            val system = "You edit text that someone typed on their phone keyboard by following their instruction." +
                req.about + req.appHint + " Unless the instruction says otherwise, keep the same language as the text." + tail
            complete(req, system, "Instruction: $instruction\n\nText:\n$text")
        } else {
            val system = "You write text for someone typing on their phone keyboard, following their request " +
                "(for example a message, reply, or note)." + req.about + req.appHint + tail
            complete(req, system, instruction)
        }
    }

    private fun complete(req: Request, system: String, user: String): String {
        val sink = req.onPartial
        val emit: ((String) -> Unit)? = if (sink == null) null else { raw -> visible(raw)?.let(sink) }
        val out = when (req.provider) {
            Provider.OLLAMA -> ollamaChat(req.apiKey, req.model, system, user, emit)
            Provider.ANTHROPIC -> anthropicMessage(req.apiKey, req.model, system, user, emit)
            else -> openAiChat(req.provider.chatUrl!!, req.apiKey, req.model, system, user, emit)
        }
        return cleanUp(out)
    }

    /** The part of a streaming answer that can be shown: reasoning in <think> tags is hidden. */
    private fun visible(raw: String): String? {
        val open = raw.lastIndexOf("<think>")
        if (open >= 0 && raw.indexOf("</think>", open) < 0) {
            return raw.substring(0, open).replace(Regex("(?s)<think>.*?</think>"), "").trim().ifEmpty { null }
        }
        return cleanUp(raw).ifEmpty { null }
    }

    /** Model names available on Ollama Cloud (the list is public; no key needed). */
    fun listOllamaModels(): List<String> {
        val json = JSONObject(request("GET", "$OLLAMA_BASE/tags", emptyMap(), null))
        val models = json.getJSONArray("models")
        return (0 until models.length()).map { models.getJSONObject(it).getString("name") }.sorted()
    }

    /**
     * Model names for [provider]. Ollama's list is public; the OpenAI-style providers return
     * {"data":[{"id":...}]} and, except OpenRouter and OpenCode, need the key to list.
     */
    fun listModels(provider: Provider, apiKey: String): List<String> {
        if (provider == Provider.OLLAMA) return listOllamaModels()
        val url = provider.modelsUrl ?: return emptyList()
        if (apiKey.isBlank() && (provider == Provider.OPENAI || provider == Provider.GEMINI)) {
            throw IOException("paste your ${provider.label} API key first")
        }
        val headers = if (apiKey.isNotBlank()) mapOf("Authorization" to "Bearer ${apiKey.trim()}") else emptyMap()
        val data = JSONObject(request("GET", url, headers, null)).getJSONArray("data")
        return (0 until data.length())
            .map { data.getJSONObject(it).optString("id") }
            // Gemini lists ids as "models/gemini-..."; the chat endpoint takes the bare name.
            .map { it.removePrefix("models/") }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
    }

    // ---------------------------------------------------------------- providers

    /**
     * OpenAI Chat Completions, used by GPT, Gemini, OpenRouter and OpenCode. Streaming sends
     * server-sent events: data: {"choices":[{"delta":{"content":"..."}}]} and finally data: [DONE].
     */
    private fun openAiChat(
        url: String, apiKey: String, model: String, system: String, text: String, emit: ((String) -> Unit)?,
    ): String {
        val body = JSONObject()
            .put("model", model)
            .put("stream", emit != null)
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", text))
            )
        val headers = mapOf("Authorization" to "Bearer ${apiKey.trim()}")
        if (emit == null) {
            val json = JSONObject(request("POST", url, headers, body))
            return json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
        }
        val out = StringBuilder()
        stream("POST", url, headers, body) { line ->
            if (!line.startsWith("data:")) return@stream
            val data = line.substring(5).trim()
            if (data.isEmpty() || data == "[DONE]") return@stream
            val json = runCatching { JSONObject(data) }.getOrNull() ?: return@stream
            json.optJSONObject("error")?.let { throw IOException(it.optString("message").ifBlank { it.toString() }) }
            val piece = json.optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("delta")?.optString("content").orEmpty()
            if (piece.isNotEmpty() && piece != "null") {
                out.append(piece)
                emit(out.toString())
            }
        }
        return out.toString()
    }

    /** Ollama streams one JSON object per line: {"message":{"content":"..."},"done":false}. */
    private fun ollamaChat(apiKey: String, model: String, system: String, text: String, emit: ((String) -> Unit)?): String {
        val body = JSONObject()
            .put("model", model)
            .put("stream", emit != null)
            // No reasoning step: faster replies. Models that can't turn it off use their lowest level.
            .put("think", false)
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", text))
            )
        val headers = mapOf("Authorization" to "Bearer $apiKey")
        if (emit == null) {
            val response = request("POST", "$OLLAMA_BASE/chat", headers, body)
            return JSONObject(response).getJSONObject("message").optString("content")
        }
        val out = StringBuilder()
        stream("POST", "$OLLAMA_BASE/chat", headers, body) { line ->
            if (line.isBlank()) return@stream
            val json = JSONObject(line)
            json.optString("error").takeIf { it.isNotBlank() }?.let { throw IOException(it) }
            val piece = json.optJSONObject("message")?.optString("content").orEmpty()
            if (piece.isNotEmpty()) {
                out.append(piece)
                emit(out.toString())
            }
        }
        return out.toString()
    }

    /**
     * Anthropic streams server-sent events; the text comes in "content_block_delta" events
     * as {"delta":{"type":"text_delta","text":"..."}}.
     */
    private fun anthropicMessage(apiKey: String, model: String, system: String, text: String, emit: ((String) -> Unit)?): String {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 1024)
            .put("system", system)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", text)))
        val headers = mapOf("x-api-key" to apiKey, "anthropic-version" to ANTHROPIC_VERSION)
        if (emit != null) {
            body.put("stream", true)
            val out = StringBuilder()
            stream("POST", ANTHROPIC_URL, headers, body) { line ->
                if (!line.startsWith("data:")) return@stream
                val json = runCatching { JSONObject(line.substring(5).trim()) }.getOrNull() ?: return@stream
                when (json.optString("type")) {
                    "content_block_delta" -> {
                        val delta = json.optJSONObject("delta")
                        if (delta?.optString("type") == "text_delta") {
                            out.append(delta.optString("text"))
                            emit(out.toString())
                        }
                    }
                    "error" -> throw IOException(json.optJSONObject("error")?.optString("message") ?: "stream error")
                }
            }
            return out.toString()
        }
        val response = request("POST", ANTHROPIC_URL, headers, body)
        val content = JSONObject(response).getJSONArray("content")
        val out = StringBuilder()
        for (i in 0 until content.length()) {
            val block = content.getJSONObject(i)
            if (block.optString("type") == "text") out.append(block.getString("text"))
        }
        return out.toString()
    }

    // ---------------------------------------------------------------- helpers

    /** Some open models still wrap reasoning in <think> tags inside the answer; drop it. */
    private fun cleanUp(text: String): String =
        text.replace(Regex("(?s)<think>.*?</think>"), "").trim()

    private fun request(method: String, url: String, headers: Map<String, String>, body: JSONObject?): String {
        val conn = open(method, url, headers, body)
        try {
            body?.let { b -> conn.outputStream.use { it.write(b.toString().toByteArray(Charsets.UTF_8)) } }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("HTTP $code: ${errorMessage(response)}")
            return response
        } finally {
            conn.disconnect()
        }
    }

    /** Like [request], but hands each line of the answer to [onLine] as it arrives. */
    private fun stream(
        method: String, url: String, headers: Map<String, String>, body: JSONObject,
        onLine: (String) -> Unit,
    ) {
        val conn = open(method, url, headers, body)
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val response = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                throw IOException("HTTP $code: ${errorMessage(response)}")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) onLine(reader.readLine() ?: break)
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun open(method: String, url: String, headers: Map<String, String>, body: JSONObject?): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("content-type", "application/json")
            // ollama.com rejects Android's default "Dalvik/..." user agent with a 403 page.
            setRequestProperty("User-Agent", USER_AGENT)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            doOutput = body != null
        }

    /** Anthropic/OpenAI: {"error":{"message":...}}  Ollama: {"error":"..."}  Gemini: [{"error":{"message":...}}] */
    private fun errorMessage(response: String): String = runCatching {
        val text = response.trim()
        val json = if (text.startsWith("[")) JSONArray(text).getJSONObject(0) else JSONObject(text)
        json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: json.getString("error")
    }.getOrElse {
        if (response.trimStart().startsWith("<")) "the server sent a web page instead of an answer"
        else response.take(200)
    }
}
