package dev.tgclient.archive

import java.security.MessageDigest
import org.drinkless.tdlib.TdApi

internal const val SILENT_MARK = 1
internal const val SCHEDULED_MARK = 2

// Used only by the archive writer, inside its transaction.
internal class SendMarks(private val database: ArchiveDatabase) {
    private data class Key(val chat: Long, val id: Long)
    private data class Delivery(val fingerprint: String, val time: Int)
    private val replacements = LinkedHashMap<Key, Key>()
    private val delivered = LinkedHashMap<Key, Delivery>()
    private val changed = linkedMapOf<Long, MutableMap<Long, Int>>()
    private var lastPrune = 0

    fun takeChanges(): Map<Long, Map<Long, Int>> = changed.toMap().also { changed.clear() }

    fun record(chat: Long, id: Long, flags: Int) {
        if (flags == 0) return
        val key = replacements[Key(chat, id)] ?: Key(chat, id)
        database.addSendMarks(key.chat, key.id, flags)
        val chatChanges = changed.getOrPut(key.chat, ::linkedMapOf)
        chatChanges[key.id] = (chatChanges[key.id] ?: 0) or flags
    }

    fun scheduled(message: TdApi.Message) {
        if (!message.isOutgoing || message.schedulingState == null ||
            Key(message.chatId, message.id) in replacements
        ) return
        record(message.chatId, message.id, SCHEDULED_MARK)
        fingerprint(message.content)?.let { database.saveScheduled(message.chatId, message.id, it) }
    }

    fun update(update: TdApi.Update, time: Int) {
        when (update) {
            is TdApi.UpdateMessageSendSucceeded -> replace(update.message, update.oldMessageId)
            is TdApi.UpdateMessageSendFailed -> replace(update.message, update.oldMessageId)
            is TdApi.UpdateMessageContent -> if (database.hasScheduled(update.chatId)) {
                fingerprint(update.newContent)?.let { database.updateScheduled(update.chatId, update.messageId, it) }
            }
            is TdApi.UpdateNewMessage -> {
                val message = update.message
                if (message.schedulingState != null) {
                    scheduled(message)
                } else if (message.isOutgoing && message.sendingState == null && database.hasScheduled(message.chatId)) {
                    fingerprint(message.content)?.let {
                        val key = Key(message.chatId, message.id)
                        delivered[key] = Delivery(it, time)
                        match(key, delivered.getValue(key))
                    }
                }
            }
            is TdApi.UpdateDeleteMessages -> if (!update.fromCache && database.hasScheduled(update.chatId)) {
                for (id in update.messageIds) {
                    val fingerprint = database.removeScheduled(update.chatId, id, time) ?: continue
                    val candidate = delivered.entries.singleOrNull { (key, value) ->
                        key.chat == update.chatId && value.fingerprint == fingerprint && kotlin.math.abs(time - value.time) <= 60
                    } ?: continue
                    match(candidate.key, candidate.value)
                }
            }
        }
        if (time - lastPrune >= 60) {
            lastPrune = time
            database.pruneSchedules(time)
            delivered.entries.removeAll { time - it.value.time > 60 }
        }
    }

    private fun replace(message: TdApi.Message, oldId: Long) {
        val chat = message.chatId
        if (oldId != message.id) {
            replacements[Key(chat, oldId)] = Key(chat, message.id)
            if (replacements.size > 2048) replacements.remove(replacements.keys.first())
            val flags = database.sendMarks(chat, listOf(oldId))[oldId] ?: 0
            record(chat, message.id, flags)
            database.forgetSendMarks(chat, oldId)
            database.forgetScheduled(chat, oldId)
        }
        scheduled(message)
    }

    private fun match(key: Key, value: Delivery) {
        val old = database.removedSchedules(key.chat, value.fingerprint, value.time).singleOrNull() ?: return
        val flags = database.sendMarks(key.chat, listOf(old))[old] ?: SCHEDULED_MARK
        record(key.chat, key.id, flags)
        replacements[Key(key.chat, old)] = key
        if (replacements.size > 2048) replacements.remove(replacements.keys.first())
        database.forgetSendMarks(key.chat, old)
        database.forgetScheduled(key.chat, old)
        delivered.remove(key)
    }
}

private fun fingerprint(content: TdApi.MessageContent): String? {
    val archived = content.archiveContent()
    val key = content.retainedFiles().firstOrNull()?.archiveFileKey().orEmpty()
    if (archived.media != null && key.isBlank()) return null
    if (archived.text == null && key.isBlank() && archived.title.isBlank()) return null
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(ArchiveCodec.encode(archived.copy(media = null)))
    return android.util.Base64.encodeToString(digest.digest(key.encodeToByteArray()), android.util.Base64.NO_WRAP)
}
