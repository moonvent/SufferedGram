package dev.tgclient.export

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import java.io.File
import java.io.OutputStream
import java.time.LocalDate

private const val pageWidth = 595
private const val pageHeight = 842
private const val margin = 44
private const val textWidth = pageWidth - 2 * margin
private const val bottom = pageHeight - margin

internal fun writeChatPdf(
    output: OutputStream,
    heading: ExportHeading,
    messages: Sequence<ExportMessage>,
    photoFile: (ExportPhoto) -> File,
    footer: (Int) -> String,
    checkCancelled: () -> Unit
) {
    val document = PdfDocument()
    try {
        val writer = ChatPdfPages(document, footer, checkCancelled)
        try {
            writer.text(heading.title, size = 21f, bold = true)
            writer.text(heading.period, muted = true)
            var day: LocalDate? = null
            for (message in messages) {
                checkCancelled()
                if (day != message.day) {
                    day = message.day
                    writer.room(72)
                    writer.gap(12)
                    writer.text(day.toString(), size = 14f, bold = true)
                } else {
                    writer.room(36)
                }
                writer.gap(6)
                writer.text(message.sender, bold = true)
                writer.text((listOf(message.time) + message.marks).joinToString(" · "), muted = true)
                message.forwarded?.let { writer.text(it, muted = true) }
                message.reply?.let {
                    writer.text(heading.replyLabel, muted = true)
                    writer.text(it.forPdf(), indent = 14)
                }
                writer.body(message.body, photoFile)
                if (message.reactions.isNotEmpty()) writer.text(message.reactions.joinToString(" · "), muted = true)
                if (message.versions.isNotEmpty()) writer.text(heading.previousLabel, bold = true, indent = 14)
                for (version in message.versions) {
                    checkCancelled()
                    writer.text(version.time, muted = true, indent = 14)
                    writer.body(version.body, photoFile, indent = 14)
                }
            }
            if (day == null) writer.text(heading.empty)
        } finally {
            writer.finish()
        }
        checkCancelled()
        document.writeTo(output)
    } finally {
        document.close()
    }
}

private class ChatPdfPages(
    private val document: PdfDocument,
    private val footer: (Int) -> String,
    private val checkCancelled: () -> Unit
) {
    private var page: PdfDocument.Page? = null
    private var pageNumber = 0
    private var y = margin

    fun finish() {
        val current = page ?: return
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 9f
            textAlign = Paint.Align.RIGHT
            color = Color.DKGRAY
        }
        current.canvas.drawText(footer(pageNumber), (pageWidth - margin).toFloat(), (pageHeight - 22).toFloat(), paint)
        document.finishPage(current)
        page = null
    }

    private fun newPage() {
        finish()
        checkCancelled()
        page = document.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, ++pageNumber).create())
        y = margin
    }

    fun room(height: Int) {
        if (page == null || y + height > bottom) newPage()
    }

    fun gap(height: Int) { y += height }

    fun text(value: CharSequence, size: Float = 11f, bold: Boolean = false, muted: Boolean = false, indent: Int = 0) {
        if (value.isEmpty()) return
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            color = if (muted) Color.DKGRAY else Color.BLACK
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        val layout = StaticLayout.Builder.obtain(value, 0, value.length, paint, textWidth - indent)
            .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
            .build()
        var line = 0
        while (line < layout.lineCount) {
            val top = layout.getLineTop(line)
            room(layout.getLineTop(line + 1) - top)
            val first = line++
            while (line < layout.lineCount && y + layout.getLineTop(line + 1) - top <= bottom) line++
            val height = layout.getLineTop(line) - layout.getLineTop(first)
            val canvas = checkNotNull(page).canvas
            canvas.save()
            canvas.clipRect(margin + indent, y, pageWidth - margin, y + height)
            canvas.translate((margin + indent).toFloat(), (y - top).toFloat())
            layout.draw(canvas)
            canvas.restore()
            y += height
        }
        gap(2)
    }

    fun body(body: ExportBody, photoFile: (ExportPhoto) -> File, indent: Int = 0) {
        body.media?.let { text(it, muted = true, indent = indent) }
        body.photo?.let { photo ->
            val bitmap = BitmapFactory.decodeFile(photoFile(photo).absolutePath)
            if (bitmap != null) {
                val scale = minOf((textWidth - indent).toFloat() / bitmap.width, 390f / bitmap.height)
                val width = bitmap.width * scale
                val height = bitmap.height * scale
                room(height.toInt() + 10)
                val x = (margin + indent).toFloat()
                checkNotNull(page).canvas.drawBitmap(bitmap, null, RectF(x, y.toFloat(), x + width, y + height),
                    Paint(Paint.FILTER_BITMAP_FLAG))
                gap(height.toInt() + 10)

            }
        }
        text(body.text.forPdf(), indent = indent)
    }
}

private fun ExportText.forPdf(): CharSequence {
    val result = SpannableStringBuilder(text)
    val links = linkedSetOf<String>()
    for ((start, end, style, url) in spans) {
        if (start !in text.indices || end !in start + 1..text.length) continue
        val span = when (style) {
            ExportStyle.Bold -> StyleSpan(Typeface.BOLD)
            ExportStyle.Italic, ExportStyle.Quote -> StyleSpan(Typeface.ITALIC)
            ExportStyle.Underline -> UnderlineSpan()
            ExportStyle.Strike -> StrikethroughSpan()
            ExportStyle.Code -> TypefaceSpan("monospace")
            ExportStyle.Spoiler -> BackgroundColorSpan(0xffe6e9f0.toInt())
            ExportStyle.Link -> {
                url?.let(::safeExportUrl)?.let { if (text.substring(start, end) != it) links += it }
                result.setSpan(ForegroundColorSpan(0xff005bab.toInt()), start, end, 0)
                UnderlineSpan()
            }
        }
        result.setSpan(span, start, end, 0)
    }
    for (url in links) result.append("\n").append(url)
    return result
}
