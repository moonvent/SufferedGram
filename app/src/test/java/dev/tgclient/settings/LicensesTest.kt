package dev.tgclient.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class LicensesTest {
    @Test
    fun reflowJoinsWrappedLinesAndKeepsParagraphs() {
        val text = "MIT License\n\nPermission is hereby granted,\n  free of charge.\r\n\r\nTHE SOFTWARE\nIS PROVIDED\n"
        assertEquals("MIT License\n\nPermission is hereby granted, free of charge.\n\nTHE SOFTWARE IS PROVIDED", text.reflowed())
    }
}
