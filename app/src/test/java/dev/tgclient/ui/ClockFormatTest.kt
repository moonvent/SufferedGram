package dev.tgclient.ui

import java.time.LocalTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ClockFormatTest {
    private val evening = LocalTime.of(21, 5)

    @Test
    fun usEnglishFollowsThePhoneSetting() {
        assertEquals("9:05 PM", evening.format(ClockFormat.timeFormatter(Locale.US, hour24 = false)).normalized())
        assertEquals("21:05", evening.format(ClockFormat.timeFormatter(Locale.US, hour24 = true)))
    }

    @Test
    fun twentyFourHourLocaleCanShowTwelveHours() {
        assertEquals("21:05", evening.format(ClockFormat.timeFormatter(Locale.GERMANY, hour24 = true)))
        assertEquals("9:05 PM", evening.format(ClockFormat.timeFormatter(Locale.GERMANY, hour24 = false)).normalized())
    }

    // JDK locale data may use a narrow no-break space before the marker.
    private fun String.normalized() = replace('\u202F', ' ').replace('\u00A0', ' ')
}
