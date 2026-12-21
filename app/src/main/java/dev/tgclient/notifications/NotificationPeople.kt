package dev.tgclient.notifications

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.LruCache
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import dev.tgclient.R
import dev.tgclient.chats.singleLine
import dev.tgclient.chats.chatInitials
import dev.tgclient.chats.preview
import dev.tgclient.chats.mediaCaption
import dev.tgclient.chats.stickerLabel
import dev.tgclient.files.FileRepository
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

internal class NotificationPeople(
    private val context: Context,
    private val client: TdClient,
    private val files: FileRepository
) {
    private val icons = LruCache<String, IconCompat>(64)

    val savedAvatar: Bitmap by lazy {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(62, 99, 164))
        context.getDrawable(R.drawable.ic_bookmark)?.apply {
            setBounds(24, 24, 72, 72)
            draw(canvas)
        }
        bitmap
    }

    val appIcon by lazy {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        context.packageManager.getApplicationIcon(context.applicationInfo).apply {
            setBounds(0, 0, bitmap.width, bitmap.height)
            draw(Canvas(bitmap))
        }
        bitmap
    }

    fun clear() = icons.evictAll()

    suspend fun sender(id: TdApi.MessageSender, chat: TdApi.Chat, fallback: String?): NotificationPerson =
        when (id) {
            is TdApi.MessageSenderUser -> {
                val user = lookup { client.send(TdApi.GetUser(id.userId)) }
                val name = user?.let { listOf(it.firstName, it.lastName).filter(String::isNotBlank).joinToString(" ") }
                NotificationPerson("user/${id.userId}", name.orFallback(fallback), user?.profilePhoto?.small)
            }
            is TdApi.MessageSenderChat -> {
                val source = if (id.chatId == chat.id) chat else lookup { client.send(TdApi.GetChat(id.chatId)) }
                NotificationPerson("chat/${id.chatId}", source?.title.orFallback(fallback), source?.photo?.small)
            }
            else -> NotificationPerson(null, null.orFallback(fallback), null)
        }

    suspend fun person(sender: NotificationPerson, paths: MutableMap<Int, String?>): Person {
        val file = sender.photo
        val path = file?.let {
            files.track(it)
            files.localPath(it.id).value.also { current ->
                paths[it.id] = current
                if (current == null) files.requestDownload(it.id)
            }
        }
        val photo = path?.let {
            icons.get(it) ?: withContext(Dispatchers.IO) { BitmapFactory.decodeFile(it) }
                ?.let { bitmap -> IconCompat.createWithAdaptiveBitmap(bitmap).also { icon -> icons.put(it, icon) } }
                .also { icon -> if (icon == null) files.invalidateMissing(file.id, it) }
        }
        return Person.Builder()
            .setKey(sender.key)
            .setName(sender.name)
            .setIcon(if (sender.saved) IconCompat.createWithAdaptiveBitmap(savedAvatar) else photo ?: letterIcon(sender.name))
            .build()
    }

    private fun letterIcon(name: String): IconCompat {
        val key = "letter/$name"
        icons.get(key)?.let { return it }
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.HSVToColor(floatArrayOf(Math.floorMod(name.hashCode(), 360).toFloat(), 0.65f, 0.55f))
        }
        canvas.drawColor(paint.color)
        paint.color = Color.WHITE
        paint.textSize = 34f
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(chatInitials(context, name), 48f, 48f - (paint.ascent() + paint.descent()) / 2f, paint)
        return IconCompat.createWithAdaptiveBitmap(bitmap).also { icons.put(key, it) }
    }

    private fun String?.orFallback(fallback: String?): String =
        this?.takeIf(String::isNotBlank) ?: fallback?.takeIf(String::isNotBlank)
        ?: context.getString(R.string.sender_unknown)
}

internal data class NotificationPerson(val key: String?, val name: String, val photo: TdApi.File?, val saved: Boolean = false)

internal suspend inline fun <T> lookup(block: () -> T): T? = try {
    block()
} catch (_: TdException) {
    null
}

internal fun TdApi.NotificationType.preview(context: Context): String {
    val text = when (this) {
        is TdApi.NotificationTypeNewMessage -> {
            if (!showPreview) return context.getString(R.string.notification_new_message)
            val content = message.content
            mediaCaption(context, content, album = message.mediaAlbumId != 0L)?.text(context)
                ?: content.preview(context)
        }
        is TdApi.NotificationTypeNewPushMessage -> when (val push = content) {
            is TdApi.PushMessageContentText -> push.text
            is TdApi.PushMessageContentPoll -> context.getString(R.string.poll_preview, singleLine(push.question))
            is TdApi.PushMessageContentPollOptionAdded -> context.getString(R.string.poll_option_added, singleLine(push.text))
            is TdApi.PushMessageContentSticker ->
                stickerLabel(context, push.emoji.ifBlank { push.sticker?.emoji.orEmpty() })
            is TdApi.PushMessageContentPhoto -> withCaption(context, R.string.photo, push.caption)
            is TdApi.PushMessageContentVideo -> withCaption(context, R.string.video, push.caption)
            is TdApi.PushMessageContentAnimation -> withCaption(context, R.string.animation, push.caption)
            is TdApi.PushMessageContentVoiceNote -> context.getString(R.string.voice_note)
            is TdApi.PushMessageContentVideoNote -> context.getString(R.string.video_note)
            else -> context.getString(R.string.notification_new_message)
        }
        else -> context.getString(R.string.notification_new_message)
    }
    return text.take(512).ifBlank { context.getString(R.string.notification_new_message) }
}

private fun withCaption(context: Context, label: Int, caption: String): String {
    val body = context.getString(label)
    val line = singleLine(caption)
    return if (line.isEmpty()) body else context.getString(R.string.media_preview_with_caption, body, line)
}
