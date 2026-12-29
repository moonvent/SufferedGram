package dev.tgclient.messages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.collections.immutable.ImmutableList

/** The blocks of a message as one text, with a line break between every two of them. */
internal class SelectableText(val blocks: List<TextBlock>) {
    private val starts = IntArray(blocks.size).also {
        for (i in 1 until blocks.size) it[i] = it[i - 1] + blocks[i - 1].text.length + 1
    }
    val length = if (blocks.isEmpty()) 0 else starts.last() + blocks.last().text.length

    fun start(block: Int) = starts[block]

    fun blockAt(offset: Int): Int = starts.indexOfLast { it <= offset }.coerceAtLeast(0)

    fun sameAs(other: SelectableText) = blocks.size == other.blocks.size &&
        blocks.indices.all { blocks[it].text.text == other.blocks[it].text.text }

    fun copy(start: Int, end: Int): String = blocks.indices.mapNotNull { i ->
        val from = (start - starts[i]).coerceAtLeast(0)
        val to = (end - starts[i]).coerceAtMost(blocks[i].text.length)
        if (from < to) blocks[i].copyText(from, to) else null
    }.joinToString("\n")

    /** The same part in the text as it was sent, or null when it spans the captions of several messages. */
    fun source(start: Int, end: Int): SourcePart? {
        if (start >= end) return null
        val first = blockAt(start)
        val last = blockAt(end)
        val id = blocks[first].messageId ?: return null
        if (blocks[last].messageId != id) return null
        return SourcePart(
            id, blocks[first].sourceOffset((start - starts[first]).coerceAtMost(blocks[first].text.length)),
            blocks[last].sourceOffset((end - starts[last]).coerceAtMost(blocks[last].text.length))
        )
    }
}

internal data class SourcePart(val messageId: Long, val start: Int, val end: Int)

/** Selected words of one message: started with a long press, changed with two handles. */
@Stable
internal class TextSelection {
    /** The message as it was when the selection began. */
    var row by mutableStateOf<MessageRow?>(null)
        private set
    private var part = 0
    var text by mutableStateOf<SelectableText?>(null)
        private set

    /** The message on the screen. Null while it is scrolled out of view. */
    var body by mutableStateOf<SelectableBody?>(null)
        private set

    /** The two ends; dragging can turn them around. */
    private var anchor by mutableIntStateOf(0)
    private var focus by mutableIntStateOf(0)
    private var firstWord = TextSpan(0, 0)

    /** The finger that made the long press is up. Until then the composer stays, so that the text does not move under the finger. */
    var settled by mutableStateOf(false)
        private set

    /** Where the magnifier looks, in the window. */
    var magnified by mutableStateOf<Offset?>(null)

    /** A finger is on text that a long press would select, so the bubble leaves the long press to it. */
    var touching = false
    var handleHeld = false

    val active get() = row != null
    val start get() = minOf(anchor, focus)
    val end get() = maxOf(anchor, focus)
    val all get() = start == 0 && end == text?.length

    fun isIn(rowId: Long, part: Int) = row?.id == rowId && this.part == part

    fun begin(body: SelectableBody, offset: Int) {
        firstWord = body.wordAt(offset)
        anchor = firstWord.start
        focus = firstWord.end
        part = body.part
        text = body.text
        this.body = body
        settled = false
        row = body.row
    }

    /** The first finger moves on: the selection grows by whole words. */
    fun extend(window: Offset) {
        val body = body ?: return
        val offset = body.offsetAt(window) ?: return
        val word = body.wordAt(offset)
        if (offset >= firstWord.start) {
            anchor = firstWord.start
            focus = maxOf(firstWord.end, word.end)
        } else {
            anchor = firstWord.end
            focus = word.start
        }
        magnified = body.lineCentre(offset, window)
    }

    fun settle() {
        magnified = null
        if (active) settled = true
    }

    fun handle(first: Boolean) = if (first) anchor else focus

    fun moveHandle(first: Boolean, window: Offset) {
        val body = body ?: return
        val offset = body.offsetAt(window) ?: return
        magnified = body.lineCentre(offset, window)
        when {
            offset == handle(!first) -> Unit
            first -> anchor = offset
            else -> focus = offset
        }
    }

    fun selectAll() {
        anchor = 0
        focus = text?.length ?: 0
    }

    /** The message was laid out anew, or came back into view. After an edit the old offsets mean nothing. */
    fun attach(body: SelectableBody) {
        if (this.body === body) return
        if (text?.sameAs(body.text) == true) this.body = body else clear()
    }

    fun clear() {
        if (row == null) return
        row = null
        text = null
        body = null
        settled = false
        magnified = null
    }
}

/** The text of a message on the screen: knows where its characters are. */
@Stable
internal class SelectableBody(
    val selection: TextSelection, val row: MessageRow, val part: Int, val text: SelectableText
) {
    private val places = arrayOfNulls<LayoutCoordinates>(text.blocks.size)
    private val layouts = arrayOfNulls<TextLayoutResult>(text.blocks.size)
    private var changes by mutableIntStateOf(0)

    fun placed(block: Int, coordinates: LayoutCoordinates) {
        places[block] = coordinates
        if (selection.body === this) changes++
    }

    fun laidOut(block: Int, layout: TextLayoutResult) {
        layouts[block] = layout
        if (selection.body === this) changes++
    }

    fun offsetIn(block: Int, position: Offset): Int = text.start(block) + (layouts[block]?.getOffsetForPosition(position) ?: 0)

    fun toWindow(block: Int, position: Offset): Offset = places[block]?.takeIf { it.isAttached }?.localToWindow(position) ?: position

    /** The character nearest to a point of the window. */
    fun offsetAt(window: Offset): Int? {
        var best: Int? = null
        var distance = Float.MAX_VALUE
        for (block in places.indices) {
            val place = places[block]?.takeIf { it.isAttached } ?: continue
            val local = place.windowToLocal(window)
            val away = maxOf(-local.y, local.y - place.size.height, 0f)
            if (away < distance) {
                distance = away
                best = offsetIn(block, local)
            }
        }
        return best
    }

    fun wordAt(offset: Int): TextSpan {
        val block = text.blockAt(offset)
        val start = text.start(block)
        val content = text.blocks[block].text
        val layout = layouts[block]
        if (layout == null || content.isEmpty()) return TextSpan(offset, offset)
        // Behind the last character there is no word to find.
        val word = layout.getWordBoundary((offset - start).coerceIn(0, content.length - 1))
        return if (word.collapsed) TextSpan(start, start + content.length) else TextSpan(start + word.start, start + word.end)
    }

    /** The point under a character where a handle hangs, in the window; [opening] for the handle before the selection. */
    fun handlePoint(offset: Int, opening: Boolean): Offset? {
        changes // Read, so that the handles follow the text.
        val block = text.blockAt(offset)
        val place = places[block]?.takeIf { it.isAttached } ?: return null
        val layout = layouts[block] ?: return null
        val local = (offset - text.start(block)).coerceIn(0, layout.layoutInput.text.length)
        // The end of a line is also the start of the next one.
        val line = layout.getLineForOffset(if (opening) local else (local - 1).coerceAtLeast(0))
        val x = if (!opening && local == layout.getLineEnd(line)) layout.getLineRight(line)
            else layout.getHorizontalPosition(local, usePrimaryDirection = true)
        return place.localToWindow(Offset(x, layout.getLineBottom(line)))
    }

    /** The middle of the line with [offset], as far along it as [window]. */
    fun lineCentre(offset: Int, window: Offset): Offset? {
        val block = text.blockAt(offset)
        val place = places[block]?.takeIf { it.isAttached } ?: return null
        val layout = layouts[block] ?: return null
        val line = layout.getLineForOffset((offset - text.start(block)).coerceIn(0, layout.layoutInput.text.length))
        val x = place.windowToLocal(window).x.coerceIn(0f, place.size.width.toFloat())
        return place.localToWindow(Offset(x, (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f))
    }

    /** What to colour behind the characters of a block. */
    fun highlight(block: Int): Path? {
        if (!selection.isIn(row.id, part)) return null
        val layout = layouts[block] ?: return null
        val length = layout.layoutInput.text.length
        val from = (selection.start - text.start(block)).coerceIn(0, length)
        val to = (selection.end - text.start(block)).coerceIn(0, length)
        return if (from < to) layout.getPathForRange(from, to) else null
    }
}

@Composable
internal fun rememberSelectableBody(
    selection: TextSelection?, row: MessageRow, part: Int, blocks: ImmutableList<TextBlock>
): SelectableBody? {
    if (selection == null || blocks.isEmpty()) return null
    val body = remember(selection, row.id, part, blocks) { SelectableBody(selection, row, part, SelectableText(blocks)) }
    SideEffect { if (selection.isIn(row.id, part)) selection.attach(body) }
    return body
}
