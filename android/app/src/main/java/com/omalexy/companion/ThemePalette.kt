package com.omalexy.companion

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.drawable.GradientDrawable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import org.json.JSONObject

enum class ThemeAppearanceMode(val key: String, val label: String) {
    DARK("dark", "Dark (Default)"),
    LIGHT("light", "Light"),
    AUTO("auto", "Device Auto");

    companion object {
        fun fromKey(key: String?): ThemeAppearanceMode =
            entries.firstOrNull { it.key == key } ?: DARK
    }
}

enum class ThemeSource(val key: String, val label: String) {
    DEFAULT("default", "Omalexy Default (Minimal Monochrome)"),
    OMARCHY_LIVE("omarchy_live", "Follow Omarchy Desktop Live"),
    OMARCHY_PRESET("omarchy_preset", "Pick an Omarchy Theme");

    companion object {
        fun fromKey(key: String?): ThemeSource =
            entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

data class OmarchyThemeSpec(
    val id: String,
    val name: String,
    val isLight: Boolean = false,
    val canvasSoft: Color,
    val canvas: Color,
    val canvasSoft2: Color,
    val divider: Color,
    val accent: Color,
    val onAccent: Color,
    val ink: Color,
    val body: Color,
    val mute: Color,
    val active: Color,
    val dot1: Color,
    val dot2: Color,
    val dot3: Color,
    val error: Color = Color(0xFFF7768E),
    val warning: Color = Color(0xFFE0AF68),
)

@Immutable
data class OmalexyPalette(
    val isLight: Boolean,
    val primary: Color,
    val onPrimary: Color,
    val ink: Color,
    val body: Color,
    val mute: Color,
    val canvas: Color,
    val canvasSoft: Color,
    val canvasSoft2: Color,
    val tonal: Color,
    val divider: Color,
    val dock: Color,
    val dockRim: Color,
    val hairline: Color,
    val hairlineStrong: Color,
    val link: Color,
    val success: Color,
    val successSoft: Color,
    val warning: Color,
    val warningSoft: Color,
    val error: Color,
    val errorSoft: Color,
    val log: Color,
    val syncedThemeName: String? = null,
) {
    fun toResolvedPalette(): ResolvedPalette {
        return ResolvedPalette(
            isLight = isLight,
            bgTop = canvasSoft.toArgb(),
            bgBottom = canvasSoft.toArgb(),
            surface = canvas.toArgb(),
            surfaceHigh = tonal.toArgb(),
            surfaceInset = log.toArgb(),
            outline = hairline.toArgb(),
            accent = primary.toArgb(),
            onAccent = onPrimary.toArgb(),
            accentSoft = successSoft.toArgb(),
            textPrimary = ink.toArgb(),
            textSecondary = body.toArgb(),
            danger = error.toArgb(),
            success = success.toArgb(),
        )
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

object OmalexyTypographyTokens {
    val sansFamily = FontFamily.SansSerif
    val monoFamily = FontFamily.Monospace

    val displayLg = TextStyle(
        fontFamily = sansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-1.1).sp,
    )
    val displayMd = TextStyle(
        fontFamily = sansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.7).sp,
    )
    val titleSm = TextStyle(
        fontFamily = sansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.4).sp,
    )
    val bodyMd = TextStyle(
        fontFamily = sansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    )
    val bodyMdStrong = TextStyle(
        fontFamily = sansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    )
    val bodySm = TextStyle(
        fontFamily = sansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = (-0.15).sp,
    )
    val captionMono = TextStyle(
        fontFamily = monoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    )
    val codeTerminal = TextStyle(
        fontFamily = monoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 18.sp,
    )
    val buttonLg = TextStyle(
        fontFamily = sansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    )
    val buttonSm = TextStyle(
        fontFamily = sansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    )
}

object OmalexyShapes {
    val xs = RoundedCornerShape(4.dp)
    val sm = RoundedCornerShape(6.dp)
    val md = RoundedCornerShape(10.dp)
    val lg = RoundedCornerShape(14.dp)
    val pill = RoundedCornerShape(9999.dp)
}

object ThemeEngine {
    private const val PREFS = "omalexy_prefs"
    private const val KEY_APPEARANCE = "theme_appearance_mode"
    private const val KEY_SOURCE = "theme_source"
    private const val KEY_OMARCHY_PRESET_ID = "theme_omarchy_preset_id"
    private const val KEY_ONBOARDING_DONE = "onboarding_done"

    val DarkDefault = OmalexyPalette(
        isLight = false,
        primary = Color(0xFFEDEDED),
        onPrimary = Color(0xFF0A0A0A),
        ink = Color(0xFFEDEDED),
        body = Color(0xFFA1A1A1),
        mute = Color(0xFF666666),
        canvas = Color(0xFF141414),
        canvasSoft = Color(0xFF0A0A0A),
        canvasSoft2 = Color(0xFF1C1C1C),
        tonal = Color(0xFF161616),
        divider = Color(0xFF1A1A1A),
        dock = Color(0xD9161616),
        dockRim = Color(0x14FFFFFF),
        hairline = Color(0xFF262626),
        hairlineStrong = Color(0xFF525252),
        link = Color(0xFF3291FF),
        success = Color(0xFF3291FF),
        successSoft = Color(0xFF0D2544),
        warning = Color(0xFFF5A623),
        warningSoft = Color(0xFF332205),
        error = Color(0xFFFF453A),
        errorSoft = Color(0xFF3B0D0C),
        log = Color(0xFF0E0E0E),
        syncedThemeName = null,
    )

    val LightDefault = OmalexyPalette(
        isLight = true,
        primary = Color(0xFF171717),
        onPrimary = Color(0xFFFFFFFF),
        ink = Color(0xFF171717),
        body = Color(0xFF4D4D4D),
        mute = Color(0xFF888888),
        canvas = Color(0xFFFFFFFF),
        canvasSoft = Color(0xFFFAFAFA),
        canvasSoft2 = Color(0xFFF5F5F5),
        tonal = Color(0xFFF0F0F0),
        divider = Color(0xFFEBEBEB),
        dock = Color(0xD9FFFFFF),
        dockRim = Color(0x14000000),
        hairline = Color(0xFFEBEBEB),
        hairlineStrong = Color(0xFFA1A1A1),
        link = Color(0xFF0070F3),
        success = Color(0xFF0070F3),
        successSoft = Color(0xFFD3E5FF),
        warning = Color(0xFFF5A623),
        warningSoft = Color(0xFFFFEFCF),
        error = Color(0xFFEE0000),
        errorSoft = Color(0xFFF7D4D6),
        log = Color(0xFFF5F5F5),
        syncedThemeName = null,
    )

    val OmarchyThemeGallery = listOf(
        OmarchyThemeSpec(
            id = "tokyo_night",
            name = "Tokyo Night",
            canvasSoft = Color(0xFF1A1B26),
            canvas = Color(0xFF24283B),
            canvasSoft2 = Color(0xFF1F2335),
            divider = Color(0xFF292E42),
            accent = Color(0xFF7AA2F7),
            onAccent = Color(0xFF1A1B26),
            ink = Color(0xFFC0CAF5),
            body = Color(0xFFA9B1D6),
            mute = Color(0xFF565F89),
            active = Color(0xFF9ECE6A),
            dot1 = Color(0xFF1A1B26),
            dot2 = Color(0xFF7AA2F7),
            dot3 = Color(0xFFBB9AF7),
        ),
        OmarchyThemeSpec(
            id = "catppuccin_mocha",
            name = "Catppuccin Mocha",
            canvasSoft = Color(0xFF1E1E2E),
            canvas = Color(0xFF313244),
            canvasSoft2 = Color(0xFF181825),
            divider = Color(0xFF313244),
            accent = Color(0xFFCBA6F7),
            onAccent = Color(0xFF1E1E2E),
            ink = Color(0xFFCDD6F4),
            body = Color(0xFFBAC2DE),
            mute = Color(0xFF6C7086),
            active = Color(0xFFA6E3A1),
            dot1 = Color(0xFF1E1E2E),
            dot2 = Color(0xFFCBA6F7),
            dot3 = Color(0xFFF38BA8),
            error = Color(0xFFF38BA8),
        ),
        OmarchyThemeSpec(
            id = "nord",
            name = "Nord",
            canvasSoft = Color(0xFF2E3440),
            canvas = Color(0xFF3B4252),
            canvasSoft2 = Color(0xFF272C36),
            divider = Color(0xFF434C5E),
            accent = Color(0xFF88C0D0),
            onAccent = Color(0xFF2E3440),
            ink = Color(0xFFECEFF4),
            body = Color(0xFFD8DEE9),
            mute = Color(0xFF7B88A1),
            active = Color(0xFFA3BE8C),
            dot1 = Color(0xFF2E3440),
            dot2 = Color(0xFF88C0D0),
            dot3 = Color(0xFF81A1C1),
            error = Color(0xFFBF616A),
        ),
        OmarchyThemeSpec(
            id = "gruvbox_dark",
            name = "Gruvbox Dark",
            canvasSoft = Color(0xFF282828),
            canvas = Color(0xFF3C3836),
            canvasSoft2 = Color(0xFF1D2021),
            divider = Color(0xFF504945),
            accent = Color(0xFFFABD2F),
            onAccent = Color(0xFF282828),
            ink = Color(0xFFEBDBB2),
            body = Color(0xFFD5C4A1),
            mute = Color(0xFF928374),
            active = Color(0xFFB8BB26),
            dot1 = Color(0xFF282828),
            dot2 = Color(0xFFFABD2F),
            dot3 = Color(0xFFFE8019),
            error = Color(0xFFFB4934),
        ),
        OmarchyThemeSpec(
            id = "rose_pine",
            name = "Rose Pine",
            canvasSoft = Color(0xFF191724),
            canvas = Color(0xFF26233A),
            canvasSoft2 = Color(0xFF1F1D2E),
            divider = Color(0xFF2E2A44),
            accent = Color(0xFFEBBCBA),
            onAccent = Color(0xFF191724),
            ink = Color(0xFFE0DEF4),
            body = Color(0xFF908CAA),
            mute = Color(0xFF6E6A86),
            active = Color(0xFF9CCFD8),
            dot1 = Color(0xFF191724),
            dot2 = Color(0xFFEBBCBA),
            dot3 = Color(0xFFC4A7E7),
            error = Color(0xFFEB6F92),
        ),
        OmarchyThemeSpec(
            id = "everforest",
            name = "Everforest",
            canvasSoft = Color(0xFF272E33),
            canvas = Color(0xFF323C41),
            canvasSoft2 = Color(0xFF1E2326),
            divider = Color(0xFF414B50),
            accent = Color(0xFFA7C080),
            onAccent = Color(0xFF272E33),
            ink = Color(0xFFD3C6AA),
            body = Color(0xFFA7B09E),
            mute = Color(0xFF7A8478),
            active = Color(0xFF83C092),
            dot1 = Color(0xFF272E33),
            dot2 = Color(0xFFA7C080),
            dot3 = Color(0xFFDBBC7F),
            error = Color(0xFFE67E80),
        ),
    )

    fun loadAppearanceMode(context: Context): ThemeAppearanceMode =
        ThemeAppearanceMode.fromKey(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_APPEARANCE, null))

    fun saveAppearanceMode(context: Context, mode: ThemeAppearanceMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_APPEARANCE, mode.key).apply()
    }

    fun loadThemeSource(context: Context): ThemeSource =
        ThemeSource.fromKey(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SOURCE, null))

    fun saveThemeSource(context: Context, source: ThemeSource) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SOURCE, source.key).apply()
    }

    fun loadOmarchyPresetId(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_OMARCHY_PRESET_ID, null) ?: "tokyo_night"

    fun saveOmarchyPresetId(context: Context, id: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_OMARCHY_PRESET_ID, id).apply()
    }

    fun isOnboardingDone(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ONBOARDING_DONE, false)

    fun setOnboardingDone(context: Context, done: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ONBOARDING_DONE, done).apply()
    }

    fun resolvePalette(
        context: Context,
        appearanceMode: ThemeAppearanceMode = loadAppearanceMode(context),
        source: ThemeSource = loadThemeSource(context),
        omarchyPresetId: String = loadOmarchyPresetId(context),
        laptopTheme: JSONObject? = LinkState.laptopTheme.value,
    ): OmalexyPalette {
        if (source == ThemeSource.OMARCHY_PRESET) {
            val spec = OmarchyThemeGallery.firstOrNull { it.id == omarchyPresetId } ?: OmarchyThemeGallery.first()
            return fromOmarchySpec(spec)
        }

        if (source == ThemeSource.OMARCHY_LIVE && laptopTheme != null) {
            return fromLaptopThemeJson(laptopTheme)
        }

        val sysNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val useLight = when (appearanceMode) {
            ThemeAppearanceMode.DARK -> false
            ThemeAppearanceMode.LIGHT -> true
            ThemeAppearanceMode.AUTO -> !sysNight
        }
        return if (useLight) LightDefault else DarkDefault
    }

    private fun fromOmarchySpec(spec: OmarchyThemeSpec): OmalexyPalette {
        val dockBg = spec.canvas.copy(alpha = 0.88f)
        val dockRim = spec.accent.copy(alpha = 0.16f)
        return OmalexyPalette(
            isLight = spec.isLight,
            primary = spec.accent,
            onPrimary = spec.onAccent,
            ink = spec.ink,
            body = spec.body,
            mute = spec.mute,
            canvas = spec.canvas,
            canvasSoft = spec.canvasSoft,
            canvasSoft2 = spec.canvasSoft2,
            tonal = spec.canvas,
            divider = spec.divider,
            dock = dockBg,
            dockRim = dockRim,
            hairline = spec.divider,
            hairlineStrong = spec.accent.copy(alpha = 0.5f),
            link = spec.accent,
            success = spec.active,
            successSoft = spec.accent.copy(alpha = 0.18f),
            warning = spec.warning,
            warningSoft = spec.warning.copy(alpha = 0.16f),
            error = spec.error,
            errorSoft = spec.error.copy(alpha = 0.18f),
            log = spec.canvasSoft2,
            syncedThemeName = spec.name,
        )
    }

    private fun fromLaptopThemeJson(laptopTheme: JSONObject): OmalexyPalette {
        val light = laptopTheme.optBoolean("light", false)
        val bgInt = parseHex(laptopTheme.optString("background"), if (light) AndroidColor.parseColor("#FAFAFA") else AndroidColor.parseColor("#1A1B26"))
        val fgInt = parseHex(laptopTheme.optString("foreground"), if (light) AndroidColor.parseColor("#171717") else AndroidColor.parseColor("#C0CAF5"))
        val accInt = parseHex(laptopTheme.optString("accent"), AndroidColor.parseColor("#7AA2F7"))
        val onAccInt = parseHex(laptopTheme.optString("accentForeground"), contrastFg(accInt))
        val redInt = parseHex(laptopTheme.optString("red"), if (light) AndroidColor.parseColor("#EE0000") else AndroidColor.parseColor("#F7768E"))
        val greenInt = parseHex(laptopTheme.optString("green"), if (light) AndroidColor.parseColor("#0070F3") else AndroidColor.parseColor("#9ECE6A"))
        val yellowInt = parseHex(laptopTheme.optString("yellow"), AndroidColor.parseColor("#E0AF68"))
        val mutedInt = parseHex(laptopTheme.optString("muted"), ColorUtils.setAlphaComponent(fgInt, 128))
        val mixTarget = if (light) AndroidColor.BLACK else AndroidColor.WHITE
        val surfaceInt = ColorUtils.blendARGB(bgInt, mixTarget, if (light) 0.04f else 0.07f)
        val surfaceAltInt = ColorUtils.blendARGB(bgInt, AndroidColor.BLACK, if (light) 0.04f else 0.18f)
        val dividerInt = ColorUtils.blendARGB(bgInt, fgInt, if (light) 0.10f else 0.12f)
        val bodyInt = ColorUtils.blendARGB(fgInt, bgInt, 0.22f)

        val surfaceColor = Color(surfaceInt)
        val accentColor = Color(accInt)
        return OmalexyPalette(
            isLight = light,
            primary = accentColor,
            onPrimary = Color(onAccInt),
            ink = Color(fgInt),
            body = Color(bodyInt),
            mute = Color(mutedInt),
            canvas = surfaceColor,
            canvasSoft = Color(bgInt),
            canvasSoft2 = Color(surfaceAltInt),
            tonal = surfaceColor,
            divider = Color(dividerInt),
            dock = surfaceColor.copy(alpha = 0.88f),
            dockRim = accentColor.copy(alpha = 0.18f),
            hairline = Color(dividerInt),
            hairlineStrong = accentColor.copy(alpha = 0.5f),
            link = accentColor,
            success = Color(greenInt),
            successSoft = accentColor.copy(alpha = 0.18f),
            warning = Color(yellowInt),
            warningSoft = Color(yellowInt).copy(alpha = 0.16f),
            error = Color(redInt),
            errorSoft = Color(redInt).copy(alpha = 0.18f),
            log = Color(surfaceAltInt),
            syncedThemeName = laptopTheme.optString("name").ifBlank { "OMARCHY LIVE" },
        )
    }

    // Backwards-compatible resolver for View widgets / TouchpadView
    fun resolveCurrent(context: Context): ResolvedPalette = resolvePalette(context).toResolvedPalette()

    private fun parseHex(hex: String, fallback: Int): Int {
        if (hex.isBlank()) return fallback
        return try {
            AndroidColor.parseColor(hex.trim())
        } catch (_: Exception) {
            fallback
        }
    }

    private fun contrastFg(color: Int): Int =
        if (ColorUtils.calculateLuminance(color) > 0.35) AndroidColor.parseColor("#0A0A0A") else AndroidColor.WHITE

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

val LocalOmalexyPalette = staticCompositionLocalOf { ThemeEngine.DarkDefault }

@Composable
fun OmalexyTheme(
    palette: OmalexyPalette,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (palette.isLight) {
        lightColorScheme(
            primary = palette.primary,
            onPrimary = palette.onPrimary,
            background = palette.canvasSoft,
            onBackground = palette.ink,
            surface = palette.canvas,
            onSurface = palette.ink,
            surfaceVariant = palette.tonal,
            onSurfaceVariant = palette.body,
            outline = palette.hairline,
            error = palette.error,
        )
    } else {
        darkColorScheme(
            primary = palette.primary,
            onPrimary = palette.onPrimary,
            background = palette.canvasSoft,
            onBackground = palette.ink,
            surface = palette.canvas,
            onSurface = palette.ink,
            surfaceVariant = palette.tonal,
            onSurfaceVariant = palette.body,
            outline = palette.hairline,
            error = palette.error,
        )
    }
    CompositionLocalProvider(LocalOmalexyPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}
