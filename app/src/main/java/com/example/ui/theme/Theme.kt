package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.data.AppLanguage
import com.example.data.AppThemeMode

private val DarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = Color(0xFF001F26),
    primaryContainer = CyanContainer,
    onPrimaryContainer = OnCyanContainer,
    secondary = AzureBlue,
    onSecondary = Color.White,
    secondaryContainer = AzureContainer,
    onSecondaryContainer = OnAzureContainer,
    tertiary = CinemaAmber,
    onTertiary = Color(0xFF241800),
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = OnAmberContainer,
    background = ObsidianCanvas,
    onBackground = TextPrimaryDark,
    surface = SlateSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = SlateContainer,
    onSurfaceVariant = TextSecondaryDark,
    surfaceContainerLowest = ObsidianCanvas,
    surfaceContainerLow = SlateSurface,
    surfaceContainer = SlateContainer,
    surfaceContainerHigh = SlateContainerHigh,
    surfaceContainerHighest = Color(0xFF24314F),
    outline = SlateOutline,
    outlineVariant = Color(0xFF1D2740),
    error = ErrorRed,
    onError = Color.White,
    errorContainer = ErrorContainerDark,
    onErrorContainer = Color(0xFFFFD6D6)
)

private val LightColorScheme = lightColorScheme(
    primary = CyanLightPrimary,
    onPrimary = Color.White,
    primaryContainer = CyanLightContainer,
    onPrimaryContainer = Color(0xFF002026),
    secondary = AzureLightSecondary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDBEAFE),
    onSecondaryContainer = Color(0xFF0A2463),
    tertiary = AmberLightTertiary,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFEAB5),
    onTertiaryContainer = Color(0xFF2B1C00),
    background = DaylightCanvas,
    onBackground = TextPrimaryLight,
    surface = DaylightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = DaylightContainer,
    onSurfaceVariant = TextSecondaryLight,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = DaylightSurface,
    surfaceContainer = DaylightContainer,
    surfaceContainerHigh = DaylightContainerHigh,
    surfaceContainerHighest = Color(0xFFD2DDF0),
    outline = DaylightOutline,
    outlineVariant = Color(0xFFDCE5F4),
    error = Color(0xFFBA1A1A),
    onError = Color.White
)

private val WaqasShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun WaqasPlayerTheme(
    themeMode: AppThemeMode = AppThemeMode.DARK,
    language: AppLanguage = AppLanguage.ENGLISH,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme = if (isDark) DarkColorScheme else LightColorScheme
    val typography = buildAppTypography(isUrdu = language == AppLanguage.URDU)

    MaterialTheme(
        colorScheme = colorScheme,
        typography = typography,
        shapes = WaqasShapes,
        content = content
    )
}
