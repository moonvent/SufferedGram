package dev.tgclient.settings

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import dev.tgclient.R

internal enum class ReadingFont(val label: Int) {
    System(R.string.accessibility_font_system),
    Atkinson(R.string.accessibility_font_atkinson),
    OpenDyslexic(R.string.accessibility_font_dyslexic)
}

internal enum class ColourPalette(val label: Int) {
    Default(R.string.accessibility_palette_default),
    RedGreen(R.string.accessibility_palette_red_green),
    BlueYellow(R.string.accessibility_palette_blue_yellow),
    HighContrast(R.string.accessibility_palette_high_contrast);

    companion object {
        fun fromKey(key: String?) = entries.firstOrNull { it.name == key } ?: Default
    }
}

@Immutable
internal data class AccessibilityOptions(
    val font: ReadingFont = ReadingFont.System,
    val textScale: Int = 100,
    val spacing: Boolean = false,
    val reduceMotion: Boolean = false,
    val palette: ColourPalette = ColourPalette.Default,
    val haptics: Boolean = true
)

internal val textScales = (90..160 step 10).toList()

internal fun clampTextScale(percent: Int): Int = ((percent.coerceIn(90, 160) + 5) / 10) * 10

internal val LocalSystemReduceMotion = compositionLocalOf { false }
internal val LocalReduceMotion = compositionLocalOf { false }
internal val LocalHighContrast = compositionLocalOf { false }
internal val LocalReadingScale = compositionLocalOf { 100 }
internal val LocalSpokenFeedback = compositionLocalOf { false }

internal fun spokenSummary(vararg parts: String?): String =
    parts.filterNotNull().filter(String::isNotBlank).joinToString(", ")
