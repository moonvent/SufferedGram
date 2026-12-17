package dev.tgclient.export

import java.io.Serializable
import java.net.URI
import java.time.LocalDate

internal enum class ExportStyle { Bold, Italic, Underline, Strike, Code, Quote, Spoiler, Link }

internal data class ExportSpan(
    val start: Int,
    val end: Int,
    val style: ExportStyle,
    val url: String? = null
) : Serializable

internal data class ExportText(val text: String = "", val spans: List<ExportSpan> = emptyList()) : Serializable

internal data class ExportPhoto(val fileName: String, val relativePath: String) : Serializable

internal data class ExportBody(
    val text: ExportText = ExportText(),
    val media: String? = null,
    val photo: ExportPhoto? = null,
    val spoiler: Boolean = false,
    val pollOptions: List<String> = emptyList(),
    val pollVoters: String? = null
) : Serializable

internal data class ExportMessage(
    val day: LocalDate,
    val time: String,
    val sender: String,
    val body: ExportBody,
    val reply: ExportText? = null,
    val forwarded: String? = null,
    val marks: List<String> = emptyList(),
    val reactions: List<String> = emptyList()
) : Serializable

internal data class ExportHeading(
    val title: String,
    val period: String,
    val empty: String,
    val replyLabel: String,
    val language: String
)

internal fun safeExportUrl(value: String): String? {
    val input = value.trim()
    if (input.isEmpty() || input.any { it.isWhitespace() || it.isISOControl() }) return null
    val link = when {
        input.startsWith("//") -> "https:$input"
        "://" in input -> input
        else -> "https://$input"
    }
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    return link.takeIf {
        uri.scheme.lowercase() in setOf("https", "http") && !uri.rawAuthority.isNullOrBlank() && uri.rawUserInfo == null
    }
}

// A deletion can bring a message sent before the selected period into the export.
internal fun exportDeletedDate(sentAt: Int, deletedAt: Int, period: LongRange): Int? = when {
    deletedAt <= 0 -> null
    deletedAt.toLong() in period -> deletedAt
    sentAt.toLong() in period -> sentAt
    else -> null
}
