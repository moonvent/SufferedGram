package dev.tgclient.search

import android.content.Context
import dev.tgclient.R
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.isSavedMessages
import dev.tgclient.chats.chatInitials
import dev.tgclient.chats.previewText
import dev.tgclient.chats.singleLine
import dev.tgclient.files.FileRepository
import dev.tgclient.messages.MessageClock
import dev.tgclient.messages.MessageFormatting
import dev.tgclient.messages.SenderKey
import dev.tgclient.messages.senderKey
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

internal data class SearchChat(
    val chatId: Long?,
    val userId: Long?,
    val title: String,
    val avatar: ChatAvatar
) {
    val key = chatId?.let { "chat:$it" } ?: "contact:$userId"

    fun duplicates(other: SearchChat): Boolean =
        chatId != null && chatId == other.chatId || userId != null && userId == other.userId
}

internal data class SearchMessage(
    val chatId: Long,
    val id: Long,
    val chat: SearchChat,
    val sender: String,
    val snippet: SearchSnippet,
    val date: String
) {
    val key = "message:$chatId:$id"
}

internal data class SearchChatSection(val rows: List<SearchChat>, val failed: Boolean = false)
internal data class SearchMessagePage(val rows: List<SearchMessage>, val nextOffset: String)
internal enum class MessageSearchScope {
    ThisChat, AllChats, PublicPosts,
    // Categories of the main search: chats outside the archive by type, and the archive.
    Private, Channels, Groups, Bots, Archive
}

internal class SearchRepository(
    private val context: Context,
    private val client: TdClient,
    private val files: FileRepository,
    private val scope: CoroutineScope
) {
    private val recentsLock = Mutex()

    suspend fun recentChats(): SearchChatSection = withContext(Dispatchers.Default) {
        val recent = sendOrNull(TdApi.SearchChats("", null, RECENT_LIMIT))
        SearchChatSection(chatRows(recent?.chatIds), failed = recent == null)
    }

    fun recordOpenedChat(chatId: Long) {
        scope.launch {
            recentsLock.withLock {
                if (sendOrNull(TdApi.AddRecentlyFoundChat(chatId)) == null) return@withLock
                val recent = sendOrNull(TdApi.SearchChats("", null, TDLIB_RECENT_LIMIT)) ?: return@withLock
                for (id in recent.chatIds.drop(RECENT_LIMIT)) sendOrNull(TdApi.RemoveRecentlyFoundChat(id))
            }
        }
    }

    suspend fun resolveChatId(chat: SearchChat): Long? =
        chat.chatId ?: chat.userId?.let { sendOrNull(TdApi.CreatePrivateChat(it, false))?.id }

    suspend fun localChats(term: String): SearchChatSection = withContext(Dispatchers.Default) {
        val query = directoryQuery(term)
        val known = async { sendOrNull(TdApi.SearchChats(query, null, CHAT_LIMIT)) }
        val contacts = async { sendOrNull(TdApi.SearchContacts(query, CHAT_LIMIT)) }
        val chatResult = known.await()
        val userResult = contacts.await()
        val rows = chatRows(chatResult?.chatIds)
        val savedId = client.myUserId
        val saved = if (savedId != 0L && rows.none { it.chatId == savedId } &&
            context.getString(R.string.saved_messages).startsWith(query, ignoreCase = true)
        ) sendOrNull(TdApi.CreatePrivateChat(savedId, false))?.let(::chatRow) else null
        val knownUsers = rows.mapNotNullTo(HashSet()) { it.userId }
        val people = userResult?.userIds.orEmptyIds().distinct().filterNot { it in knownUsers }.map {
            async { sendOrNull(TdApi.GetUser(it))?.let(::contactRow) }
        }.awaitAll().filterNotNull()
        SearchChatSection(rows + people, failed = chatResult == null || userResult == null)
    }

    suspend fun globalChats(term: String): SearchChatSection = withContext(Dispatchers.Default) {
        val query = directoryQuery(term)
        val public = async { sendOrNull(TdApi.SearchPublicChats(query, null)) }
        val server = async { sendOrNull(TdApi.SearchChatsOnServer(query, null, CHAT_LIMIT)) }
        val exact = async {
            if (term.startsWith('@') && USERNAME.matches(query)) sendOrNull(TdApi.SearchPublicChat(query))
            else null
        }
        val exactRow = exact.await()?.let(::chatRow)
        val serverResult = server.await()
        val publicResult = public.await()
        val ids = serverResult?.chatIds.orEmptyIds() + publicResult?.chatIds.orEmptyIds()
        val rest = chatRows(ids.filterNot { it == exactRow?.chatId }.toLongArray())
        SearchChatSection(listOfNotNull(exactRow) + rest, failed = serverResult == null || publicResult == null)
    }

    suspend fun supportsPublicTagSearch(chatId: Long): Boolean {
        val type = sendOrNull(TdApi.GetChat(chatId))?.type as? TdApi.ChatTypeSupergroup ?: return false
        if (type.isChannel) return true
        val group = sendOrNull(TdApi.GetSupergroup(type.supergroupId)) ?: return false
        return group.hasLocation || !group.usernames?.activeUsernames.isNullOrEmpty()
    }

    fun messageSearch(query: String, kind: MessageSearchScope = MessageSearchScope.AllChats, chatId: Long = 0L) =
        MessageSearch(query, kind, chatId)

    inner class MessageSearch(
        private val query: String,
        private val kind: MessageSearchScope,
        private val chatId: Long
    ) {
        private val chatCache = HashMap<Long, SearchChat>()
        private val userNames = HashMap<Long, String>()
        private val botChats = HashMap<Long, Boolean>()
        private val formatting by lazy { MessageFormatting(context, files) }
        private val clock by lazy { MessageClock(context) }

        suspend fun page(offset: String): SearchMessagePage = withContext(Dispatchers.Default) {
            val limit = if (chatId == 0L) PAGE_SIZE else TAG_PAGE_SIZE
            val (messages, nextOffset) = when (kind) {
                MessageSearchScope.ThisChat -> {
                    val result = client.send(TdApi.SearchChatMessages(
                        chatId, null, query, null, offset.ifEmpty { "0" }.toLong(), 0, limit, null
                    ))
                    result.messages to result.nextFromMessageId.takeUnless { it == 0L }?.toString().orEmpty()
                }
                MessageSearchScope.AllChats -> {
                    val result = client.send(TdApi.SearchMessages(null, query, offset, limit, null, null, 0, 0))
                    result.messages to result.nextOffset
                }
                MessageSearchScope.Private, MessageSearchScope.Bots, MessageSearchScope.Groups,
                MessageSearchScope.Channels, MessageSearchScope.Archive -> {
                    val list = if (kind == MessageSearchScope.Archive) TdApi.ChatListArchive() else TdApi.ChatListMain()
                    val type = when (kind) {
                        MessageSearchScope.Private, MessageSearchScope.Bots -> TdApi.SearchMessagesChatTypeFilterPrivate()
                        MessageSearchScope.Groups -> TdApi.SearchMessagesChatTypeFilterGroup()
                        MessageSearchScope.Channels -> TdApi.SearchMessagesChatTypeFilterChannel()
                        else -> null
                    }
                    val result = client.send(TdApi.SearchMessages(list, query, offset, limit, null, type, 0, 0))
                    val messages = if (type is TdApi.SearchMessagesChatTypeFilterPrivate) {
                        // Telegram counts bots as private chats: split them by the other side.
                        val bots = kind == MessageSearchScope.Bots
                        learnBots(result.messages)
                        result.messages.filter { botChats[it.chatId] == bots }.toTypedArray()
                    } else result.messages
                    messages to result.nextOffset
                }
                MessageSearchScope.PublicPosts -> {
                    val result = client.send(TdApi.SearchPublicMessagesByTag(query, offset, limit))
                    result.messages to result.nextOffset
                }
            }
            val senders = messages.mapNotNullTo(HashSet()) { it.senderId.senderKey() }
            val chatIds = messages.mapTo(HashSet()) { it.chatId }
            senders.filterNot { it.user }.mapTo(chatIds) { it.id }

            val chats = chatIds.filterNot { it in chatCache }.map { id ->
                async { id to (sendOrNull(TdApi.GetChat(id))?.let(::chatRow) ?: unknownChat(id)) }
            }
            val users = senders.filter { it.user && it.id !in userNames }.map { sender ->
                val id = sender.id
                async { id to (sendOrNull(TdApi.GetUser(id))?.let(::userTitle) ?: context.getString(R.string.user_unknown)) }
            }
            chatCache.putAll(chats.awaitAll())
            userNames.putAll(users.awaitAll())

            SearchMessagePage(messages.map { message ->
                val chat = chatCache.getValue(message.chatId)
                SearchMessage(
                    message.chatId, message.id, chat,
                    message.authorSignature.takeIf { it.isNotBlank() } ?: senderName(message.senderId.senderKey()),
                    searchSnippet(preview(message.content), query),
                    clock.dateTime(message.date)
                )
            }, nextOffset)
        }

        private suspend fun learnBots(messages: Array<TdApi.Message>) = coroutineScope {
            val unknown = messages.mapTo(HashSet()) { it.chatId }.filterNot { it in botChats }
            botChats.putAll(unknown.map { id ->
                async {
                    val user = (sendOrNull(TdApi.GetChat(id))?.type as? TdApi.ChatTypePrivate)?.userId
                    id to (user != null && sendOrNull(TdApi.GetUser(user))?.type is TdApi.UserTypeBot)
                }
            }.awaitAll())
        }

        private fun senderName(key: SenderKey?): String = when {
            key == null -> context.getString(R.string.sender_unknown)
            key.user -> userNames.getValue(key.id)
            else -> chatCache.getValue(key.id).title
        }

        private fun preview(content: TdApi.MessageContent): String {
            val metadata = when (content) {
                is TdApi.MessageText -> content.linkPreview?.let {
                    listOf(it.siteName, it.title, it.description.previewText(context), it.author)
                }.orEmpty()
                is TdApi.MessageDocument -> listOf(content.document.fileName)
                is TdApi.MessageAudio -> with(content.audio) { listOf(fileName, title, performer) }
                is TdApi.MessageAnimation -> listOf(content.animation.fileName)
                is TdApi.MessageVideo -> listOf(content.video.fileName)
                is TdApi.MessagePaidMedia -> listOf(content.caption.previewText(context))
                is TdApi.MessagePoll -> listOf(content.poll.question.previewText(context), content.description.previewText(context)) +
                    content.poll.options.map { it.text.previewText(context) }
                else -> emptyList()
            }
            return singleLine((listOf(formatting.preview(content)) + metadata).distinct().joinToString(" "))
        }
    }

    private suspend fun chatRows(ids: LongArray?): List<SearchChat> = coroutineScope {
        ids.orEmptyIds().distinct().map { id ->
            async { sendOrNull(TdApi.GetChat(id))?.let(::chatRow) }
        }.awaitAll().filterNotNull()
    }

    private fun chatRow(chat: TdApi.Chat): SearchChat? {
        if (chat.type is TdApi.ChatTypeSecret) return null
        val saved = chat.isSavedMessages(client.myUserId)
        val title = if (saved) context.getString(R.string.saved_messages)
            else singleLine(chat.title).ifBlank { context.getString(R.string.search_unknown_chat) }
        val userId = (chat.type as? TdApi.ChatTypePrivate)?.userId
        return SearchChat(chat.id, userId, title, avatar(chat.id, title, chat.photo?.small, saved))
    }

    private fun unknownChat(id: Long): SearchChat {
        val title = context.getString(R.string.search_unknown_chat)
        return SearchChat(id, null, title, avatar(id, title, null))
    }

    private fun contactRow(user: TdApi.User): SearchChat {
        val saved = user.id == client.myUserId
        val title = if (saved) context.getString(R.string.saved_messages) else userTitle(user)
        return SearchChat(user.id.takeIf { saved }, user.id, title, avatar(user.id, title, user.profilePhoto?.small, saved))
    }

    private fun userTitle(user: TdApi.User): String =
        singleLine("${user.firstName} ${user.lastName}").ifBlank { context.getString(R.string.user_unknown) }

    private fun avatar(id: Long, title: String, photo: TdApi.File?, saved: Boolean = false): ChatAvatar {
        val file = photo.takeUnless { saved }
        file?.let(files::track)
        return ChatAvatar(file?.id, chatInitials(context, title), Math.floorMod(id.hashCode(), 8), saved)
    }

    private suspend fun <T : TdApi.Object> sendOrNull(request: TdApi.Function<T>): T? = try {
        client.send(request)
    } catch (_: TdException) {
        null
    }

    private fun directoryQuery(term: String): String = term.removePrefix("@").trim().ifEmpty { term }

    private fun LongArray?.orEmptyIds(): LongArray = this ?: longArrayOf()

    private companion object {
        const val CHAT_LIMIT = 25
        const val PAGE_SIZE = 30
        const val TAG_PAGE_SIZE = 10
        const val RECENT_LIMIT = 10
        const val TDLIB_RECENT_LIMIT = 50
        val USERNAME = Regex("[a-zA-Z0-9_]+")
    }
}
