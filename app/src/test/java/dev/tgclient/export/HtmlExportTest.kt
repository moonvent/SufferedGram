package dev.tgclient.export

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlExportTest {
    private val firstDay = LocalDate.of(2026, 12, 16)
    private val heading = ExportHeading("Chat <&> \"'\"", "A & B", "No messages", "Reply", "en")
    private fun message(day: LocalDate = firstDay, text: String = "") = ExportMessage(
        day, "12:04", "A <sender>", ExportBody(ExportText(text))
    )

    @Test
    fun escapesContentAttributesAndUnsafeLinks() {
        val text = "one <two> & three"
        val row = message().copy(
            body = ExportBody(
                ExportText(text, listOf(
                    ExportSpan(0, 9, ExportStyle.Bold),
                    ExportSpan(4, 9, ExportStyle.Link, "https://example.test/?q=\"<&\""),
                    ExportSpan(12, 17, ExportStyle.Link, "javascript:alert(1)")
                )),
                media = "<photo>",
                photo = ExportPhoto("photo.jpg", "media/a\" onerror=\"bad.jpg")
            ),
            reply = ExportText("<reply>"),
            forwarded = "From <forward>"
        )
        val html = buildString { writeChatHtml(this, heading, sequenceOf(row)) }
        assertTrue(html.contains("Chat &lt;&amp;&gt; &quot;&#39;&quot;"))
        assertTrue(html.contains("A &lt;sender&gt;"))
        assertTrue(html.contains("&lt;two&gt;"))
        assertTrue(html.contains("From &lt;forward&gt;"))
        assertTrue(html.contains("&lt;reply&gt;"))
        assertTrue(html.contains("src=\"media/a&quot; onerror=&quot;bad.jpg\""))
        assertFalse(html.contains("href=\"javascript:"))
        assertFalse(html.contains(" onerror=\"bad"))
        assertTrue(html.contains("prefers-color-scheme:dark"))
    }

    @Test
    fun groupsChronologicalMessagesByDayAndSupportsEmptyExports() {
        val next = firstDay.plusDays(1)
        val rows = sequenceOf(message(text = "First"), message(text = "Second"), message(next, "Third"))
        val html = buildString { writeChatHtml(this, heading, rows) }
        assertEquals(2, "<section>".toRegex().findAll(html).count())
        assertEquals(1, "<h2>$firstDay</h2>".toRegex().findAll(html).count())
        assertEquals(1, "<h2>$next</h2>".toRegex().findAll(html).count())
        assertTrue(html.indexOf("First") < html.indexOf("Second"))
        assertTrue(html.indexOf("Second") < html.indexOf("<h2>$next</h2>"))
        assertTrue(html.indexOf("<h2>$next</h2>") < html.indexOf("Third"))
        val empty = buildString { writeChatHtml(this, heading, emptySequence()) }
        assertTrue(empty.contains("<p>No messages</p>"))
        assertFalse(empty.contains("<section>"))
    }

    @Test
    fun includesAnOlderMessageDeletedInThePeriodAndShowsItsEarlierVersion() {
        val period = 100L until 200L
        assertEquals(175, exportDeletedDate(sentAt = 25, deletedAt = 175, period))
        assertEquals(125, exportDeletedDate(sentAt = 125, deletedAt = 200, period))
        assertEquals(null, exportDeletedDate(sentAt = 25, deletedAt = 200, period))
        assertEquals(null, exportDeletedDate(sentAt = 125, deletedAt = 0, period))

        val original = message(text = "Old & <text>").copy(marks = listOf("Earlier version"))
        val deleted = message(firstDay.plusDays(1), "Final deleted text").copy(marks = listOf("Deleted"))
        val html = buildString {
            writeChatHtml(this, heading, sequenceOf(original, message(text = "Live text"), deleted))
        }
        assertTrue(html.contains("<span>Earlier version</span>"))
        assertTrue(html.contains("<span>Deleted</span>"))
        assertTrue(html.contains("Old &amp; &lt;text&gt;"))
        assertTrue(html.indexOf("Old &amp; &lt;text&gt;") < html.indexOf("Live text"))
        assertTrue(html.indexOf("Live text") < html.indexOf("Final deleted text"))
    }

    @Test
    fun handlesOverlappingFormattingAndEscapesApprovedLink() {
        val message = message().copy(body = ExportBody(ExportText("abcdef", listOf(
            ExportSpan(0, 4, ExportStyle.Bold),
            ExportSpan(2, 6, ExportStyle.Italic),
            ExportSpan(4, 6, ExportStyle.Link, "https://example.test/?a=1&b=2")
        ))))
        val html = buildString { writeChatHtml(this, heading, sequenceOf(message)) }
        assertTrue(html.contains("<strong>ab</strong><strong><em>cd</em></strong>"))
        assertTrue(html.contains("href=\"https://example.test/?a=1&amp;b=2\"><em>ef</em></a>"))
    }
}
