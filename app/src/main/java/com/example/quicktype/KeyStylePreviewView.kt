package com.example.quicktype

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/**
 * Draws a crisp miniature keyboard preview for each KeyStyle (Default, Mechanical, Backlit)
 * inside Keyboard Settings, matching Design/07.jpg.
 */
class KeyStylePreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var keyStyle: KeyStyle = KeyStyle.DEFAULT
    private var palette: AppPalette = ThemePalette.Light

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val enterPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val rect = RectF()

    fun configure(style: KeyStyle, appPalette: AppPalette) {
        keyStyle = style
        palette = appPalette
        updateEnterShader(width.toFloat())
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        updateEnterShader(w.toFloat())
    }

    private fun updateEnterShader(w: Float) {
        if (w <= 0f) return
        enterPaint.shader = LinearGradient(
            w * 0.7f, 0f, w, 0f,
            palette.brandStart, palette.brandEnd, Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val dp = resources.displayMetrics.density
        val pad = 8f * dp
        val availW = w - pad * 2
        val availH = h - pad * 2

        paint.color = palette.kbBg
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, 10f * dp, 10f * dp, paint)

        val rows = 4
        val gapX = 3f * dp
        val gapY = 4f * dp
        val keyH = (availH - gapY * (rows - 1)) / rows
        val radius = 3.5f * dp

        fun drawKey(x: Float, y: Float, kw: Float, kh: Float, special: Boolean = false, enter: Boolean = false) {
            when (keyStyle) {
                KeyStyle.BACKLIT -> {
                    glowPaint.color = if (palette.isDark) Color.parseColor("#B8FF7B1F") else Color.parseColor("#99FF8E2B")
                    rect.set(x - 0.8f * dp, y + 1.5f * dp, x + kw + 0.8f * dp, y + kh + 2.2f * dp)
                    canvas.drawRoundRect(rect, radius + dp, radius + dp, glowPaint)
                }
                KeyStyle.DEFAULT, KeyStyle.MECHANICAL -> {
                    paint.color = palette.kbKeyShadow
                    rect.set(x, y + 1.2f * dp, x + kw, y + kh + 1.2f * dp)
                    canvas.drawRoundRect(rect, radius, radius, paint)
                }
            }

            rect.set(x, y, x + kw, y + kh)
            if (enter) {
                canvas.drawRoundRect(rect, radius, radius, enterPaint)
            } else {
                paint.color = if (special) palette.kbKeySpecial else palette.kbKey
                canvas.drawRoundRect(rect, radius, radius, paint)
                if (keyStyle == KeyStyle.MECHANICAL) {
                    strokePaint.strokeWidth = 0.9f * dp
                    strokePaint.color = palette.kbMechStroke
                    canvas.drawRoundRect(rect, radius, radius, strokePaint)
                }
            }
        }

        // Row 1: 10 keys
        val r1Count = 10
        val r1W = (availW - gapX * (r1Count - 1)) / r1Count
        for (i in 0 until r1Count) {
            drawKey(pad + i * (r1W + gapX), pad, r1W, keyH)
        }

        // Row 2: 9 staggered keys
        val r2Count = 9
        val r2Inset = r1W * 0.45f
        val r2W = (availW - r2Inset * 2 - gapX * (r2Count - 1)) / r2Count
        val y2 = pad + keyH + gapY
        for (i in 0 until r2Count) {
            drawKey(pad + r2Inset + i * (r2W + gapX), y2, r2W, keyH)
        }

        // Row 3: shift + 7 keys + backspace
        val y3 = y2 + keyH + gapY
        val modW = r1W * 1.4f
        drawKey(pad, y3, modW, keyH, special = true)
        val innerStart = pad + modW + gapX
        val innerEnd = w - pad - modW - gapX
        val r3W = (innerEnd - innerStart - gapX * 6) / 7f
        for (i in 0 until 7) {
            drawKey(innerStart + i * (r3W + gapX), y3, r3W, keyH)
        }
        drawKey(w - pad - modW, y3, modW, keyH, special = true)

        // Row 4: 123 + spacebar + orange enter
        val y4 = y3 + keyH + gapY
        val leftW = availW * 0.22f
        val enterW = availW * 0.24f
        val spaceW = availW - leftW - enterW - gapX * 2
        drawKey(pad, y4, leftW, keyH, special = true)
        drawKey(pad + leftW + gapX, y4, spaceW, keyH)
        drawKey(w - pad - enterW, y4, enterW, keyH, enter = true)

        textPaint.color = palette.brandStart
        textPaint.textSize = keyH * 0.56f
        val fm = textPaint.fontMetrics
        val cy = y4 + keyH / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText("space", pad + leftW + gapX + spaceW / 2f, cy, textPaint)
    }
}
