package dev.tgclient.ui

import android.content.Context
import android.text.format.DateFormat
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Follows the phone's 12/24-hour setting instead of the locale default.
 * [refresh] runs at startup and on ACTION_TIME_CHANGED, which Android also sends when the user flips that setting.
 */
object ClockFormat {
    @Volatile
    var is24Hour: Boolean = false
        private set

    fun refresh(context: Context) {
        is24Hour = DateFormat.is24HourFormat(context)
    }

    fun timeFormatter(locale: Locale, hour24: Boolean = is24Hour): DateTimeFormatter =
        DateTimeFormatter.ofPattern(timePattern(locale, hour24), locale)

    /** The locale's short time pattern, switched to the requested clock (pure JVM, unit-testable). */
    fun timePattern(locale: Locale, hour24: Boolean): String {
        val localized = DateTimeFormatterBuilder.getLocalizedDateTimePattern(
            null, FormatStyle.SHORT, IsoChronology.INSTANCE, locale
        )
        val has12 = localized.any { it == 'h' || it == 'K' }
        return when {
            hour24 && has12 -> localized.replace(Regex("[hK]+"), "HH").replace(Regex("\\s*a+\\s*"), " ").trim()
            !hour24 && !has12 -> localized.replace(Regex("[Hk]+"), "h") + " a"
            else -> localized
        }
    }
}
