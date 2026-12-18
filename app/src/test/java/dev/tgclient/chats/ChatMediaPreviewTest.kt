package dev.tgclient.chats

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ChatMediaPreviewTest {
    @Test
    fun usesEmbeddedMiniatureWhenThumbnailIsIncomplete() {
        val bytes = byteArrayOf(1, 2, 3)
        val message = video(bytes, completed = false)
        val thumbnail = checkNotNull(message.previewThumbnail { "Video" })
        assertArrayEquals(bytes, checkNotNull(thumbnail.miniature).coilData() as ByteArray)
    }

    @Test
    fun prefersAThumbnailAlreadyOnDisk() {
        val message = video(byteArrayOf(1, 2, 3), completed = true)
        val thumbnail = checkNotNull(message.previewThumbnail { "Video" })
        assertEquals("Video", thumbnail.label)
        assertNotNull(thumbnail.path)
        assertNull(thumbnail.miniature)
        message.video.minithumbnail = null
        assertNotNull(message.previewThumbnail { "Video" }?.path)
    }

    @Test
    fun hidesProtectedMediaThumbnails() {
        val message = video(byteArrayOf(1, 2, 3), completed = true)
        message.hasSpoiler = true
        assertNull(message.previewThumbnail { "Video" })
        message.hasSpoiler = false
        message.isSecret = true
        assertNull(message.previewThumbnail { "Video" })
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
