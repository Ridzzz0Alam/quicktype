package com.example.quicktype

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Sound styles offered in Keyboard Settings (matching Design/07.jpg). */
enum class KeySound(val label: String, val iconRes: Int) {
    CLASSIC("Classic", R.drawable.ic_sound_classic),
    IPHONE("iPhone", R.drawable.ic_sound_iphone),
    SOFT("Soft", R.drawable.ic_sound_soft),
    MECHANICAL("Mechanical", R.drawable.ic_sound_mechanical),
    CLICKY("Clicky", R.drawable.ic_sound_clicky),
    RAZER("Razer", R.drawable.ic_sound_razer),
    OFF("Silent", R.drawable.ic_sound_silent),
}

/** Which kind of key was pressed; each kind sounds slightly different. */
enum class KeyKind { STANDARD, DELETE, SPACE, RETURN }

/**
 * Plays key-press sounds.
 * - Classic uses Android's built-in keyboard clicks.
 * - Soft, Mechanical, Clicky, and Razer are synthesised once into small WAV files in
 *   the cache and played through a SoundPool (low latency, zero bundled audio assets).
 * Stays silent when the phone is on silent or vibrate.
 */
class KeySounds(context: Context) {

    private val ctx = context.applicationContext
    private val audio = ctx.getSystemService(AudioManager::class.java)

    private val pool = SoundPool.Builder()
        .setMaxStreams(4)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()

    private val ids = mutableMapOf<Pair<KeySound, KeyKind>, Int>()
    private val loaded = mutableSetOf<Int>()

    /** A sound requested before it finished loading (the first preview tap). */
    private var pending: Pair<Int, Float>? = null

    init {
        pool.setOnLoadCompleteListener { p, id, status ->
            if (status != 0) return@setOnLoadCompleteListener
            loaded += id
            pending?.let { (pid, vol) ->
                if (pid == id) {
                    p.play(id, vol, vol, 1, 0, 1f)
                    pending = null
                }
            }
        }
    }

    /** Load a style's sounds ahead of time so the first key press isn't silent. */
    fun prepare(style: KeySound) {
        if (style != KeySound.OFF && style != KeySound.CLASSIC) {
            KeyKind.values().forEach { soundId(style, it) }
        }
    }

    /** [volume] is 0..1. */
    fun play(style: KeySound, kind: KeyKind, volume: Float) {
        if (style == KeySound.OFF || volume <= 0f) return
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        when (style) {
            KeySound.OFF -> Unit
            KeySound.CLASSIC -> audio.playSoundEffect(
                when (kind) {
                    KeyKind.STANDARD -> AudioManager.FX_KEYPRESS_STANDARD
                    KeyKind.DELETE -> AudioManager.FX_KEYPRESS_DELETE
                    KeyKind.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
                    KeyKind.RETURN -> AudioManager.FX_KEYPRESS_RETURN
                },
                volume,
            )
            else -> {
                val id = soundId(style, kind) ?: return
                if (id in loaded) pool.play(id, volume, volume, 1, 0, 1f) else pending = id to volume
            }
        }
    }

    fun release() = pool.release()

    // ---------------------------------------------------------------- synthesis

    private fun soundId(style: KeySound, kind: KeyKind): Int? = ids.getOrPut(style to kind) {
        val file = File(ctx.cacheDir, "keysound_${style.name}_${kind.name}_v2.wav".lowercase())
        if (!file.exists()) {
            val samples = when (style) {
                KeySound.IPHONE -> iphone(kind)
                KeySound.SOFT -> soft(kind)
                KeySound.MECHANICAL -> mechanical(kind)
                KeySound.CLICKY -> clicky(kind)
                KeySound.RAZER -> razer(kind)
                else -> return null
            }
            writeWav(file, samples)
        }
        pool.load(file.path, 1)
    }

    /**
     * iPhone-style "tock": a very short, woody tap - a soft noise transient on top of a
     * few quickly damped resonances, like a fingertip on a hollow wooden block.
     * Space/Return/Delete are a touch deeper and rounder, as on iOS. Synthesised here;
     * no Apple audio is used.
     */
    private fun iphone(kind: KeyKind): FloatArray {
        val pitch = when (kind) {
            KeyKind.STANDARD -> 1.0
            KeyKind.DELETE -> 0.88
            KeyKind.SPACE -> 0.78
            KeyKind.RETURN -> 0.74
        }
        val rnd = Random(23)
        var lp = 0.0
        return synth(0.045) { t ->
            // Low-passed noise: the dull "tap" of the fingertip
            lp += 0.35 * ((rnd.nextDouble() * 2 - 1) - lp)
            val tap = 0.5 * lp * exp(-t / 0.0007)
            // Wood-block resonances
            val main = 0.55 * sin(2 * PI * 1350.0 * pitch * t) * exp(-t / 0.0042)
            val high = 0.22 * sin(2 * PI * 2750.0 * pitch * t) * exp(-t / 0.0016)
            val body = 0.32 * sin(2 * PI * 480.0 * pitch * t) * exp(-t / 0.0065)
            tap + main + high + body
        }
    }

    /** A short, gentle tick: a quickly decaying tone with a breath of noise. */
    private fun soft(kind: KeyKind): FloatArray {
        val freq = when (kind) {
            KeyKind.STANDARD -> 2100.0
            KeyKind.DELETE -> 1700.0
            KeyKind.SPACE -> 1400.0
            KeyKind.RETURN -> 1200.0
        }
        val rnd = Random(7)
        return synth(0.035) { t ->
            val env = exp(-t / 0.0055)
            (0.55 * sin(2 * PI * freq * t) + 0.12 * (rnd.nextDouble() * 2 - 1)) * env
        }
    }

    /** Tactile brown-switch thock: crisp onset, warm case body, faint upstroke. */
    private fun mechanical(kind: KeyKind): FloatArray {
        val thock = when (kind) {
            KeyKind.STANDARD -> 190.0
            KeyKind.DELETE -> 220.0
            KeyKind.SPACE -> 120.0
            KeyKind.RETURN -> 105.0
        }
        val rnd = Random(11)
        var prev = 0.0
        return synth(0.075) { t ->
            val n = rnd.nextDouble() * 2 - 1
            val hp = n - prev
            prev = n
            val click = 0.45 * hp * exp(-t / 0.0016)
            val body = 0.6 * sin(2 * PI * thock * t) * exp(-t / 0.016)
            val t2 = t - 0.032
            val release = if (t2 > 0) 0.18 * hp * exp(-t2 / 0.0012) else 0.0
            click + body + release
        }
    }

    /** Crisp blue-switch click: bright high-pitched snap followed by bottom-out click. */
    private fun clicky(kind: KeyKind): FloatArray {
        val ping = when (kind) {
            KeyKind.STANDARD -> 3400.0
            KeyKind.DELETE -> 2900.0
            KeyKind.SPACE -> 2400.0
            KeyKind.RETURN -> 2200.0
        }
        val rnd = Random(19)
        var prev = 0.0
        return synth(0.06) { t ->
            val n = rnd.nextDouble() * 2 - 1
            val hp = n - prev
            prev = n
            val snap = (0.55 * sin(2 * PI * ping * t) + 0.35 * hp) * exp(-t / 0.0022)
            val t2 = t - 0.014
            val bottom = if (t2 > 0) 0.4 * sin(2 * PI * 320.0 * t2) * exp(-t2 / 0.008) else 0.0
            snap + bottom
        }
    }

    /** Gaming optical switch: punchy deep thock with sharp double-transient snap. */
    private fun razer(kind: KeyKind): FloatArray {
        val base = when (kind) {
            KeyKind.STANDARD -> 160.0
            KeyKind.DELETE -> 185.0
            KeyKind.SPACE -> 95.0
            KeyKind.RETURN -> 110.0
        }
        val rnd = Random(29)
        var prev = 0.0
        return synth(0.07) { t ->
            val n = rnd.nextDouble() * 2 - 1
            val hp = n - prev
            prev = n
            val snap = (0.45 * hp + 0.4 * sin(2 * PI * 4200.0 * t)) * exp(-t / 0.0014)
            val thock = 0.72 * sin(2 * PI * base * t) * exp(-t / 0.018)
            snap + thock
        }
    }

    private fun synth(seconds: Double, fn: (Double) -> Double): FloatArray {
        val n = (SAMPLE_RATE * seconds).toInt()
        val out = FloatArray(n) { i -> fn(i.toDouble() / SAMPLE_RATE).toFloat() }
        val fade = (SAMPLE_RATE * 0.002).toInt()
        for (i in 0 until fade) out[n - 1 - i] *= i.toFloat() / fade
        return out
    }

    /** 16-bit mono PCM WAV. */
    private fun writeWav(file: File, samples: FloatArray) {
        val dataBytes = samples.size * 2
        val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
        buf.put("data".toByteArray()).putInt(dataBytes)
        samples.forEach { buf.putShort((it.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()) }
        file.writeBytes(buf.array())
    }

    private companion object {
        const val SAMPLE_RATE = 44_100
    }
}
