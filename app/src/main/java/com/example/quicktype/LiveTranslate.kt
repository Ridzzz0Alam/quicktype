package com.example.quicktype

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.log10
import kotlin.math.sqrt

/** A target language offered in Voice Translate: chip label, BCP-47 tag (for TTS), and prompt name. */
data class LiveLanguage(val label: String, val code: String, val aiName: String)

/** Target languages offered by Voice Translate. */
val LIVE_LANGUAGES: List<LiveLanguage> = listOf(
    LiveLanguage("English", "en", "English"),
    LiveLanguage("Bangla", "bn", "Bengali (Bangla), written in Bengali script"),
    LiveLanguage("Hungarian", "hu", "Hungarian"),
    LiveLanguage("Arabic", "ar", "Arabic (Modern Standard Arabic in Arabic script, unless the text is clearly in a dialect)"),
    LiveLanguage("German", "de", "German"),
    LiveLanguage("Spanish", "es", "Spanish"),
    LiveLanguage("Finnish", "fi", "Finnish"),
)

fun liveLanguageByCode(code: String): LiveLanguage =
    LIVE_LANGUAGES.firstOrNull { it.code == code } ?: LIVE_LANGUAGES.first()

/**
 * Records 16 kHz 16-bit mono PCM audio into memory and wraps it as a standard WAV byte array
 * when [stop] is called. Audio is never written to disk and is discarded as soon as the session ends.
 *
 * All [Listener] callbacks run on the main thread.
 */
class VoiceAudioRecorder(private val listener: Listener) {

    interface Listener {
        /** Microphone is open and recording. */
        fun onReady()
        /** Live microphone loudness in SpeechRecognizer's rough rmsdB range (-2..10). */
        fun onLevel(rmsDb: Float)
        /** Whole seconds elapsed since recording began. */
        fun onElapsed(seconds: Int)
        /** Finished recording; [wav] is a complete 16 kHz mono 16-bit PCM WAV clip. */
        fun onRecorded(wav: ByteArray)
        fun onError(message: String)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var recording = false
    @Volatile private var cancelled = false
    @Volatile private var activeRecord: AudioRecord? = null

    fun start() {
        recording = true
        Thread({ recordLoop() }, "QuickType-voice-rec").start()
    }

    /** Stops recording and delivers the captured WAV to [Listener.onRecorded]. */
    fun stop() {
        recording = false
        runCatching { activeRecord?.stop() }
    }

    /** Aborts recording immediately without delivering audio or error callbacks. */
    fun cancel() {
        cancelled = true
        recording = false
        runCatching { activeRecord?.stop() }
    }

    @SuppressLint("MissingPermission") // verified by the keyboard service before starting
    private fun openRecorder(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return null
        val bufSize = maxOf(minBuf, CHUNK_BYTES * 4)
        for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            val rec = runCatching {
                AudioRecord(
                    source, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize,
                )
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) return rec
            rec?.release()
        }
        return null
    }

    private fun recordLoop() {
        val rec = openRecorder()
        if (rec == null) {
            if (!cancelled) main.post { listener.onError("Couldn't open the microphone") }
            return
        }
        activeRecord = rec
        val pcm = ByteArrayOutputStream(SAMPLE_RATE * 2 * 6)
        val chunk = ByteArray(CHUNK_BYTES)
        var lastSecond = -1
        try {
            rec.startRecording()
            if (!cancelled) main.post { listener.onReady() }
            while (recording && !cancelled) {
                val n = rec.read(chunk, 0, chunk.size)
                if (n <= 0) {
                    if (!recording || cancelled) break
                    continue
                }
                pcm.write(chunk, 0, n)
                val rms = rmsLevel(chunk, n)
                val sec = pcm.size() / BYTES_PER_SEC
                main.post {
                    if (!cancelled) {
                        listener.onLevel(rms)
                        if (sec != lastSecond) {
                            lastSecond = sec
                            listener.onElapsed(sec)
                        }
                    }
                }
                if (pcm.size() >= MAX_PCM_BYTES) {
                    recording = false
                    break
                }
            }
        } catch (e: Exception) {
            if (!cancelled) main.post { listener.onError("Microphone error: ${e.message ?: "stopped"}") }
            return
        } finally {
            activeRecord = null
            runCatching { rec.stop() }
            rec.release()
            main.post { listener.onLevel(-2f) }
        }
        if (cancelled) return
        val raw = pcm.toByteArray()
        if (raw.size < MIN_PCM_BYTES) {
            main.post { listener.onError("Recording was too short - hold and speak a bit longer") }
            return
        }
        val wav = wrapWav(raw)
        main.post { if (!cancelled) listener.onRecorded(wav) }
    }

    /** Microphone loudness mapped to SpeechRecognizer's rough rmsdB range (-2 quiet .. 10 loud). */
    private fun rmsLevel(buf: ByteArray, len: Int): Float {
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

    private fun wrapWav(pcm: ByteArray): ByteArray {
        val dataBytes = pcm.size
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray())
            .putInt(36 + dataBytes)
            .put("WAVE".toByteArray())
            .put("fmt ".toByteArray())
            .putInt(16) // PCM chunk size
            .putShort(1) // PCM format
            .putShort(1) // mono
            .putInt(SAMPLE_RATE)
            .putInt(BYTES_PER_SEC)
            .putShort(2) // block align
            .putShort(16) // bits per sample
            .put("data".toByteArray())
            .putInt(dataBytes)
            .array()
        val out = ByteArray(44 + dataBytes)
        System.arraycopy(header, 0, out, 0, 44)
        System.arraycopy(pcm, 0, out, 44, dataBytes)
        return out
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val BYTES_PER_SEC = SAMPLE_RATE * 2
        /** 80 ms chunks for responsive orb animation. */
        private const val CHUNK_BYTES = BYTES_PER_SEC / 12
        /** Minimum ~0.25 s of audio before sending to the AI. */
        private const val MIN_PCM_BYTES = BYTES_PER_SEC / 4
        /** Cap in-memory recordings at 60 s (~1.9 MB). */
        private const val MAX_PCM_BYTES = BYTES_PER_SEC * 60
    }
}

/**
 * Speaks translated text aloud using Android's built-in TextToSpeech (zero dependencies).
 * Initialises lazily on first [speak] call so keyboard startup stays fast.
 */
class SpeechAloud(context: Context) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: Pair<String, String>? = null

    fun speak(text: String, bcp47Code: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (tts == null) {
            pending = clean to bcp47Code
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ready = true
                    pending?.let { (t, c) ->
                        pending = null
                        speakNow(t, c)
                    }
                } else {
                    pending = null
                }
            }
            return
        }
        if (ready) speakNow(clean, bcp47Code) else pending = clean to bcp47Code
    }

    private fun speakNow(text: String, bcp47Code: String) {
        val engine = tts ?: return
        val locale = Locale.forLanguageTag(bcp47Code)
        val res = engine.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.getDefault())
        }
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "qt_${System.currentTimeMillis()}")
    }

    fun stop() {
        pending = null
        runCatching { tts?.stop() }
    }

    fun release() {
        pending = null
        ready = false
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }
}
