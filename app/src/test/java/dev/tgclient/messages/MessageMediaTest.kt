package dev.tgclient.messages

import java.io.File
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageMediaTest {
    @Test
    fun streamKnownSizesEvenWhenTheContainerNeedsASeek() {
        val file = TdApi.File().apply { size = 5_000_000 }
        val content = TdApi.MessageVideo().apply {
            video = TdApi.Video(1, 200, 200, "clip.mp4", "video/mp4", false, false, null, null, file)
        }
        assertEquals(file.size, content.viewerSource()?.streamSize)
        val document = TdApi.MessageDocument().apply {
            document = TdApi.Document("video.mp4", "video/mp4", null, null, file)
        }
        assertEquals(file.size, document.viewerSource()?.streamSize)
        file.expectedSize = file.size
        file.size = 0
        assertNull(content.viewerSource()?.streamSize)
        content.isSecret = true
        assertNull(content.viewerSource())
    }

    @Test
    fun viewerUsesTheLargestPhotoAndExcludesSecretMedia() {
        val small = TdApi.PhotoSize().apply {
            width = 300
            height = 200
            photo = TdApi.File().apply { id = 1 }
        }
        val large = TdApi.PhotoSize().apply {
            width = 1200
            height = 800
            photo = TdApi.File().apply { id = 2 }
        }
        val message = TdApi.MessagePhoto().apply {
            photo = TdApi.Photo().apply { sizes = arrayOf(large, small) }
        }
        assertEquals(2, message.viewerSource()?.file?.id)
        message.isSecret = true
        assertNull(message.viewerSource())
    }

    @Test
    fun overlappingMediaPagesKeepTheOpeningThumbnailAndUseChatOrder() {
        val tapped = viewerItem(30, "feed")
        val merged = mergeViewerItems(
            listOf(tapped, viewerItem(31)),
            listOf(viewerItem(32), viewerItem(30, "search"), viewerItem(20))
        )

        assertEquals(listOf(20L, 30L, 31L, 32L), merged.map { it.id })
        assertSame(tapped, merged[1])
    }

    @Test
    fun mediaBatchesCapAtTenAndDocumentsStaySeparate() {
        assertEquals(emptyList<Int>(), attachmentBatchSizes(0, true))
        assertEquals(listOf(10, 10, 1), attachmentBatchSizes(21, true))
        assertEquals(listOf(1, 1, 1), attachmentBatchSizes(3, false))
    }

    @Test
    fun attachmentContentUsesTheRequestedTelegramTypeAndCaption() {
        val file = File("/tmp/test.mp4")
        val thumbnail = AttachmentThumbnail(File("/tmp/frame.jpg"), 320, 180)
        val caption = TdApi.FormattedText("Caption", emptyArray())
        val video = Attachment(file, "video/mp4", 1280, 720, 16, thumbnail)
        val media = video.content(true, caption) as TdApi.InputMessageVideo
        val document = video.content(false, null) as TdApi.InputMessageDocument

        assertSame(caption, media.caption)
        assertEquals(16, media.video.duration)
        assertEquals(1280, media.video.width)
        assertEquals(720, media.video.height)
        assertTrue(media.video.supportsStreaming)
        assertEquals(file.absolutePath, (media.video.video as TdApi.InputFileLocal).path)
        assertEquals(thumbnail.file.absolutePath, (media.video.thumbnail.thumbnail as TdApi.InputFileLocal).path)
        assertEquals(320, media.video.thumbnail.width)
        assertEquals(180, media.video.thumbnail.height)
        assertEquals(listOf(file, thumbnail.file), video.cacheFiles())
        assertNull(document.caption)
        assertNull(document.document.thumbnail)
        assertTrue(document.document.disableContentTypeDetection)
        assertEquals(file.absolutePath, (document.document.document as TdApi.InputFileLocal).path)
    }

    @Test
    fun downloadsKeepTheOriginalNameAndNumberDuplicatesBeforeTheExtension() {
        val name = safeFileName("../folder\\quarterly.report.pdf")!!
        assertEquals("quarterly.report.pdf", numberedFileName(name, 0))
        assertEquals("quarterly.report (1).pdf", numberedFileName(name, 1))
        assertEquals("README (2)", numberedFileName("README", 2))
        assertEquals(".notes (1)", numberedFileName(".notes", 1))
        assertNull(safeFileName("../.."))
    }

    @Test
    fun theOnlyTextOfAnAlbumBelongsToAllOfIt() {
        val text = TdApi.FormattedText("About all", emptyArray())
        val first = viewerItem(1).copy(albumId = 7, caption = text)
        val second = viewerItem(2).copy(albumId = 7)
        val alone = viewerItem(3)
        val items = listOf(first, second, alone, viewerItem(4).copy(albumId = 8))
        assertSame(first, viewerCaptionSource(items, first))
        assertSame(first, viewerCaptionSource(items, second))
        assertNull(viewerCaptionSource(items, alone))
        assertNull(viewerCaptionSource(items, items.last()))
    }

    @Test
    fun severalTextsOfAnAlbumStayWithTheirOwnPictures() {
        val first = viewerItem(1).copy(albumId = 7, caption = TdApi.FormattedText("One", emptyArray()))
        val second = viewerItem(2).copy(albumId = 7, caption = TdApi.FormattedText("Two", emptyArray()))
        val third = viewerItem(3).copy(albumId = 7, caption = TdApi.FormattedText(" ", emptyArray()))
        val items = listOf(first, second, third)
        assertSame(second, viewerCaptionSource(items, second))
        assertNull(viewerCaptionSource(items, third))
    }

    private fun viewerItem(id: Long, sender: String = "") = ViewerMedia(
        id, sender, null, "", MediaImage(null, null, 1f, 0), 0, "image/jpeg", "",
        motion = false, loop = false, previewOnly = false, canSave = true
    )
}
