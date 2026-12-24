package dev.tgclient.newchat

import androidx.compose.runtime.Immutable
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

@Immutable
internal data class PersonRow(val id: Long, val name: String, val username: String?, val photoId: Int?)

internal class NewChatDraft(
    val channel: Boolean, val title: String, val description: String, val username: String, val photo: File?, val members: List<Long>
)

/** The new chat, what could not be applied to it (string resources), and how many people could not be added. */
internal class CreatedChat(val id: Long, val title: String, val problems: List<Int>, val notAdded: Int)

internal enum class PublicLinkState(val message: Int?) {
    Free(null),
    Invalid(R.string.new_chat_link_invalid),
    Taken(R.string.new_chat_link_taken),
    TooMany(R.string.new_chat_link_too_many),
    Unknown(R.string.new_chat_link_unknown)
}

internal class NewChats(private val client: TdClient, private val files: FileRepository, private val scope: CoroutineScope) {
    /** Contacts and people from recent chats; a [query] also searches public usernames. */
    suspend fun people(query: String): List<PersonRow> {
        val me = client.send(TdApi.GetMe()).id
        val ids = linkedSetOf<Long>()
        suspend fun addChats(chats: LongArray) = chats.forEach { id ->
            (optional { client.send(TdApi.GetChat(id)) }?.type as? TdApi.ChatTypePrivate)?.let { ids += it.userId }
        }
        if (query.isBlank()) {
            ids += client.send(TdApi.GetContacts()).userIds.asList()
            optional { client.send(TdApi.GetChats(TdApi.ChatListMain(), 100)) }?.let { addChats(it.chatIds) }
        } else {
            ids += client.send(TdApi.SearchContacts(query, 50)).userIds.asList()
            optional { client.send(TdApi.SearchChats(query, null, 30)) }?.let { addChats(it.chatIds) }
            optional { client.send(TdApi.SearchPublicChats(query.removePrefix("@"), null)) }?.let { addChats(it.chatIds) }
        }
        return ids.mapNotNull { id ->
            val user = if (id == me) null else optional { client.send(TdApi.GetUser(id)) }
            val bot = user?.type as? TdApi.UserTypeBot
            if (user == null || user.type is TdApi.UserTypeDeleted || user.type is TdApi.UserTypeUnknown || user.isSupport ||
                bot != null && (query.isBlank() || !bot.canJoinGroups)
            ) return@mapNotNull null
            user.profilePhoto?.small?.let(files::track)
            PersonRow(
                id, "${user.firstName} ${user.lastName}".trim(), user.usernames?.activeUsernames?.firstOrNull(),
                user.profilePhoto?.small?.id
            )
        }.let { rows -> if (query.isBlank()) rows.sortedBy { it.name.lowercase() } else rows }
    }

    suspend fun linkState(username: String): PublicLinkState = client.publicLinkState(0L, username)

    /**
     * Creates the chat, then applies the rest one by one: once the chat exists, a photo that fails must not make it look
     * as if nothing was created. Runs in the account's scope, so that leaving the screen does not stop it halfway.
     */
    suspend fun create(draft: NewChatDraft): CreatedChat = scope.async {
        var notAdded = 0
        var supergroupId = 0L
        val id = if (draft.channel) {
            val chat = client.send(TdApi.CreateNewSupergroupChat(draft.title, false, true, draft.description, null, 0, false))
            supergroupId = (chat.type as? TdApi.ChatTypeSupergroup)?.supergroupId ?: 0L
            chat.id
        } else {
            val created = client.send(TdApi.CreateNewBasicGroupChat(draft.members.toLongArray(), draft.title, 0))
            notAdded = created.failedToAddMembers?.failedToAddMembers.orEmpty().size
            created.chatId
        }
        val problems = mutableListOf<Int>()
        suspend fun apply(problem: Int, action: suspend () -> Unit) {
            if (optional { action() } == null) problems += problem
        }
        if (!draft.channel && draft.description.isNotEmpty()) apply(R.string.new_chat_description_failed) {
            client.send(TdApi.SetChatDescription(id, draft.description))
        }
        if (draft.channel && draft.username.isNotEmpty()) apply(R.string.new_chat_link_failed) {
            client.send(TdApi.SetSupergroupUsername(supergroupId, draft.username))
        }
        if (draft.photo != null) try {
            apply(R.string.new_chat_photo_failed) {
                client.send(TdApi.SetChatPhoto(id, TdApi.InputChatPhotoStatic(TdApi.InputFileLocal(draft.photo.absolutePath))))
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { draft.photo.delete() }
        }
        // A chat has no invite link until somebody asks for one, and its profile shows only an existing link.
        if (draft.username.isEmpty() || problems.isNotEmpty()) optional { client.send(TdApi.ReplacePrimaryChatInviteLink(id)) }
        CreatedChat(id, draft.title, problems, notAdded)
    }.await()

    private suspend fun <T : Any> optional(action: suspend () -> T): T? = try {
        action()
    } catch (_: TdException) {
        null
    }
}

/** The username from what was typed or pasted as a public link. */
internal fun linkName(value: String): String = value.trim().removePrefix("https://").removePrefix("http://")
    .removePrefix("t.me/").removePrefix("@").filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }.take(32)

/** Whether [username] is free for the chat, which is 0 for a chat that does not exist yet. */
internal suspend fun TdClient.publicLinkState(chatId: Long, username: String): PublicLinkState =
    when (send(TdApi.CheckChatUsername(chatId, username))) {
        is TdApi.CheckChatUsernameResultOk -> PublicLinkState.Free
        is TdApi.CheckChatUsernameResultUsernameInvalid -> PublicLinkState.Invalid
        is TdApi.CheckChatUsernameResultUsernameOccupied, is TdApi.CheckChatUsernameResultUsernamePurchasable -> PublicLinkState.Taken
        is TdApi.CheckChatUsernameResultPublicChatsTooMany -> PublicLinkState.TooMany
        else -> PublicLinkState.Unknown
    }
