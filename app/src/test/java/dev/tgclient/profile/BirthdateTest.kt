package dev.tgclient.profile

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BirthdateTest {
    private val today = LocalDate.of(2026, 12, 24)

    @Test
    fun onlyRealPastDatesAreAccepted() {
        assertNotNull(birthdate(24, 12, 2026, today))
        assertNull(birthdate(25, 12, 2026, today))
        assertNull(birthdate(31, 4, 1990, today))
        assertNull(birthdate(1, 13, null, today))
        assertNull(birthdate(1, 1, 1800, today))
    }

    @Test
    fun theYearIsOptional() {
        assertEquals(0, checkNotNull(birthdate(29, 2, null, today)).year)
        assertNull(birthdate(29, 2, 2001, today))
        assertNotNull(birthdate(29, 2, 2004, today))
    }
}
