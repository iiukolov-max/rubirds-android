package ru.rubirds.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import ru.rubirds.app.security.AppThemeMode

object BirdBrand {
    val HeaderYellow = Color(0xFFF6D444)
    val OnHeaderYellow = Color(0xFF17191E)
    val ActionGreen = Color(0xFF146C43)
    val ActionGreenDark = Color(0xFF0F5132)
    val InputTint = Color(0xFFDFECEF)
    val ScreenBgLight = Color(0xFFF2F3F7)
    val DividerGray = Color(0xFFE6E8EE)
    val AmberTarget = Color(0xFFD97706)
    val BlueTarget = Color(0xFF0284C7)
    val PurpleTarget = Color(0xFF6D28D9)
}

private val LightColors = lightColorScheme(
    primary = BirdBrand.ActionGreen,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7EFE2),
    onPrimaryContainer = Color(0xFF0B3A24),
    secondary = BirdBrand.HeaderYellow,
    onSecondary = BirdBrand.OnHeaderYellow,
    secondaryContainer = Color(0xFFFFF4C2),
    onSecondaryContainer = Color(0xFF2B2300),
    tertiary = BirdBrand.AmberTarget,
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF451A03),
    background = BirdBrand.ScreenBgLight,
    onBackground = Color(0xFF15181E),
    surface = Color.White,
    onSurface = Color(0xFF15181E),
    surfaceVariant = BirdBrand.InputTint,
    onSurfaceVariant = Color(0xFF5D6673),
    outline = Color(0xFFD0D6E0),
    error = Color(0xFFC62828),
    errorContainer = Color(0xFFFDE8E8),
    onErrorContainer = Color(0xFF7F1D1D),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF4CC38A),
    onPrimary = Color(0xFF052E1B),
    primaryContainer = Color(0xFF144B32),
    onPrimaryContainer = Color(0xFFD5F5E3),
    secondary = Color(0xFFE8C438),
    onSecondary = Color(0xFF1E1902),
    tertiary = Color(0xFFF6AD55),
    background = Color(0xFF101316),
    onBackground = Color(0xFFE6E9EE),
    surface = Color(0xFF1A1E24),
    onSurface = Color(0xFFE6E9EE),
    surfaceVariant = Color(0xFF242B33),
    onSurfaceVariant = Color(0xFFA7B1BE),
    outline = Color(0xFF333C47),
)

private val NightColors = darkColorScheme(
    primary = Color(0xFFE07A38),
    onPrimary = Color(0xFF1C0C02),
    primaryContainer = Color(0xFF3A1D0D),
    onPrimaryContainer = Color(0xFFF7C9A6),
    secondary = Color(0xFFD69E2E),
    onSecondary = Color(0xFF1A1200),
    tertiary = Color(0xFF68A357),
    background = Color(0xFF090807),
    onBackground = Color(0xFFE8CDB8),
    surface = Color(0xFF12100E),
    onSurface = Color(0xFFE8CDB8),
    surfaceVariant = Color(0xFF211C18),
    onSurfaceVariant = Color(0xFFB39B88),
    outline = Color(0xFF362D27),
)

@Composable
fun RuBirdsTheme(
    mode: AppThemeMode,
    content: @Composable () -> Unit,
) {
    val scheme = when (mode) {
        AppThemeMode.LIGHT -> LightColors
        AppThemeMode.DARK -> DarkColors
        AppThemeMode.NIGHT -> NightColors
    }
    MaterialTheme(
        colorScheme = scheme,
        content = content,
    )
}
