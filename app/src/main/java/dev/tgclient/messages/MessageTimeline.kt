package dev.tgclient.messages

import dev.tgclient.ui.grouped
import android.content.Context
import dev.tgclient.archive.ArchivedMessage
import dev.tgclient.bots.buttonBotId
import dev.tgclient.bots.inlineKeyboard
import dev.tgclient.R
import dev.tgclient.media.PlaybackItem
import java.time.LocalDate
import java.util.TreeMap
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import org.drinkless.tdlib.TdApi

internal enum class ChatKind { Private, Group, Channel }

internal class MessagePatch {
    var content: TdApi.MessageContent? = null
    var editDate: Int? = null
    var replyMarkup: TdApi.ReplyMarkup? = null
    var views: Int? = null
    var replyInfo: TdApi.MessageReplyInfo? = null
    var interactionChanged = false
    var reactions: ImmutableList<ReactionChip>? = null
    var unreadReactions: Set<UnreadReactionKey>? = null
    var pinned: Boolean? = null
    var contentOpened = false
}

internal data class ReplySource(val sender: SenderKey?, val preview: String)

internal fun MessageFormatting.source(message: TdApi.Message) =
    ReplySource(message.senderId.senderKey(), preview(message.content))

internal class MessageItem(
    val message: TdApi.Message,
    private val formatting: MessageFormatting,
    private val reveal: (Long, Int) -> Unit,
    val archived: ArchivedMessage? = null
) {
    val id = message.id
    val botId = message.buttonBotId()
    val sender = message.senderId.senderKey()
    val album = message.mediaAlbumId
    var retainedDeletion = false
    val isDeleted get() = retainedDeletion || archived != null
    val isEdited get() = editDate > 0 || (archived?.contentAt ?: 0) > 0
    val replyTarget = (message.replyTo as? TdApi.MessageReplyToMessage)?.target()
    val singleId = persistentListOf(id)
    var entrance: MessageEntrance? = null
    var content = message.content
        private set
    var keyboard = message.inlineKeyboard().takeIf { archived == null }
        private set
    var editDate = message.editDate
        private set
    var views = message.interactionInfo?.viewCount ?: 0
        private set
    var replyInfo: TdApi.MessageReplyInfo? = message.interactionInfo?.replyInfo
        private set
    var reactions = message.interactionInfo?.reactions.chips(id)
        private set
    var unreadReactions = message.unreadReactions.orEmpty().map(TdApi.UnreadReaction::key).toSet()
        private set
    private var pendingPulse = unreadReactions
    private var pulsedTypes = emptySet<Reaction>()
    private var pulseAt = 0L

    fun reactionChips(): ImmutableList<ReactionChip> = if (pulsedTypes.isEmpty()) reactions else {
        reactions.map { if (it.type in pulsedTypes) it.copy(pulseAt = pulseAt) else it }.toImmutableList()
    }

    fun pulseUnreadReactions(now: Long): Boolean {
        if (pendingPulse.isEmpty()) return false
        pulsedTypes = pendingPulse.mapNotNull(UnreadReactionKey::type).toSet()
        pendingPulse = emptySet()
        pulseAt = now
        refresh = true
        return true
    }

    var pinned = message.isPinned
        private set
    var refresh = true
    var sendMarks = 0
    private var cachedBody: MessageBody? = null
    private var cachedPreview: String? = null
    private var contentOpened = false
    private val revealed = mutableSetOf<Int>()

    fun body(): MessageBody = cachedBody ?: (
        if (archived != null) {
            formatting.archivedBody(archived.content, revealed) { reveal(id, it) }
        } else {
            formatting.body(content, album != 0L, revealed, id) { reveal(id, it) }.let { body ->
                if (contentOpened) body.markContentOpened() else body
            }
        }
    ).let { body ->
        val retainedMedia = archived != null && body.archivedPath != null && (body.kind == MessageKind.Photo ||
            body.kind == MessageKind.Video || body.kind == MessageKind.Animation)
        val image = if (body.image != null &&
            (retainedMedia || message.selfDestructType == null && content.viewerSource() != null)
        ) body.image.copy(viewerMessageId = id) else body.image
        val attachment = body.attachment?.copy(canExport = message.canBeSaved && message.selfDestructType == null)
        if (image != body.image || attachment != body.attachment) body.copy(image = image, attachment = attachment) else body
    }.also { cachedBody = it }

    fun playbackItem(people: MessagePeople): PlaybackItem? =
        body().playbackItem(message.chatId, id) { message.authorSignature.ifBlank { people.name(sender) } }

    fun pendingUpload(): PendingUpload? {
        if (message.sendingState !is TdApi.MessageSendingStatePending) return null
        val file = content.uploadFile() ?: return null
        return PendingUpload(id, formatting.trackUpload(file))
    }

    private fun MessageBody.markContentOpened() = when {
        voice?.listened == false -> copy(voice = voice.copy(listened = true))
        videoNote?.viewed == false -> copy(videoNote = videoNote.copy(viewed = true))
        else -> this
    }

    fun replySource(): ReplySource {
        val preview = cachedPreview ?: formatting.preview(content).also { cachedPreview = it }
        return ReplySource(sender, preview)
    }

    fun apply(patch: MessagePatch) {
        patch.content?.let {
            content = it
            cachedBody = null
            cachedPreview = null
            revealed.clear()
        }
        patch.editDate?.let {
            editDate = it
            if (archived == null) keyboard = message.inlineKeyboard(patch.replyMarkup)
        }
        patch.views?.let { views = it }
        if (patch.interactionChanged) replyInfo = patch.replyInfo
        patch.reactions?.let { reactions = it }
        patch.unreadReactions?.let {
            pendingPulse = (pendingPulse intersect it) + (it - unreadReactions)
            unreadReactions = it
        }
        patch.pinned?.let { pinned = it }
        if (patch.contentOpened) {
            contentOpened = true
            cachedBody = cachedBody?.markContentOpened()
        }
        refresh = true
    }

    fun reveal(offset: Int) {
        if (revealed.add(offset)) {
            cachedBody = null
            refresh = true
        }
    }
}

private fun TdApi.MessageReplyToMessage.target(): MessageRef? =
    if (chatId != 0L && messageId != 0L) MessageRef(chatId, messageId) else null

internal class MessageTimeline(
    private val context: Context,
    private val formatting: MessageFormatting,
    private val reveal: (Long, Int) -> Unit,
    private val commenterAvatars: CommenterAvatars?,
    private val threadRoots: Set<Long>,
    private val isRepliesChat: (Long) -> Boolean = { false }
) {
    private val items = TreeMap<Long, MessageItem>()
    private val albumKeys = mutableMapOf<Long, Long>()
    private val repliesByTarget = mutableMapOf<MessageRef, MutableSet<Long>>()
    private var cachedRows: ImmutableList<MessageRow> = persistentListOf()
    private var rowsByKey = mutableMapOf<Long, MessageRow>()
    private var rowIndices = emptyMap<Long, Int>()
    private val changedMetadata = mutableSetOf<Long>()
    var playbackQueue: ImmutableList<PlaybackItem> = persistentListOf()
        private set
    private var dirty = true
    private var labelsDirty = true
    private var unreadDivider: Long? = null
    private var outbox = 0L
    private var clock = MessageClock(context)
    private val dates = mutableMapOf<LocalDate, String>()
    private val days = mutableMapOf<Int, LocalDate>()
    private val times = mutableMapOf<Int, String>()
    private val forwardTimes = mutableMapOf<Int, String>()
    private val viewsLabels = mutableMapOf<Int, Pair<String, String>>()

    val size: Int get() = items.size
    val newestId: Long get() = if (items.isEmpty()) 0L else items.lastKey()
    val oldestId: Long get() = if (items.isEmpty()) 0L else items.firstKey()

    operator fun get(id: Long) = items[id]
    fun contains(id: Long): Boolean = items.containsKey(id)
    fun row(key: Long): MessageRow? = rowsByKey[key]
    fun indexOfMessage(id: Long): Int = rowIndices[id] ?: -1

    fun firstIncomingAfter(id: Long): Long? =
        items.tailMap(id, false).values.firstOrNull { !it.message.isOutgoing && !it.isDeleted }?.id

    fun incomingCount(after: Long, through: Long, exclude: Set<Long>): Int =
        items.subMap(after, false, through, true).values.count {
            !it.message.isOutgoing && !it.isDeleted && it.id !in exclude
        }

    fun add(message: TdApi.Message, patch: MessagePatch?, entrance: MessageEntrance? = null) {
        val existing = items[message.id]
        if (existing != null) {
            if (patch != null) patch(message.id, patch)
            if (entrance != null && existing.entrance == null) {
                existing.entrance = entrance
                existing.refresh = true
                dirty = true
            }
            return
        }
        val item = MessageItem(message, formatting, reveal)
        item.entrance = entrance
        patch?.let(item::apply)
        items[message.id] = item
        item.replyTarget?.let { repliesByTarget.getOrPut(it, ::mutableSetOf).add(item.id) }
        invalidateReply(MessageRef(message.chatId, message.id))
        dirty = true
    }

    fun addArchived(snapshot: ArchivedMessage) {
        val previous = items[snapshot.id]?.archived
        if (previous != null && previous.content.media?.localPath == snapshot.content.media?.localPath) return
        val flags = items[snapshot.id]?.sendMarks ?: 0
        remove(snapshot.id)
        val message = TdApi.Message().apply {
            chatId = snapshot.chatId
            id = snapshot.id
            senderId = if (snapshot.senderIsUser) TdApi.MessageSenderUser(snapshot.senderId)
            else TdApi.MessageSenderChat(snapshot.senderId)
            date = snapshot.date
            editDate = snapshot.editDate
            isOutgoing = snapshot.outgoing
            isChannelPost = snapshot.channel
            canBeSaved = snapshot.canCopy
            authorSignature = snapshot.signature
            content = TdApi.MessageUnsupported()
        }
        items[snapshot.id] = MessageItem(message, formatting, reveal, snapshot).apply { sendMarks = flags }
        dirty = true
    }

    fun replace(oldId: Long, message: TdApi.Message, patch: MessagePatch?) {
        val entrance = items[oldId]?.entrance
        remove(oldId)
        add(message, patch, entrance)
    }

    fun updatePoll(poll: TdApi.Poll): Boolean {
        var changed = false
        for (item in items.values) {
            val content = item.content as? TdApi.MessagePoll ?: continue
            if (content.poll.id != poll.id) continue
            patch(item.id, MessagePatch().apply {
                this.content = TdApi.MessagePoll(poll, content.description, content.media, content.canAddOption)
            })
            changed = true
        }
        return changed
    }

    fun patch(id: Long, patch: MessagePatch) {
        val item = items[id] ?: return
        val pollRefresh = item.album == 0L && item.content is TdApi.MessagePoll && patch.content is TdApi.MessagePoll
        val oldPreview = if (pollRefresh) item.replySource() else null
        item.apply(patch)
        if (pollRefresh && oldPreview == item.replySource()) {
            changedMetadata.add(id)
            return
        }
        if (patch.content != null) invalidateReply(MessageRef(item.message.chatId, id))
        if ((patch.reactions != null || patch.unreadReactions != null) && patch.content == null && patch.editDate == null &&
            patch.pinned == null && !patch.contentOpened
        ) changedMetadata.add(id)
        else dirty = true
    }

    fun pulseUnreadReactions(id: Long, now: Long): Boolean {
        if (items[id]?.pulseUnreadReactions(now) != true) return false
        changedMetadata.add(id)
        return true
    }

    fun mark(id: Long, flags: Int): Boolean {
        val item = items[id] ?: return false
        val updated = item.sendMarks or flags
        if (item.sendMarks == updated) return false
        item.sendMarks = updated
        item.refresh = true
        changedMetadata.add(id)
        return true
    }

    fun mark(flags: Map<Long, Int>): Boolean {
        var changed = false
        for ((id, bits) in flags) if (mark(id, bits)) changed = true
        return changed
    }

    fun reveal(id: Long, offset: Int) {
        items[id]?.reveal(offset)
        dirty = true
    }

    fun markRetainedDeletion(id: Long) {
        val item = items[id] ?: return
        item.retainedDeletion = true
        item.refresh = true
        dirty = true
    }

    fun remove(id: Long) {
        val item = items.remove(id) ?: return
        item.replyTarget?.let { target ->
            val ids = repliesByTarget[target]
            ids?.remove(id)
            if (ids?.isEmpty() == true) repliesByTarget.remove(target)
        }
        invalidateReply(MessageRef(item.message.chatId, id))
        dirty = true
    }

    fun invalidateReply(target: MessageRef) {
        val ids = repliesByTarget[target] ?: return
        for (id in ids) items[id]?.refresh = true
        dirty = true
    }

    fun clear() {
        val roots = threadRoots.mapNotNull(items::get)
        items.clear()
        changedMetadata.clear()
        albumKeys.clear()
        repliesByTarget.clear()
        for (root in roots) {
            items[root.id] = root
            root.replyTarget?.let { repliesByTarget.getOrPut(it, ::mutableSetOf).add(root.id) }
        }
        days.clear()
        times.clear()
        forwardTimes.clear()
        dirty = true
        labelsDirty = true
    }

    fun setUnread(id: Long?) {
        unreadDivider = id
        dirty = true
    }

    fun updateReadOutbox(id: Long) {
        if (id <= outbox) return
        for (item in items.subMap(outbox, false, id, true).values) {
            if (item.message.isOutgoing) item.refresh = true
        }
        outbox = id
        dirty = true
    }

    fun refreshClock() {
        clock = MessageClock(context)
        dates.clear()
        days.clear()
        times.clear()
        forwardTimes.clear()
        viewsLabels.clear()
        invalidateLabels()
    }

    fun invalidateLabels() {
        labelsDirty = true
        dirty = true
    }

    private fun day(item: MessageItem): LocalDate = days.getOrPut(item.message.date) { clock.day(item.message.date) }

    fun rows(
        kind: ChatKind,
        people: MessagePeople,
        replySource: (MessageRef) -> ReplySource?,
        replyUnavailable: (MessageRef) -> Boolean
    ): ImmutableList<MessageRow> {
        if (!dirty) return updateMetadataRows()
        val rows = persistentListOf<MessageRow>().builder()
        val byKey = HashMap<Long, MessageRow>(items.size)
        val indices = HashMap<Long, Int>(items.size)
        val iterator = items.descendingMap().values.iterator()
        var below: MessageItem? = null
        var next = if (iterator.hasNext()) iterator.next() else null
        while (next != null) {
            val newest = next
            var oldest = newest
            next = if (iterator.hasNext()) iterator.next() else null

            val album = if (newest.album != 0L && next?.album == newest.album && day(newest) == day(next)) {
                arrayListOf(newest).apply {
                    while (next?.album == newest.album && size < 10) {
                        val item = next
                        if (day(item) != day(newest)) break
                        add(item)
                        oldest = item
                        next = if (iterator.hasNext()) iterator.next() else null
                    }
                }
            } else null

            val ids = album?.map(MessageItem::id)?.toImmutableList() ?: newest.singleId
            // Keep the lazy item and its running layer when TDLib replaces the temporary ID.
            val key = if (album == null) newest.entrance?.pendingId ?: newest.id else {
                albumKeys[newest.album]?.takeIf { it in ids } ?: oldest.id.also { albumKeys[newest.album] = it }
            }
            val unread = unreadDivider?.let { it in ids } == true
            val belowUnread = rows.lastOrNull()?.unread == true
            val joinedAbove = !unread && joins(next, oldest)
            val joinedBelow = !belowUnread && joins(newest, below)
            val day = day(oldest)
            val date = if (next == null || day(next) != day) dates.getOrPut(day) { clock.dayLabel(day) } else null

            val cached = rowsByKey[key]
            val reusable = !labelsDirty && !newest.refresh && album?.none { it.refresh } != false &&
                cached != null && cached.messageIds == ids && cached.connectedAbove == joinedAbove &&
                cached.connectedBelow == joinedBelow && cached.unread == unread && cached.date == date
            val row = if (reusable) cached else makeRow(
                key, ids, newest, oldest, album, kind, people, replySource, replyUnavailable,
                date, unread, joinedAbove, joinedBelow
            )
            for (id in ids) indices[id] = rows.size
            rows.add(row)
            byKey[key] = row
            newest.refresh = false
            album?.forEach { it.refresh = false }
            below = oldest
        }
        cachedRows = rows.build()
        rowsByKey = byKey
        rowIndices = indices
        changedMetadata.clear()
        playbackQueue = cachedRows.asReversed().flatMap { row ->
            row.albumPlaybackItems.ifEmpty { listOfNotNull(row.playbackItem) }
        }.toImmutableList()
        dirty = false
        labelsDirty = false
        return cachedRows
    }

    private fun updateMetadataRows(): ImmutableList<MessageRow> {
        if (changedMetadata.isEmpty()) return cachedRows
        val rows = cachedRows.toPersistentList().builder()
        val indices = changedMetadata.mapNotNull(rowIndices::get).distinct()
        for (index in indices) {
            val row = rows[index]
            val members = row.messageIds.mapNotNull(items::get)
            val newest = members.firstOrNull() ?: continue
            val reactions = members.asReversed().flatMap(MessageItem::reactionChips).toImmutableList()
            val views = views(newest, row.channel)
            val updated = row.copy(
                body = if (row.body.poll != null) newest.body() else row.body,
                reactions = reactions, views = views?.first, viewsDescription = views?.second,
                threadFooter = threadFooter(row.channel, members.asReversed()),
                sendMarks = members.fold(0) { flags, item -> flags or item.sendMarks }
            )
            if (updated != row) {
                rows[index] = updated
                rowsByKey[row.id] = updated
            }
            members.forEach { it.refresh = false }
        }
        changedMetadata.clear()
        cachedRows = rows.build()
        return cachedRows
    }

    private fun views(message: MessageItem, channel: Boolean): Pair<String, String>? =
        if (channel && !message.isDeleted) viewsLabels.getOrPut(message.views) {
            // The label shows grouped digits; the spoken description keeps plain digits for TalkBack.
            message.views.grouped() to
                context.resources.getQuantityString(R.plurals.message_view_count, message.views, message.views.toString())
        } else null

    private fun joins(older: MessageItem?, newer: MessageItem?): Boolean {
        if (older == null || newer == null || older.isDeleted || newer.isDeleted || older.sender == null || older.sender != newer.sender ||
            (older.id in threadRoots) != (newer.id in threadRoots) ||
            older.message.isOutgoing != newer.message.isOutgoing ||
            older.message.isChannelPost != newer.message.isChannelPost
        ) return false
        val seconds = newer.message.date.toLong() - older.message.date
        return seconds in 0..300 && day(older) == day(newer) &&
            older.body().kind != MessageKind.Service && newer.body().kind != MessageKind.Service
    }

    private fun makeRow(
        key: Long,
        ids: ImmutableList<Long>,
        newest: MessageItem,
        first: MessageItem,
        albumItems: List<MessageItem>?,
        chatKind: ChatKind,
        people: MessagePeople,
        replySource: (MessageRef) -> ReplySource?,
        replyUnavailable: (MessageRef) -> Boolean,
        date: String?,
        unread: Boolean,
        joinedAbove: Boolean,
        joinedBelow: Boolean
    ): MessageRow {
        val message = first.message
        val channel = chatKind == ChatKind.Channel || message.isChannelPost
        val base = first.body()
        val media = albumItems?.asReversed()?.mapNotNull { it.body().image }.orEmpty()
        val albumParts = albumItems?.asReversed()?.map(MessageItem::body).orEmpty()
        val body = if (albumParts.isNotEmpty()) {
            base.copy(
                blocks = albumParts.flatMap(MessageBody::blocks).toImmutableList(),
                attachment = null,
                copyText = albumParts.map(MessageBody::copyText).filter(String::isNotBlank).joinToString("\n")
            )
        } else base
        // Files and audio can also form albums. Preserve each summary when there is no image grid.
        val albumText = if (media.size <= 1) albumParts else albumParts.filter { it.attachment != null }
        val groupIncoming = chatKind == ChatKind.Group && !message.isOutgoing && !channel && base.kind != MessageKind.Service
        val person = if (groupIncoming && (!joinedAbove || !joinedBelow)) people.person(first.sender) else null
        val senderName = if (groupIncoming && (!joinedAbove || !joinedBelow)) person?.name ?: people.name(first.sender) else null
        val forward = message.forwardInfo
        val source = forward?.source?.takeIf {
            isRepliesChat(message.chatId) && it.chatId != 0L && it.chatId != message.chatId && it.messageId != 0L
        }
        val forwardedTarget = source?.let { MessageRef(it.chatId, it.messageId, openInThread = true) }
        val reply = (message.replyTo as? TdApi.MessageReplyToMessage)?.let {
            val preview = reply(it, people, replySource, replyUnavailable).let { found ->
                // In a private chat the header already leads to the only other person, and the whole reply to its message.
                if (chatKind == ChatKind.Group) found else found.copy(author = null)
            }
            if (forwardedTarget != null) preview.copy(target = forwardedTarget) else preview
        }
        val origin = people.name(forward?.origin) ?: source?.senderName?.takeIf(String::isNotBlank)
        val forwardOrigin = if (origin == null && forwardedTarget == null) null else ForwardOrigin(
            origin?.let { context.getString(R.string.message_forwarded, it) },
            forward?.date?.takeIf { it > 0 }?.let { sent -> forwardTimes.getOrPut(sent) { clock.dateTime(sent) } },
            forwardedTarget ?: (forward?.origin as? TdApi.MessageOriginChannel)
                ?.takeIf { it.chatId != 0L && it.messageId != 0L }?.let { MessageRef(it.chatId, it.messageId) },
            forward?.origin.senderKey()
        )
        val outgoing = message.isOutgoing
        val deleted = newest.isDeleted
        val delivery = if (!outgoing || deleted) null else when (newest.message.sendingState) {
            is TdApi.MessageSendingStatePending -> Delivery.Sending
            is TdApi.MessageSendingStateFailed -> Delivery.Failed
            else -> if (newest.id <= outbox) Delivery.Read else Delivery.Sent
        }
        val views = views(newest, channel)

        val playbackItem = first.playbackItem(people)
        val albumPlaybackItems = albumItems?.asReversed()?.mapNotNull { it.playbackItem(people) }.orEmpty()
        return MessageRow(
            id = key, messageIds = ids, kind = if (albumParts.isNotEmpty()) MessageKind.Album else base.kind,
            body = body,
            album = if (media.size > 1) media.toImmutableList() else persistentListOf(),
            albumBodies = albumText.toImmutableList(),
            uploads = albumItems?.asReversed()?.mapNotNull(MessageItem::pendingUpload)?.toImmutableList()
                ?: first.pendingUpload()?.let { persistentListOf(it) } ?: persistentListOf(),
            outgoing = outgoing, channel = channel, connectedAbove = joinedAbove, connectedBelow = joinedBelow,
            date = date, unread = unread, sender = senderName.takeUnless { joinedAbove },
            senderColor = Math.floorMod(first.sender?.id?.hashCode() ?: 0, 8), groupIncoming = groupIncoming,
            avatar = if (groupIncoming && !joinedBelow) {
                person?.avatar ?: people.fallbackAvatar(first.sender, senderName.orEmpty())
            } else null,
            reply = reply, forwarded = forwardOrigin,
            time = times.getOrPut(newest.message.date) { clock.time(newest.message.date) },
            signature = message.authorSignature.takeIf { channel && it.isNotBlank() },
            editedIds = albumItems?.asReversed()?.filter(MessageItem::isEdited)?.map(MessageItem::id)?.toImmutableList()
                ?: if (newest.isEdited) newest.singleId else persistentListOf(),
            deleted = deleted,
            pinned = albumItems?.any { it.pinned } ?: newest.pinned,
            sendMarks = albumItems?.fold(0) { flags, item -> flags or item.sendMarks } ?: newest.sendMarks,
            delivery = delivery, views = views?.first, viewsDescription = views?.second,
            canCopy = (albumItems?.all { it.message.canBeSaved } ?: message.canBeSaved) && body.copyText.isNotBlank(),
            copySender = message.authorSignature.ifBlank {
                if (outgoing) context.getString(R.string.you) else people.name(first.sender)
            },
            copyDate = newest.message.date,
            actionable = !deleted && albumItems.orEmpty().all { !it.isDeleted && it.message.sendingState == null } &&
                message.sendingState == null && base.kind != MessageKind.Service,
            deletable = message.sendingState == null && albumItems.orEmpty().all { it.message.sendingState == null },
            actionId = albumItems?.lastOrNull { it.pinned }?.id ?: message.id,
            reactions = albumItems?.asReversed()?.flatMap(MessageItem::reactionChips)?.toImmutableList() ?: first.reactionChips(),
            playbackItem = playbackItem, albumPlaybackItems = albumPlaybackItems.toImmutableList(),
            entrance = newest.entrance.takeUnless { deleted },
            mediaAlbumId = first.album,
            botId = first.botId,
            botKeyboard = if (deleted) null else first.keyboard ?: albumItems?.firstNotNullOfOrNull(MessageItem::keyboard),
            threadFooter = if (commenterAvatars == null || albumItems == null && first.replyInfo == null) null
                else threadFooter(channel, albumItems?.asReversed() ?: listOf(first)),
            author = first.sender.takeIf { groupIncoming }
        )
    }

    private fun threadFooter(channel: Boolean, members: Iterable<MessageItem>): ThreadFooter? {
        val avatars = commenterAvatars ?: return null
        for (item in members) {
            val info = item.replyInfo ?: continue
            if (item.message.sendingState != null || item.isDeleted) continue
            val label = threadFooterLabel(channel, info.replyCount) ?: continue
            return ThreadFooter(
                item.id, label, info.replyCount, info.hasUnreadReplies(),
                info.recentReplierIds.orEmpty().take(3).mapNotNull(avatars::avatar).toImmutableList()
            )
        }
        return null
    }

    private fun reply(
        ref: TdApi.MessageReplyToMessage,
        people: MessagePeople,
        replySource: (MessageRef) -> ReplySource?,
        replyUnavailable: (MessageRef) -> Boolean
    ): ReplyPreview {
        val target = ref.target()
        val original = target?.let(replySource)
        val unavailable = target?.let(replyUnavailable) ?: true
        val fallback = context.getString(if (unavailable) R.string.message_reply_unavailable else R.string.message_reply_loading)
        val sender = people.name(ref.origin) ?: original?.let { people.name(it.sender) }
        val author = if (ref.origin != null) ref.origin.senderKey() else original?.sender
        // TDLib also cuts a quote by itself for replies to other chats. Only a chosen one is shown as a quote.
        val chosen = ref.quote?.takeIf { it.isManual }?.let(formatting::quote)
        if (chosen != null) return ReplyPreview(target, sender, chosen.first, chosen.second, author)
        return ReplyPreview(
            target, sender,
            formatting.quotePreview(ref.quote).ifBlank {
                ref.content?.let(formatting::preview)?.takeIf(String::isNotBlank)
                    ?: original?.preview?.takeIf(String::isNotBlank) ?: fallback
            },
            author = author
        )
    }
}
