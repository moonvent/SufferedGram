package dev.tgclient.chats

import dev.tgclient.td.TdClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.drinkless.tdlib.TdApi

internal const val FolderNameLimit = 12

/** What a folder takes in or leaves out by itself, besides the chats chosen one by one. */
internal enum class FolderFilter { Contacts, NonContacts, Groups, Channels, Bots, NoMuted, NoRead, NoArchived }

private val typeFilters =
    setOf(FolderFilter.Contacts, FolderFilter.NonContacts, FolderFilter.Groups, FolderFilter.Channels, FolderFilter.Bots)

/** The editable content of a folder. [name] keeps custom emoji until the text is changed. */
internal data class FolderDraft(
    val name: TdApi.FormattedText = TdApi.FormattedText("", emptyArray()),
    val animatedName: Boolean = true,
    val icon: String? = null,
    val colorId: Int = -1,
    val shareable: Boolean = false,
    val pinned: List<Long> = emptyList(),
    val included: List<Long> = emptyList(),
    val excluded: List<Long> = emptyList(),
    val filters: Set<FolderFilter> = emptySet()
) {
    val chats: List<Long> get() = pinned + included
    val hasContent: Boolean get() = chats.isNotEmpty() || filters.any { it in typeFilters }
    val valid: Boolean get() = name.text.isNotBlank() && name.text.trim().let { it.codePointCount(0, it.length) } <= FolderNameLimit && hasContent

    fun named(text: String): FolderDraft =
        if (text == name.text) this else copy(name = TdApi.FormattedText(text.replace('\n', ' '), emptyArray()))

    fun with(filter: FolderFilter, on: Boolean) = copy(filters = if (on) filters + filter else filters - filter)

    /** Makes [ids] the chosen chats. Pinned ones keep their place, and a chosen chat can't be excluded. */
    fun withChats(ids: Collection<Long>): FolderDraft {
        val pinnedLeft = pinned.filter { it in ids }
        return copy(
            pinned = pinnedLeft, included = ids.filter { it !in pinnedLeft }.distinct(), excluded = excluded.filter { it !in ids }
        )
    }

    fun withExcluded(ids: Collection<Long>) =
        copy(pinned = pinned.filter { it !in ids }, included = included.filter { it !in ids }, excluded = ids.distinct())

    fun plus(ids: Collection<Long>): FolderDraft = withChats(chats + ids.filter { it !in chats })

    /** Takes chats out. A folder that fills itself by chat type has to exclude them, or they would come back. */
    fun minus(ids: Collection<Long>): FolderDraft {
        val left = withChats(chats.filter { it !in ids })
        return if (filters.any { it in typeFilters }) left.copy(excluded = (left.excluded + ids).distinct()) else left
    }

    fun toTd(): TdApi.ChatFolder = TdApi.ChatFolder().also {
        // Trimming could shift custom emoji, so only a plain name is trimmed.
        val text = if (name.entities.isEmpty()) TdApi.FormattedText(name.text.trim(), name.entities) else name
        it.name = TdApi.ChatFolderName(text, animatedName)
        it.icon = icon?.let(TdApi::ChatFolderIcon)
        it.colorId = colorId
        it.isShareable = shareable
        it.pinnedChatIds = pinned.toLongArray()
        it.includedChatIds = included.toLongArray()
        it.excludedChatIds = excluded.toLongArray()
        it.includeContacts = FolderFilter.Contacts in filters
        it.includeNonContacts = FolderFilter.NonContacts in filters
        it.includeGroups = FolderFilter.Groups in filters
        it.includeChannels = FolderFilter.Channels in filters
        it.includeBots = FolderFilter.Bots in filters
        it.excludeMuted = FolderFilter.NoMuted in filters
        it.excludeRead = FolderFilter.NoRead in filters
        it.excludeArchived = FolderFilter.NoArchived in filters
    }

    companion object {
        fun from(folder: TdApi.ChatFolder) = FolderDraft(
            folder.name.text, folder.name.animateCustomEmoji, folder.icon?.name?.takeIf(String::isNotBlank), folder.colorId,
            folder.isShareable, folder.pinnedChatIds.toList(), folder.includedChatIds.toList(), folder.excludedChatIds.toList(),
            buildSet {
                if (folder.includeContacts) add(FolderFilter.Contacts)
                if (folder.includeNonContacts) add(FolderFilter.NonContacts)
                if (folder.includeGroups) add(FolderFilter.Groups)
                if (folder.includeChannels) add(FolderFilter.Channels)
                if (folder.includeBots) add(FolderFilter.Bots)
                if (folder.excludeMuted) add(FolderFilter.NoMuted)
                if (folder.excludeRead) add(FolderFilter.NoRead)
                if (folder.excludeArchived) add(FolderFilter.NoArchived)
            }
        )
    }
}

/** Creates, changes and deletes chat folders. TDLib then reports the new list, which [ChatRepository] shows. */
internal class ChatFolders(private val client: TdClient, private val scope: CoroutineScope) {
    private val changes = Mutex()

    suspend fun load(id: Int): FolderDraft = FolderDraft.from(client.send(TdApi.GetChatFolder(id)))

    suspend fun save(id: Int?, draft: FolderDraft) = change {
        if (id == null) client.send(TdApi.CreateChatFolder(draft.toTd()))
        else client.send(TdApi.EditChatFolder(id, draft.toTd()))
    }

    /** Deletes the folder only: its chats stay in the other lists. */
    suspend fun delete(id: Int) = change { client.send(TdApi.DeleteChatFolder(id, longArrayOf())) }

    /** The folders among [folderIds] that hold every one of [chatIds] now. */
    suspend fun holding(chatIds: Set<Long>, folderIds: List<Int>): Set<Int> = coroutineScope {
        val lists = chatIds.map { id ->
            async {
                client.send(TdApi.GetChat(id)).chatLists.orEmpty().filterIsInstance<TdApi.ChatListFolder>().map { it.chatFolderId }
            }
        }.awaitAll()
        val chosen = folderIds.map { id -> async { id to load(id).chats.toSet() } }.awaitAll().toMap()
        folderIds.filterTo(mutableSetOf()) { folder ->
            chatIds.withIndex().all { (index, chat) -> folder in lists[index] || chat in chosen.getValue(folder) }
        }
    }

    suspend fun move(chatIds: Set<Long>, into: Set<Int>, outOf: Set<Int>) = change {
        for (id in into) edit(id) { it.plus(chatIds) }
        for (id in outOf) edit(id) { it.minus(chatIds) }
    }

    private suspend fun edit(id: Int, change: (FolderDraft) -> FolderDraft) {
        val current = load(id)
        val next = change(current)
        if (next != current) client.send(TdApi.EditChatFolder(id, next.toTd()))
    }

    // A change that has begun finishes even if the screen is closed.
    private suspend fun change(action: suspend () -> Unit) = scope.async { changes.withLock { action() } }.await()
}
