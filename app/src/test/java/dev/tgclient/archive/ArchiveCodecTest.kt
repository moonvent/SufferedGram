package dev.tgclient.archive

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveCodecTest {
    @Test
    fun roundTripsPollCountsAndPreservesKnownCountsWhenResultsAreHidden() {
        val question = TdApi.FormattedText("Question?", emptyArray())
        val original = ArchiveContent(
            TdApi.MessagePoll.CONSTRUCTOR, question,
            pollOptions = listOf(ArchivePollOption("First", 2), ArchivePollOption("Second", null)),
            pollVoters = 2
        )
        val decoded = ArchiveCodec.decode(ArchiveCodec.encode(original))
        assertEquals(question.text, decoded.text?.text)
        assertEquals(original.pollOptions, decoded.pollOptions)
        assertEquals(original.pollVoters, decoded.pollVoters)
        val hidden = decoded.copy(pollOptions = decoded.pollOptions.map { it.copy(voters = null) })
        assertEquals(decoded.pollOptions, hidden.withKnownPollCounts(decoded).pollOptions)

        val legacy = ArchiveCodec.decode(ArchiveCodec.encode(ArchiveContent(TdApi.MessagePoll.CONSTRUCTOR, question)))
        assertEquals(question.text, legacy.text?.text)
        assertTrue(legacy.pollOptions.isEmpty())
        assertNull(legacy.pollVoters)
    }

    @Test
    fun roundTripsTextEntitiesAndMedia() {
        val text = "🎬 café https://example.com"
        val entities = arrayOf(
            TdApi.TextEntity(0, 2, TdApi.TextEntityTypeCustomEmoji(1_234_567_890_123L)),
            TdApi.TextEntity(3, 4, TdApi.TextEntityTypeBold()),
            TdApi.TextEntity(8, 19, TdApi.TextEntityTypeTextUrl("https://example.com/target")),
            TdApi.TextEntity(3, 4, TdApi.TextEntityTypePreCode("kotlin")),
            TdApi.TextEntity(3, 4, TdApi.TextEntityTypeDateTime(
                1234, TdApi.DateTimeFormattingTypeAbsolute(
                    TdApi.DateTimePartPrecisionShort(), TdApi.DateTimePartPrecisionLong(), true
                )
            ))
        )
        val original = ArchiveContent(
            TdApi.MessageVideo.CONSTRUCTOR, TdApi.FormattedText(text, entities),
            ArchiveMedia(1920, 1080, 30, 42, "remote", byteArrayOf(1, 0, -1), "/cache/video", "/archive/video"),
            "A video", spoiler = true
        )

        val encoded = ArchiveCodec.encode(original)
        val decoded = ArchiveCodec.decode(encoded)
        val decodedText = checkNotNull(decoded.text)
        assertEquals(text, decodedText.text)
        assertEquals(2, decodedText.entities.first().length)
        assertEquals(1_234_567_890_123L, (decodedText.entities.first().type as TdApi.TextEntityTypeCustomEmoji).customEmojiId)
        assertEquals("https://example.com/target", (decodedText.entities[2].type as TdApi.TextEntityTypeTextUrl).url)
        assertArrayEquals(original.media?.minithumbnail, decoded.media?.minithumbnail)
        assertEquals("/archive/video", decoded.media?.localPath)
        assertArrayEquals(encoded, ArchiveCodec.encode(decoded))
    }

    @Test
    fun roundTripsVoiceWaveformAndReadsSnapshotsWithoutIt() {
        val media = ArchiveMedia(0, 0, 5, 42, "note", null, null, waveform = byteArrayOf(1, 2, 3))
        val voice = ArchiveContent(TdApi.MessageVoiceNote.CONSTRUCTOR, media = media)
        val decoded = ArchiveCodec.decode(ArchiveCodec.encode(voice))
        assertEquals(5, decoded.media?.duration)
        assertArrayEquals(media.waveform, decoded.media?.waveform)
        val legacy = voice.copy(media = media.copy(waveform = null))
        assertNull(ArchiveCodec.decode(ArchiveCodec.encode(legacy)).media?.waveform)
    }

    @Test
    fun largeRoundVideosAreRetainedUnlessSecret() {
        val file = TdApi.File().apply {
            local = TdApi.LocalFile().apply { canBeDownloaded = true }
            size = 15L * 1024 * 1024
        }
        val note = TdApi.MessageVideoNote().apply { videoNote = TdApi.VideoNote().apply { video = file } }
        assertEquals(file, note.archivePrefetchFile(note.retainedFiles()))
        assertEquals(listOf(file), note.photoOrVideoFiles())
        note.isSecret = true
        assertTrue(note.photoOrVideoFiles().isEmpty())
        assertNull(note.archivePrefetchFile(note.retainedFiles()))
    }

    @Test
    fun prefetchRequiresADownloadableFileWithAKnownSmallSize() {
        val file = TdApi.File().apply {
            local = TdApi.LocalFile().apply { canBeDownloaded = true }
        }
        assertFalse(file.canPrefetchForArchive())
        file.expectedSize = 1024
        assertTrue(file.canPrefetchForArchive())
        file.size = 8L * 1024 * 1024 + 1
        assertFalse(file.canPrefetchForArchive())
        file.size = 1024
        file.local.canBeDownloaded = false
        assertFalse(file.canPrefetchForArchive())
    }

    @Test
    fun channelCopiesExpireFromTheOriginalCacheTime() {
        val originalCacheTime = 1_800_000_000_000L
        val path = "$originalCacheTime-cached.mp4"
        val day = 86_400_000L
        assertEquals(originalCacheTime + day, archiveChannelExpiry(path, day))
        assertEquals(originalCacheTime + 7 * day, archiveChannelExpiry(path, 7 * day))
        assertEquals(0L, archiveChannelExpiry("missing-timestamp.mp4", day))
    }

    @Test
    fun roundTripsTextBeyondModifiedUtfLimit() {
        val text = "界".repeat(25_000)
        val content = ArchiveContent(TdApi.MessageText.CONSTRUCTOR, TdApi.FormattedText(text, emptyArray()))
        assertEquals(text, ArchiveCodec.decode(ArchiveCodec.encode(content)).text?.text)
    }

    @Test
    fun archivePhotoIncludesDownloadableSizesLargestFirst() {
        val small = TdApi.File().apply {
            id = 1
            local = TdApi.LocalFile().apply {
                path = "/cache/photo"
                isDownloadingCompleted = true
            }
            remote = TdApi.RemoteFile().apply { id = "small" }
        }
        val large = TdApi.File().apply {
            id = 2
            remote = TdApi.RemoteFile().apply {
                id = "large"
                uniqueId = "large-unique"
            }
        }
        val content = TdApi.MessagePhoto().apply {
            photo = TdApi.Photo(false, null, arrayOf(
                TdApi.PhotoSize("large", large, 1920, 1080, intArrayOf()),
                TdApi.PhotoSize("small", small, 640, 360, intArrayOf())
            ))
        }

        assertEquals(listOf(large, small), content.retainedFiles())
        val media = checkNotNull(content.archiveContent().media)
        assertEquals("large", media.remoteId)
        assertEquals(listOf(ArchiveFile("small", "/cache/photo")), media.alternates)
        val alias = TdApi.File().apply {
            remote = TdApi.RemoteFile().apply {
                id = "another-reference"
                uniqueId = "large-unique"
            }
        }
        assertEquals(large.archiveFileKey(), alias.archiveFileKey())

        content.isSecret = true
        assertTrue(content.retainedFiles().isEmpty())
        assertNull(content.archiveContent().media)
    }

    @Test
    fun onlyPermanentNonCacheDeletionsAreArchived() {
        assertTrue(shouldArchiveDeletion(permanent = true, fromCache = false))
        assertFalse(shouldArchiveDeletion(permanent = true, fromCache = true))
        assertFalse(shouldArchiveDeletion(permanent = false, fromCache = false))
        assertFalse(shouldArchiveDeletion(permanent = false, fromCache = true))
    }
}
