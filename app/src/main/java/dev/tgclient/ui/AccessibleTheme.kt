package dev.tgclient.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import android.accessibilityservice.AccessibilityServiceInfo
import android.animation.ValueAnimator
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.tgclient.R
import dev.tgclient.settings.ColourPalette
import dev.tgclient.settings.LocalHighContrast
import dev.tgclient.settings.LocalReadingScale
import dev.tgclient.settings.ReadingFont

internal object DisabledHaptics : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}

@Composable
internal fun systemReducesMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    var reduced by remember { mutableStateOf(!ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            }
        }
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer
        )
        observer.onChange(false)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced
}

@Composable
internal fun spokenFeedbackEnabled(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager }
    fun spoken() = manager.isTouchExplorationEnabled || (
        manager.isEnabled && manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).isNotEmpty()
    )
    var enabled by remember(manager) { mutableStateOf(spoken()) }
    DisposableEffect(manager) {
        val exploration = AccessibilityManager.TouchExplorationStateChangeListener { enabled = spoken() }
        val state = AccessibilityManager.AccessibilityStateChangeListener { enabled = spoken() }
        val services = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AccessibilityManager.AccessibilityServicesStateChangeListener { enabled = spoken() }.also {
                manager.addAccessibilityServicesStateChangeListener(context.mainExecutor, it)
            }
        } else null
        manager.addTouchExplorationStateChangeListener(exploration)
        manager.addAccessibilityStateChangeListener(state)
        enabled = spoken()
        onDispose {
            manager.removeTouchExplorationStateChangeListener(exploration)
            manager.removeAccessibilityStateChangeListener(state)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && services != null) {
                manager.removeAccessibilityServicesStateChangeListener(services)
            }
        }
    }
    return enabled
}

@Composable
internal fun ReadingScale(content: @Composable () -> Unit) {
    val percent = LocalReadingScale.current
    if (percent == 100) {
        content()
    } else {
        val base = LocalDensity.current
        val density = remember(base, percent) {
            val multiplier = percent / 100f
            object : Density {
                override val density = base.density
                override val fontScale = base.fontScale * multiplier

                override fun TextUnit.toDp(): Dp = with(base) { toDp() } * multiplier
                override fun Dp.toSp(): TextUnit = with(base) { (this@toSp / multiplier).toSp() }
            }
        }
        CompositionLocalProvider(LocalDensity provides density, content = content)
    }
}

private val defaultTypography = Typography()

internal fun readingTypography(font: ReadingFont, spacing: Boolean): Typography {
    if (font == ReadingFont.System && !spacing) return defaultTypography
    val family = when (font) {
        ReadingFont.System -> null
        ReadingFont.Atkinson -> family(
            R.font.atkinsonhyperlegible_regular, R.font.atkinsonhyperlegible_bold,
            R.font.atkinsonhyperlegible_italic, R.font.atkinsonhyperlegible_bold_italic
        )
        ReadingFont.OpenDyslexic -> family(
            R.font.opendyslexic_regular, R.font.opendyslexic_bold,
            R.font.opendyslexic_italic, R.font.opendyslexic_bold_italic
        )
    }
    fun TextStyle.adjust() = copy(
        fontFamily = family ?: fontFamily,
        letterSpacing = if (spacing) (letterSpacing.value / fontSize.value + 0.05f).em else letterSpacing,
        lineHeight = if (spacing) 1.5.em else lineHeight
    )
    return with(defaultTypography) {
        copy(
            displayLarge = displayLarge.adjust(), displayMedium = displayMedium.adjust(), displaySmall = displaySmall.adjust(),
            headlineLarge = headlineLarge.adjust(), headlineMedium = headlineMedium.adjust(), headlineSmall = headlineSmall.adjust(),
            titleLarge = titleLarge.adjust(), titleMedium = titleMedium.adjust(), titleSmall = titleSmall.adjust(),
            bodyLarge = bodyLarge.adjust(), bodyMedium = bodyMedium.adjust(), bodySmall = bodySmall.adjust(),
            labelLarge = labelLarge.adjust(), labelMedium = labelMedium.adjust(), labelSmall = labelSmall.adjust()
        )
    }
}

private fun family(regular: Int, bold: Int, italic: Int, boldItalic: Int) = FontFamily(
    Font(regular), Font(bold, FontWeight.Bold),
    Font(italic, style = FontStyle.Italic), Font(boldItalic, FontWeight.Bold, FontStyle.Italic)
)

@Immutable
internal data class SemanticColours(
    val success: Color, val reaction: Color, val onReaction: Color, val link: Color = Color.Unspecified
)

private val defaultSemantic = SemanticColours(Color(0xFF176B39), Color(0xFFBA1A1A), Color.White)
internal val LocalSemanticColours = staticCompositionLocalOf { defaultSemantic }

internal fun semanticColours(palette: ColourPalette, dark: Boolean, scheme: ColorScheme): SemanticColours {
    val success = when (palette) {
        ColourPalette.Default -> if (dark) Color(0xFF79DCA2) else defaultSemantic.success
        ColourPalette.RedGreen, ColourPalette.BlueYellow, ColourPalette.HighContrast -> scheme.primary
    }
    return SemanticColours(
        success, scheme.error, scheme.onError,
        if (palette == ColourPalette.Default) Color.Unspecified else scheme.primary
    )
}

internal fun accessibleScheme(base: ColorScheme, palette: ColourPalette, dark: Boolean): ColorScheme {
    if (palette == ColourPalette.Default) return base
    val ink = if (dark) Color.White else Color.Black
    val paper = if (dark) Color.Black else Color.White
    val accent = when (palette) {
        ColourPalette.RedGreen, ColourPalette.HighContrast -> if (dark) Color(0xFFA8CDFF) else Color(0xFF004D9C)
        ColourPalette.BlueYellow -> if (dark) Color(0xFF80E4D6) else Color(0xFF005952)
        ColourPalette.Default -> base.primary
    }
    val error = if (palette == ColourPalette.RedGreen) {
        if (dark) Color(0xFFFFBC81) else Color(0xFF863800)
    } else {
        if (dark) Color(0xFFFFB4AB) else Color(0xFF9C1818)
    }
    val accentContainer = if (dark) Color(0xFF282D35) else Color(0xFFE7EDF3)
    val errorContainer = if (dark) Color(0xFF362C28) else Color(0xFFFFEDE5)
    val themed = base.copy(
        primary = accent, onPrimary = paper, primaryContainer = accentContainer, onPrimaryContainer = ink,
        secondary = accent, onSecondary = paper, secondaryContainer = accentContainer, onSecondaryContainer = ink,
        tertiary = accent, onTertiary = paper, tertiaryContainer = accentContainer, onTertiaryContainer = ink,
        error = error, onError = paper, errorContainer = errorContainer, onErrorContainer = ink,
        inversePrimary = if (dark) Color(0xFF004D75) else Color(0xFFA8CDFF),
        surfaceTint = accent
    )
    if (palette != ColourPalette.HighContrast) return themed
    return themed.copy(
        background = paper, onBackground = ink, surface = paper, onSurface = ink,
        surfaceBright = paper, surfaceDim = paper, surfaceVariant = paper, onSurfaceVariant = ink,
        surfaceContainerLowest = paper, surfaceContainerLow = paper, surfaceContainer = paper,
        surfaceContainerHigh = paper, surfaceContainerHighest = paper,
        outline = ink, outlineVariant = ink, inverseSurface = ink, inverseOnSurface = paper
    )
}

@Composable
internal fun AccessibleDivider(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.outlineVariant) {
    HorizontalDivider(modifier, thickness = if (LocalHighContrast.current) 2.dp else 1.dp, color = color)
}
