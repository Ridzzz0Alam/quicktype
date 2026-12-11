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
    FORMAL("Formal", "Make it professional, clear and polite."),
    FRIENDLY("Friendly", "Make it warm, casual and friendly."),
    SHORTER("Shorter", "Make it as concise as possible without losing meaning."),
    FIX("Fix typos", "Only fix spelling, grammar and punctuation. Change nothing else."),
}

/** Languages offered by the Translate button: label shown on the keyboard -> name given to the AI. */
val TRANSLATE_LANGUAGES: List<Pair<String, String>> = listOf(
    "Hungarian" to "Hungarian",
    "Arabic" to "Arabic",
    "Bangla" to "Bengali (Bangla)",
    "German" to "German",
    "Spanish" to "Spanish",
    "Finnish" to "Finnish",
)

/** Where rewrites are sent. */
enum class Provider(val label: String, val defaultModel: String, val keyHint: String) {
    OLLAMA("Ollama Cloud", "gpt-oss:20b", "Paste your Ollama key"),
    ANTHROPIC("Anthropic", "claude-haiku-5-5", "sk-ant-..."),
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

    fun rewrite(
        provider: Provider, apiKey: String, model: String, role: String,
        style: RewriteStyle, text: String, translateTo: String = "English",
    ): String {
        val about = if (role.isNotBlank()) " The writer describes themselves as: $role." else ""
        val system = if (style == RewriteStyle.TRANSLATE) {
            "You translate text that someone typed on their phone keyboard into $translateTo." +
                " Keep the meaning, tone and formatting. If it is already in $translateTo, just fix any mistakes." +
                about +
                " Reply with ONLY the translation - no quotes, no preamble, no explanation."
        } else {
            "You rewrite text that someone typed on their phone keyboard. " +
                style.instruction + about +
                " Keep the same language as the input and keep the meaning." +
                " Reply with ONLY the rewritten text - no quotes, no preamble, no explanation."
        }

        return complete(provider, apiKey, model, system, text)
    }

    /**
     * A free-form prompt typed in the keyboard's "Type here…" bar.
     * With [text]: apply the instruction to it. Without: write new text from the prompt.
     */
    fun prompt(
        provider: Provider, apiKey: String, model: String, role: String,
        instruction: String, text: String,
    ): String {
        val about = if (role.isNotBlank()) " The writer describes themselves as: $role." else ""
        val tail = " Reply with ONLY the text to put in their text box - no quotes, no preamble, no explanation."
        return if (text.isNotBlank()) {
            val system = "You edit text that someone typed on their phone keyboard by following their instruction." +
                about + " Unless the instruction says otherwise, keep the same language as the text." + tail
            complete(provider, apiKey, model, system, "Instruction: $instruction\n\nText:\n$text")
        } else {
            val system = "You write text for someone typing on their phone keyboard, following their request " +
                "(for example a message, reply, or note)." + about + tail
            complete(provider, apiKey, model, system, instruction)
        }
    }

    private fun complete(provider: Provider, apiKey: String, model: String, system: String, user: String): String {
        val out = when (provider) {
            Provider.OLLAMA -> ollamaChat(apiKey, model, system, user)
            Provider.ANTHROPIC -> anthropicMessage(apiKey, model, system, user)
        }
        return cleanUp(out)
    }

    /** Model names available on Ollama Cloud (the list is public; no key needed). */
    fun listOllamaModels(): List<String> {
        val json = JSONObject(request("GET", "$OLLAMA_BASE/tags", emptyMap(), null))
        val models = json.getJSONArray("models")
        return (0 until models.length()).map { models.getJSONObject(it).getString("name") }.sorted()
    }

    // ---------------------------------------------------------------- providers

    private fun ollamaChat(apiKey: String, model: String, system: String, text: String): String {
        val body = JSONObject()
            .put("model", model)
            .put("stream", false)
            // No reasoning step: faster replies. Models that can't turn it off use their lowest level.
            .put("think", false)
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", text))
            )
        val response = request(
            "POST", "$OLLAMA_BASE/chat",
            mapOf("Authorization" to "Bearer $apiKey"),
            body,
        )
        return JSONObject(response).getJSONObject("message").optString("content")
    }

    private fun anthropicMessage(apiKey: String, model: String, system: String, text: String): String {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 1024)
            .put("system", system)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", text)))
        val response = request(
            "POST", ANTHROPIC_URL,
            mapOf("x-api-key" to apiKey, "anthropic-version" to ANTHROPIC_VERSION),
            body,
        )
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
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("content-type", "application/json")
            // ollama.com rejects Android's default "Dalvik/..." user agent with a 403 page.
            setRequestProperty("User-Agent", USER_AGENT)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            doOutput = body != null
        }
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

    /** Anthropic: {"error":{"message":...}}  Ollama: {"error":"..."} */
    private fun errorMessage(response: String): String = runCatching {
        val json = JSONObject(response)
        json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: json.getString("error")
    }.getOrElse {
        if (response.trimStart().startsWith("<")) "the server sent a web page instead of an answer"
        else response.take(200)
    }
}
