package dev.tgclient.messages

import dev.tgclient.media.PlaybackControls
import dev.tgclient.media.PlaybackItem
import dev.tgclient.media.PlaybackKey
import dev.tgclient.media.PlaybackKind
import dev.tgclient.media.PlaybackPhase
import dev.tgclient.media.PlaybackState
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TimecodeReplyTest {
    private val source = MessageRef(2L, 10L)
    private val target = MessageRef(2L, 11L)
    private val item = PlaybackItem(PlaybackKey(2L, 11L, PlaybackKind.Voice), 5, 120_000L, "Alex")
    private val controls = PlaybackControls(item, PlaybackPhase.Ready, started = true, instance = 1L)
    private val reply = TimecodeReply(item, controls.instance, 84L, addedReply = true)

    @Test
    fun formatsMinuteAndHourBoundaries() {
        assertEquals(
            listOf("0:00", "0:59", "1:00", "59:59", "1:00:00", "1:01:01"),
            listOf(0L, 59L, 60L, 3599L, 3600L, 3661L).map(::formatTimecode)
        )
    }

    @Test
    fun buildsPlainTextAndCaptionsWithAnOptionalPrefix() {
        assertEquals("1:24 nice point", timecodeText("nice point", 84L))
        assertEquals("1:24 .", timecodeText(".", 84L))
        assertEquals("1:24", timecodeText("", 84L))
        assertEquals("1:01:01 first\nsecond", timecodeText("first\nsecond", 3661L))
        assertEquals("nice point", timecodeText("nice point", null))
        assertEquals("", timecodeText("", null))
    }

    @Test
    fun sendsAttachedReplyTextOrCaptionWithTheChosenPrefix() {
        val current = reply.copy(seconds = 85)
        assertEquals("nice point", timecodeText("nice point", current.secondsForSend(null)))
        assertEquals("1:24 nice point", timecodeText("nice point", current.secondsForSend(reply)))
        assertEquals("", timecodeText("", current.secondsForSend(null)))
        assertEquals("1:24", timecodeText("", current.secondsForSend(reply)))
        assertNull(current.secondsForSend(reply.copy(instance = 2L)))
    }

    @Test
    fun firstInputAttachesOnlyWhenThePlayingItemCanReplaceTheReply() {
        val composer = ComposerState(allowed = true)
        assertTrue(canAttachTimecode(true, composer, target, null, true))
        assertTrue(canAttachTimecode(true, composer, target, target, true))
        assertFalse(canAttachTimecode(false, composer, target, null, true))
        assertFalse(canAttachTimecode(true, composer, target, null, false))
        assertFalse(canAttachTimecode(true, composer, target, source, true))
        assertFalse(canAttachTimecode(true, composer.copy(allowed = false), target, null, true))
        val edit = MessageEdit(TdApi.Message(), TdApi.FormattedText("", emptyArray()), false)
        assertFalse(canAttachTimecode(true, composer.copy(edit = edit), target, null, true))
    }

    @Test
    fun followsTheSameItemInWholeSecondsEvenWhenTheTextIsCleared() {
        assertSame(reply, reply.follow(state(84_999L), hasText = false))
        val seek = reply.follow(state(37_999L), hasText = false)
        assertEquals(reply.copy(seconds = 37L), seek)
        assertEquals(reply.copy(seconds = 92L), seek?.follow(
            state(92_010L, controls.copy(playing = true)), hasText = true
        ))
    }

    @Test
    fun dropsEmptyOrFreezesNonemptyDraftsWhenPlaybackChanges() {
        val another = controls.copy(instance = 2L)
        val stopped = PlaybackControls()
        val failed = controls.copy(phase = PlaybackPhase.Failed)
        for (replacement in listOf(another, stopped, failed)) {
            assertNull(reply.follow(state(1000L, replacement), hasText = false))
            val frozen = reply.copy(following = false)
            assertEquals(frozen, reply.follow(state(1000L, replacement), hasText = true))
            assertSame(frozen, frozen.follow(state(32_000L), hasText = true))
        }
    }

    @Test
    fun resolvesOwnMediaBeforeASameChatReply() {
        val timestamp = 84
        assertEquals(source to 84_000L, resolveMediaTimestamp(source, true, target, timestamp) { true })
        assertEquals(target to 84_000L, resolveMediaTimestamp(source, false, target, timestamp) { it == target })
        assertNull(resolveMediaTimestamp(source, false, target, timestamp) { false })
        assertNull(resolveMediaTimestamp(source, true, target, timestamp) { it == target })
        assertNull(resolveMediaTimestamp(source, false, target.copy(chatId = 4L), timestamp) { true })
        assertNull(resolveMediaTimestamp(source, false, null, timestamp) { true })
        assertNull(resolveMediaTimestamp(source, true, target, -1) { true })
    }

    @Test
    fun formatsTdlibTimestampRangesAndRespectsSpoilers() {
        val timestamp = TdApi.TextEntity(0, 4, TdApi.TextEntityTypeMediaTimestamp(84))
        val text = TdApi.FormattedText("1:24 nice point", arrayOf(timestamp))
        val block = formatMessageText(text, '*', emptySet(), timestampSourceId = source.id) {}.single()
        val range = block.text.getStringAnnotations(0, text.text.length).single()
        assertEquals(source.id, block.timestampSourceId)
        assertEquals("84", range.item)
        assertEquals("1:24", block.text.text.substring(range.start, range.end))

        text.entities = arrayOf(timestamp, TdApi.TextEntity(0, 4, TdApi.TextEntityTypeSpoiler()))
        val concealed = formatMessageText(text, '*', emptySet(), timestampSourceId = source.id) {}.single()
        assertNull(concealed.timestampSourceId)
        assertEquals("**** nice point", concealed.text.text)
    }

    private fun state(positionMs: Long, controls: PlaybackControls = this.controls) =
        PlaybackState(controls, positionMs, item.durationMs)
}
