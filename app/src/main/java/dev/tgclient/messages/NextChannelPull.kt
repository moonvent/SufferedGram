package dev.tgclient.messages

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.ChatListId
import dev.tgclient.chats.ChatListState
import dev.tgclient.chats.ChatRow
import dev.tgclient.chats.nextUnreadChannel
import dev.tgclient.files.FileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface NextChannelTarget {
    data class Ready(val chat: ChatRow) : NextChannelTarget
    enum class Unavailable : NextChannelTarget { Loading, Empty, Failed, FolderChanged }
}

internal class NextChannelPull(
    private val threshold: Float,
    private val scope: CoroutineScope,
    private val chatLists: StateFlow<ChatListState>,
    private val chatId: Long,
    private val canPull: () -> Boolean,
    private val atEnd: () -> Boolean,
    private val reduceMotion: () -> Boolean = { false },
    private val tick: () -> Unit,
    private val open: (ChatRow) -> Unit,
    private val log: (String) -> Unit
) : NestedScrollConnection {
    var visible by mutableStateOf(false)
        private set
    var target by mutableStateOf<NextChannelTarget>(NextChannelTarget.Unavailable.Empty)
        private set
    private var distance by mutableFloatStateOf(0f)
    // Keep the returning footer visible while a new gesture counts from zero.
    private var returningDistance by mutableFloatStateOf(0f)
    private var folder: ChatListId? = null
    private var touching = false
    private var attempted = false
    private var ticked = false
    private var stopFling = false
    private var watchJob: Job? = null
    private var pendingOpen: Job? = null
    private var returnJob: Job? = null
    val progress get() = (if (distance > 0f) distance else returningDistance) / threshold
    val revealOffset: Float
        get() {
            val fraction = maxOf(distance, returningDistance) / threshold
            // Increase resistance toward the threshold, where the feed has moved half the drag distance.
            return threshold * fraction * (0.75f - 0.25f * fraction)
        }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (!touching || distance == 0f || source != NestedScrollSource.UserInput || !canPull()) return Offset.Zero
        if (available.y < 0f) {
            extend(-available.y)
            return Offset(0f, available.y)
        }
        val consumed = minOf(distance, available.y)
        distance -= consumed
        if (distance == 0f) {
            watchJob?.cancel()
            folder = null
            hideHintIfClosed()
        }
        return Offset(0f, consumed)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (!touching || source != NestedScrollSource.UserInput || available.y >= 0f || !canPull() || !atEnd()) {
            return Offset.Zero
        }
        if (folder == null) {
            val state = chatLists.value
            val selected = state.selected
            folder = selected
            attempted = true
            target = resolve(state, selected)
            visible = true
            watchJob = scope.launch {
                chatLists.collect {
                    target = resolve(it, selected)
                    tickIfArmed()
                }
            }
        }
        extend(-available.y)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        val suppress = stopFling || distance > 0f
        stopFling = false
        return if (suppress) Velocity(0f, available.y) else Velocity.Zero
    }

    fun begin() {
        pendingOpen?.cancel()
        touching = true
        attempted = false
        stopFling = false
    }

    fun release() {
        if (!touching) return
        val selected = folder
        val fullPull = distance >= threshold
        val eligible = canPull()
        val destination = selected?.let { resolve(chatLists.value, it) }
        if (destination != null) target = destination
        finishGesture()
        if (selected == null) {
            if (attempted) log("Pull closed before release")
            return
        }
        when {
            !eligible -> log("Feed unavailable")
            !fullPull -> log("Below threshold")
            destination is NextChannelTarget.Ready -> open(destination.chat)
            destination == NextChannelTarget.Unavailable.Loading -> {
                log("Waiting for folder")
                pendingOpen = scope.launch {
                    // A release can arrive while TDLib is still loading this folder.
                    val resolved = withTimeoutOrNull(2_000) {
                        chatLists.map { resolve(it, selected) }.first { it != NextChannelTarget.Unavailable.Loading }
                    }
                    if (resolved is NextChannelTarget.Ready && canPull()) open(resolved.chat)
                    else log("Deferred release: ${resolved?.reason() ?: "Folder load timed out"}")
                }
            }
            destination != null -> log(destination.reason())
        }
    }

    fun cancel() {
        pendingOpen?.cancel()
        if (!touching) return
        if (folder != null) log("Gesture cancelled")
        finishGesture()
    }

    private fun resolve(state: ChatListState, selected: ChatListId): NextChannelTarget {
        if (state.selected != selected) return NextChannelTarget.Unavailable.FolderChanged
        val page = state.page
        val next = page.rows.nextUnreadChannel(chatId)
        return when {
            next != null -> NextChannelTarget.Ready(next)
            page.error != null -> NextChannelTarget.Unavailable.Failed
            page.loading -> NextChannelTarget.Unavailable.Loading
            else -> NextChannelTarget.Unavailable.Empty
        }
    }

    private fun NextChannelTarget.reason(): String = when (this) {
        is NextChannelTarget.Ready -> "Feed unavailable"
        NextChannelTarget.Unavailable.Loading -> "Waiting for folder"
        NextChannelTarget.Unavailable.Empty -> "No more unread channels"
        NextChannelTarget.Unavailable.Failed -> "Folder load failed"
        NextChannelTarget.Unavailable.FolderChanged -> "Folder changed"
    }

    private fun extend(delta: Float) {
        distance = (distance + delta).coerceAtMost(threshold)
        tickIfArmed()
    }

    private fun tickIfArmed() {
        if (distance >= threshold && target is NextChannelTarget.Ready && !ticked && canPull()) {
            ticked = true
            tick()
        }
    }

    private fun finishGesture() {
        touching = false
        ticked = false
        watchJob?.cancel()
        folder = null
        if (distance == 0f) return
        stopFling = true
        returnJob?.cancel()
        returningDistance = maxOf(distance, returningDistance)
        distance = 0f
        if (reduceMotion()) {
            returningDistance = 0f
            hideHintIfClosed()
            return
        }
        returnJob = scope.launch {
            animate(returningDistance, 0f, animationSpec = spring(visibilityThreshold = 0.5f)) { value, _ ->
                returningDistance = value
            }
            hideHintIfClosed()
        }
    }

    private fun hideHintIfClosed() {
        if (distance == 0f && returningDistance == 0f) visible = false
    }
}

internal fun Modifier.trackChannelPull(pull: NextChannelPull): Modifier = pointerInput(pull) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.type != PointerType.Touch) return@awaitEachGesture
        pull.begin()
        var released = false
        try {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull() ?: break
                if (change.id != down.id) break
                if (change.changedToUpIgnoreConsumed()) {
                    released = true
                    pull.release()
                    break
                }
            }
        } finally {
            if (!released) pull.cancel()
        }
    }
}

@Composable
internal fun NextChannelHint(pull: NextChannelPull, files: FileRepository, modifier: Modifier) {
    if (!pull.visible) return
    val target = pull.target
    val chat = (target as? NextChannelTarget.Ready)?.chat
    val accent = MaterialTheme.colorScheme.primary
    Surface(modifier, shape = MaterialTheme.shapes.large, tonalElevation = 6.dp, shadowElevation = 2.dp) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            if (chat != null) Avatar(chat.avatar, files, 32.dp)
            Text(
                when (target) {
                    is NextChannelTarget.Ready -> stringResource(R.string.next_unread_channel, target.chat.title)
                    NextChannelTarget.Unavailable.Loading -> stringResource(R.string.next_channel_loading)
                    NextChannelTarget.Unavailable.Empty -> stringResource(R.string.no_unread_channels)
                    NextChannelTarget.Unavailable.Failed -> stringResource(R.string.next_channel_load_error)
                    NextChannelTarget.Unavailable.FolderChanged -> stringResource(R.string.next_channel_folder_changed)
                },
                Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            if (chat != null) Canvas(Modifier.size(22.dp)) {
                val stroke = 2.5.dp.toPx()
                val inset = stroke / 2
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(accent.copy(alpha = 0.18f), -90f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
                drawArc(accent, -90f, pull.progress * 360f, false, Offset(inset, inset), arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
    }
}
