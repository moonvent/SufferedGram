package dev.tgclient.sharing

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dev.tgclient.MainActivity
import dev.tgclient.R
import dev.tgclient.accounts.AccountManager
import dev.tgclient.auth.AuthStep
import dev.tgclient.chats.avatarColors
import dev.tgclient.chats.chatInitials
import dev.tgclient.notifications.NotificationIntents
import dev.tgclient.settings.SettingsPreferences
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val ShortcutPrefix = "share:"
private const val ShareCategory = "dev.tgclient.category.SHARE_CHAT"
private const val RefreshIntervalMs = 60_000L
private const val StartupDelayMs = 15_000L
private const val IconSize = 108

internal fun parseShareShortcutId(id: String): Pair<Int, Long>? {
    if (!id.startsWith(ShortcutPrefix)) return null
    val target = id.removePrefix(ShortcutPrefix)
    val slot = target.substringBefore(':').toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val chat = target.substringAfter(':', "").toLongOrNull()?.takeIf { it != 0L } ?: return null
    return slot to chat
}

internal class ShareShortcuts(
    private val context: Context,
    private val accounts: AccountManager,
    private val settings: SettingsPreferences,
    private val scope: CoroutineScope
) {
    private data class Target(val id: String, val chatId: Long, val title: String, val path: String?, val saved: Boolean)

    private val changes = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var avatarIds = emptySet<Int>()
    private var published: List<Target>? = null

    fun start() {
        scope.launch {
            accounts.active.collectLatest { account ->
                if (account == null) requestRefresh()
                else account.auth.state.map { state ->
                    (state.step == AuthStep.Ready).takeUnless { state.step == AuthStep.Starting }
                }.distinctUntilChanged().collect { requestRefresh() }
            }
        }
        scope.launch {
            settings.disclaimerAccepted.collect { requestRefresh() }
        }
        scope.launch(Dispatchers.IO) {
            // Stay out of the way of startup: the first publish waits until the chat list has settled.
            var nextRefresh = SystemClock.elapsedRealtime() + StartupDelayMs
            for (ignored in changes) {
                val accepted = settings.disclaimerAccepted.value ?: continue
                val account = accounts.active.value ?: continue
                if (accepted && account.auth.state.value.step == AuthStep.Starting) continue
                delay((nextRefresh - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                nextRefresh = SystemClock.elapsedRealtime() + RefreshIntervalMs
                try {
                    refresh()
                } catch (error: TdException) {
                    Log.w("ShareShortcuts", "Could not read chats (${error.code})")
                } catch (error: IllegalStateException) {
                    Log.w("ShareShortcuts", "Could not update sharing shortcuts", error)
                } catch (error: IllegalArgumentException) {
                    Log.w("ShareShortcuts", "Could not publish sharing shortcuts", error)
                }
            }
        }
    }

    private fun requestRefresh() {
        changes.trySend(Unit)
    }

    fun chatsChanged(slot: Int) {
        if (accounts.active.value?.slot?.id == slot) requestRefresh()
    }

    fun avatarAvailable(slot: Int, fileId: Int) {
        if (fileId in avatarIds) chatsChanged(slot)
    }

    private suspend fun refresh() {
        val account = accounts.active.value ?: return
        if (account.auth.state.value.step == AuthStep.Starting && settings.disclaimerAccepted.value == true) return
        val graph = accounts.graph(account.slot.id)?.takeIf {
            settings.disclaimerAccepted.value == true && account.auth.state.value.step == AuthStep.Ready &&
                account.slot.environment != TdEnvironment.Demo
        }
        val limit = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).coerceIn(0, 8)
        val rows = if (limit > 0) graph?.profiles?.recentShareTargets(limit).orEmpty() else emptyList()
        if (accounts.active.value != account || graph != null &&
            (account.auth.state.value.step != AuthStep.Ready || settings.disclaimerAccepted.value != true)
        ) return
        avatarIds = rows.mapNotNull { it.photoId }.toSet()
        val targets = rows.map { row ->
            val title = if (row.saved) context.getString(R.string.saved_messages)
                else row.title.ifBlank { context.getString(R.string.untitled_chat) }
            val path = row.photoId?.let { graph?.files?.localPath(it)?.value }
            Target("$ShortcutPrefix${account.slot.id}:${row.id}", row.id, title, path, row.saved)
        }
        if (targets == published) return
        val ids = targets.mapTo(hashSetOf()) { it.id }
        val stale = ShortcutManagerCompat.getShortcuts(
            context, ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED
        ).map { it.id }.filter { it.startsWith(ShortcutPrefix) && it !in ids }
        if (stale.isNotEmpty()) ShortcutManagerCompat.removeLongLivedShortcuts(context, stale)
        val activity = ComponentName(context, MainActivity::class.java)
        var complete = true
        for (rank in targets.indices.reversed()) {
            val target = targets[rank]
            if (published?.getOrNull(rank) == target) continue
            val shortcut = ShortcutInfoCompat.Builder(context, target.id)
                .setActivity(activity)
                .setIntent(NotificationIntents.navigationIntent(context, target.chatId, slotId = account.slot.id))
                .setShortLabel(target.title)
                .setCategories(setOf(ShareCategory))
                .setIcon(icon(target))
                .setRank(rank)
                .setLongLived(true)
                .build()
            if (!ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)) complete = false
        }
        published = targets.takeIf { complete }
    }

    private fun icon(target: Target): IconCompat {
        val photo = target.path?.let { path ->
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, options)
            val largest = maxOf(options.outWidth, options.outHeight)
            options.inSampleSize = Integer.highestOneBit((largest / IconSize).coerceAtLeast(1))
            options.inJustDecodeBounds = false
            BitmapFactory.decodeFile(path, options)
        }
        val bitmap = Bitmap.createBitmap(IconSize, IconSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(avatarColors[Math.floorMod(target.chatId.hashCode(), avatarColors.size)].toArgb())
        if (photo != null) {
            val side = minOf(photo.width, photo.height)
            val left = (photo.width - side) / 2
            val top = (photo.height - side) / 2
            canvas.drawBitmap(photo, Rect(left, top, left + side, top + side), Rect(0, 0, IconSize, IconSize), Paint(Paint.FILTER_BITMAP_FLAG))
            photo.recycle()
        } else if (target.saved) {
            ContextCompat.getDrawable(context, R.drawable.ic_bookmark)?.mutate()?.apply {
                setTint(Color.WHITE)
                setBounds(34, 34, 74, 74)
                draw(canvas)
            }
        } else {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 36f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(chatInitials(context, target.title), 54f, 54f - (paint.ascent() + paint.descent()) / 2, paint)
        }
        return IconCompat.createWithAdaptiveBitmap(bitmap)
    }
}
