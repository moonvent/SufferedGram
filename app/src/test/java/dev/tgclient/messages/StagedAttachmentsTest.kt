package dev.tgclient.messages

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class StagedAttachmentsTest {
    private fun source(number: Int) = AttachmentSource.Copied(File("$number.jpg"), "image/jpeg")
    private fun staged(count: Int, vararg starts: Int) =
        StagedAttachments(List(count, ::source), fromMediaPicker = true, albumStarts = starts.mapTo(mutableSetOf(), ::source))
    private fun StagedAttachments.numbers() = albums().map { album ->
        album.map { (it as AttachmentSource.Copied).file.nameWithoutExtension.toInt() }
    }

    @Test
    fun albumsHoldAtMostTenAndStartWhereAsked() {
        assertEquals(listOf(10, 10, 3), staged(23).albums().map { it.size })
        assertEquals(listOf(4, 10, 9), staged(23, 4).albums().map { it.size })
        assertEquals(listOf(3), staged(3, 0).albums().map { it.size })
    }

    @Test
    fun gifsGoAloneBetweenBreaks() {
        val gifs = listOf(false, true, false, false, false)
        val breaks = listOf(false, false, false, true, false)
        assertEquals(listOf(1, 1, 1, 2), attachmentBatchSizes(gifs, true, breaks))
        assertEquals(attachmentBatchSizes(gifs, false), attachmentBatchSizes(gifs, false, breaks))
    }

    @Test
    fun movingTakesThePlaceOfTheTarget() {
        assertEquals(listOf(listOf(1, 2, 0, 3)), staged(4).move(source(0), source(2)).numbers())
        assertEquals(listOf(listOf(3, 0, 1, 2)), staged(4).move(source(3), source(0)).numbers())
    }

    @Test
    fun albumStartStaysWithTheAlbum() {
        // The first picture leaves its album: the next one starts it.
        assertEquals(listOf(listOf(2, 0, 1), listOf(3, 4)), staged(5, 2).move(source(2), source(0)).numbers())
        assertEquals(listOf(listOf(0, 1), listOf(3, 4)), staged(5, 2).without(source(2)).numbers())
        // A picture put on the first place of an album starts it.
        assertEquals(listOf(listOf(0, 1), listOf(4, 2, 3)), staged(5, 2).move(source(4), source(2)).numbers())
        assertEquals(listOf(listOf(0, 1)), staged(3, 2).without(source(2)).numbers())
    }

    @Test
    fun addingKeepsOneOfEach() {
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), (staged(3, 2) + staged(4)).numbers())
    }
}
