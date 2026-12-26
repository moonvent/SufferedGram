package dev.tgclient.ui

import dev.tgclient.settings.LocalSystemReduceMotion
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalHapticFeedback
import dev.tgclient.settings.AccessibilityOptions
import dev.tgclient.settings.ColourPalette
import dev.tgclient.settings.LocalHighContrast
import dev.tgclient.settings.LocalReadingScale
import dev.tgclient.settings.LocalReduceMotion
import dev.tgclient.settings.LocalSpokenFeedback
import androidx.compose.ui.graphics.Color

private val light = lightColorScheme(
    primary = Color(0xFF17695D),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC8E9E0),
    onPrimaryContainer = Color(0xFF073B34),
    secondary = Color(0xFF47665F),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE9E5),
    onSecondaryContainer = Color(0xFF233F38),
    tertiary = Color(0xFF47665F),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDCE9E5),
    onTertiaryContainer = Color(0xFF233F38),
    background = Color(0xFFFAF9F7),
    onBackground = Color(0xFF1B1D1D),
    surface = Color(0xFFFAF9F7),
    onSurface = Color(0xFF1B1D1D),
    surfaceVariant = Color(0xFFE6E8E6),
    onSurfaceVariant = Color(0xFF555C59),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF4F3F0),
    surfaceContainer = Color(0xFFEFEEEB),
    surfaceContainerHigh = Color(0xFFEAE9E6),
    surfaceContainerHighest = Color(0xFFE4E6E3),
    outline = Color(0xFF707975),
    outlineVariant = Color(0xFFCED3CF),
    inverseSurface = Color(0xFF303432),
    inverseOnSurface = Color(0xFFF1F1EE),
    inversePrimary = Color(0xFF91D4C5)
)

private val dark = darkColorScheme(
    primary = Color(0xFF91D4C5),
    onPrimary = Color(0xFF073B34),
    primaryContainer = Color(0xFF15534A),
    onPrimaryContainer = Color(0xFFC8E9E0),
    secondary = Color(0xFFABCAC2),
    onSecondary = Color(0xFF233F38),
    secondaryContainer = Color(0xFF334E47),
    onSecondaryContainer = Color(0xFFDCE9E5),
    tertiary = Color(0xFFABCAC2),
    onTertiary = Color(0xFF233F38),
    tertiaryContainer = Color(0xFF334E47),
    onTertiaryContainer = Color(0xFFDCE9E5),
    background = Color(0xFF151719),
    onBackground = Color(0xFFE9EAE7),
    surface = Color(0xFF151719),
    onSurface = Color(0xFFE9EAE7),
    surfaceVariant = Color(0xFF343A38),
    onSurfaceVariant = Color(0xFFB7BFBB),
    surfaceContainerLowest = Color(0xFF101214),
    surfaceContainerLow = Color(0xFF1B1E20),
    surfaceContainer = Color(0xFF202426),
    surfaceContainerHigh = Color(0xFF2A2D30),
    surfaceContainerHighest = Color(0xFF33373A),
    outline = Color(0xFF8A9390),
    outlineVariant = Color(0xFF444B47),
    inverseSurface = Color(0xFFE9EAE7),
    inverseOnSurface = Color(0xFF303432),
    inversePrimary = Color(0xFF17695D)
)

/** Text over a picture or a video is light on dark in both themes. */
@Composable
internal fun OverMediaTheme(content: @Composable () -> Unit) {
    val semantic = remember { semanticColours(ColourPalette.Default, true, dark) }
    CompositionLocalProvider(LocalSemanticColours provides semantic) {
        MaterialTheme(colorScheme = dark, typography = MaterialTheme.typography, content = content)
    }
}

@Composable
internal fun TgTheme(options: AccessibilityOptions, content: @Composable () -> Unit) {
    val isDark = isSystemInDarkTheme()
    val scheme = remember(isDark, options.palette) {
        accessibleScheme(if (isDark) dark else light, options.palette, isDark)
    }
    val semantic = remember(scheme, options.palette, isDark) { semanticColours(options.palette, isDark, scheme) }
    val typography = remember(options.font, options.spacing) { readingTypography(options.font, options.spacing) }
    val systemMotion = systemReducesMotion()
    CompositionLocalProvider(
        LocalSystemReduceMotion provides systemMotion,
        LocalReduceMotion provides (systemMotion || options.reduceMotion),
        LocalHighContrast provides (options.palette == ColourPalette.HighContrast),
        LocalReadingScale provides options.textScale,
        LocalSpokenFeedback provides spokenFeedbackEnabled(),
        LocalSemanticColours provides semantic,
        LocalHapticFeedback provides if (options.haptics) LocalHapticFeedback.current else DisabledHaptics
    ) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}
