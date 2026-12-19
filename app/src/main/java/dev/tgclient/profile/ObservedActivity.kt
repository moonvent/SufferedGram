package dev.tgclient.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.archive.ActivityKind
import dev.tgclient.archive.ObservedEvent
import dev.tgclient.archive.LocalMessageArchive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import dev.tgclient.ui.ClockFormat
import kotlinx.coroutines.delay
import org.drinkless.tdlib.TdApi

internal fun TdApi.UserStatus?.isHiddenStatus() = this is TdApi.UserStatusRecently ||
    this is TdApi.UserStatusLastWeek || this is TdApi.UserStatusLastMonth

@Composable
internal fun observedEvents(userId: Long): List<ObservedEvent> {
    val archive = LocalMessageArchive.current
    val events by remember(archive, userId) { archive.activity(userId) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    return events
}

@Composable
internal fun observedTimeFormatter(): (Int) -> String {
    val today by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(60_000L - Math.floorMod(value, 60_000L))
        }
    }
    val context = LocalContext.current
    val locale = context.resources.configuration.locales[0]
    val zone = ZoneId.systemDefault()
    return remember(context, locale, today, zone) {
        val date = Instant.ofEpochMilli(today).atZone(zone).toLocalDate()
        val timeFormat = ClockFormat.timeFormatter(locale)
        val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale)
        val format: (Int) -> String = { seconds ->
            val event = Instant.ofEpochSecond(seconds.toLong()).atZone(zone)
            val time = event.format(timeFormat)
            when (event.toLocalDate()) {
                date -> context.getString(R.string.archive_activity_today, time)
                date.minusDays(1) -> context.getString(R.string.archive_activity_yesterday, time)
                else -> context.getString(R.string.archive_activity_date, event.format(dateFormat), time)
            }
        }
        format
    }
}

/** The event's name with how long it lasted, as in "online for 12 min", once its end is known. */
@Composable
internal fun ObservedEvent.label(): String {
    val name = kindLabel()
    val seconds = durationSeconds ?: return name
    return stringResource(R.string.archive_event_with_duration, name, observedDuration(seconds))
}

@Composable
private fun observedDuration(seconds: Int): String = when {
    seconds < 60 -> stringResource(R.string.archive_duration_seconds, seconds)
    seconds < 3600 -> stringResource(R.string.archive_duration_minutes, seconds / 60)
    else -> stringResource(R.string.archive_duration_hours, seconds / 3600, seconds / 60 % 60)
}

@Composable
private fun ObservedEvent.kindLabel() = stringResource(when (kind) {
    ActivityKind.Online -> R.string.archive_event_online
    ActivityKind.Offline -> R.string.archive_event_offline
    ActivityKind.Message -> R.string.archive_event_message
    ActivityKind.Read -> R.string.archive_event_read
    ActivityKind.Typing -> R.string.archive_event_typing
    ActivityKind.RecordingVoice -> R.string.archive_event_recording_voice
    ActivityKind.RecordingVideo -> R.string.archive_event_recording_video
    ActivityKind.SendingVoice -> R.string.archive_event_sending_voice
    ActivityKind.SendingVideo -> R.string.archive_event_sending_video
    ActivityKind.SendingPhoto -> R.string.archive_event_sending_photo
    ActivityKind.SendingFile -> R.string.archive_event_sending_file
    ActivityKind.ChoosingSticker -> R.string.archive_event_choosing_sticker
    ActivityKind.ChoosingLocation -> R.string.archive_event_choosing_location
    ActivityKind.ChoosingContact -> R.string.archive_event_choosing_contact
    ActivityKind.PlayingGame -> R.string.archive_event_playing_game
    ActivityKind.WatchingAnimations -> R.string.archive_event_watching_animation
})
