package dev.tgclient.export

import java.time.LocalDate

internal fun writeChatHtml(
    out: Appendable,
    heading: ExportHeading,
    messages: Sequence<ExportMessage>,
    embedPhoto: (ExportPhoto) -> String? = { null },
    checkCancelled: () -> Unit = {}
) {
    out.append("<!doctype html><html lang=\"").escaped(heading.language).append("\"><head><meta charset=\"utf-8\">")
    out.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>")
        .escaped(heading.title).append("</title><style>")
    out.append("""
        :root{color-scheme:light dark;--page:#f4f6fb;--card:#fff;--text:#172232;--muted:#4b586d;--link:#005bab;--border:#cbd5e1}
        @media(prefers-color-scheme:dark){:root{--page:#151b24;--card:#212b39;--text:#eef3fb;--muted:#bac7da;--link:#9acdff;--border:#43536a}}
        body{max-width:48rem;margin:auto;padding:1rem;background:var(--page);color:var(--text);font:1rem/1.5 system-ui,sans-serif;overflow-wrap:anywhere}
        h1{line-height:1.15} h2{font-size:1.1rem} article{background:var(--card);border-radius:.65rem;margin:.5rem 0;padding:.6rem 1rem}
        header,.muted,time,summary{color:var(--muted)} article header strong{color:var(--text)} a{color:var(--link)}
        p{margin:.35rem 0} .body,blockquote{white-space:pre-wrap} blockquote{margin:.4rem 0;border-inline-start:3px solid var(--border);padding-inline-start:.6rem}
        img{display:block;max-width:100%;height:auto;margin:.4rem 0} .quote{border-inline-start:2px solid var(--border);padding-inline-start:.4rem}
        .spoiler{color:transparent;background:var(--muted);border-radius:.15rem} .spoiler:hover,.spoiler:focus{color:var(--card)}
        details{margin:.4rem 0}
    """.trimIndent())
    out.append("</style></head><body><header><h1>").escaped(heading.title)
        .append("</h1><p>").escaped(heading.period).append("</p></header><main>")
    var day: LocalDate? = null
    for (message in messages) {
        checkCancelled()
        if (day != message.day) {
            if (day != null) out.append("</section>")
            day = message.day
            out.append("<section><h2>").escaped(day.toString()).append("</h2>")
        }
        out.append("<article><header><strong>").escaped(message.sender).append("</strong> <time>")
            .escaped(message.time).append("</time>")
        if (message.marks.isNotEmpty()) out.append(" <span>").escaped(message.marks.joinToString(" · ")).append("</span>")
        out.append("</header>")
        message.forwarded?.let { out.append("<p class=\"muted\">").escaped(it).append("</p>") }
        message.reply?.let {
            out.append("<blockquote><strong>").escaped(heading.replyLabel).append("</strong>\n")
            out.rich(it)
            out.append("</blockquote>")
        }
        out.body(message.body, embedPhoto)
        if (message.reactions.isNotEmpty()) {
            out.append("<p class=\"muted\">").escaped(message.reactions.joinToString(" · ")).append("</p>")
        }
        if (message.versions.isNotEmpty()) {
            out.append("<details><summary>").escaped(heading.previousLabel).append("</summary>")
            for (version in message.versions) {
                checkCancelled()
                out.append("<p><time>").escaped(version.time).append("</time></p>")
                out.body(version.body, embedPhoto)
            }
            out.append("</details>")
        }
        out.append("</article>")
    }
    if (day != null) out.append("</section>") else out.append("<p>").escaped(heading.empty).append("</p>")
    out.append("</main></body></html>")
}

private fun Appendable.body(body: ExportBody, embedPhoto: (ExportPhoto) -> String?) {
    body.media?.let { append("<p class=\"muted\">").escaped(it).append("</p>") }
    body.photo?.let { photo ->
        if (body.spoiler) append("<details><summary>").escaped(body.media.orEmpty()).append("</summary>")
        append("<img loading=\"lazy\" src=\"").escaped(photo.relativePath)
            .append("\" alt=\"").escaped(body.media.orEmpty()).append('"')
        embedPhoto(photo)?.let { append(" srcset=\"data:image/jpeg;base64,").escaped(it).append('"') }
        append('>')
        if (body.spoiler) append("</details>")
    }
    if (body.text.text.isNotEmpty()) {
        append("<p class=\"body\">")
        rich(body.text)
        append("</p>")
    }
}

private fun Appendable.rich(content: ExportText) {
    val text = content.text
    val spans = content.spans.filter { it.start in text.indices && it.end in it.start + 1..text.length }
    val points = (listOf(0, text.length) + spans.flatMap { listOf(it.start, it.end) }).distinct().sorted()
    val starts = spans.groupBy(ExportSpan::start)
    val active = mutableListOf<ExportSpan>()
    for ((start, end) in points.zipWithNext()) {
        active.removeAll { it.end <= start }
        active.addAll(starts[start].orEmpty())
        val tags = active.asSequence().map(ExportSpan::style).filter { it != ExportStyle.Link }.distinct().toList()
        val link = active.firstNotNullOfOrNull { it.url?.let(::safeExportUrl) }
        if (link != null) append("<a rel=\"noreferrer\" href=\"").escaped(link).append("\">")
        for (style in tags) append(style.openHtml)
        escaped(text.substring(start, end))
        for (style in tags.asReversed()) append(style.closeHtml)
        if (link != null) append("</a>")
    }
}

private val ExportStyle.openHtml: String
    get() = when (this) {
        ExportStyle.Bold -> "<strong>"
        ExportStyle.Italic -> "<em>"
        ExportStyle.Underline -> "<u>"
        ExportStyle.Strike -> "<s>"
        ExportStyle.Code -> "<code>"
        ExportStyle.Quote -> "<span class=\"quote\">"
        ExportStyle.Spoiler -> "<span class=\"spoiler\" tabindex=\"0\">"
        ExportStyle.Link -> error("Links need a URL")
    }

private val ExportStyle.closeHtml: String
    get() = when (this) {
        ExportStyle.Bold -> "</strong>"
        ExportStyle.Italic -> "</em>"
        ExportStyle.Underline -> "</u>"
        ExportStyle.Strike -> "</s>"
        ExportStyle.Code -> "</code>"
        ExportStyle.Quote, ExportStyle.Spoiler -> "</span>"
        ExportStyle.Link -> error("Links need a URL")
    }

private fun Appendable.escaped(value: String): Appendable = apply {
    for (char in value) when (char) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '"' -> append("&quot;")
        '\'' -> append("&#39;")
        '\u0000' -> append('\uFFFD')
        else -> append(char)
    }
}
