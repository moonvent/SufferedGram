package dev.tgclient.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class NumberGroupingTest {
    @Test
    fun smallNumbersStayPlain() {
        assertEquals("0", 0.grouped())
        assertEquals("999", 999.grouped())
        assertEquals("-999", (-999).grouped())
    }

    @Test
    fun thousandsAreGroupedWithUnderscores() {
        assertEquals("1_000", 1000.grouped())
        assertEquals("1_234", 1234.grouped())
        assertEquals("123_456", 123456.grouped())
        assertEquals("1_234_567", 1234567.grouped())
        assertEquals("2_147_483_647", Int.MAX_VALUE.grouped())
    }

    @Test
    fun negativeNumbersKeepTheSignOutsideTheGroups() {
        assertEquals("-12_345", (-12345).grouped())
        assertEquals("-123_456", (-123456L).grouped())
    }

    @Test
    fun longExtremesAreHandled() {
        assertEquals("9_223_372_036_854_775_807", Long.MAX_VALUE.grouped())
        assertEquals("-9_223_372_036_854_775_808", Long.MIN_VALUE.grouped())
    }
}
