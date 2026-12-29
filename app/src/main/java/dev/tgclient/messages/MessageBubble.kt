package dev.tgclient.messages

import dev.tgclient.stars.LockedMediaCard
import dev.tgclient.settings.LocalHighContrast
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.collections.immutable.persistentListOf
import dev.tgclient.bots.InlineKeyboard
import dev.tgclient.R
import dev.tgclient.archive.SCHEDULED_MARK
import dev.tgclient.archive.SILENT_MARK
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.avatarColors
import dev.tgclient.files.FileRepository
import dev.tgclient.media.AudioPlayButton
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.PlaybackItem
import dev.tgclient.media.PlaybackKind
import dev.tgclient.media.VideoNoteBubble
import dev.tgclient.media.SoundBubble
import dev.tgclient.stickers.StickerArt
import dev.tgclient.stickers.StickerViewport

@Composable
internal fun MessageItemRow(
    message: MessageRow,
    files: FileRepository,
    playback: MediaPlaybackController,
    playbackQueue: () -> List<PlaybackItem>,
    availableWidth: Dp,
    session: MessageSession,
    selection: MessageSelection,
    onSelect: (MessageRow) -> Unit,
    onWho: (ReactionChip) -> Unit,
    onJump: (MessageRef) -> Unit,
    onHistory: (List<Long>) -> Unit,
    onMedia: (MediaTap) -> Unit,
    animateEntrance: Boolean,
    playSticker: Boolean,
    stickerViewport: StickerViewport,
    onStickerSet: (MessageRow) -> Unit,
    atEntranceDestination: () -> Boolean,
    onPollVotes: (PollVotesTarget) -> Unit,
    onAddPollOption: (Long) -> Unit,
    spokenActions: SpokenMessageActions?,
    incomingRead: Boolean,
    onOpenThread: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val entrance = messageEntranceModifier(message.entrance, animateEntrance && !selection.active, atEntranceDestination)
    Column(modifier.fillMaxWidth().then(if (entrance != Modifier) Modifier.zIndex(1f) else Modifier)) {
        message.date?.let { FeedPill(it, modifier = Modifier.semantics { heading() }) }
        if (message.unread) FeedPill(stringResource(R.string.message_unread_divider), accent = true)
        val selecting = selection.active
        val selected by remember(selection, message.id) { derivedStateOf { selection.contains(message) } }
        val select: () -> Unit = { onSelect(message) }
        val selectAction by rememberUpdatedState(select)
        val selectLabel = stringResource(R.string.message_select)
        val service = message.kind == MessageKind.Service
        val textSelected by remember(selection, message.id) { derivedStateOf { selection.text.row?.id == message.id } }
        // Child controls see the event first. This catches taps in the row outside the bubble.
        val rowTap = if (!selecting) Modifier.pointerInput(message.id) {
            detectTapGestures(onTap = { selectAction() })
        } else Modifier
        val summary = if (spokenActions != null) spokenMessageSummary(message, incomingRead) else null
        val spoken = if (spokenActions != null && !selecting && summary != null) {
            spokenMessageModifier(message, session, spokenActions, summary, select)
        } else Modifier
        // The handles of selected text hang over the neighbouring rows.
        val raised = if (textSelected) Modifier.zIndex(1f) else Modifier
        Box(raised.fillMaxWidth().heightIn(min = 48.dp).then(rowTap).then(spoken)) {
            if (service) {
                FeedPill(
                    message.body.title,
                    modifier = if (selecting) Modifier.clearAndSetSemantics {} else Modifier.semantics {
                        onClick(label = selectLabel) { select(); true }
                    }
                )
            } else {
                val quick: (() -> Unit)? = if (!selecting && message.actionable) {
                    val id = message.messageIds.last()
                    remember(session, id) { { session.reactions.react(id) } }
                } else null
                val stickerSet: (() -> Unit)? = if (!selecting && (message.body.sticker?.setId ?: 0L) != 0L) {
                    { onStickerSet(message) }
                } else null
                val bubbleSelect = select.takeUnless { selecting }
                MessageBubble(
                    message, session, files, playback, playbackQueue,
                    if (selecting) (availableWidth - 28.dp).coerceAtLeast(0.dp) else availableWidth,
                    bubbleSelect, stickerSet ?: bubbleSelect, quick,
                    onWho, onJump, onHistory, onMedia,
                    entrance, playSticker, stickerViewport, stickerSet, onPollVotes, onAddPollOption,
                    if (selecting) Modifier.padding(start = 28.dp).clearAndSetSemantics {} else Modifier,
                    onOpenThread.takeUnless { selecting }, keyboardEnabled = !selecting,
                    // What the sender forbids to save is not to be copied in pieces either.
                    textSelection = selection.text.takeIf { !selecting && message.canCopy }
                )
            }
            if (textSelected) TextSelectionHandles(selection.text, Modifier.matchParentSize())
            if (selecting) {
                val tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                val description = summary ?: message.body.copyText.ifBlank {
                    message.body.sticker?.emoji ?: message.body.title.ifBlank { message.time }
                }
                Box(
                    Modifier.matchParentSize()
                        .then(if (selected) Modifier.background(tint) else Modifier)
                        .toggleable(selected, role = Role.Checkbox) { select() }
                        .semantics { contentDescription = description },
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (selected) {
                        val colors = MaterialTheme.colorScheme
                        Icon(
                            painterResource(R.drawable.ic_tick), null,
                            Modifier.size(22.dp).background(colors.primary, CircleShape).padding(4.dp),
                            tint = colors.onPrimary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedPill(label: String, accent: Boolean = false, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.fillMaxWidth().padding(vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            Modifier.background(if (accent) colors.secondaryContainer else colors.surfaceContainerHigh, CircleShape)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            color = if (accent) colors.onSecondaryContainer else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium
        )
    }
}

private val noLayout: (TextLayoutResult) -> Unit = {}

private data class BubbleCorners(val above: Boolean, val below: Boolean, val outgoing: Boolean, val channel: Boolean)

private val bubbleShapes = buildMap {
    for (above in listOf(false, true)) for (below in listOf(false, true)) {
        for (outgoing in listOf(false, true)) for (channel in listOf(false, true)) {
            val left = channel || !outgoing
            val right = channel || outgoing
            put(BubbleCorners(above, below, outgoing, channel), RoundedCornerShape(
                topStart = if (above && left) 5.dp else 16.dp,
                topEnd = if (above && right) 5.dp else 16.dp,
                bottomEnd = if (below && right) 5.dp else 16.dp,
                bottomStart = if (below && left) 5.dp else 16.dp
            ))
        }
    }
}

@Composable
private fun MessageBubble(
    message: MessageRow,
    session: MessageSession,
    files: FileRepository,
    playback: MediaPlaybackController,
    playbackQueue: () -> List<PlaybackItem>,
    availableWidth: Dp,
    onSelect: (() -> Unit)?,
    onMenu: (() -> Unit)?,
    onQuickReaction: (() -> Unit)?,
    onWho: (ReactionChip) -> Unit,
    onJump: (MessageRef) -> Unit,
    onHistory: (List<Long>) -> Unit,
    onMedia: (MediaTap) -> Unit,
    entrance: Modifier,
    playSticker: Boolean,
    stickerViewport: StickerViewport,
    onStickerSet: (() -> Unit)?,
    onPollVotes: (PollVotesTarget) -> Unit,
    onAddPollOption: (Long) -> Unit,
    modifier: Modifier,
    onOpenThread: ((Long) -> Unit)?,
    keyboardEnabled: Boolean,
    textSelection: TextSelection?
) {
    val outgoing = message.outgoing
    val channel = message.channel
    val colors = MaterialTheme.colorScheme
    val background = if (outgoing && !channel) colors.primaryContainer else colors.surfaceContainerHigh
    val foreground = if (outgoing && !channel) colors.onPrimaryContainer else colors.onSurface
    val shape = remember(message.connectedAbove, message.connectedBelow, outgoing, channel) {
        bubbleShapes.getValue(BubbleCorners(message.connectedAbove, message.connectedBelow, outgoing, channel))
    }
    val selectAction by rememberUpdatedState(onSelect)
    val menuAction by rememberUpdatedState(onMenu)
    val quickAction by rememberUpdatedState(onQuickReaction)
    val selectLabel = stringResource(R.string.message_select)
    val menuLabel = if (onStickerSet != null) stringResource(R.string.stickers_view_set) else selectLabel
    val gestures = if (onSelect == null && onMenu == null && onQuickReaction == null) Modifier else Modifier
        .pointerInput(message.id, textSelection, onSelect != null, onMenu != null, onQuickReaction != null) {
            detectTapGestures(
                onTap = if (onSelect == null) null else { { selectAction?.invoke() } },
                // Long presses on selectable text begin a selection there.
                onLongPress = if (onMenu == null) null else { { if (textSelection?.touching != true) menuAction?.invoke() } },
                onDoubleTap = if (onQuickReaction == null) null else { { quickAction?.invoke() } }
            )
        }.semantics {
            if (onSelect != null) onClick(label = selectLabel) { selectAction?.invoke(); true }
            if (onMenu != null) onLongClick(label = menuLabel) {
                menuAction?.invoke()
                true
            }
        }

    val sticker = message.body.sticker
    val videoNote = message.body.videoNote
    val showAvatarSlot = message.groupIncoming
    val avatarSlot = if (showAvatarSlot) 38.dp else 0.dp
    val width = when {
        channel -> minOf(availableWidth, 540.dp)
        // A round video has no bubble around it and takes the whole width.
        videoNote != null -> minOf(availableWidth - avatarSlot, 540.dp)
        else -> minOf(availableWidth * 0.81f, 424.dp, availableWidth - avatarSlot)
    }
    val sidePadding = if (videoNote != null) 0.dp else 9.dp
    Row(
        modifier.fillMaxWidth().padding(top = if (message.connectedAbove) 2.dp else 6.dp),
        horizontalArrangement = when {
            channel -> Arrangement.Center
            outgoing -> Arrangement.End
            else -> Arrangement.Start
        },
        verticalAlignment = Alignment.Bottom
    ) {
        if (showAvatarSlot) {
            Box(Modifier.width(38.dp).heightIn(min = 30.dp), contentAlignment = Alignment.BottomStart) {
                message.avatar?.let {
                    Box(Modifier.opensProfile(message.author, CircleShape, onLongClick = onMenu)) { Avatar(it, files, 30.dp) }
                }
            }
        }
        Column(Modifier.widthIn(max = width), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Column(
                (if (videoNote == null) entrance else Modifier).widthIn(max = width)
                    .then(
                        if (videoNote != null || sticker != null) Modifier else Modifier
                            .then(if (channel) Modifier.width(width) else Modifier)
                            .clip(shape).background(background)
                    )
                    .then(gestures).padding(horizontal = sidePadding, vertical = 6.dp),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                message.sender?.let { name ->
                    val color = avatarColors[message.senderColor]
                    Text(
                        name, Modifier.opensProfile(message.author, onLongClick = onMenu),
                        color = if (LocalHighContrast.current) foreground else lerp(color, foreground, 0.42f),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                val framed = message.forwarded != null && videoNote == null && sticker == null
                val widthInside = width - sidePadding * 2 - if (framed) forwardInset * 2 else 0.dp
                val quoteMark = LocalQuoteHighlight.current?.takeIf { it.messageId in message.messageIds }?.quote
                ForwardFrame(message.forwarded, framed, foreground, fill = channel, onJump) {
                    message.reply?.let { reply ->
                        val ref = reply.target
                        ReplyHeader(reply, if (ref == null) Modifier else {
                            val label = if (reply.quote == null) null else stringResource(R.string.quote_open)
                            Modifier.clickable(onClickLabel = label) { onJump(ref.copy(quote = reply.quote)) }
                        })
                    }
                    val voice = message.body.voice
                    val playbackItem = message.playbackItem
                    val richPage = message.body.richPage
                    if (voice != null && playbackItem != null) {
                        SoundBubble(
                            playbackItem, voice.waveform, !outgoing && !voice.listened, widthInside,
                            playback, playbackQueue, onMenu, onQuickReaction
                        )
                    }
                    val openMedia: (MediaImage, String?) -> Unit = { image, path ->
                        image.viewerMessageId?.let { onMedia(MediaTap(it, message.messageIds, image, path)) }
                    }
                    fun audioControl(body: MessageBody): (@Composable () -> Unit)? {
                        val audio = if (message.albumBodies.isEmpty()) playbackItem
                        else message.albumPlaybackItems.firstOrNull { it.key.messageId == body.sourceMessageId }
                        return audio?.takeIf { it.key.kind == PlaybackKind.Audio }?.let {
                            { AudioPlayButton(it, playback, playbackQueue) }
                        }
                    }
                    val selectable = if (richPage != null || message.body.blocks.isEmpty()) null
                        else rememberSelectableBody(textSelection, message, 0, message.body.blocks)
                    when {
                        richPage != null -> RichMessageContent(
                            richPage, widthInside, foreground, files, playback,
                            MessageRef(session.chatId, message.actionId), message.copySender,
                            message.botId, keyboardEnabled && !message.deleted, onMenu, onQuickReaction, onMedia
                        )
                        message.body.locked != null -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LockedMediaCard(message.body.locked, message.actionId, widthInside, files)
                            BodyContent(
                                message.body, widthInside, foreground, files, showImage = false, quoteMark = quoteMark,
                                selectable = selectable
                            )
                        }
                        sticker != null -> Box(
                            Modifier.widthIn(min = minOf(88.dp, widthInside.coerceAtLeast(0.dp))),
                            contentAlignment = Alignment.Center
                        ) {
                            StickerArt(
                                sticker, files, minOf(widthInside, if (sticker.animatedEmoji) 96.dp else 180.dp),
                                modifier = if (onStickerSet == null) Modifier else Modifier.combinedClickable(
                                    interactionSource = null, indication = null, onClickLabel = menuLabel,
                                    onClick = onStickerSet, onLongClick = onMenu, onDoubleClick = onQuickReaction
                                ),
                                play = playSticker, viewport = stickerViewport
                            )
                            MessageMeta(
                                message,
                                Modifier.align(Alignment.BottomEnd)
                                    .background(colors.surfaceContainerHigh.copy(alpha = 0.94f), CircleShape)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                onHistory, channel
                            )
                        }
                        videoNote != null && playbackItem != null -> VideoNoteBubble(
                            playbackItem, videoNote, outgoing, widthInside, files, playback, playbackQueue,
                            onLongClick = onMenu, onDoubleClick = onQuickReaction, modifier = entrance
                        )
                        message.body.poll != null -> PollBubble(
                            message, message.body.poll, session, files, widthInside, foreground, onMenu,
                            onPollVotes, onAddPollOption
                        )
                        message.body.place != null -> PlaceCard(
                            message.body.place, message.copyDate, session.maps, files, widthInside, foreground, onMenu
                        )
                        message.album.isNotEmpty() -> {
                            AlbumGrid(message.album, widthInside, files, openMedia, onMenu)
                            BodyContent(
                                message.body, widthInside, foreground, files, showImage = false, quoteMark = quoteMark,
                                selectable = selectable
                            )
                            message.albumBodies.forEach { part ->
                                BodyContent(
                                    part.copy(blocks = persistentListOf()), widthInside, foreground, files,
                                    showImage = false, onMenu = onMenu, onQuickReaction = onQuickReaction,
                                    playbackControl = audioControl(part)
                                )
                            }
                        }
                        message.albumBodies.isNotEmpty() -> {
                            message.albumBodies.forEachIndexed { index, it ->
                                BodyContent(
                                    it, widthInside, foreground, files, onOpen = openMedia, onMenu = onMenu,
                                    onQuickReaction = onQuickReaction, playbackControl = audioControl(it),
                                    quoteMark = quoteMark,
                                    selectable = rememberSelectableBody(textSelection, message, index + 1, it.blocks)
                                )
                            }
                        }
                        else -> BodyContent(
                            message.body, widthInside, foreground, files, onOpen = openMedia, onMenu = onMenu,
                            onQuickReaction = onQuickReaction, playbackControl = audioControl(message.body),
                            quoteMark = quoteMark, selectable = selectable
                        )
                    }
                }
                for (upload in message.uploads) {
                    key(upload.messageId) { AttachmentUpload(upload, files, session) }
                }
                if (sticker == null) MessageMeta(
                    message, Modifier.align(Alignment.End), onHistory, channel
                )
            }

            message.botKeyboard?.let { InlineKeyboard(it, width, keyboardEnabled) }
            MessageReactionChips(message.reactions, session, files, onWho)
            if (onOpenThread != null) message.threadFooter?.let { footer ->
                MessageThreadFooter(footer, files) { onOpenThread(footer.messageId) }
            }
        }
    }
}

private val forwardInset = 8.dp

/** A card of its own inside the bubble for forwarded content: whose it is, the content, and when it was first sent. */
@Composable
private fun ColumnScope.ForwardFrame(
    forward: ForwardOrigin?, framed: Boolean, foreground: Color, fill: Boolean,
    onJump: (MessageRef) -> Unit, content: @Composable () -> Unit
) {
    if (forward == null) {
        content()
        return
    }
    val colors = MaterialTheme.colorScheme
    val target = forward.target
    val openLabel = stringResource(
        if (target?.openInThread == true) R.string.message_open_comment else R.string.message_forward_open
    )
    val header: @Composable (Modifier) -> Unit = { modifier ->
        Row(
            if (target == null) modifier.opensProfile(forward.author)
            else modifier.clickable(onClickLabel = openLabel) { onJump(target) },
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(painterResource(R.drawable.ic_message_forward), null, Modifier.size(16.dp), tint = colors.primary)
            Text(
                forward.label ?: openLabel, Modifier.weight(1f, fill = false), color = colors.primary,
                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
    val sent: @Composable (Modifier) -> Unit = { modifier ->
        forward.time?.let { time ->
            val spoken = stringResource(R.string.message_forward_sent, time)
            Text(
                time, modifier.semantics { contentDescription = spoken }, color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall, maxLines = 1
            )
        }
    }
    val shape = RoundedCornerShape(10.dp)
    if (framed) Column(
        Modifier.then(if (fill) Modifier.fillMaxWidth() else Modifier)
            .clip(shape).background(Color.Black.copy(alpha = if (foreground.luminance() > 0.5f) 0.3f else 0.1f)).border(1.dp, foreground.copy(alpha = 0.16f), shape)
            .padding(horizontal = forwardInset, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        header(Modifier)
        content()
        sent(Modifier.align(Alignment.End))
    } else {
        // Stickers and round videos have no bubble to hold a card, so only the origin gets one.
        val card = Modifier.clip(shape).background(colors.surfaceContainerHigh)
        header(card.padding(horizontal = 8.dp, vertical = 5.dp))
        content()
        sent(Modifier.align(Alignment.End).then(card).padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

@Composable
internal fun ReplyHeader(reply: ReplyPreview, modifier: Modifier = Modifier, quoteLines: Int = 5) {
    val colors = MaterialTheme.colorScheme
    val quoted = reply.quote != null
    Row(
        modifier.then(
            if (quoted) Modifier.clip(RoundedCornerShape(6.dp)).background(colors.primary.copy(alpha = 0.10f)) else Modifier
        ).padding(vertical = if (quoted) 0.dp else 2.dp).drawBehind {
            val bar = 3.dp.toPx()
            val left = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - bar
            drawRoundRect(colors.primary, Offset(left, 0f), Size(bar, size.height), CornerRadius(bar / 2))
        },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            Modifier.weight(1f, fill = false).heightIn(min = 32.dp).padding(start = 10.dp, end = 5.dp)
                .padding(vertical = if (quoted) 4.dp else 0.dp),
            verticalArrangement = Arrangement.Center
        ) {
            reply.sender?.let {
                ExactTouchTarget {
                    Text(
                        it, Modifier.opensProfile(reply.author), style = MaterialTheme.typography.labelLarge, color = colors.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                reply.text, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                maxLines = if (quoted) quoteLines else 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (quoted) Text(
            stringResource(R.string.quote_symbol), Modifier.align(Alignment.Top).padding(end = 6.dp).clearAndSetSemantics {},
            color = colors.primary, style = MaterialTheme.typography.titleMedium
        )
    }
}

@Composable
internal fun BodyContent(
    body: MessageBody,
    width: Dp,
    foreground: Color,
    files: FileRepository,
    showImage: Boolean = true,
    onOpen: ((MediaImage, String?) -> Unit)? = null,
    onMenu: (() -> Unit)? = null,
    onQuickReaction: (() -> Unit)? = null,
    playbackControl: (@Composable () -> Unit)? = null,
    quoteMark: QuoteRange? = null,
    selectable: SelectableBody? = null
) {
    if (showImage) body.image?.let { media ->
        MessageImage(
            media, width, files, circle = body.kind == MessageKind.Circle,
            showPlay = (body.kind == MessageKind.Video || body.kind == MessageKind.Animation) &&
                media.viewerMessageId != null,
            onOpen = onOpen, onMenu = onMenu
        )
    }
    if (body.title.isNotBlank() && body.attachment == null) {
        val icon = body.summaryIcon ?: when (body.kind) {
            MessageKind.Document -> R.drawable.ic_document
            MessageKind.Audio -> R.drawable.ic_audio
            else -> null
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (icon != null) {
                Icon(
                    painterResource(icon), null,
                    Modifier.size(34.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape).padding(7.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            Column(Modifier.weight(1f, fill = false)) {
                Text(
                    body.title, color = foreground, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (body.detail.isNotBlank()) {
                    Text(
                        body.detail, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
    body.attachment?.let {
        FileAttachmentRow(
            it, files, foreground, onSelect = onMenu, onQuickReaction = onQuickReaction, playbackControl = playbackControl
        )
    }
    MessageTextBlocks(body.blocks, foreground, quoteMark = quoteMark, selectable = selectable)
    body.web?.let { LinkPreviewCard(it, width, foreground, files) }
}

@Composable
internal fun MessageTextBlocks(
    blocks: List<TextBlock>,
    foreground: Color,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    quoteMark: QuoteRange? = null,
    selectable: SelectableBody? = null
) {
    for ((index, block) in blocks.withIndex()) {
        val onLayout: (TextLayoutResult) -> Unit = selectable?.let { body -> { body.laidOut(index, it) } } ?: noLayout
        if (block.isCode) {
            val copy = rememberTextCopy()
            Text(
                block.text,
                Modifier.background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(6.dp))
                    .clip(RoundedCornerShape(6.dp)).clickable(onClickLabel = stringResource(R.string.message_copy)) {
                        copy(block.text.text)
                    }
                    .horizontalScroll(rememberScrollState()).padding(8.dp).selectable(selectable, index),
                onTextLayout = onLayout,
                color = foreground, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
            )
        } else {
            val accent = MaterialTheme.colorScheme.primary
            val frame = if (!block.isQuote) Modifier else Modifier.clip(RoundedCornerShape(5.dp))
                .background(accent.copy(alpha = 0.1f)).drawBehind {
                    val bar = Size(3.dp.toPx(), size.height)
                    drawRect(accent, if (layoutDirection == LayoutDirection.Ltr) Offset.Zero else Offset(size.width - bar.width, 0f), bar)
                }.padding(start = 10.dp, end = 8.dp, top = 3.dp, bottom = 3.dp)
            Text(
                block.withMediaTimestampLinks().withCopyLinks().withMessageTagLinks().withQuoteMark(quoteMark),
                frame.selectable(selectable, index), onTextLayout = onLayout,
                color = foreground, style = style
            )
        }
    }
}

@Composable
private fun MessageMeta(
    message: MessageRow, modifier: Modifier, onHistory: (List<Long>) -> Unit, channel: Boolean
) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.labelSmall
    val tint = colors.onSurfaceVariant
    FlowRow(
        modifier,
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)
    ) {
        message.signature?.let {
            Text(it, color = tint, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (message.pinned) {
            Icon(painterResource(R.drawable.ic_pin), stringResource(R.string.pinned), Modifier.size(13.dp), tint)
        }
        message.views?.let {
            Icon(painterResource(R.drawable.ic_views), message.viewsDescription, Modifier.size(14.dp), tint)
            Text(it, color = tint, style = style, maxLines = 1)
        }
        if (message.editedIds.isNotEmpty()) {
            Row(
                Modifier.clickable(onClickLabel = stringResource(R.string.archive_edit_history)) { onHistory(message.editedIds) }
                    .padding(vertical = 3.dp, horizontal = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(13.dp), tint)
                Text(stringResource(R.string.message_edited), color = tint, style = style, maxLines = 1)
            }
        }
        if (message.deleted) {
            val deletedTint = lerp(tint, colors.error, 0.75f)
            Icon(painterResource(R.drawable.ic_archive_trash), null, Modifier.size(13.dp), deletedTint)
            Text(stringResource(R.string.archive_deleted), color = deletedTint, style = style, maxLines = 1)
        }
        if (message.sendMarks and SILENT_MARK != 0) {
            Icon(painterResource(R.drawable.ic_muted), stringResource(R.string.message_sent_silently), Modifier.size(13.dp), tint)
        }
        if (message.sendMarks and SCHEDULED_MARK != 0) {
            Icon(painterResource(R.drawable.ic_clock), stringResource(R.string.message_was_scheduled), Modifier.size(13.dp), tint)
        }
        val timeStyle = if (channel) style else style.copy(fontSize = style.fontSize * 1.3f)
        Text(message.time, color = tint, style = timeStyle, maxLines = 1)
        val delivery = message.delivery
        if (delivery != null) {
            val icon = when (delivery) {
                Delivery.Sending -> R.drawable.ic_clock
                Delivery.Sent -> R.drawable.ic_tick
                Delivery.Read -> R.drawable.ic_ticks
                Delivery.Failed -> R.drawable.ic_failed
            }
            val label = when (delivery) {
                Delivery.Sending -> R.string.message_sending
                Delivery.Sent -> R.string.message_sent
                Delivery.Read -> R.string.message_read
                Delivery.Failed -> R.string.message_failed
            }
            Icon(
                painterResource(icon), stringResource(label), Modifier.size(19.5.dp),
                if (delivery == Delivery.Failed) colors.error else if (delivery == Delivery.Read) colors.primary else tint
            )
        }
    }
}
