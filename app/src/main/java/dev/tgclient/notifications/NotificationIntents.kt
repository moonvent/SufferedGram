package dev.tgclient.notifications

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.RemoteInput
import dev.tgclient.MainActivity
import dev.tgclient.TgApplication

internal object NotificationIntents {
    private const val OPEN = "dev.tgclient.notifications.OPEN"
    private const val SETTING = "dev.tgclient.notifications.SETTING"
    const val REPLY = "dev.tgclient.notifications.REPLY"
    const val READ = "dev.tgclient.notifications.READ"
    const val DISMISS = "dev.tgclient.notifications.DISMISS"
    const val REPLY_TEXT = "reply_text"
    private const val EXTRA_MESSAGES = "message_ids"
    private const val EXTRA_REPLY_TO = "reply_to"

    fun open(
        context: Context,
        chatId: Long? = null,
        messageId: Long = 0L,
        reaction: Boolean = false,
        slotId: Int? = null
    ): PendingIntent = PendingIntent.getActivity(
        context, 0, navigationIntent(context, chatId, messageId, reaction, slotId), PendingIntent.FLAG_IMMUTABLE
    )

    /** Opens the settings at one of their entries. */
    fun openSetting(context: Context, entry: String): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(SETTING, uri("setting", entry)).setClassName(context, "${context.packageName}.notifications.OpenChat")
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE
    )

    fun settingEntry(context: Context, intent: Intent?): String? = intent?.takeIf {
        it.action == SETTING && it.component?.className == "${context.packageName}.notifications.OpenChat"
    }?.data?.lastPathSegment

    fun navigationIntent(
        context: Context,
        chatId: Long?,
        messageId: Long = 0L,
        reaction: Boolean = false,
        slotId: Int? = null
    ): Intent = Intent(context, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (chatId != null || slotId != null) {
            setClassName(context, "${context.packageName}.notifications.OpenChat")
            action = OPEN
            val host = "chat-${slotId ?: 0}"
            data = if (reaction) uri(host, (chatId ?: 0L).toString(), messageId.toString(), "reaction")
            else uri(host, (chatId ?: 0L).toString(), messageId.toString())
        }
    }

    fun openTarget(context: Context, intent: Intent?): NotificationOpenTarget? {
        val uri = intent?.takeIf {
            it.action == OPEN && it.component?.className == "${context.packageName}.notifications.OpenChat"
        }?.data ?: return null
        val slotId = slotId(uri, "chat") ?: return null
        val parts = uri.pathSegments
        val chatId = parts.firstOrNull()?.toLongOrNull() ?: return null
        return NotificationOpenTarget(chatId, parts.getOrNull(1)?.toLongOrNull() ?: 0L, parts.getOrNull(2) == "reaction", slotId)
    }

    fun action(
        context: Context,
        slotId: Int,
        action: String,
        chatId: Long,
        groupId: Int,
        lastNotificationId: Int,
        messageIds: LongArray = longArrayOf(),
        replyTo: Long = 0
    ): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            this.action = action
            data = uri("notification-$slotId", chatId.toString(), groupId.toString(), lastNotificationId.toString())
            putExtra(EXTRA_MESSAGES, messageIds)
            putExtra(EXTRA_REPLY_TO, replyTo)
        }
        val mutability = if (action == REPLY) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, 0, intent, mutability or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun target(intent: Intent): NotificationTarget? {
        val uri = intent.data ?: return null
        val slotId = slotId(uri, "notification") ?: return null
        val parts = uri.pathSegments
        if (parts.size != 3) return null
        return NotificationTarget(
            chatId = parts[0].toLongOrNull() ?: return null,
            groupId = parts[1].toIntOrNull() ?: return null,
            lastNotificationId = parts[2].toIntOrNull() ?: return null,
            messageIds = intent.getLongArrayExtra(EXTRA_MESSAGES) ?: longArrayOf(),
            replyTo = intent.getLongExtra(EXTRA_REPLY_TO, 0),
            slotId = slotId
        )
    }

    private fun slotId(uri: Uri, base: String): Int? {
        if (uri.scheme != "tgclient") return null
        val host = uri.host ?: return null
        return when (host) {
            base -> 0
            "${base}_test" -> 1
            else -> host.removePrefix("$base-").takeIf { host.startsWith("$base-") }
                ?.toIntOrNull()?.takeIf { it >= 0 }
        }
    }

    private fun uri(host: String, vararg parts: String): Uri =
        Uri.Builder().scheme("tgclient").authority(host).apply { parts.forEach { appendPath(it) } }.build()
}

internal data class NotificationOpenTarget(
    val chatId: Long,
    val messageId: Long,
    val reaction: Boolean,
    val slotId: Int,
    /** The way back leads to the screen that was open, not to the chat list. */
    val keepScreens: Boolean = false
)

internal data class NotificationTarget(
    val chatId: Long,
    val groupId: Int,
    val lastNotificationId: Int,
    val messageIds: LongArray,
    val replyTo: Long,
    val slotId: Int
)

class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val target = NotificationIntents.target(intent) ?: return
        val reply = if (action == NotificationIntents.REPLY) {
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence(NotificationIntents.REPLY_TEXT)
                ?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return
        } else null
        val result = goAsync()
        (context.applicationContext as TgApplication).graph.runNotificationAction(action, target, reply, result)
    }
}
