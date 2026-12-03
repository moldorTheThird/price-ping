package com.dealhunter.app.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.dealhunter.app.data.AppSettings

data class AccentDef(val name: String, val color: Color)

val Accents = listOf(
    AccentDef("Teal", Color(0xFF0F766E)),
    AccentDef("Indigo", Color(0xFF4F46E5)),
    AccentDef("Rose", Color(0xFFE11D48)),
    AccentDef("Amber", Color(0xFFD97706)),
    AccentDef("Emerald", Color(0xFF059669)),
    AccentDef("Sky", Color(0xFF0284C7)),
    AccentDef("Violet", Color(0xFF7C3AED)),
)

private fun lightScheme(a: Color): ColorScheme {
    val sec = lerp(a, Color(0xFF475569), 0.6f)
    return lightColorScheme(
        primary = a, onPrimary = Color.White,
        primaryContainer = lerp(a, Color.White, 0.86f), onPrimaryContainer = lerp(a, Color.Black, 0.55f),
        secondary = sec, onSecondary = Color.White,
        secondaryContainer = lerp(sec, Color.White, 0.88f), onSecondaryContainer = lerp(sec, Color.Black, 0.5f),
        tertiary = Color(0xFFD97706), onTertiary = Color.White,
        tertiaryContainer = Color(0xFFFDF0D5), onTertiaryContainer = Color(0xFF5C3A00),
        background = Color(0xFFF6F7F9), onBackground = Color(0xFF0F172A),
        surface = Color(0xFFF6F7F9), onSurface = Color(0xFF0F172A),
        surfaceVariant = Color(0xFFE6EAF0), onSurfaceVariant = Color(0xFF475569),
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFFFFFF),
        surfaceContainer = Color(0xFFEEF1F5), surfaceContainerHigh = Color(0xFFE8ECF1), surfaceContainerHighest = Color(0xFFE1E6ED),
        outline = Color(0xFF94A3B8), outlineVariant = Color(0xFFD5DBE4),
        error = Color(0xFFB3261E),
    )
}

private fun darkScheme(a: Color, amoled: Boolean): ColorScheme {
    val sec = lerp(a, Color(0xFFCBD5E1), 0.6f)
    val c = if (amoled) listOf(Color.Black, Color(0xFF0A0C0F), Color(0xFF0F1216), Color(0xFF14181D), Color(0xFF1A1F26))
    else listOf(Color(0xFF0E1116), Color(0xFF141820), Color(0xFF181D26), Color(0xFF1E242E), Color(0xFF252C37))
    return darkColorScheme(
        primary = lerp(a, Color.White, 0.45f), onPrimary = lerp(a, Color.Black, 0.75f),
        primaryContainer = lerp(a, Color.Black, 0.45f), onPrimaryContainer = lerp(a, Color.White, 0.8f),
        secondary = sec, onSecondary = Color(0xFF0F172A),
        secondaryContainer = lerp(sec, Color.Black, 0.6f), onSecondaryContainer = lerp(sec, Color.White, 0.75f),
        tertiary = Color(0xFFFBBF24), onTertiary = Color(0xFF1C1300),
        tertiaryContainer = Color(0xFF3A2D0C), onTertiaryContainer = Color(0xFFFCE3A1),
        errorContainer = Color(0xFF4A1C1A), onErrorContainer = Color(0xFFF9DEDC),
        background = c[0], onBackground = Color(0xFFE6EAF0),
        surface = c[0], onSurface = Color(0xFFE6EAF0),
        surfaceVariant = c[3], onSurfaceVariant = Color(0xFF9AA6B8),
        surfaceContainerLowest = c[0], surfaceContainerLow = c[1],
        surfaceContainer = c[2], surfaceContainerHigh = c[3], surfaceContainerHighest = c[4],
        outline = Color(0xFF5B6678), outlineVariant = Color(0xFF232A34),
        error = Color(0xFFF2B8B5),
    )
}

private val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(28.dp),
)

private val AppTypography = Typography(
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun isDark(s: AppSettings): Boolean = when (s.themeMode) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }

@Composable
fun DealTheme(s: AppSettings, content: @Composable () -> Unit) {
    val dark = isDark(s)
    val ctx = LocalContext.current
    val accent = Accents.getOrElse(s.accent) { Accents[0] }.color
    var scheme = when {
        s.dynamicColor && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkScheme(accent, s.amoled)
        else -> lightScheme(accent)
    }
    if (dark && s.amoled && s.dynamicColor) scheme = scheme.copy(
        background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color(0xFF0A0C0F), surfaceContainer = Color(0xFF0F1216),
    )
    MaterialTheme(colorScheme = scheme, typography = AppTypography, shapes = AppShapes, content = content)
}

fun scoreColor(score: Int): Color = when {
    score >= 85 -> Color(0xFF16A34A)
    score >= 70 -> Color(0xFF65A30D)
    score >= 55 -> Color(0xFFD97706)
    else -> Color(0xFF94A3B8)
}

fun scoreLabel(score: Int): String = when {
    score >= 85 -> "Great deal"
    score >= 70 -> "Good deal"
    score >= 55 -> "Fair"
    else -> "Not a deal"
}

fun trustLabel(t: Int): String = when { t >= 80 -> "high"; t >= 60 -> "medium"; t >= 40 -> "low"; else -> "risky" }

@Composable
fun trustColor(t: Int): Color = when {
    t >= 80 -> scoreColor(85)
    t >= 60 -> MaterialTheme.colorScheme.onSurfaceVariant
    else -> MaterialTheme.colorScheme.error
}
