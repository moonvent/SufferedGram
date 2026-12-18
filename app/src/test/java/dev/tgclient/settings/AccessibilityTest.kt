package dev.tgclient.settings

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.tgclient.ui.accessibleScheme
import dev.tgclient.ui.semanticColours
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityTest {
    @Test
    fun restoresPaletteWithDefaultFallback() {
        for (palette in ColourPalette.entries) assertEquals(palette, ColourPalette.fromKey(palette.name))
        assertEquals(ColourPalette.Default, ColourPalette.fromKey(null))
        assertEquals(ColourPalette.Default, ColourPalette.fromKey("old-palette"))
    }

    @Test
    fun mapsSemanticColoursAndKeepsHighContrastTextReadable() {
        for (dark in listOf(false, true)) {
            val base = if (dark) darkColorScheme() else lightColorScheme()
            assertSame(base, accessibleScheme(base, ColourPalette.Default, dark))
            val green = accessibleScheme(base, ColourPalette.RedGreen, dark)
            val yellow = accessibleScheme(base, ColourPalette.BlueYellow, dark)
            assertNotEquals(green.primary, yellow.primary)
            assertNotEquals(green.error, yellow.error)
            for (palette in ColourPalette.entries.filter { it != ColourPalette.Default }) {
                val scheme = accessibleScheme(base, palette, dark)
                val semantic = semanticColours(palette, dark, scheme)
                assertEquals(scheme.primary, semantic.link)
                assertEquals(scheme.primary, semantic.success)
                assertEquals(scheme.error, semantic.reaction)
                assertNotEquals(semantic.success, semantic.reaction)
                if (palette == ColourPalette.HighContrast) {
                    assertEquals(if (dark) Color.Black else Color.White, scheme.surface)
                    assertContrast(scheme.onSurface, scheme.surface)
                    assertContrast(scheme.onSurfaceVariant, scheme.surfaceVariant)
                    assertContrast(scheme.onBackground, scheme.background)
                    assertContrast(scheme.onPrimary, scheme.primary)
                    assertContrast(scheme.onSecondaryContainer, scheme.secondaryContainer)
                    assertContrast(scheme.onPrimaryContainer, scheme.primaryContainer)
                    assertContrast(scheme.onError, scheme.error)
                    assertContrast(scheme.onErrorContainer, scheme.errorContainer)
                    assertContrast(scheme.primary, scheme.surface)
                    assertContrast(scheme.error, scheme.surface)
                    assertContrast(scheme.outline, scheme.surface)
                }
            }
        }
    }

    @Test
    fun snapsAndClampsReadingScale() {
        assertEquals(90, clampTextScale(Int.MIN_VALUE))
        assertEquals(90, clampTextScale(94))
        assertEquals(100, clampTextScale(95))
        assertEquals(160, clampTextScale(159))
        assertEquals(160, clampTextScale(Int.MAX_VALUE))
        for (scale in textScales) assertEquals(scale, clampTextScale(scale))
    }

    @Test
    fun keepsSpokenSummaryOrderedAndSkipsMissingFields() {
        assertEquals("", spokenSummary(null, "", " "))
        assertEquals("Alex, Photo, A caption, 10:28, Read, Edited, 👍, 2 reactions", spokenSummary(
            "Alex", "Photo", "A caption", "10:28", "Read", "Edited", null, "", "👍, 2 reactions"
        ))
        assertEquals("Weekend, New photo, 4 unread messages, Muted, Pinned", spokenSummary(
            "Weekend", "New photo", null, "4 unread messages", "Muted", "Pinned"
        ))
    }

    private fun assertContrast(foreground: Color, background: Color) {
        val light = maxOf(foreground.luminance(), background.luminance())
        val dark = minOf(foreground.luminance(), background.luminance())
        val ratio = (light + 0.05f) / (dark + 0.05f)
        assertTrue("Contrast ratio $ratio for $foreground on $background", ratio >= 4.5f)
    }
}
