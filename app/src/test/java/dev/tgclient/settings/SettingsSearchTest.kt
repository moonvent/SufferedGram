package dev.tgclient.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsSearchTest {
    @Test
    fun blankOrPunctuationOnlyQueryRestoresAllRows() {
        val text = SettingsSearchText("Font", "System", "typeface")
        assertEquals(SettingsMatch(), text.match(settingsSearchTerms("   ")))
        assertEquals(SettingsMatch(), text.match(settingsSearchTerms(" -… ")))
    }

    @Test
    fun matchesWordPrefixesAcrossTitleSummaryAndKeywords() {
        val speed = SettingsSearchText("Maximum speed", "2x", "voice audio playback")
        assertEquals(SettingsMatch(title = listOf(8..10)), speed.match(settingsSearchTerms(" VOICE   spe ")))
        assertEquals(
            SettingsMatch(title = listOf(8..12), summary = listOf(0..0)),
            speed.match(settingsSearchTerms("2 SPEED voice"))
        )
        assertNull(speed.match(settingsSearchTerms("voice spd")))
        assertNull(speed.match(settingsSearchTerms("peed")))
        assertNull(speed.match(settingsSearchTerms("max nonexistent")))
    }

    @Test
    fun matchesAccentsAndHighlightsOriginalText() {
        val text = SettingsSearchText("Café cache", "Cafe\u0301 storage", "mémoire")
        assertEquals(
            SettingsMatch(title = listOf(0..3), summary = listOf(0..4)),
            text.match(settingsSearchTerms("cafe mem"))
        )
        assertEquals(SettingsMatch(title = listOf(5..9)), text.match(settingsSearchTerms("CÁCHE")))
    }

    @Test
    fun keepsHighlightRangesSeparateAndUsesLongestMatchingPrefix() {
        val text = SettingsSearchText("Font fallback", "Fallback font", "typeface")
        assertEquals(
            SettingsMatch(title = listOf(0..3, 5..5), summary = listOf(0..0, 9..12)),
            text.match(settingsSearchTerms("f font f"))
        )
    }

    @Test
    fun metadataCanMatchWithoutVisibleHighlights() {
        val palette = SettingsSearchText("Colour palette", "Default", "color appearance dark light")
        assertEquals(SettingsMatch(), palette.match(settingsSearchTerms("dark")))
        assertNotNull(palette.match(settingsSearchTerms("PALET DEFAULT")))
        assertNull(palette.match(settingsSearchTerms("ark")))
    }
}
