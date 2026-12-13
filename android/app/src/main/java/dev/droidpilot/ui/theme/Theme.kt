package dev.droidpilot.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Developer-tool palette: near-black surfaces, one mint accent, semantic status colours. */
object Palette {
    val Bg = Color(0xFF0B0E14)
    val Surface = Color(0xFF121722)
    val SurfaceHi = Color(0xFF1A2130)
    val Outline = Color(0xFF263042)
    val Text = Color(0xFFE6EDF3)
    val Muted = Color(0xFF8B96A8)
    val Accent = Color(0xFF3DDC97)
    val AccentDim = Color(0xFF1F6B4D)
    val Info = Color(0xFF58A6FF)
    val Warn = Color(0xFFF2B33D)
    val Danger = Color(0xFFFF6B6B)
    val Ok = Color(0xFF3DDC97)

    val LightBg = Color(0xFFF7F8FA)
    val LightSurface = Color(0xFFFFFFFF)
    val LightText = Color(0xFF111827)
    val LightAccent = Color(0xFF0E9F6E)
}

private val Dark = darkColorScheme(
    primary = Palette.Accent, onPrimary = Color(0xFF00281A), primaryContainer = Palette.AccentDim, onPrimaryContainer = Palette.Text,
    secondary = Palette.Info, background = Palette.Bg, onBackground = Palette.Text,
    surface = Palette.Surface, onSurface = Palette.Text, surfaceVariant = Palette.SurfaceHi, onSurfaceVariant = Palette.Muted,
    surfaceContainer = Palette.Surface, surfaceContainerHigh = Palette.SurfaceHi, surfaceContainerLow = Palette.Bg,
    outline = Palette.Outline, outlineVariant = Palette.Outline, error = Palette.Danger,
)

private val Light = lightColorScheme(
    primary = Palette.LightAccent, onPrimary = Color.White, background = Palette.LightBg, onBackground = Palette.LightText,
    surface = Palette.LightSurface, onSurface = Palette.LightText, surfaceVariant = Color(0xFFEEF1F5), onSurfaceVariant = Color(0xFF5B6475),
    outline = Color(0xFFD5DAE1), error = Color(0xFFD64545),
)

val Mono = FontFamily.Monospace

private val Type = Typography().let { t ->
    t.copy(
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = t.labelSmall.copy(letterSpacing = 0.8.sp),
    )
}

val CodeStyle = TextStyle(fontFamily = Mono, fontSize = 12.sp, lineHeight = 17.sp)

@Composable
fun DroidPilotTheme(dark: Boolean? = null, content: @Composable () -> Unit) {
    val useDark = dark ?: isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = if (useDark) Dark else Light,
        typography = Type,
        shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(18.dp)),
        content = content,
    )
}
