package com.example.quicktype

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Voice listening orb matching Design/04.jpg and Design/16.jpg:
 * - Soft luminous orange halo rings
 * - Organic gently-morphing orange gradient core that swells with voice loudness
 * - Crisp white rounded-square Stop button in the center
 */
class VoiceOrbView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** Smoothed loudness, 0..1. */
    private var level = 0f
    private var targetLevel = 0f
    private var phase = 0f

    var processing = false

    private val brand = Color.parseColor("#FF6D24")
    private val brandEnd = Color.parseColor("#FF9E1F")

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = brand }
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blobSoftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#55FF8826")
    }
    private val stopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    private val blobPath = Path()
    private val rect = RectF()

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2200
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            level += (targetLevel - level) * 0.22f
            invalidate()
        }
    }

    fun start() {
        level = 0f
        targetLevel = 0f
        processing = false
        if (!animator.isStarted) animator.start()
    }

    fun stop() = animator.cancel()

    /** Feed SpeechRecognizer's onRmsChanged value (roughly -2..10 dB). */
    fun setRms(rmsDb: Float) {
        targetLevel = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val cx = w / 2f
        val cy = h / 2f
        val maxR = min(w, h) / 2f
        blobPaint.shader = LinearGradient(
            cx - maxR * 0.5f, cy - maxR * 0.5f,
            cx + maxR * 0.5f, cy + maxR * 0.5f,
            brandEnd, brand, Shader.TileMode.CLAMP,
        )
        haloPaint.shader = RadialGradient(
            cx, cy, maxR,
            intArrayOf(Color.parseColor("#66FF7B24"), Color.parseColor("#22FF8824"), Color.TRANSPARENT),
            floatArrayOf(0.32f, 0.68f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(width, height) / 2f
        val base = maxR * 0.44f
        val lvl = if (processing) 0f else level
        val angle = phase * (2f * PI.toFloat())

        // Ambient radial orange glow
        canvas.drawCircle(cx, cy, maxR * (0.85f + 0.15f * lvl), haloPaint)

        // Concentric soft rings (like Design/16.jpg)
        for (i in 0 until 2) {
            val p = (phase + i * 0.5f) % 1f
            val r = base * 1.05f + (maxR * 0.92f - base) * p
            val strength = if (processing) 0.25f else 0.4f + 0.5f * lvl
            ringPaint.alpha = ((1f - p) * 80 * strength).toInt()
            canvas.drawCircle(cx, cy, r, ringPaint)
        }

        // Secondary organic blob layer (offset phase)
        val breathe = if (processing) 0.92f + 0.06f * sin(angle * 2f) else 1f
        val coreR = base * (1f + 0.22f * lvl) * breathe
        drawOrganicBlob(canvas, cx, cy, coreR * 1.09f, -angle + 0.8f, 0.07f + 0.05f * lvl, blobSoftPaint)

        // Primary organic orange orb (like Design/04.jpg)
        drawOrganicBlob(canvas, cx, cy, coreR, angle, 0.055f + 0.045f * lvl, blobPaint)

        // Centered white rounded square Stop icon (■)
        val sq = base * 0.34f
        rect.set(cx - sq, cy - sq, cx + sq, cy + sq)
        canvas.drawRoundRect(rect, sq * 0.36f, sq * 0.36f, stopPaint)
    }

    private fun drawOrganicBlob(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        phaseRad: Float, wobble: Float, paint: Paint,
    ) {
        val steps = 48
        blobPath.reset()
        for (i in 0..steps) {
            val theta = (i.toFloat() / steps) * (2f * PI.toFloat())
            val wave = sin(theta * 3f + phaseRad) * 0.6f + cos(theta * 2f - phaseRad * 1.3f) * 0.4f
            val r = radius * (1f + wobble * wave)
            val x = cx + r * cos(theta)
            val y = cy + r * sin(theta)
            if (i == 0) blobPath.moveTo(x, y) else blobPath.lineTo(x, y)
        }
        blobPath.close()
        canvas.drawPath(blobPath, paint)
    }
}
