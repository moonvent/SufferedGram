package dev.tgclient.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import dev.tgclient.R
import dev.tgclient.chats.ReactionText
import dev.tgclient.messages.MessageRef
import dev.tgclient.messages.UnreadReactionKey
import dev.tgclient.messages.forEachUnreadReactionMessage
import dev.tgclient.messages.key
import dev.tgclient.td.TdClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal class ReactionNotifications(
    private val context: Context,
    private val manager: NotificationManager,
    private val client: TdClient,
    private val people: NotificationPeople,
    private val scope: CoroutineScope,
    private val accountName: () -> String?,
    private val quietForVoice: () -> Boolean,
    private val canPost: (Long) -> Boolean
) {
    private val unread = LinkedHashMap<MessageRef, Set<UnreadReactionKey>>()
    private val counts = mutableMapOf<Long, Int>()
    private val lookups = mutableMapOf<Long, Job>()
    private val pending = mutableMapOf<MessageRef, Job>()
    private val tagPrefix = client.slot.localName("tdlib_reaction") + "/"
    private val posted = manager.activeNotifications.mapNotNull { it.tag }
        .filter { it.startsWith(tagPrefix) }.toMutableSet()
    private var settings: TdApi.ReactionNotificationSettings? = null

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.notification_reactions), NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    fun handle(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateReactionNotificationSettings -> {
                settings = update.notificationSettings
                if (settings?.messageReactionSource is TdApi.ReactionNotificationSourceNone) clearNotifications()
            }
            is TdApi.UpdateNewChat -> if (update.chat.unreadReactionCount > 0) {
                counts[update.chat.id] = update.chat.unreadReactionCount
            } else cancelChat(update.chat.id)
            is TdApi.UpdateMessageUnreadReactions -> {
                val target = MessageRef(update.chatId, update.messageId)
                if (update.unreadReactionCount == 0) cancelChat(update.chatId)
                else {
                    if (update.unreadReactionCount > 0) counts[update.chatId] = update.unreadReactionCount
                    changed(target, update.unreadReactions.orEmpty())
                }
            }
            is TdApi.UpdateChatUnreadReactionCount -> countChanged(update.chatId, update.unreadReactionCount)
            is TdApi.UpdateDeleteMessages -> if (!update.fromCache) {
                for (id in update.messageIds) cancel(MessageRef(update.chatId, id))
            }
        }
    }

    private fun countChanged(chatId: Long, count: Int) {
        if (count == 0) {
            cancelChat(chatId)
            return
        }
        val previous = counts.put(chatId, count) ?: 0
        if (count == previous || (settings?.messageReactionSource is TdApi.ReactionNotificationSourceNone)) return
        lookups.remove(chatId)?.cancel()
        if (count < previous && unread.keys.none { it.chatId == chatId }) return
        lookups[chatId] = scope.launch {
            try {
                if (!canPost(chatId)) return@launch
                val messages = linkedMapOf<MessageRef, Array<out TdApi.UnreadReaction>>()
                lookup {
                    client.forEachUnreadReactionMessage(chatId) {
                        messages[MessageRef(chatId, it.id)] = it.unreadReactions.orEmpty()
                    }
                } ?: return@launch
                if (counts[chatId] != count || messages.size != count) return@launch
                val known = unread.keys.filter { it.chatId == chatId }
                val newTargets = messages.keys - known.toSet()
                // An older unread message can only be distinguished from a new one with a complete baseline.
                val canIdentifyNew = count > previous && known.size >= previous &&
                    newTargets.size == count - previous
                for (target in known) if (target !in messages) cancel(target)
                for ((target, reactions) in messages) {
                    if (canIdentifyNew && target in newTargets) changed(target, reactions)
                    else remember(target, reactions.map(TdApi.UnreadReaction::key).toSet())
                }
            } finally {
                lookups.remove(chatId, coroutineContext[Job])
            }
        }
    }

    private fun remember(target: MessageRef, keys: Set<UnreadReactionKey>): Set<UnreadReactionKey> {
        val previous = unread.put(target, keys).orEmpty()
        if (unread.size > 512) unread.remove(unread.keys.first())
        return previous
    }

    private fun changed(target: MessageRef, reactions: Array<out TdApi.UnreadReaction>) {
        if (reactions.isEmpty()) {
            cancel(target)
            return
        }
        val byKey = reactions.associateBy(TdApi.UnreadReaction::key)
        val previous = remember(target, byKey.keys)
        val added = byKey.filterKeys { it !in previous }
        if (added.isEmpty()) return
        pending.remove(target)?.cancel()
        pending[target] = scope.launch {
            try {
                post(target, added)
            } finally {
                pending.remove(target, coroutineContext[Job])
            }
        }
    }

    private suspend fun post(target: MessageRef, added: Map<UnreadReactionKey, TdApi.UnreadReaction>) {
        if (!canPost(target.chatId)) return
        val preferences = settings ?: return
        val reaction = when (preferences.messageReactionSource) {
            is TdApi.ReactionNotificationSourceAll -> added.entries.first()
            is TdApi.ReactionNotificationSourceContacts -> added.entries.firstOrNull { (key, _) ->
                val sender = key.sender
                sender?.user == true && lookup { client.send(TdApi.GetUser(sender.id)).isContact } == true
            } ?: return
            else -> return
        }
        val generic = context.getString(R.string.notification_new_reaction)
        var title = generic
        var text: String? = null
        if (preferences.showPreview) {
            val chat = lookup { client.send(TdApi.GetChat(target.chatId)) } ?: return
            val message = lookup { client.send(TdApi.GetMessage(target.chatId, target.id)) } ?: return
            val sender = people.sender(reaction.value.senderId, chat, null)
            title = chat.title.ifBlank { generic }
            val emoji = ReactionText.emoji(client, reaction.value.type)
            // A private chat is titled with the name of the person who reacted.
            val name = sender.name.takeUnless { chat.type is TdApi.ChatTypePrivate }
            text = ReactionText.describe(context, name, emoji, message.content).take(512)
        }
        if (settings !== preferences || reaction.key !in unread[target].orEmpty() || !canPost(target.chatId)) return
        val originalChannel = manager.getNotificationChannel(CHANNEL)
        if (originalChannel.importance == NotificationManager.IMPORTANCE_NONE) return
        val quiet = quietForVoice()
        val playbackChannel = if (quiet && preferences.soundId != 0L) {
            manager.voicePlaybackChannel(context, originalChannel)
        } else null
        val tag = tag(target)
        manager.notify(
            tag, ID,
            NotificationCompat.Builder(context, playbackChannel ?: CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setLargeIcon(people.appIcon)
                .setContentTitle(title)
                .setSubText(accountName())
                .setContentText(text)
                .setContentIntent(NotificationIntents.open(
                    context, target.chatId, target.id, reaction = true, slotId = client.slot.id
                ))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setSilent(preferences.soundId == 0L || quiet && playbackChannel == null)
                .build()
        )
        posted.add(tag)
    }

    fun updateAccountName(name: String?) {
        if (posted.isEmpty()) return
        for (entry in manager.activeNotifications) {
            if (entry.tag !in posted) continue
            val updated = Notification.Builder.recoverBuilder(context, entry.notification)
                .setSubText(name)
                .setOnlyAlertOnce(true)
                .build()
            manager.notify(entry.tag, entry.id, updated)
        }
    }

    private fun cancel(target: MessageRef) {
        unread.remove(target)
        pending.remove(target)?.cancel()
        cancelPosted(tag(target))
    }

    private fun cancelChat(chatId: Long) {
        counts.remove(chatId)
        lookups.remove(chatId)?.cancel()
        unread.keys.removeAll { it.chatId == chatId }
        pending.keys.filter { it.chatId == chatId }.forEach { pending.remove(it)?.cancel() }
        val prefix = "$tagPrefix$chatId/"
        posted.filter { it.startsWith(prefix) }.forEach(::cancelPosted)
    }

    private fun cancelPosted(tag: String) {
        if (posted.remove(tag)) scope.launch {
            if (tag !in posted) manager.cancel(tag, ID)
        }
    }

    fun clear() {
        settings = null
        counts.clear()
        unread.clear()
        clearNotifications()
    }

    private fun clearNotifications() {
        lookups.values.forEach { it.cancel() }
        lookups.clear()
        pending.values.forEach { it.cancel() }
        pending.clear()
        posted.toList().forEach(::cancelPosted)
    }

    private fun tag(target: MessageRef) = "$tagPrefix${target.chatId}/${target.id}"

    private companion object {
        const val CHANNEL = "reactions"
        const val ID = 0
    }
}
