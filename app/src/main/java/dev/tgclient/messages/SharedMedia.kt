package dev.tgclient.messages

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import dev.tgclient.R
import dev.tgclient.media.PlaybackItem
import dev.tgclient.td.TdException
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal enum class SharedMediaKind(@param:StringRes val label: Int, @param:StringRes val empty: Int, val grid: Boolean = false) {
    Photos(R.string.chat_media_photos, R.string.chat_media_photos_empty, grid = true),
    Voice(R.string.chat_media_voice, R.string.chat_media_voice_empty),
    Round(R.string.chat_media_round, R.string.chat_media_round_empty, grid = true),
    Files(R.string.chat_media_files, R.string.chat_media_files_empty),
    Links(R.string.chat_media_links, R.string.chat_media_links_empty),
    Music(R.string.chat_media_music, R.string.chat_media_music_empty),
    Gifs(R.string.chat_media_gifs, R.string.chat_media_gifs_empty, grid = true);

    fun filter(): TdApi.SearchMessagesFilter = when (this) {
        Photos -> TdApi.SearchMessagesFilterPhotoAndVideo()
        Voice -> TdApi.SearchMessagesFilterVoiceNote()
        Round -> TdApi.SearchMessagesFilterVideoNote()
        Files -> TdApi.SearchMessagesFilterDocument()
        Links -> TdApi.SearchMessagesFilterUrl()
        Music -> TdApi.SearchMessagesFilterAudio()
        Gifs -> TdApi.SearchMessagesFilterAnimation()
    }
}

@Immutable
internal data class SharedMediaItem(
    val id: Long,
    val outgoing: Boolean,
    val sender: String,
    val date: String,
    val month: String,
    val body: MessageBody,
    val playback: PlaybackItem? = null,
    val links: ImmutableList<String> = persistentListOf()
)

@Immutable
internal data class SharedMediaPage(
    /** The newest first. */
    val items: ImmutableList<SharedMediaItem> = persistentListOf(),
    val loading: Boolean = false,
    val failed: Boolean = false,
    /** Where the next page starts: 0 before the first one, null after the last one. */
    val next: Long? = 0L
)

@Immutable
internal data class SharedMediaState(
    val pages: ImmutableMap<SharedMediaKind, SharedMediaPage> = persistentMapOf(),
    val counts: ImmutableMap<SharedMediaKind, Int> = persistentMapOf()
) {
    fun page(kind: SharedMediaKind) = pages[kind] ?: SharedMediaPage()
}

/** Everything of one kind that was sent in the chat, page by page. */
internal class SharedMedia(chat: OpenChat) : OpenChatPart(chat) {
    private val mutableState = MutableStateFlow(SharedMediaState())
    val state = mutableState.asStateFlow()
    private var loads = newLoads()
    private val clock by lazy(LazyThreadSafetyMode.NONE) { MessageClock(context) }
    private val months by lazy(LazyThreadSafetyMode.NONE) {
        DateTimeFormatter.ofPattern("LLLL yyyy", context.resources.configuration.locales[0])
    }

    private fun newLoads() = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))

    /** Starts over, so messages that came since the last look are there. */
    fun open() = scope.launch {
        loads.cancel()
        loads = newLoads()
        mutableState.value = SharedMediaState()
        loads.launch {
            val kinds = SharedMediaKind.entries
            try {
                val found = client.send(TdApi.GetChatMessageCounts(
                    chatId, threadTopic, kinds.map { it.filter() }.toTypedArray(), false
                )).counts
                val counts = kinds.zip(found.asList()).filter { it.second >= 0 }.toMap().toPersistentMap()
                mutableState.update { it.copy(counts = counts) }
            } catch (_: TdException) {
                // The tabs stay without numbers.
            }
        }
    }

    fun load(kind: SharedMediaKind) = scope.launch {
        val page = state.value.page(kind)
        val from = page.next
        if (page.loading || from == null) return@launch
        change(kind) { it.copy(loading = true, failed = false) }
        loads.launch {
            try {
                val found = client.send(TdApi.SearchChatMessages(
                    chatId, threadTopic, "", null, from, 0, pageSize, kind.filter()
                ))
                archive.seen(found.messages)
                val names = found.messages.mapNotNull { it.senderId.senderKey() }.distinct()
                    .associateWith { people.resolve(it).name }
                val items = found.messages.mapNotNull { item(it, kind, names) }
                change(kind) { current ->
                    current.copy(
                        items = (current.items + items).filter { it.id !in deleted }.distinctBy { it.id }.toImmutableList(),
                        loading = false,
                        next = found.nextFromMessageId.takeIf { it != 0L && it != from }
                    )
                }
            } catch (_: TdException) {
                change(kind) { it.copy(loading = false, failed = true) }
            }
        }
    }

    fun remove(ids: LongArray) = mutableState.update { state ->
        state.copy(pages = state.pages.mapValues { (_, page) ->
            if (page.items.none { it.id in ids }) page
            else page.copy(items = page.items.filterNot { it.id in ids }.toImmutableList())
        }.toPersistentMap())
    }

    fun listened(id: Long) = change(SharedMediaKind.Voice) { page ->
        page.copy(items = page.items.map { item ->
            val voice = item.body.voice?.takeIf { item.id == id && !it.listened }
            if (voice == null) item else item.copy(body = item.body.copy(voice = voice.copy(listened = true)))
        }.toImmutableList())
    }

    private fun change(kind: SharedMediaKind, edit: (SharedMediaPage) -> SharedMediaPage) = mutableState.update { state ->
        val page = state.page(kind)
        val next = edit(page)
        if (next == page) state else state.copy(pages = (state.pages + (kind to next)).toPersistentMap())
    }

    private fun item(message: TdApi.Message, kind: SharedMediaKind, names: Map<SenderKey, String>): SharedMediaItem? {
        if (message.selfDestructType != null) return null
        val content = message.content
        var body = chat.formatting.body(content, album = kind.grid, emptySet(), message.id) {}
        val image = body.image?.takeIf { content.viewerSource() != null }?.copy(viewerMessageId = message.id)
        when (kind) {
            SharedMediaKind.Photos, SharedMediaKind.Gifs -> if (image == null) return null
            SharedMediaKind.Voice -> if (body.voice == null) return null
            SharedMediaKind.Round -> if (body.videoNote == null) return null
            SharedMediaKind.Files, SharedMediaKind.Music -> if (body.attachment == null) return null
            SharedMediaKind.Links -> Unit
        }
        body = body.copy(image = image, attachment = body.attachment?.copy(canExport = message.canBeSaved))
        val links = if (kind == SharedMediaKind.Links) content.sharedLinks().mapNotNull(::browserUrl).distinct() else emptyList()
        if (kind == SharedMediaKind.Links && links.isEmpty()) return null
        val sender = message.authorSignature.ifBlank { names[message.senderId.senderKey()] ?: chat.title }
        return SharedMediaItem(
            message.id, message.isOutgoing, sender, clock.dateTime(message.date),
            months.format(YearMonth.from(clock.day(message.date))), body,
            body.playbackItem(chatId, message.id) { sender }, links.toImmutableList()
        )
    }

    private companion object {
        const val pageSize = 60
    }
}

/** The links of a message in the order of its text, as they were written. */
internal fun TdApi.MessageContent.sharedLinks(): List<String> {
    val text = formattedText()
    val written = text?.entities.orEmpty().sortedBy { it.offset }.mapNotNull { entity ->
        when (val type = entity.type) {
            is TdApi.TextEntityTypeTextUrl -> type.url
            is TdApi.TextEntityTypeUrl -> {
                val end = entity.offset + entity.length
                text?.text?.takeIf { entity.offset >= 0 && end <= it.length }?.substring(entity.offset, end)
            }
            else -> null
        }
    }
    return written.ifEmpty { listOfNotNull((this as? TdApi.MessageText)?.linkPreview?.url) }.distinct()
}
