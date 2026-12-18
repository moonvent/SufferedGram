package dev.tgclient.sharing

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IncomingShareTest {
    @Test
    fun singleStreamUsesTheAttachmentInsteadOfThePreview() {
        val share = parseShare(
            Intent.ACTION_SEND, "image/jpeg", listOf("photo"), emptyList(), null,
            clipStreams = listOf("preview")
        )
        assertEquals(ParsedShare("", listOf("photo")), share)
    }

    @Test
    fun multipleStreamsKeepTheSourceOrder() {
        val share = parseShare(
            Intent.ACTION_SEND_MULTIPLE, "*/*", listOf("photo", "video", "file", "photo"), emptyList(), null
        )
        assertEquals(ParsedShare("", listOf("photo", "video", "file")), share)
    }

    @Test
    fun textShareIncludesSubjectAndBodyAndIgnoresPreviewUris() {
        val share = parseShare(
            Intent.ACTION_SEND, "text/plain", emptyList<String>(), listOf("https://example.com"), "Article",
            clipStreams = listOf("thumbnail"), data = "preview"
        )
        assertEquals(ParsedShare("Article\nhttps://example.com", emptyList<String>()), share)
    }

    @Test
    fun mixedShareKeepsStreamsAndAllTextItems() {
        val share = parseShare(
            Intent.ACTION_SEND_MULTIPLE, "*/*", listOf("picture", "document"), listOf("First", "Second"), "Subject",
            clipText = listOf("First", "Second")
        )
        assertEquals(ParsedShare("Subject\nFirst\nSecond", listOf("picture", "document")), share)
    }

    @Test
    fun missingExtrasCanUseClipDataOrIntentData() {
        assertEquals(
            ParsedShare("Caption", listOf("video", "document")),
            parseShare(
                Intent.ACTION_SEND_MULTIPLE, "*/*", emptyList<String>(), emptyList(), null,
                clipStreams = listOf("video", "document"), clipText = listOf("Caption")
            )
        )
        assertEquals(
            ParsedShare("", listOf("file")),
            parseShare(Intent.ACTION_SEND, "application/pdf", emptyList<String>(), emptyList(), null, data = "file")
        )
    }

    @Test
    fun subjectOnlyAndExplicitPlainTextFilesAreSupported() {
        assertEquals(
            ParsedShare("Subject", emptyList<String>()),
            parseShare(Intent.ACTION_SEND, "text/plain", emptyList<String>(), emptyList(), "Subject")
        )
        assertEquals(
            ParsedShare("Caption", listOf("file")),
            parseShare(Intent.ACTION_SEND, "text/plain", listOf("file"), listOf("Caption"), null)
        )
    }

    @Test
    fun emptySharesAndUnrelatedActionsAreIgnored() {
        assertNull(parseShare(Intent.ACTION_SEND, "*/*", emptyList<String>(), emptyList(), null))
        assertNull(parseShare(Intent.ACTION_SEND_MULTIPLE, "*/*", emptyList<String>(), listOf(" "), null))
        assertNull(parseShare(Intent.ACTION_VIEW, "text/plain", listOf("file"), listOf("body"), null))
    }

    @Test
    fun shortcutIdsIncludeAccountAndSignedChatId() {
        assertEquals(2 to -100L, parseShareShortcutId("share:2:-100"))
        assertNull(parseShareShortcutId("share:2:0"))
        assertNull(parseShareShortcutId("share:2"))
        assertNull(parseShareShortcutId("unknown:2:-100"))
    }
}
