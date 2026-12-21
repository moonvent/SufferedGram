package dev.tgclient.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import dev.tgclient.R

internal fun NotificationManager.voicePlaybackChannel(context: Context, original: NotificationChannel): String? {
    if (!original.shouldVibrate() || original.importance < NotificationManager.IMPORTANCE_DEFAULT) return null
    val id = "${original.id}_voice_playback"
    if (getNotificationChannel(id) == null) {
        createNotificationChannel(
            NotificationChannel(
                id, context.getString(R.string.notification_voice_playback_channel, original.name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                setSound(null, null)
                vibrationPattern = original.vibrationPattern
                enableVibration(true)
            }
        )
    }
    return getNotificationChannel(id)?.takeIf { it.sound == null && it.shouldVibrate() }?.id
}
