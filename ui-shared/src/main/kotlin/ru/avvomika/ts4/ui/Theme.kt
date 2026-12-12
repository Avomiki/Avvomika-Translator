package ru.avvomika.ts4.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** AVVOMIKA "Emerald Noir": deep emerald, graphite, dusty lilac, muted violet, neutral grey. No gold. */
object Emerald {
    val Emerald900 = Color(0xFF0B3A2D)
    val Emerald700 = Color(0xFF0F5C45)
    val Emerald500 = Color(0xFF1F8A66)
    val Emerald300 = Color(0xFF6CCBA4)
    val Emerald100 = Color(0xFFD3EFE3)
    val Graphite900 = Color(0xFF15171A)
    val Graphite800 = Color(0xFF1D2024)
    val Graphite700 = Color(0xFF272A2F)
    val Graphite600 = Color(0xFF33373D)
    val Lilac300 = Color(0xFFC3B6D9)
    val Lilac200 = Color(0xFFE4DCEF)
    val Violet600 = Color(0xFF6B5A8C)
    val Violet400 = Color(0xFF9A88BD)
    val Grey500 = Color(0xFF8A8F96)
    val Grey200 = Color(0xFFE3E5E8)
    val Grey100 = Color(0xFFF2F3F5)
    val Error = Color(0xFFC0392B)
    val ErrorDark = Color(0xFFFF8A80)
    val Warning = Color(0xFFB7791F)   // amber/brown, intentionally not gold
    val WarningDark = Color(0xFFE0A85C)
}

val LightColors: ColorScheme = lightColorScheme(
    primary = Emerald.Emerald700, onPrimary = Color.White,
    primaryContainer = Emerald.Emerald100, onPrimaryContainer = Emerald.Emerald900,
    secondary = Emerald.Violet600, onSecondary = Color.White,
    secondaryContainer = Emerald.Lilac200, onSecondaryContainer = Color(0xFF2B2140),
    tertiary = Emerald.Grey500,
    background = Emerald.Grey100, onBackground = Emerald.Graphite800,
    surface = Color.White, onSurface = Emerald.Graphite800,
    surfaceVariant = Color(0xFFECEEF0), onSurfaceVariant = Color(0xFF4A4F57),
    surfaceContainer = Color(0xFFF6F7F8), surfaceContainerHigh = Color(0xFFEEF0F2), surfaceContainerLow = Color(0xFFFAFBFB),
    outline = Color(0xFFB9BEC5), outlineVariant = Color(0xFFDDE0E4),
    error = Emerald.Error,
)

val DarkColors: ColorScheme = darkColorScheme(
    primary = Emerald.Emerald300, onPrimary = Emerald.Emerald900,
    primaryContainer = Emerald.Emerald700, onPrimaryContainer = Emerald.Emerald100,
    secondary = Emerald.Lilac300, onSecondary = Color(0xFF2B2140),
    secondaryContainer = Color(0xFF3F3556), onSecondaryContainer = Emerald.Lilac200,
    tertiary = Emerald.Grey500,
    background = Emerald.Graphite900, onBackground = Color(0xFFE6E7E9),
    surface = Emerald.Graphite800, onSurface = Color(0xFFE6E7E9),
    surfaceVariant = Emerald.Graphite700, onSurfaceVariant = Color(0xFFB8BCC2),
    surfaceContainer = Emerald.Graphite800, surfaceContainerHigh = Emerald.Graphite700, surfaceContainerLow = Color(0xFF191B1F),
    outline = Color(0xFF555A61), outlineVariant = Emerald.Graphite600,
    error = Emerald.ErrorDark,
)

data class ExtraColors(val warning: Color, val tokenVar: Color, val tokenGender: Color, val tokenTag: Color, val tokenBreak: Color, val statusNew: Color, val statusTranslated: Color, val statusReview: Color, val statusApproved: Color)

val LocalExtra = staticCompositionLocalOf {
    ExtraColors(Emerald.Warning, Color(0xFF1F6FB2), Emerald.Violet600, Color(0xFF0F7B6C), Emerald.Grey500, Emerald.Grey500, Emerald.Emerald500, Emerald.Violet400, Emerald.Emerald700)
}

fun extraColors(dark: Boolean) = if (dark) ExtraColors(Emerald.WarningDark, Color(0xFF8EC3F2), Emerald.Lilac300, Color(0xFF6CCBA4), Color(0xFF9AA0A6), Color(0xFF6B7078), Emerald.Emerald300, Emerald.Violet400, Color(0xFF7FE0B5))
else ExtraColors(Emerald.Warning, Color(0xFF1F6FB2), Emerald.Violet600, Color(0xFF0F7B6C), Emerald.Grey500, Color(0xFFB0B4BA), Emerald.Emerald500, Emerald.Violet400, Emerald.Emerald700)

val Mono = FontFamily.Monospace

fun appTypography(scale: Float): Typography {
    val base = Typography()
    fun TextStyle.s() = copy(fontSize = (fontSize.value * scale).sp, lineHeight = (lineHeight.value * scale).sp)
    return Typography(
        displaySmall = base.displaySmall.s(), headlineSmall = base.headlineSmall.s(),
        titleLarge = base.titleLarge.s().copy(fontWeight = FontWeight.SemiBold), titleMedium = base.titleMedium.s(), titleSmall = base.titleSmall.s(),
        bodyLarge = base.bodyLarge.s(), bodyMedium = base.bodyMedium.s(), bodySmall = base.bodySmall.s(),
        labelLarge = base.labelLarge.s(), labelMedium = base.labelMedium.s(), labelSmall = base.labelSmall.s(),
    )
}

@Composable
fun AvvomikaTheme(dark: Boolean, scale: Float, content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(LocalExtra provides extraColors(dark)) {
        MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, typography = appTypography(scale), content = content)
    }
}
