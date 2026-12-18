package dev.tgclient.messages

import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal data class PinnedMessage(val id: Long, val preview: String)
internal data class PinnedState(
    val messages: ImmutableList<PinnedMessage> = persistentListOf(),
    val current: PinnedMessage? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val hasMore: Boolean = false
)

internal class PinnedMessages(
    private val chatId: Long,
    private val client: TdClient,
    private val scope: CoroutineScope,
    private val threadTopic: TdApi.MessageTopicThread?,
    private val preview: (TdApi.MessageContent) -> String
) {
    private val mutableState = MutableStateFlow(PinnedState())
    val state = mutableState.asStateFlow()

    private var next = 0L
    private var loading: Job? = null
    private var refreshPending = false
    private var refreshFailed = false
    private var resetOnRefresh = false
    private var advanceFrom: Long? = null

    // Coalesce bursts such as unpin-all, and cancel pages from the previous pinned list.
    fun refresh(resetCurrent: Boolean = false) {
        val old = mutableState.value
        resetOnRefresh = resetCurrent || resetOnRefresh
        val current = old.current?.id.takeUnless { resetOnRefresh }
        loading?.cancel()
        refreshPending = true
        advanceFrom = null
        mutableState.value = old.copy(loading = true, failed = false)
        loading = scope.launch {
            delay(40)
            refreshFailed = false
            try {
                if (threadTopic != null) {
                    val page = search(0L)
                    val messages = mergePinned(emptyList(), page.messages.map { it.toPreview() })
                    next = page.nextFromMessageId
                    val shown = messages.firstOrNull { it.id == current } ?: messages.firstOrNull()
                    mutableState.value = PinnedState(messages, shown, hasMore = next != 0L)
                    return@launch
                }
                val newest = try {
                    client.send(TdApi.GetChatPinnedMessage(chatId)).takeIf { it.isPinned }?.toPreview()
                } catch (error: TdException) {
                    if (error.code != 404) throw error
                    null
                }
                next = 0L
                val shouldSearch = newest != null || resetOnRefresh
                val currentPreview = old.current?.takeIf { it.id == current && newest != null }
                val initial = listOfNotNull(newest, currentPreview).distinctBy(PinnedMessage::id).toImmutableList()
                mutableState.value = PinnedState(initial, currentPreview ?: newest, loading = shouldSearch)
                if (shouldSearch) {
                    val page = search(0L)
                    val messages = mergePinned(listOfNotNull(newest), page.messages.map { it.toPreview() })
                    next = page.nextFromMessageId
                    val shown = messages.firstOrNull { it.id == current } ?: messages.firstOrNull()
                    mutableState.value = PinnedState(messages, shown, hasMore = next != 0L)
                }
            } catch (_: TdException) {
                refreshFailed = true
                mutableState.value = mutableState.value.copy(loading = false, failed = true)
            } finally {
                if (currentCoroutineContext().isActive) {
                    refreshPending = false
                    resetOnRefresh = false
                }
            }
        }
    }

    fun retry() {
        if (refreshFailed) refresh() else loadMore()
    }

    fun loadMore() {
        if (loading?.isActive == true || next == 0L) return
        mutableState.value = mutableState.value.copy(loading = true, failed = false)
        loading = scope.launch {
            try {
                val old = mutableState.value
                var messages = old.messages
                var cursor = next
                do {
                    val page = search(cursor)
                    messages = mergePinned(messages, page.messages.map { it.toPreview() })
                    val previous = cursor
                    cursor = page.nextFromMessageId.takeIf { it < previous } ?: 0L
                } while (cursor != 0L && messages.size == old.messages.size)
                next = cursor
                val latest = mutableState.value
                // Keep bar navigation and preview edits that arrived while the page was loading.
                if (latest.messages !== old.messages) {
                    val previous = old.messages.associateBy(PinnedMessage::id)
                    val edits = latest.messages.filter { it != previous[it.id] }
                    messages = mergePinned(messages, edits)
                }
                val from = advanceFrom
                val older = from?.let { id -> messages.firstOrNull { it.id < id } }
                val current = when {
                    older != null -> older
                    from != null && next == 0L -> messages.firstOrNull()
                    else -> messages.firstOrNull { it.id == latest.current?.id }
                }
                if (older != null || next == 0L) advanceFrom = null
                mutableState.value = latest.copy(messages = messages, current = current, loading = false, hasMore = next != 0L)
            } catch (_: TdException) {
                mutableState.value = mutableState.value.copy(loading = false, failed = true)
            }
        }
    }

    fun opened(id: Long) {
        val old = mutableState.value
        if (old.current?.id != id || refreshPending) return
        val older = old.messages.firstOrNull { it.id < id }
        if (older != null) {
            mutableState.value = old.copy(current = older)
            if (older == old.messages.lastOrNull() && old.hasMore) loadMore()
        } else if (old.hasMore) {
            advanceFrom = id
            loadMore()
        } else {
            mutableState.value = old.copy(current = old.messages.firstOrNull())
        }
    }

    fun remove(ids: LongArray, refreshIfUnknown: Boolean = false) {
        val old = mutableState.value
        val messages = old.messages.filterNot { it.id in ids }
        if (messages.size == old.messages.size) {
            if (refreshIfUnknown) refresh()
            return
        }
        val current = old.current?.takeUnless { it.id in ids } ?: messages.firstOrNull()
        mutableState.value = old.copy(messages = messages.toImmutableList(), current = current)
        refresh()
    }

    fun contentChanged(id: Long, content: TdApi.MessageContent) {
        val old = mutableState.value
        val index = old.messages.indexOfFirst { it.id == id }
        if (index < 0) return
        val message = PinnedMessage(id, preview(content))
        mutableState.value = old.copy(
            messages = old.messages.toPersistentList().replacingAt(index, message),
            current = if (old.current?.id == id) message else old.current
        )
    }

    private suspend fun search(cursor: Long): TdApi.FoundChatMessages =
        client.send(TdApi.SearchChatMessages(chatId, threadTopic, "", null, cursor, 0, 40, TdApi.SearchMessagesFilterPinned()))

    private fun TdApi.Message.toPreview() = PinnedMessage(id, preview(content))
}

internal fun mergePinned(loaded: List<PinnedMessage>, page: List<PinnedMessage>): ImmutableList<PinnedMessage> =
    (page + loaded).distinctBy(PinnedMessage::id).sortedByDescending(PinnedMessage::id).toImmutableList()
