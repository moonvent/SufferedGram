package dev.tgclient.notifications

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.tgclient.R
import org.drinkless.tdlib.TdApi

internal enum class MuteDuration(val seconds: Int, val label: Int) {
    FifteenMinutes(15 * 60, R.string.chat_mute_fifteen_minutes),
    ThirtyMinutes(30 * 60, R.string.chat_mute_thirty_minutes),
    OneHour(60 * 60, R.string.chat_mute_one_hour),
    EightHours(8 * 60 * 60, R.string.chat_mute_eight_hours),
    // TDLib treats durations greater than 366 days as forever.
    Forever(Int.MAX_VALUE, R.string.chat_mute_forever)
}

internal fun TdApi.ChatNotificationSettings.withMuteFor(seconds: Int, scopeMuted: Boolean?) =
    TdApi.ChatNotificationSettings(
        seconds == 0 && scopeMuted == false, seconds,
        useDefaultSound, soundId, useDefaultShowPreview, showPreview,
        useDefaultMuteStories, muteStories, useDefaultStorySound, storySoundId,
        useDefaultShowStoryPoster, showStoryPoster,
        useDefaultDisablePinnedMessageNotifications, disablePinnedMessageNotifications,
        useDefaultDisableMentionNotifications, disableMentionNotifications
    )

@Composable
internal fun MuteDurationDialog(onDismiss: () -> Unit, onSelect: (MuteDuration) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_mute_duration)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (duration in MuteDuration.entries) {
                    TextButton(onClick = { onSelect(duration) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(duration.label))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_mute_cancel)) } }
    )
}
