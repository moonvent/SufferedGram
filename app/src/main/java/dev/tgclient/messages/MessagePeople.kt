package dev.tgclient.messages

import android.content.Context
import dev.tgclient.R
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.chatInitials
import dev.tgclient.chats.singleLine
import dev.tgclient.files.FileRepository
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal data class SenderKey(val id: Long, val user: Boolean)

internal fun TdApi.MessageSender?.senderKey(): SenderKey? = when (this) {
    is TdApi.MessageSenderUser -> SenderKey(userId, user = true)
    is TdApi.MessageSenderChat -> SenderKey(chatId, user = false)
    else -> null
}

/** The person or chat behind [this]. Null for people who hide their account. */
internal fun TdApi.MessageOrigin?.senderKey(): SenderKey? = when (this) {
    is TdApi.MessageOriginUser -> SenderKey(senderUserId, user = true)
    is TdApi.MessageOriginChat -> SenderKey(senderChatId, user = false)
    is TdApi.MessageOriginChannel -> SenderKey(chatId, user = false)
    else -> null
}

internal class MessagePeople(
    private val context: Context,
    private val client: TdClient,
    private val files: FileRepository,
    private val scope: CoroutineScope,
    private val changed: () -> Unit
) {
    internal data class Person(val name: String, val avatar: ChatAvatar)

    private val people = HashMap<SenderKey, Person?>()
    private val unknownUser = context.getString(R.string.user_unknown)
    private val unknownSender = context.getString(R.string.sender_unknown)

    fun person(key: SenderKey?): Person? {
        if (key == null) return null
        if (!people.containsKey(key)) {
            people[key] = null
            scope.launch {
                try {
                    if (key.user) update(client.send(TdApi.GetUser(key.id)))
                    else update(client.send(TdApi.GetChat(key.id)))
                } catch (_: TdException) {
                    // A deleted or inaccessible sender keeps the fallback name.
                }
            }
        }
        return people[key]
    }

    fun cachedName(key: SenderKey?): String? = people[key]?.name

    fun name(key: SenderKey?): String = person(key)?.name ?: if (key?.user == true) unknownUser else unknownSender

    fun name(origin: TdApi.MessageOrigin?): String? =
        if (origin is TdApi.MessageOriginHiddenUser) singleLine(origin.senderName).ifBlank { unknownSender }
        else origin.senderKey()?.let(::name)

    suspend fun resolve(key: SenderKey): Person {
        people[key]?.let { return it }
        return try {
            if (key.user) fromUser(key, client.send(TdApi.GetUser(key.id)))
            else fromChat(key, client.send(TdApi.GetChat(key.id)))
        } catch (_: TdException) {
            val name = if (key.user) unknownUser else unknownSender
            Person(name, fallbackAvatar(key, name))
        }
    }

    fun update(user: TdApi.User) {
        val key = SenderKey(user.id, user = true)
        if (key in people) store(key, fromUser(key, user))
    }

    fun update(chat: TdApi.Chat) {
        val key = SenderKey(chat.id, user = false)
        if (key in people) store(key, fromChat(key, chat))
    }

    private fun fromUser(key: SenderKey, user: TdApi.User): Person {
        val name = singleLine("${user.firstName} ${user.lastName}").ifBlank { unknownUser }
        val photo = user.profilePhoto?.small
        photo?.let(files::track)
        return Person(name, avatar(key, name, photo?.id))
    }

    private fun fromChat(key: SenderKey, chat: TdApi.Chat): Person {
        val photo = chat.photo?.small
        photo?.let(files::track)
        val name = singleLine(chat.title).ifBlank { unknownSender }
        return Person(name, avatar(key, name, photo?.id))
    }

    fun updateTitle(chatId: Long, title: String) {
        val key = SenderKey(chatId, user = false)
        val person = people[key] ?: return
        val name = singleLine(title).ifBlank { unknownSender }
        store(key, Person(name, avatar(key, name, person.avatar.fileId)))
    }

    fun updatePhoto(chatId: Long, photo: TdApi.ChatPhotoInfo?) {
        val key = SenderKey(chatId, user = false)
        val person = people[key] ?: return
        photo?.small?.let(files::track)
        store(key, person.copy(avatar = person.avatar.copy(fileId = photo?.small?.id)))
    }

    fun fallbackAvatar(key: SenderKey?, name: String): ChatAvatar = avatar(key, name, null)

    private fun avatar(key: SenderKey?, name: String, fileId: Int?) =
        ChatAvatar(fileId, chatInitials(context, name), Math.floorMod(key?.id?.hashCode() ?: 0, 8))

    private fun store(key: SenderKey, person: Person) {
        if (people.put(key, person) != person) changed()
    }
}
