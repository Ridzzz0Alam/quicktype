package com.example.quicktype

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable

/**
 * Unified light & dark design tokens matching the Design/ screenshots,
 * plus helpers to build crisp rounded cards, pills, and keycap styles
 * (Default, Mechanical, Backlit) without external UI libraries.
 */
data class AppPalette(
    val isDark: Boolean,
    val brandStart: Int,
    val brandEnd: Int,
    val brandDark: Int,
    val brandSoft: Int,
    val brandBorder: Int,
    val onBrand: Int,
    val screenBg: Int,
    val cardBg: Int,
    val cardBorder: Int,
    val sheetBg: Int,
    val pillBg: Int,
    val inputBg: Int,
    val textPrimary: Int,
    val textMuted: Int,
    val divider: Int,
    // Keyboard specific
    val kbBg: Int,
    val kbKey: Int,
    val kbKeyPressed: Int,
    val kbKeySpecial: Int,
    val kbKeyShadow: Int,
    val kbKeyText: Int,
    val kbMutedText: Int,
    val kbMechStroke: Int,
    val kbBacklitGlow: Int,
    val kbBacklitGlowSoft: Int,
)

object ThemePalette {

    val Light = AppPalette(
        isDark = false,
        brandStart = Color.parseColor("#FF6D24"),
        brandEnd = Color.parseColor("#FF9A1F"),
        brandDark = Color.parseColor("#E55B14"),
        brandSoft = Color.parseColor("#FFF0E4"),
        brandBorder = Color.parseColor("#FF9347"),
        onBrand = Color.WHITE,
        screenBg = Color.parseColor("#F5F0E6"),
        cardBg = Color.WHITE,
        cardBorder = Color.parseColor("#E5DBCE"),
        sheetBg = Color.parseColor("#F5F0E6"),
        pillBg = Color.parseColor("#ECE4D8"),
        inputBg = Color.parseColor("#FAF7F2"),
        textPrimary = Color.parseColor("#1C1815"),
        textMuted = Color.parseColor("#8A8075"),
        divider = Color.parseColor("#E3D9CB"),
        kbBg = Color.parseColor("#EBE6DF"),
        kbKey = Color.WHITE,
        kbKeyPressed = Color.parseColor("#D2C9BC"),
        kbKeySpecial = Color.parseColor("#DDD6CC"),
        kbKeyShadow = Color.parseColor("#C8C0B6"),
        kbKeyText = Color.parseColor("#1C1815"),
        kbMutedText = Color.parseColor("#8A8177"),
        kbMechStroke = Color.parseColor("#D89A68"),
        kbBacklitGlow = Color.parseColor("#CCFF7B1F"),
        kbBacklitGlowSoft = Color.parseColor("#4DFF8E2B"),
    )

    val Dark = AppPalette(
        isDark = true,
        brandStart = Color.parseColor("#FF6D24"),
        brandEnd = Color.parseColor("#FF9A1F"),
        brandDark = Color.parseColor("#D9530E"),
        brandSoft = Color.parseColor("#332013"),
        brandBorder = Color.parseColor("#FF8C3B"),
        onBrand = Color.WHITE,
        screenBg = Color.parseColor("#120D09"),
        cardBg = Color.parseColor("#1D1611"),
        cardBorder = Color.parseColor("#2E241C"),
        sheetBg = Color.parseColor("#231C16"),
        pillBg = Color.parseColor("#2A211A"),
        inputBg = Color.parseColor("#18120D"),
        textPrimary = Color.parseColor("#FAF6F0"),
        textMuted = Color.parseColor("#9B8E82"),
        divider = Color.parseColor("#32271F"),
        kbBg = Color.parseColor("#171412"),
        kbKey = Color.parseColor("#393634"),
        kbKeyPressed = Color.parseColor("#625D59"),
        kbKeySpecial = Color.parseColor("#282523"),
        kbKeyShadow = Color.parseColor("#0B0908"),
        kbKeyText = Color.parseColor("#FAF6F0"),
        kbMutedText = Color.parseColor("#8E857C"),
        kbMechStroke = Color.parseColor("#8C5528"),
        kbBacklitGlow = Color.parseColor("#E6FF7B1F"),
        kbBacklitGlowSoft = Color.parseColor("#59FF8E2B"),
    )

    fun resolve(ctx: Context): AppPalette {
        val dark = when (Prefs.themeMode(ctx)) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
        return if (dark) Dark else Light
    }

    fun dp(ctx: Context, value: Float): Int = (value * ctx.resources.displayMetrics.density).toInt()

    fun roundedCard(ctx: Context, fill: Int, stroke: Int? = null, radiusDp: Float = 18f, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setColor(fill)
            if (stroke != null) setStroke(dp(ctx, strokeDp), stroke)
        }

    fun selectableRounded(
        ctx: Context,
        fill: Int,
        pressedFill: Int,
        stroke: Int? = null,
        radiusDp: Float = 12f,
        strokeDp: Float = 1f,
    ): StateListDrawable {
        val normal = roundedCard(ctx, fill = fill, stroke = stroke, radiusDp = radiusDp, strokeDp = strokeDp)
        val pressed = roundedCard(ctx, fill = pressedFill, stroke = stroke, radiusDp = radiusDp, strokeDp = strokeDp)
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    fun topRounded(ctx: Context, fill: Int, radiusDp: Float = 24f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            val r = dp(ctx, radiusDp).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setColor(fill)
        }

    fun orangeGradient(ctx: Context, p: AppPalette, radiusDp: Float = 24f): StateListDrawable {
        val r = dp(ctx, radiusDp).toFloat()
        val normal = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(p.brandStart, p.brandEnd),
        ).apply { cornerRadius = r }
        val pressed = GradientDrawable().apply {
            setColor(p.brandDark)
            cornerRadius = r
        }
        val disabled = GradientDrawable().apply {
            setColor(p.pillBg)
            cornerRadius = r
        }
        return StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), disabled)
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    fun orangeCircle(p: AppPalette): StateListDrawable {
        val normal = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(p.brandStart, p.brandEnd),
        ).apply { shape = GradientDrawable.OVAL }
        val pressed = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(p.brandDark)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    fun softCircle(fill: Int, pressedFill: Int): StateListDrawable {
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
        }
        val pressed = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(pressedFill)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    /**
     * Builds keycap drawables for Default, Mechanical, and Backlit styles
     * matching Design/02.jpg, 03.jpg, 06.jpg, and 14.jpg.
     */
    fun keyDrawable(ctx: Context, p: AppPalette, style: KeyStyle, special: Boolean): Drawable {
        val r = dp(ctx, 8f).toFloat()
        val normalBg = if (special) p.kbKeySpecial else p.kbKey

        fun singleCap(fill: Int, pressed: Boolean): Drawable = when (style) {
            KeyStyle.DEFAULT -> {
                val shadow = GradientDrawable().apply {
                    cornerRadius = r
                    setColor(p.kbKeyShadow)
                }
                val top = GradientDrawable().apply {
                    cornerRadius = r
                    setColor(fill)
                }
                LayerDrawable(arrayOf(shadow, top)).apply {
                    setLayerInset(1, 0, 0, 0, if (pressed) 0 else dp(ctx, 1.5f))
                }
            }
            KeyStyle.MECHANICAL -> {
                val base = GradientDrawable().apply {
                    cornerRadius = r
                    setColor(p.kbKeyShadow)
                }
                val top = GradientDrawable().apply {
                    cornerRadius = r
                    setColor(fill)
                    setStroke(dp(ctx, 1f), if (pressed) p.brandStart else p.kbMechStroke)
                }
                LayerDrawable(arrayOf(base, top)).apply {
                    setLayerInset(1, 0, 0, 0, if (pressed) dp(ctx, 0.5f) else dp(ctx, 2.2f))
                }
            }
            KeyStyle.BACKLIT -> {
                val outerGlow = GradientDrawable().apply {
                    cornerRadius = dp(ctx, 10f).toFloat()
                    setColor(if (pressed) p.brandStart else p.kbBacklitGlowSoft)
                }
                val underGlow = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.TRANSPARENT, p.kbBacklitGlow),
                ).apply {
                    cornerRadius = dp(ctx, 9f).toFloat()
                }
                val cap = GradientDrawable().apply {
                    cornerRadius = r
                    setColor(fill)
                    setStroke(dp(ctx, 0.8f), if (p.isDark) Color.parseColor("#66FF8E33") else Color.parseColor("#55FF8E33"))
                }
                val inset = dp(ctx, 1f)
                val bottomGlow = if (pressed) dp(ctx, 1f) else dp(ctx, 3f)
                LayerDrawable(arrayOf(outerGlow, underGlow, cap)).apply {
                    setLayerInset(1, 0, dp(ctx, 2f), 0, 0)
                    setLayerInset(2, inset, inset, inset, bottomGlow)
                }
            }
        }

        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), singleCap(p.kbKeyPressed, pressed = true))
            addState(intArrayOf(), singleCap(normalBg, pressed = false))
        }
    }
}
