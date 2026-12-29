package dev.tgclient.messages

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import dev.tgclient.media.PlaybackKind
import dev.tgclient.media.PlaybackKey
import dev.tgclient.settings.LocalReduceMotion
import dev.tgclient.ui.ReadingScale
import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.chats.ChatListState
import dev.tgclient.chats.ChatRow
import dev.tgclient.files.FileRepository
import dev.tgclient.media.FeedPlayback
import dev.tgclient.media.LocalFeedPlayback
import dev.tgclient.media.MediaPlaybackController
import androidx.compose.ui.layout.layoutBounds
import dev.tgclient.stickers.StickerViewport
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val pagingThreshold = 20
private const val BAR_SETTLE_MS = 1500L

private data class Viewport(
    val keys: List<Long>,
    val prefetchKeys: List<Long>,
    val atLatest: Boolean,
    val nearOlder: Boolean,
    val nearNewer: Boolean,
    val newestId: Long?,
    val oldestId: Long?
)

internal fun channelPrefetchRange(rowCount: Int, first: Int, last: Int): IntRange {
    if (rowCount == 0 || first !in 0 until rowCount || last < first) return IntRange.EMPTY
    val margin = 2
    val end = last.coerceAtMost(rowCount - 1)
    return (first - margin).coerceAtLeast(0)..end + minOf(margin, rowCount - 1 - end)
}

@Composable
internal fun MessageList(
    session: MessageSession,
    feed: MessageFeedState,
    files: FileRepository,
    playback: MediaPlaybackController,
    foreground: Boolean,
    animateStickers: Boolean,
    onStickerSet: (MessageRow) -> Unit,
    channelPullEnabled: Boolean,
    selection: MessageSelection,
    onSelect: (MessageRow) -> Unit,
    onWho: (ReactionChip) -> Unit,
    onMedia: (MediaTap) -> Unit,
    onOpenMessage: (MessageRef) -> Unit,
    chatLists: StateFlow<ChatListState>,
    onNextChannel: (ChatRow) -> Unit,
    onPollVotes: (PollVotesTarget) -> Unit,
    onAddPollOption: (Long) -> Unit,
    spokenActions: SpokenMessageActions?,
    onOpenThread: (Long, String) -> Unit,
    swipeReply: ((MessageRow) -> Unit)?,
    recordingVideo: Boolean
) {
    val reduceMotion = LocalReduceMotion.current
    val motionReduced by rememberUpdatedState(reduceMotion)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = feed.scrollTarget?.index ?: 0)
    val atEntranceDestination = remember(list) {
        { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 }
    }
    val latestFeed by rememberUpdatedState(feed)
    val openThread by rememberUpdatedState(onOpenThread)
    val openThreadMessage: (Long) -> Unit = remember(session) { { id -> openThread(id, latestFeed.title) } }
    var appliedScroll by remember(session) { mutableIntStateOf(-1) }
    val endThreshold = with(LocalDensity.current) { 24.dp.roundToPx() }
    val atLatest by remember(list, endThreshold) {
        derivedStateOf {
            list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset <= endThreshold
        }
    }
    LaunchedEffect(session, recordingVideo) {
        if (recordingVideo && (!atLatest || latestFeed.hasNewer)) session.latest()
    }

    // Only once the finger is up: a gesture handler that leaves the tree cancels the drag that is going on inside it.
    val offerChannelPull = feed.channel && foreground && channelPullEnabled && !feed.hasNewer &&
        !selection.active && !selection.text.settled
    val canPull by rememberUpdatedState(offerChannelPull)
    val openChannel by rememberUpdatedState(onNextChannel)
    val pullThreshold = with(LocalDensity.current) { 192.dp.toPx() }
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    val pullScope = rememberCoroutineScope()
    val channelPull = remember(session, list, pullThreshold, pullScope, chatLists) {
        NextChannelPull(
            pullThreshold, pullScope, chatLists, session.chatId,
            canPull = { canPull },
            atEnd = { !list.canScrollBackward },
            reduceMotion = { motionReduced },
            tick = { haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) },
            open = { openChannel(it) },
            log = { Log.d("NextChannel", it) }
        )
    }
    LaunchedEffect(offerChannelPull) {
        if (!offerChannelPull) channelPull.cancel()
    }

    val highlight = remember(session) { Animatable(0f) }
    var highlightRequest by remember(session) { mutableStateOf<ScrollTarget?>(null) }
    var highlightedMessage by remember(session) { mutableStateOf<Long?>(null) }
    val flashColor = MaterialTheme.colorScheme.primary
    val target = feed.scrollTarget
    LaunchedEffect(session, target?.request) {
        if (target == null) return@LaunchedEffect
        channelPull.cancel()
        val index = latestFeed.scrollTarget?.takeIf { it.request == target.request }?.index
            ?: return@LaunchedEffect
        val key = latestFeed.rows.getOrNull(index)?.id
        try {
            if (key != null) {
                list.scrollToItem(index)
                val layout = list.layoutInfo
                val item = layout.visibleItemsInfo.firstOrNull { it.key == key }
                if (item != null) when (target.align) {
                    ScrollAlign.Latest -> Unit
                    ScrollAlign.Center -> {
                        val first = layout.visibleItemsInfo.first()
                        val last = layout.visibleItemsInfo.last()
                        list.scrollBy(messageCenterScrollDelta(
                            item.offset, item.size, layout.viewportStartOffset, layout.viewportEndOffset,
                            firstOffset = first.offset.takeIf { first.index == 0 },
                            lastEnd = (last.offset + last.size).takeIf { last.index == layout.totalItemsCount - 1 },
                            beforePadding = layout.beforeContentPadding,
                            afterPadding = layout.afterContentPadding
                        ))
                    }
                    ScrollAlign.Top -> list.scrollItemToTop(key)
                }
            }
        } finally {
            // Also after a touch interrupts the scroll: reading marks and the hidden first frame wait for this.
            appliedScroll = target.request
        }
        if (target.highlightId != null) {
            highlightRequest = target
            session.finishJump(target.request)
        }
        if (target.align == ScrollAlign.Top && key != null) list.keepItemAtTop(key)
    }
    LaunchedEffect(highlightRequest, reduceMotion) {
        val id = highlightRequest?.highlightId ?: return@LaunchedEffect
        highlight.snapTo(1f)
        highlightedMessage = id
        // A marked quote takes longer to find and read than a flashing row.
        delay(if (highlightRequest?.quote == null) 1500 else 3000)
        if (!reduceMotion) highlight.animateTo(0f, tween(1500))
        highlightedMessage = null
        highlightRequest = null
    }

    LaunchedEffect(session, playback, list) {
        var last = playback.controls.value.item?.key
        playback.controls.map { it.item?.key to it.continued }.distinctUntilChanged().collect { (key, continued) ->
            val finished = last
            last = key
            if (key == null || finished == null || !continued || key.chatId != session.chatId || list.isScrollInProgress) return@collect
            list.followPlayback(latestFeed.rows, finished, key, motionReduced)
        }
    }

    LaunchedEffect(session, list, foreground, endThreshold) {
        if (!foreground) return@LaunchedEffect
        var firstViewport = true
        try {
            snapshotFlow {
                val state = latestFeed
                val layout = list.layoutInfo
                val pendingScroll = state.scrollTarget?.let { appliedScroll != it.request } == true
                if (pendingScroll || layout.visibleItemsInfo.isEmpty()) {
                    return@snapshotFlow null
                }
                val first = layout.visibleItemsInfo.minOf { it.index }
                val last = layout.visibleItemsInfo.maxOf { it.index }
                val keys = layout.visibleItemsInfo.mapNotNull { it.key as? Long }
                Viewport(
                    keys = keys,
                    prefetchKeys = if (state.channel) {
                        val range = channelPrefetchRange(state.rows.size, first, last)
                        if (!range.isEmpty() && state.rows[first].id in keys) range.map { state.rows[it].id } else keys
                    } else keys,
                    atLatest = atLatest && !state.hasNewer,
                    nearOlder = state.hasOlder && layout.totalItemsCount - 1 - last <= pagingThreshold,
                    nearNewer = state.hasNewer && first <= pagingThreshold,
                    newestId = state.rows.firstOrNull()?.id,
                    oldestId = state.rows.lastOrNull()?.id
                )
            }.collectLatest { viewport ->
                if (viewport == null) {
                    session.visible(emptyList())
                    return@collectLatest
                }
                session.setAtLatest(viewport.atLatest)
                if (viewport.nearNewer || viewport.nearOlder) session.page(viewport.nearOlder, viewport.nearNewer)
                delay(40)
                session.visible(viewport.keys)
                if (firstViewport) {
                    withFrameNanos { }
                    firstViewport = false
                }
                session.prefetchMedia(viewport.prefetchKeys)
            }
        } finally {
            session.visible(emptyList())
        }
    }

    val playbackQueue = remember(session) { { session.feed.value.playbackQueue } }
    var historyIds by remember(session) { mutableStateOf<List<Long>?>(null) }
    val showHistory: (List<Long>) -> Unit = remember(session) { { historyIds = it } }
    val channelAd by session.ad.collectAsStateWithLifecycle()
    val adReport by session.adReport.collectAsStateWithLifecycle()
    adReport?.let { AdReportDialog(it, session) }
    val shownAd = channelAd.takeIf { feed.channel && !feed.hasNewer && session.threadTopic == null }
    historyIds?.let {
        EditHistorySheet(session, it, files, playback, { historyIds = null }, onMedia)
    }

    val stickerViewport = remember(list) { StickerViewport() }
    val stickerPlayback = animateStickers && historyIds == null
    val feedPlayback = remember(stickerViewport, stickerPlayback) { FeedPlayback(stickerViewport, stickerPlayback) }

    val openReply by rememberUpdatedState(onOpenMessage)
    val jump: (MessageRef) -> Unit = remember(session) {
        { ref -> if (ref.chatId == session.chatId) session.jump(ref.id, ref.quote) else openReply(ref) }
    }
    val quoteMark = highlightRequest?.let { request ->
        request.quote?.let { quote -> highlightedMessage?.let { QuoteHighlight(it, quote) } }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().then(
            if (feed.channel) Modifier.clipToBounds() else Modifier
        ).then(
            if (offerChannelPull) Modifier.trackChannelPull(channelPull).nestedScroll(channelPull) else Modifier
        ).then(
            if (selection.text.settled) Modifier.endsTextSelection(selection.text) else Modifier
        )
    ) {
        val availableWidth = maxWidth - 20.dp
        val viewportHeight = constraints.maxHeight.toFloat()
        val pulledFeed = if (feed.channel) Modifier.graphicsLayer {
            translationY = -channelPull.revealOffset.coerceAtMost(viewportHeight)
            clip = true
        } else Modifier
        // An item's height is known only after a layout, so the frame before the first unread message is in place stays hidden.
        val placing = Modifier.graphicsLayer {
            alpha = if (appliedScroll == -1 && latestFeed.scrollTarget?.align == ScrollAlign.Top) 0f else 1f
        }
        if (feed.rows.isEmpty()) {
            Text(
                stringResource(R.string.message_empty), Modifier.align(Alignment.Center).then(pulledFeed),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        ReadingScale { CompositionLocalProvider(LocalQuoteHighlight provides quoteMark, LocalFeedPlayback provides feedPlayback) {
            LazyColumn(
                state = list,
                reverseLayout = true,
                verticalArrangement = if (session.threadTopic == null) Arrangement.Bottom else Arrangement.Top,
                modifier = Modifier.fillMaxSize().testTag("message_feed").then(pulledFeed).then(placing)
                    .layoutBounds(stickerViewport.bounds),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                items(feed.rows, key = { it.id }, contentType = { it.kind }) { row ->
                    val content = @Composable {
                        MessageItemRow(
                            row, files, playback, playbackQueue, availableWidth, session, selection, onSelect, onWho,
                            onJump = jump, onPollVotes = onPollVotes, onAddPollOption = onAddPollOption,
                            onHistory = showHistory, onMedia = onMedia,
                            animateEntrance = foreground && !reduceMotion, playSticker = stickerPlayback,
                            stickerViewport = stickerViewport, onStickerSet = onStickerSet,
                            spokenActions = spokenActions,
                            incomingRead = spokenActions != null && row.messageIds.first() <= feed.lastReadInbox,
                            atEntranceDestination = atEntranceDestination,
                            onOpenThread = openThreadMessage,
                            modifier = Modifier.swipeToReply(row, swipeReply).drawBehind {
                                if (highlightedMessage in row.messageIds) {
                                    drawRect(flashColor.copy(alpha = 0.25f * highlight.value))
                                }
                            }.padding(horizontal = 10.dp)
                        )
                    }
                    // In channels the newest post always sits in this column, so the ad's arrival
                    // does not recreate it.
                    if (feed.channel && session.threadTopic == null && row.id == feed.rows.first().id) Column {
                        content()
                        shownAd?.let {
                            ChannelAdCard(
                                it, session, files, availableWidth, foreground, Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    } else content()
                }
            }
        } }
        NextChannelHint(
            channelPull, files,
            Modifier.align(Alignment.BottomCenter).graphicsLayer {
                // The footer starts just beyond the viewport and follows the translated feed's bottom edge.
                translationY = size.height - channelPull.revealOffset.coerceAtMost(viewportHeight)
            }.padding(horizontal = 10.dp, vertical = 6.dp)
        )
        Column(
            Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (feed.unreadReactions > 0) {
                JumpToUnreadReaction(
                    feed.unreadReactions,
                    onClick = { session.jumps.toReaction() },
                    onMarkRead = { session.jumps.markReactionsRead() }
                )
            }
            if (feed.unreadMentions > 0) {
                JumpToUnreadMention(
                    feed.unreadMentions,
                    onClick = { session.jumps.toMention() },
                    onMarkRead = { session.jumps.markMentionsRead() }
                )
            }
            if (feed.hasNewer || !atLatest) {
                JumpToLatest(feed.unread, onClick = { session.latest() }, modifier = Modifier)
            }
        }
    }
}

/**
 * Moves to the message that began to play by itself after [finished]. Whoever has scrolled away from what was playing is
 * reading something else and stays there.
 */
private suspend fun LazyListState.followPlayback(
    rows: List<MessageRow>, finished: PlaybackKey, next: PlaybackKey, reduceMotion: Boolean
) {
    val index = rows.indexOfFirst { next.messageId in it.messageIds }
    val from = rows.firstOrNull { finished.messageId in it.messageIds }?.id
    val layout = layoutInfo
    val previous = layout.visibleItemsInfo.firstOrNull { it.key == from }
    if (index < 0 || previous == null) return
    val shown = layout.visibleItemsInfo.firstOrNull { it.index == index }
    if (next.kind != PlaybackKind.VideoNote && shown != null && shown.offset >= layout.viewportStartOffset &&
        shown.offset + shown.size <= layout.viewportEndOffset) return
    // A row outside the screen has no height yet. The next one is usually like the previous one.
    val viewport = layout.viewportEndOffset - layout.viewportStartOffset
    val gap = (viewport - (shown ?: previous).size) / 2 - layout.beforeContentPadding
    try {
        if (reduceMotion) scrollToItem(index, -gap) else animateScrollToItem(index, -gap)
    } catch (_: CancellationException) {
        // A finger took over the scroll. Leaving the chat cancels the caller itself.
        currentCoroutineContext().ensureActive()
    }
}

private suspend fun LazyListState.scrollItemToTop(key: Any) {
    val layout = layoutInfo
    val item = layout.visibleItemsInfo.firstOrNull { it.key == key } ?: return
    scrollBy(messageTopScrollDelta(item.offset, item.size, layout.viewportEndOffset, layout.afterContentPadding))
}

/** The bar below the list can appear after the scroll. The list keeps its bottom edge then, which pushes the top out of view. */
private suspend fun LazyListState.keepItemAtTop(key: Any) {
    withTimeoutOrNull(BAR_SETTLE_MS) {
        val follower = launch {
            snapshotFlow { layoutInfo.viewportSize.height }.collect { scrollItemToTop(key) }
        }
        interactionSource.interactions.first { it is DragInteraction.Start }
        follower.cancel()
    }
}

/** The list is laid out from the bottom, so an item's first line is at the end of its extent. The list clamps the rest. */
internal fun messageTopScrollDelta(offset: Int, size: Int, viewportEnd: Int, afterPadding: Int = 0): Float =
    (offset + size - (viewportEnd - afterPadding)).toFloat()

internal fun messageCenterScrollDelta(
    offset: Int,
    size: Int,
    viewportStart: Int,
    viewportEnd: Int,
    firstOffset: Int? = null,
    lastEnd: Int? = null,
    beforePadding: Int = 0,
    afterPadding: Int = 0
): Float {
    val ideal = offset + size / 2f - (viewportStart + viewportEnd) / 2f
    val backward = firstOffset?.let { (it - viewportStart - beforePadding).coerceAtMost(0).toFloat() }
    val forward = lastEnd?.let { (it + afterPadding - viewportEnd).coerceAtLeast(0).toFloat() }
    return ideal.coerceIn(backward ?: Float.NEGATIVE_INFINITY, forward ?: Float.POSITIVE_INFINITY)
}
