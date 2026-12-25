package dev.tgclient.media

import dev.tgclient.messages.SendMode
import java.io.File
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnsentRecordingsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { File(folder.root, "unsent") }

    private fun recording(name: String, content: String) = File(folder.root, name).apply { writeText(content) }

    private fun target(
        thread: Long? = null, topic: TdApi.MessageTopic? = null, reply: Long? = null, mode: SendMode = SendMode()
    ) = RecordingTarget(-1_001_234_567_890L, thread, topic, reply, mode)

    @Test
    fun `a kept round video survives a restart`() = runBlocking {
        val source = recording("note.mp4", "video")
        UnsentRecordings(directory).keep(
            source, target(7, TdApi.MessageTopicThread(7), 42, SendMode(true, TdApi.MessageSchedulingStateSendAtDate(1_800_000_000, 0)))
        )
        assertFalse(source.exists())

        val item = UnsentRecordings(directory).apply { load() }.items.value.single()
        assertEquals("video", item.file.readText())
        assertNull(item.voice)
        assertEquals(-1_001_234_567_890L, item.target.chatId)
        assertEquals(7L, item.target.threadId)
        assertEquals(42L, item.target.replyId)
        assertEquals(7L, (item.target.topic as TdApi.MessageTopicThread).messageThreadId)
        assertTrue(item.target.mode.silent)
        assertEquals(1_800_000_000, (item.target.mode.schedule as TdApi.MessageSchedulingStateSendAtDate).sendDate)
    }

    @Test
    fun `a kept voice message keeps its duration and waveform`() = runBlocking {
        val source = recording("voice.ogg", "voice")
        UnsentRecordings(directory).keep(source, target(), RecordedVoice(source, 12, byteArrayOf(1, -2, 3)))

        val item = UnsentRecordings(directory).apply { load() }.items.value.single()
        assertEquals(12, item.voice?.duration)
        assertArrayEquals(byteArrayOf(1, -2, 3), item.voice?.waveform)
        assertEquals(item.file, item.voice?.file)
        assertNull(item.target.threadId)
        assertNull(item.target.topic)
        assertNull(item.target.replyId)
        assertNull(item.target.mode.schedule)
    }

    @Test
    fun `a recording is taken once`() = runBlocking {
        val store = UnsentRecordings(directory)
        store.keep(recording("note.mp4", "video"), target())
        val item = store.items.value.single()
        val destination = File(folder.root, "recordings")

        assertEquals("video", store.take(item, destination)?.readText())
        assertNull(store.take(item, destination))
        assertTrue(store.items.value.isEmpty())
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `deleting one recording leaves the others`() = runBlocking {
        val store = UnsentRecordings(directory)
        store.keep(recording("first.mp4", "first"), target())
        store.keep(recording("second.mp4", "second"), target())
        store.delete(store.items.value.first())

        assertEquals("second", store.items.value.single().file.readText())
        assertEquals(2, directory.listFiles().orEmpty().size)
    }

    @Test
    fun `a description without its recording is ignored`() = runBlocking {
        val store = UnsentRecordings(directory)
        store.keep(recording("note.mp4", "video"), target())
        store.items.value.single().file.delete()

        assertTrue(UnsentRecordings(directory).apply { load() }.items.value.isEmpty())
    }
}
