package dev.tgclient.chats

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatMediaPreviewTest {
    @Test
    fun usesEmbeddedMiniatureWhenThumbnailIsIncomplete() {
        val bytes = byteArrayOf(1, 2, 3)
        val message = video(bytes, completed = false)
        val thumbnail = checkNotNull(message.previewThumbnail("Video"))
        assertNull(thumbnail.path)
        assertArrayEquals(bytes, thumbnail.miniature?.coilData() as ByteArray)
    }

    @Test
    fun usesCompletedThumbnailAlreadyInTheUpdate() {
        val message = video(byteArrayOf(1, 2, 3), completed = true)
        val thumbnail = checkNotNull(message.previewThumbnail("Video"))
        assertEquals("/thumb.jpg", thumbnail.path)
        assertNull(thumbnail.miniature)
    }

    @Test
    fun hidesProtectedMediaThumbnails() {
        val message = video(byteArrayOf(1, 2, 3), completed = true)
        message.hasSpoiler = true
        assertNull(message.previewThumbnail("Video"))
        message.hasSpoiler = false
        message.isSecret = true
        assertNull(message.previewThumbnail("Video"))
    }

    private fun video(bytes: ByteArray, completed: Boolean) = TdApi.MessageVideo().apply {
        video = TdApi.Video().apply {
            minithumbnail = TdApi.Minithumbnail(16, 16, bytes)
            thumbnail = TdApi.Thumbnail().apply {
                file = TdApi.File().apply {
                    local = TdApi.LocalFile().apply {
                        path = "/thumb.jpg"
                        isDownloadingCompleted = completed
                    }
                }
            }
        }
    }
}
