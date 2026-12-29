package dev.tgclient.messages

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.magnifier
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.settings.SettingsPreferences
import dev.tgclient.settings.selectionSideDrag
import dev.tgclient.td.TdException
import kotlin.math.roundToInt
import org.drinkless.tdlib.TdApi

/** Makes a block of a message's text selectable. Sits next to the text, inside its padding and scrolling. */
@Composable
internal fun Modifier.selectable(body: SelectableBody?, block: Int): Modifier {
    if (body == null) return this
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    val tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    val modifier = onPlaced { body.placed(block, it) }.pointerInput(body, block) {
        detectLongPressOnText(body, block) { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
    }
    return if (body.selection.body !== body) modifier
    else modifier.drawBehind { body.highlight(block)?.let { drawPath(it, tint) } }
}

/**
 * Watches the finger without taking anything from links, scrolling or the bubble, until it has rested long enough. From then on
 * every movement belongs to the selection.
 */
private suspend fun PointerInputScope.detectLongPressOnText(body: SelectableBody, block: Int, onStart: () -> Unit) =
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val selection = body.selection
        selection.touching = true
        try {
            if (!restsUntilLongPress(down)) return@awaitEachGesture
            onStart()
            selection.begin(body, body.offsetIn(block, down.position))
            var moved = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                event.changes.forEach(PointerInputChange::consume)
                if (!change.pressed) break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                if (moved) selection.extend(body.toWindow(block, change.position))
            }
        } finally {
            selection.touching = false
            selection.settle()
        }
    }

private suspend fun AwaitPointerEventScope.restsUntilLongPress(down: PointerInputChange): Boolean =
    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        while (true) {
            // The last pass shows whether scrolling has taken the movement.
            val event = awaitPointerEvent(PointerEventPass.Final)
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change == null || !change.pressed || event.changes.size > 1) break
            if (change.changedToDownIgnoreConsumed()) continue
            if (change.isConsumed || (change.position - down.position).getDistance() >= viewConfiguration.touchSlop) break
        }
    } == null

/** While words are selected, a tap anywhere in the list only ends the selection. */
internal fun Modifier.endsTextSelection(selection: TextSelection): Modifier = pointerInput(selection) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        while (true) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
            if (selection.handleHeld || (change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis
            ) break
            if (!change.pressed) {
                change.consume()
                selection.clear()
                break
            }
        }
    }
}

private val handleTouch = 44.dp
private val handleSize = 20.dp

/** The two handles and the magnifier, over the whole row: they reach out of the bubble. */
@Composable
internal fun TextSelectionHandles(selection: TextSelection, modifier: Modifier) {
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Box(
        modifier.onPlaced { place[0] = it }.magnifier(
            sourceCenter = {
                selection.magnified?.let { point -> place[0]?.takeIf { it.isAttached }?.windowToLocal(point) } ?: Offset.Unspecified
            }
        )
    ) {
        if (selection.settled) {
            SelectionHandle(selection, first = true, place)
            SelectionHandle(selection, first = false, place)
        }
    }
}

@Composable
private fun SelectionHandle(selection: TextSelection, first: Boolean, row: Array<LayoutCoordinates?>) {
    val color = MaterialTheme.colorScheme.primary
    val own = remember { arrayOfNulls<LayoutCoordinates>(1) }
    fun opening() = selection.handle(first) == selection.start
    fun point() = selection.body?.handlePoint(selection.handle(first), opening())
    Box(
        Modifier.offset {
            val at = point()?.let { point -> row[0]?.takeIf { it.isAttached }?.windowToLocal(point) }
            if (at == null) IntOffset(-10_000, 0)
            else IntOffset((at.x - if (opening()) handleTouch.toPx() else 0f).roundToInt(), at.y.roundToInt())
        }.size(handleTouch).testTag("text_selection_handle").onPlaced { own[0] = it }.pointerInput(selection, first) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                selection.handleHeld = true
                try {
                    val finger = own[0]?.localToWindow(down.position) ?: return@awaitEachGesture
                    // Aim at the line above the handle, not at the finger below it.
                    val grip = (point() ?: return@awaitEachGesture) - finger - Offset(0f, handleSize.toPx() / 3)
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) break
                        val now = own[0]?.takeIf { it.isAttached }?.localToWindow(change.position) ?: break
                        selection.moveHandle(first, now + grip)
                    }
                } finally {
                    selection.handleHeld = false
                    selection.magnified = null
                }
            }
        }.drawBehind {
            val side = handleSize.toPx()
            val left = if (opening()) size.width - side else 0f
            val round = CornerRadius(side / 2)
            drawPath(Path().apply {
                addRoundRect(RoundRect(
                    Rect(Offset(left, 0f), Size(side, side)),
                    topLeft = if (opening()) round else CornerRadius.Zero, topRight = if (opening()) CornerRadius.Zero else round,
                    bottomRight = round, bottomLeft = round
                ))
            }, color)
        }
    )
}

/** What can be done with the selected words, in place of the composer. */
@Composable
internal fun TextSelectionPanel(
    settings: SettingsPreferences,
    selection: TextSelection,
    rows: List<MessageRow>,
    session: MessageSession,
    canCompose: Boolean,
    onQuote: (Long, TdApi.InputTextQuote) -> Unit,
    onSelectMessage: (MessageRow) -> Unit
) {
    val text = selection.text ?: return
    val row = selection.row?.let { selected -> rows.firstOrNull { it.id == selected.id } }
    LaunchedEffect(row == null) { if (row == null) selection.clear() }
    if (row == null) return
    val copy = rememberTextCopy()
    val part = text.source(selection.start, selection.end)
    val canAnswer = canCompose && row.actionable && !row.deleted
    var source by remember(session, row.id) { mutableStateOf<QuoteSource?>(null) }
    LaunchedEffect(session, part?.messageId, canAnswer) {
        source = null
        val id = part?.messageId ?: return@LaunchedEffect
        if (!canAnswer) return@LaunchedEffect
        try {
            if (session.messageActions(id).canReply) source = session.draft.quoteSource(listOf(id))
        } catch (_: TdException) {
            // Without an answer about the rights only copying is offered.
        }
    }
    val quote = source?.let { from -> part?.let { textQuote(from.text, it.start, it.end) } }
    val limit = source?.maxLength ?: Int.MAX_VALUE
    val tooLong = quote != null && quote.text.text.length > limit
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().selectionSideDrag(settings).windowInsetsPadding(WindowInsets.navigationBars)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = selection::clear) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.message_selection_close))
                }
                Text(
                    if (tooLong) stringResource(R.string.quote_too_long, limit) else stringResource(R.string.text_selection_title),
                    Modifier.weight(1f), color = if (tooLong) colors.error else Color.Unspecified,
                    style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            val side by settings.selectionPanelSide.collectAsStateWithLifecycle()
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, panelAlignment(side))
            ) {
                if (canAnswer) SelectionAction(R.string.message_quote, enabled = quote != null && !tooLong) {
                    val from = source
                    if (quote != null && from != null) {
                        selection.clear()
                        onQuote(from.messageId, quote)
                    }
                }
                SelectionAction(R.string.message_copy) {
                    copy(text.copy(selection.start, selection.end))
                    selection.clear()
                }
                SelectionAction(R.string.quote_select_all, enabled = !selection.all, onClick = selection::selectAll)
                SelectionAction(R.string.message_select) { onSelectMessage(row) }
            }
        }
    }
}
