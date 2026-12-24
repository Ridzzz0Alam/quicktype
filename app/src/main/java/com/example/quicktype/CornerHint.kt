package com.example.quicktype

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics

/** The small number in the top right corner of a key: what holding it types. */
class CornerHint(private val label: String, color: Int, metrics: DisplayMetrics) : Drawable() {
    private val inset = 5f * metrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = 9.5f * metrics.density
        textAlign = Paint.Align.RIGHT
    }

    override fun draw(canvas: Canvas) {
        canvas.drawText(label, bounds.right - inset, bounds.top + inset - paint.ascent() * 0.8f, paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
