package com.localcam.viewer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp

object CamColors {
    val Bg = Color(0xFF0A101D)
    val Surface = Color(0xFF111A2C)
    val Card = Color(0xFF172338)
    val CardBorder = Color(0xFF23324D)
    val Accent = Color(0xFF14B8A6)       // Teal
    val AccentSoft = Color(0xFF133339)
    val Info = Color(0xFF38BDF8)
    val Success = Color(0xFF22C55E)
    val Warning = Color(0xFFF59E0B)
    val Danger = Color(0xFFEF4444)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextMuted = Color(0xFF94A3B8)
}

private val AppColorScheme = darkColorScheme(
    primary = CamColors.Accent,
    onPrimary = Color(0xFF04221F),
    primaryContainer = CamColors.AccentSoft,
    onPrimaryContainer = Color(0xFF99F6E4),
    secondary = CamColors.Info,
    onSecondary = Color(0xFF042334),
    secondaryContainer = Color(0xFF132D44),
    onSecondaryContainer = Color(0xFFBAE6FD),
    tertiary = CamColors.Warning,
    tertiaryContainer = Color(0xFF3A290D),
    onTertiaryContainer = Color(0xFFFDE68A),
    background = CamColors.Bg,
    onBackground = CamColors.TextPrimary,
    surface = CamColors.Surface,
    onSurface = CamColors.TextPrimary,
    surfaceVariant = CamColors.Card,
    onSurfaceVariant = CamColors.TextMuted,
    outline = CamColors.CardBorder,
    error = CamColors.Danger,
    errorContainer = Color(0xFF3B1519),
    onErrorContainer = Color(0xFFFECACA),
)

private val AppTypography = Typography(
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = CamColors.TextPrimary),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = CamColors.TextPrimary),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = CamColors.TextPrimary),
    bodyMedium = TextStyle(fontSize = 14.sp, color = CamColors.TextPrimary),
    bodySmall = TextStyle(fontSize = 12.sp, color = CamColors.TextMuted),
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = CamColors.TextMuted),
)

@Composable
fun LocalCamTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(
            colorScheme = AppColorScheme,
            typography = AppTypography,
            content = content,
        )
    }
}
