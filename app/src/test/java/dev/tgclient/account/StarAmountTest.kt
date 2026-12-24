package dev.tgclient.account

import java.util.Locale
import org.drinkless.tdlib.TdApi.StarAmount
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class StarAmountTest {
    private val locale = Locale.getDefault()

    @Before fun english() = Locale.setDefault(Locale.US)
    @After fun restore() = Locale.setDefault(locale)

    @Test
    fun amountsShowTheirSignAndFraction() {
        assertEquals("250", StarAmount(250, 0).text(false))
        assertEquals("+250", StarAmount(250, 0).text(true))
        assertEquals("−5.5", StarAmount(-5, -500_000_000).text(true))
        assertEquals("−0.05", StarAmount(0, -50_000_000).text(true))
        assertEquals("0.000000001", StarAmount(0, 1).text(false))
    }
}
