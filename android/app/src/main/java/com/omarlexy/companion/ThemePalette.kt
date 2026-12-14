package com.omarlexy.companion

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import org.json.JSONObject

enum class ThemePreset(val key: String, val displayName: String) {
    ANDROID_DYNAMIC("android_dynamic", "Android Dynamic (Material You)"),
    OMARCHY_SYNC("omarchy_sync", "Match Laptop (Omarchy)"),
    GOLD("gold", "Omarlexy Gold"),
    OCEAN("ocean", "Ocean Cyan"),
    EMERALD("emerald", "Emerald Green");

    companion object {
        fun fromKey(key: String?): ThemePreset =
            entries.firstOrNull { it.key == key } ?: ANDROID_DYNAMIC
    }
}

data class ResolvedPalette(
    val isLight: Boolean,
    val bgTop: Int,
    val bgBottom: Int,
    val surface: Int,
    val surfaceHigh: Int,
    val surfaceInset: Int,
    val outline: Int,
    val accent: Int,
    val onAccent: Int,
    val accentSoft: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val danger: Int,
    val success: Int,
)

object ThemeEngine {
    private const val PREFS = "omarlexy_prefs"
    private const val KEY_PRESET = "theme_preset"

    fun loadPreset(context: Context): ThemePreset {
        val k = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PRESET, null)
        return ThemePreset.fromKey(k)
    }

    fun savePreset(context: Context, preset: ThemePreset) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_PRESET, preset.key).apply()
    }

    fun resolve(context: Context, preset: ThemePreset, laptopTheme: JSONObject?): ResolvedPalette {
        val sysNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        if (preset == ThemePreset.OMARCHY_SYNC && laptopTheme != null) {
            val light = laptopTheme.optBoolean("light", false)
            val bg = parseHex(laptopTheme.optString("background"), if (light) Color.parseColor("#F5F5F7") else Color.parseColor("#0D0E12"))
            val fg = parseHex(laptopTheme.optString("foreground"), if (light) Color.parseColor("#18181B") else Color.parseColor("#F4F4F6"))
            val acc = parseHex(laptopTheme.optString("accent"), Color.parseColor("#FFD60A"))
            val onAcc = parseHex(laptopTheme.optString("accentForeground"), contrastFg(acc))
            val red = parseHex(laptopTheme.optString("red"), Color.parseColor("#FF453A"))
            val green = parseHex(laptopTheme.optString("green"), Color.parseColor("#30D158"))
            val mixTarget = if (light) Color.BLACK else Color.WHITE
            return ResolvedPalette(
                isLight = light,
                bgTop = ColorUtils.blendARGB(bg, acc, 0.08f),
                bgBottom = bg,
                surface = ColorUtils.blendARGB(bg, mixTarget, if (light) 0.04f else 0.07f),
                surfaceHigh = ColorUtils.blendARGB(bg, mixTarget, if (light) 0.08f else 0.12f),
                surfaceInset = ColorUtils.blendARGB(bg, Color.BLACK, if (light) 0.05f else 0.30f),
                outline = ColorUtils.setAlphaComponent(fg, if (light) 36 else 44),
                accent = acc,
                onAccent = onAcc,
                accentSoft = ColorUtils.setAlphaComponent(acc, if (light) 40 else 52),
                textPrimary = fg,
                textSecondary = ColorUtils.setAlphaComponent(fg, 184),
                danger = red,
                success = green,
            )
        }

        if (preset == ThemePreset.ANDROID_DYNAMIC || (preset == ThemePreset.OMARCHY_SYNC && laptopTheme == null)) {
            val isLight = !sysNight
            val bg = MaterialColors.getColor(context, android.R.attr.colorBackground, if (isLight) Color.parseColor("#F8F9FA") else Color.parseColor("#111318"))
            val acc = MaterialColors.getColor(context, com.google.android.material.R.attr.colorPrimary, Color.parseColor("#A8C7FA"))
            val onAcc = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnPrimary, contrastFg(acc))
            val surf = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainer, ColorUtils.blendARGB(bg, if (isLight) Color.BLACK else Color.WHITE, 0.06f))
            val surfHigh = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, ColorUtils.blendARGB(bg, if (isLight) Color.BLACK else Color.WHITE, 0.10f))
            val onSurf = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, if (isLight) Color.parseColor("#1B1C1E") else Color.parseColor("#E3E2E6"))
            val onSurfVar = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, ColorUtils.setAlphaComponent(onSurf, 184))
            val outline = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutlineVariant, ColorUtils.setAlphaComponent(onSurf, 48))
            val err = MaterialColors.getColor(context, com.google.android.material.R.attr.colorError, Color.parseColor("#EF5350"))
            return ResolvedPalette(
                isLight = isLight,
                bgTop = ColorUtils.blendARGB(bg, acc, 0.07f),
                bgBottom = bg,
                surface = surf,
                surfaceHigh = surfHigh,
                surfaceInset = ColorUtils.blendARGB(bg, Color.BLACK, if (isLight) 0.05f else 0.25f),
                outline = outline,
                accent = acc,
                onAccent = onAcc,
                accentSoft = ColorUtils.setAlphaComponent(acc, if (isLight) 38 else 56),
                textPrimary = onSurf,
                textSecondary = onSurfVar,
                danger = err,
                success = Color.parseColor(if (isLight) "#1E8E3E" else "#4ADE80"),
            )
        }

        val (acc, bg, surf, surfHigh) = when (preset) {
            ThemePreset.OCEAN -> Quad(
                Color.parseColor("#38BDF8"),
                Color.parseColor("#0B1220"),
                Color.parseColor("#131E33"),
                Color.parseColor("#1B2945"),
            )
            ThemePreset.EMERALD -> Quad(
                Color.parseColor("#34D399"),
                Color.parseColor("#0A1512"),
                Color.parseColor("#11221D"),
                Color.parseColor("#183028"),
            )
            else -> Quad(
                Color.parseColor("#FFD60A"),
                Color.parseColor("#0D0E14"),
                Color.parseColor("#171923"),
                Color.parseColor("#212433"),
            )
        }
        val fg = Color.parseColor("#F4F4F6")
        return ResolvedPalette(
            isLight = false,
            bgTop = ColorUtils.blendARGB(bg, acc, 0.08f),
            bgBottom = bg,
            surface = surf,
            surfaceHigh = surfHigh,
            surfaceInset = Color.parseColor("#080A0F"),
            outline = ColorUtils.setAlphaComponent(fg, 44),
            accent = acc,
            onAccent = contrastFg(acc),
            accentSoft = ColorUtils.setAlphaComponent(acc, 50),
            textPrimary = fg,
            textSecondary = Color.parseColor("#A8B0C2"),
            danger = Color.parseColor("#FF5C5C"),
            success = Color.parseColor("#34D399"),
        )
    }

    private data class Quad(val a: Int, val b: Int, val c: Int, val d: Int)

    private fun parseHex(hex: String, fallback: Int): Int {
        if (hex.isBlank()) return fallback
        return try {
            Color.parseColor(hex.trim())
        } catch (_: Exception) {
            fallback
        }
    }

    private fun contrastFg(color: Int): Int =
        if (ColorUtils.calculateLuminance(color) > 0.35) Color.parseColor("#111111") else Color.WHITE

    fun cardDrawable(fill: Int, stroke: Int, radiusPx: Float, strokePx: Int = 2) = GradientDrawable().apply {
        setColor(fill)
        setStroke(strokePx, stroke)
        cornerRadius = radiusPx
    }

    fun pillDrawable(fill: Int, stroke: Int, strokePx: Int = 2) = GradientDrawable().apply {
        setColor(fill)
        setStroke(strokePx, stroke)
        cornerRadius = 9999f
    }
}
