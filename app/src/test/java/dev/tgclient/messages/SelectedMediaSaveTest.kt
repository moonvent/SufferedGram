package dev.tgclient.messages

import dev.tgclient.archive.ArchiveContent
import dev.tgclient.archive.ArchiveMedia
import dev.tgclient.archive.ArchivedMessage
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectedMediaSaveTest {
    private val file = TdApi.File().apply { id = 42 }
    private val caption = TdApi.FormattedText("", emptyArray())

    @Test
    fun photoExportUsesLargestPhotoAndExcludesSecretPhoto() {
        val small = TdApi.File().apply { id = 8 }
        val photo = TdApi.Photo(false, null, arrayOf(
            TdApi.PhotoSize("small", small, 90, 90, intArrayOf()),
            TdApi.PhotoSize("large", file, 900, 600, intArrayOf())
        ))
        val message = TdApi.MessagePhoto().apply { this.photo = photo }
        assertEquals(SelectedMediaFile.Download(file, "", "image/jpeg", gallery = true), message.selectedMediaFile())
        message.isSecret = true
        assertNull(message.selectedMediaFile())
    }

    @Test
    fun videoAnimationAndVideoNoteUseGallery() {
        val video = TdApi.Video(1, 200, 200, "clip.mp4", "", false, false, null, null, file)
        val videoMessage = TdApi.MessageVideo().apply { this.video = video }
        val gif = TdApi.Animation(1, 200, 200, "loop.gif", "", false, null, null, file)
        val message = TdApi.MessageAnimation(gif, caption, false, false, false)
        val note = TdApi.MessageVideoNote(TdApi.VideoNote(1, byteArrayOf(), 384, null, null, null, file), false, false)
        assertEquals(SelectedMediaFile.Download(file, "clip.mp4", "video/mp4", gallery = true), videoMessage.selectedMediaFile())
        assertEquals(SelectedMediaFile.Download(file, "loop.gif", "image/gif", gallery = true), message.selectedMediaFile())
        assertEquals(SelectedMediaFile.Download(file, "", "video/mp4", gallery = true), note.selectedMediaFile())
    }

    @Test
    fun documentsKeepTheirNamesAndUseDownloadsWithOrWithoutAViewerSource() {
        val document = TdApi.Document("original.png", "image/png", null, null, file)
        val message = TdApi.MessageDocument(document, caption)
        assertEquals(
            SelectedMediaFile.Download(file, "original.png", "image/png", gallery = false),
            message.selectedMediaFile()
        )
        val text = TdApi.MessageDocument(TdApi.Document("notes.txt", "text/plain", null, null, file), caption)
        assertNull(text.viewerSource())
        assertEquals(SelectedMediaFile.Download(file, "notes.txt", "text/plain", gallery = false), text.selectedMediaFile())
    }

    @Test
    fun audioAndVoiceUseDownloads() {
        val audio = TdApi.Audio(1, "", "", "original.mp3", "audio/mpeg", null, null, emptyArray(), file)
        val voice = TdApi.VoiceNote(1, byteArrayOf(), "audio/ogg", null, file)
        assertEquals(
            SelectedMediaFile.Download(file, "original.mp3", "audio/mpeg", gallery = false),
            TdApi.MessageAudio(audio, caption).selectedMediaFile()
        )
        assertEquals(
            SelectedMediaFile.Download(file, "", "audio/ogg", gallery = false),
            TdApi.MessageVoiceNote(voice, caption, false).selectedMediaFile()
        )
    }

    @Test
    fun retainedMediaUsesItsArchivePathAndRespectsProtection() {
        val media = ArchiveMedia(90, 90, 0, 42, "", null, "/td/original.jpg", "/archive/photo.jpg")
        val snapshot = ArchivedMessage(
            chatId = 1, id = 2, senderId = 3, senderIsUser = true, date = 4, editDate = 0, contentAt = 0,
            outgoing = false, channel = false, canCopy = true, signature = "",
            content = ArchiveContent(TdApi.MessagePhoto.CONSTRUCTOR, media = media)
        )
        assertEquals(
            SelectedMediaFile.Retained("/archive/photo.jpg", "original.jpg", "image/jpeg", gallery = true),
            snapshot.selectedMediaFile()
        )
        val circle = snapshot.copy(deletedAt = 9, content = ArchiveContent(
            TdApi.MessageVideoNote.CONSTRUCTOR, media = media.copy(sourcePath = null, localPath = "/archive/note.mp4")
        ))
        assertEquals(
            SelectedMediaFile.Retained("/archive/note.mp4", "", "video/mp4", gallery = true),
            circle.selectedMediaFile()
        )
        assertEquals(SelectedMediaFile.Protected, circle.copy(canCopy = false).selectedMediaFile())
        assertEquals(SelectedMediaFile.Protected, snapshot.copy(canCopy = false).selectedMediaFile())
        assertNull(snapshot.copy(content = snapshot.content.copy(media = media.copy(localPath = null))).selectedMediaFile())
    }

    @Test
    fun deletedRoundVideoRecoveryRequiresAnExportableRemoteFileId() {
        val media = ArchiveMedia(384, 384, 6, 42, "remote-id", null, null)
        val circle = ArchivedMessage(
            chatId = 1, id = 2, senderId = 3, senderIsUser = true, date = 4, editDate = 0, contentAt = 0,
            outgoing = false, channel = false, canCopy = true, signature = "", deletedAt = 9,
            content = ArchiveContent(TdApi.MessageVideoNote.CONSTRUCTOR, media = media)
        )
        assertNull(circle.selectedMediaFile())
        assertEquals("remote-id", circle.recoverableVideoNoteId())
        assertNull(circle.copy(canCopy = false).recoverableVideoNoteId())
        val uniqueOnly = circle.copy(content = circle.content.copy(media = media.copy(remoteId = "unique:id")))
        assertNull(uniqueOnly.recoverableVideoNoteId())
    }
}
