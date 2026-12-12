package com.example.quicktype

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.log10
import kotlin.math.sqrt

/** Languages Live translate can speak into: label to BCP-47 code. */
val LIVE_LANGUAGES: List<Pair<String, String>> = listOf(
    "English" to "en",
    "Hungarian" to "hu",
    "Bangla" to "bn",
    "Arabic" to "ar",
    "German" to "de",
    "Spanish" to "es",
    "Finnish" to "fi",
)

/**
 * Speak in any language and get it translated as you talk, with Gemini's Live API
 * (gemini-3.5-live-translate-preview). The microphone streams 16 kHz PCM up a WebSocket;
 * the model sends back the translation as text (typed into the field) and as speech
 * (played only when [speakAloud] is on).
 *
 * All callbacks run on the main thread. Call [stop] to finish (the last words are still
 * translated) or [cancel] to drop everything at once.
 */
class LiveTranslator(
    private val apiKey: String,
    private val targetLanguage: String,
    @Volatile var speakAloud: Boolean,
    private val listener: Listener,
) {
    interface Listener {
        /** Connected: the user can start talking. */
        fun onReady()
        /** More of what the user said (as heard, in their language). */
        fun onHeard(text: String)
        /** More of the translation. */
        fun onTranslated(text: String)
        /** The model finished translating one thing the user said. */
        fun onTurnComplete()
        /** Microphone level, in the same range as SpeechRecognizer's rmsdB. */
        fun onLevel(rmsDb: Float)
        fun onError(message: String)
        /** The session is over (after [stop], [cancel] or an error). */
        fun onClosed()
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var socket: MiniWebSocket? = null
    @Volatile private var recording = false
    @Volatile private var closed = false
    private var recorder: AudioRecord? = null
    private val playback = LinkedBlockingQueue<ByteArray>()
    private var player: AudioTrack? = null

    fun start() {
        Thread({ run() }, "QuickType-live").start()
    }

    /** Stops listening; whatever was already said is still translated, then the session closes. */
    fun stop() {
        if (closed || !recording) return cancel()
        recording = false
        runCatching { socket?.sendText("""{"realtimeInput":{"audioStreamEnd":true}}""") }
        // Give the model a moment to finish the last sentence.
        main.postDelayed({ cancel() }, FINISH_GRACE_MS)
    }

    /** Ends the session right away. */
    fun cancel() {
        if (closed) return
        closed = true
        recording = false
        socket?.close()
        playback.clear()
        playback.offer(ByteArray(0)) // wakes the player thread so it can exit
        main.post { listener.onClosed() }
    }

    private fun fail(message: String) {
        if (closed) return
        android.util.Log.w(TAG, "failed: $message")
        main.post { listener.onError(message) }
        cancel()
    }

    private fun run() {
        val ws = try {
            MiniWebSocket.connect(HOST, PATH + URLEncoder.encode(apiKey, "UTF-8"))
        } catch (e: IOException) {
            return fail("Couldn't connect: ${e.message ?: "no connection"}")
        }
        socket = ws
        android.util.Log.i(TAG, "connected")
        if (closed) return ws.close()
        val setup = JSONObject().put(
            "setup",
            JSONObject()
                .put("model", "models/$MODEL")
                // The transcripts go on "setup" itself; the live API refuses them inside generationConfig.
                .put("inputAudioTranscription", JSONObject())
                .put("outputAudioTranscription", JSONObject())
                .put(
                    "generationConfig",
                    JSONObject()
                        .put("responseModalities", org.json.JSONArray().put("AUDIO"))
                        .put("translationConfig", JSONObject().put("targetLanguageCode", targetLanguage)),
                ),
        )
        try {
            ws.sendText(setup.toString())
            readLoop(ws)
        } catch (e: IOException) {
            if (!closed) fail(ws.closeReason?.let { friendly(it) } ?: "Connection lost: ${e.message}")
        }
        android.util.Log.i(TAG, "socket ended, reason=${ws.closeReason}")
        if (!closed) {
            ws.closeReason?.let { fail(friendly(it)) } ?: cancel()
        }
    }

    private fun readLoop(ws: MiniWebSocket) {
        while (!closed) {
            val msg = ws.receive() ?: break
            val json = runCatching { JSONObject(msg) }.getOrNull() ?: continue
            if (json.has("setupComplete")) {
                android.util.Log.i(TAG, "setup complete")
                onSetupComplete()
            }
            json.optJSONObject("error")?.let { return fail(it.optString("message", "Gemini error")) }
            val content = json.optJSONObject("serverContent") ?: continue
            content.optJSONObject("inputTranscription")?.optString("text")
                ?.takeIf { it.isNotEmpty() }?.let { t -> main.post { if (!closed) listener.onHeard(t) } }
            if (content.optBoolean("turnComplete")) android.util.Log.i(TAG, "turn complete")
            content.optJSONObject("outputTranscription")?.optString("text")
                ?.takeIf { it.isNotEmpty() }?.let { t -> main.post { if (!closed) listener.onTranslated(t) } }
            content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val data = parts.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data") ?: continue
                    if (speakAloud && data.isNotEmpty()) playback.offer(Base64.decode(data, Base64.DEFAULT))
                }
            }
            if (content.optBoolean("turnComplete")) main.post { if (!closed) listener.onTurnComplete() }
        }
    }

    private fun onSetupComplete() {
        if (recording || closed) return
        val rec = openRecorder() ?: return fail("Couldn't open the microphone")
        recorder = rec
        recording = true
        Thread({ recordLoop(rec) }, "QuickType-live-mic").start()
        Thread({ playLoop() }, "QuickType-live-speaker").start()
        main.post { if (!closed) listener.onReady() }
    }

    @SuppressLint("MissingPermission") // checked by the keyboard before starting
    private fun openRecorder(): AudioRecord? = runCatching {
        val min = AudioRecord.getMinBufferSize(IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // VOICE_COMMUNICATION turns on echo cancelling, so a translation spoken aloud isn't heard again.
        AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, IN_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK_BYTES * 4),
        ).takeIf { it.state == AudioRecord.STATE_INITIALIZED }
    }.getOrNull()

    private fun recordLoop(rec: AudioRecord) {
        val buf = ByteArray(CHUNK_BYTES)
        try {
            rec.startRecording()
            while (recording && !closed) {
                var filled = 0
                while (filled < buf.size && recording) {
                    val n = rec.read(buf, filled, buf.size - filled)
                    if (n <= 0) break
                    filled += n
                }
                if (filled == 0) break
                val level = level(buf, filled)
                main.post { if (!closed) listener.onLevel(level) }
                val b64 = Base64.encodeToString(buf, 0, filled, Base64.NO_WRAP)
                socket?.sendText("""{"realtimeInput":{"audio":{"data":"$b64","mimeType":"audio/pcm;rate=$IN_RATE"}}}""")
            }
        } catch (e: IOException) {
            fail("Connection lost: ${e.message}")
        } catch (e: IllegalStateException) {
            fail("Couldn't use the microphone")
        } finally {
            runCatching { rec.stop() }
            rec.release()
            main.post { listener.onLevel(-2f) }
        }
    }

    private fun playLoop() {
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(OUT_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(
                    AudioTrack.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) * 2,
                )
                .build()
        }.getOrNull() ?: return
        player = track
        try {
            track.play()
            while (!closed) {
                val pcm = playback.take()
                if (closed) break
                if (pcm.isNotEmpty() && speakAloud) track.write(pcm, 0, pcm.size)
            }
        } catch (_: InterruptedException) {
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    /** Microphone level mapped to SpeechRecognizer's rough rmsdB range (-2 quiet .. 10 loud). */
    private fun level(buf: ByteArray, len: Int): Float {
        var sum = 0.0
        var i = 0
        while (i + 1 < len) {
            val s = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toDouble()
            sum += s * s
            i += 2
        }
        val rms = sqrt(sum / maxOf(1, len / 2))
        val dbfs = if (rms < 1) -90.0 else 20 * log10(rms / 32768.0)
        return ((dbfs + 60) / 5 - 2).toFloat().coerceIn(-2f, 10f)
    }

    /** Close reasons from the server, made readable. */
    private fun friendly(reason: String): String = when {
        reason.contains("API key", ignoreCase = true) -> "Gemini rejected the API key"
        reason.contains("not found", ignoreCase = true) || reason.contains("not supported", ignoreCase = true) ->
            "Live translate isn't available for this Gemini key ($reason)"
        reason.contains("quota", ignoreCase = true) -> "Gemini quota used up - try again later"
        else -> reason
    }

    companion object {
        const val MODEL = "gemini-3.5-live-translate-preview"
        private const val TAG = "QuickTypeLive"
        private const val HOST = "generativelanguage.googleapis.com"
        private const val PATH =
            "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key="
        private const val IN_RATE = 16_000
        private const val OUT_RATE = 24_000
        /** 100 ms of 16-bit mono audio at 16 kHz. */
        private const val CHUNK_BYTES = IN_RATE * 2 / 10
        private const val FINISH_GRACE_MS = 2_500L
    }
}

/**
 * A small WebSocket client (RFC 6455) over TLS: enough for the Live API's JSON messages.
 * Android has no WebSocket class of its own and the app uses no libraries.
 */
class MiniWebSocket private constructor(private val sock: SSLSocket) {
    private val input: InputStream = BufferedInputStream(sock.inputStream)
    private val output: OutputStream = sock.outputStream
    private val random = SecureRandom()
    @Volatile private var open = true
    /** The reason the server gave when it closed the connection, if any. */
    @Volatile var closeReason: String? = null
        private set

    /** Sends one text message. Thread-safe. */
    @Synchronized
    fun sendText(text: String) = sendFrame(OP_TEXT, text.toByteArray(Charsets.UTF_8))

    /** The next text or binary message as a string, or null once the connection is closed. Blocking. */
    fun receive(): String? {
        val message = ByteArrayOutputStream()
        while (open) {
            val b0 = input.read()
            val b1 = input.read()
            if (b0 < 0 || b1 < 0) return null.also { open = false }
            val fin = b0 and 0x80 != 0
            val op = b0 and 0x0F
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) len = ((readByte() shl 8) or readByte()).toLong()
            else if (len == 127L) {
                len = 0
                repeat(8) { len = (len shl 8) or readByte().toLong() }
            }
            if (len > MAX_MESSAGE) throw IOException("Message too large")
            val mask = if (b1 and 0x80 != 0) ByteArray(4).also { readFully(it) } else null
            val payload = ByteArray(len.toInt()).also { readFully(it) }
            if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (op) {
                OP_CLOSE -> {
                    if (payload.size > 2) closeReason = String(payload, 2, payload.size - 2, Charsets.UTF_8)
                    close()
                    return null
                }
                OP_PING -> synchronized(this) { sendFrame(OP_PONG, payload) }
                OP_PONG -> Unit
                else -> {
                    message.write(payload)
                    if (message.size() > MAX_MESSAGE) throw IOException("Message too large")
                    if (fin) return message.toString("UTF-8")
                }
            }
        }
        return null
    }

    fun close() {
        if (!open) return
        open = false
        runCatching { synchronized(this) { sendFrame(OP_CLOSE, byteArrayOf(0x03, 0xE8.toByte())) } } // 1000 normal
        runCatching { sock.close() }
    }

    private fun sendFrame(op: Int, payload: ByteArray) {
        if (!open && op != OP_CLOSE) throw IOException("Connection closed")
        val header = ByteArrayOutputStream(14)
        header.write(0x80 or op)
        when {
            payload.size < 126 -> header.write(0x80 or payload.size)
            payload.size <= 0xFFFF -> {
                header.write(0x80 or 126)
                header.write(payload.size shr 8)
                header.write(payload.size and 0xFF)
            }
            else -> {
                header.write(0x80 or 127)
                for (shift in 56 downTo 0 step 8) header.write(((payload.size.toLong() shr shift) and 0xFF).toInt())
            }
        }
        val mask = ByteArray(4).also { random.nextBytes(it) }
        header.write(mask)
        val masked = ByteArray(payload.size) { (payload[it].toInt() xor mask[it % 4].toInt()).toByte() }
        output.write(header.toByteArray())
        output.write(masked)
        output.flush()
    }

    private fun readByte(): Int {
        val b = input.read()
        if (b < 0) throw IOException("Connection closed")
        return b
    }

    private fun readFully(buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) throw IOException("Connection closed")
            off += n
        }
    }

    companion object {
        private const val OP_TEXT = 1
        private const val OP_CLOSE = 8
        private const val OP_PING = 9
        private const val OP_PONG = 10
        private const val MAX_MESSAGE = 8L * 1024 * 1024

        /** Opens wss://[host][path]. Blocking. */
        fun connect(host: String, path: String): MiniWebSocket {
            val plain = Socket().apply { connect(InetSocketAddress(host, 443), 10_000) }
            val sock = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(plain, host, 443, true) as SSLSocket
            sock.soTimeout = 15_000
            sock.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, sock.session)) {
                sock.close()
                throw IOException("Secure connection check failed")
            }
            val key = Base64.encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP)
            val request = "GET $path HTTP/1.1\r\n" +
                "Host: $host\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\n" +
                "Sec-WebSocket-Version: 13\r\n" +
                "User-Agent: QuickType-Android\r\n\r\n"
            sock.outputStream.apply { write(request.toByteArray(Charsets.UTF_8)); flush() }
            val ws = MiniWebSocket(sock)
            val head = ws.readHttpHead()
            val status = head.lineSequence().firstOrNull().orEmpty()
            if (!status.contains(" 101")) {
                sock.close()
                val code = status.split(' ').getOrNull(1) ?: "?"
                throw IOException(if (code == "403" || code == "401") "Gemini rejected the API key (HTTP $code)" else "HTTP $code")
            }
            val expected = Base64.encodeToString(
                MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.UTF_8)),
                Base64.NO_WRAP,
            )
            val accept = head.lineSequence()
                .firstOrNull { it.startsWith("sec-websocket-accept:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()
            if (accept != expected) {
                sock.close()
                throw IOException("Bad WebSocket answer")
            }
            sock.soTimeout = 0 // a session can be quiet for a while
            return ws
        }
    }

    /** Reads the HTTP response head, up to the blank line, without reading past it. */
    private fun readHttpHead(): String {
        val out = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("Connection closed")
            out.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
            if (out.size() > 16 * 1024) throw IOException("Bad HTTP answer")
        }
        return out.toString("UTF-8")
    }
}
