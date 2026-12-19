package dev.tgclient.export

import dev.tgclient.ui.grouped
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import dev.tgclient.R
import dev.tgclient.archive.ArchiveContent
import dev.tgclient.archive.ArchivedMessage
import dev.tgclient.archive.ArchiveExportMetadata
import dev.tgclient.archive.ArchiveReaction
import dev.tgclient.archive.ArchiveReply
import dev.tgclient.archive.archiveReactions
import dev.tgclient.archive.SCHEDULED_MARK
import dev.tgclient.archive.SILENT_MARK
import dev.tgclient.archive.archiveContent
import dev.tgclient.archive.MessageArchive
import dev.tgclient.chats.messageContentLabel
import dev.tgclient.chats.preview
import dev.tgclient.files.FileRepository
import dev.tgclient.files.downloadedPath
import dev.tgclient.files.originalUri
import dev.tgclient.messages.MessageClock
import dev.tgclient.messages.SenderKey
import dev.tgclient.messages.senderKey
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi

internal enum class ExportFormat(val extension: String, val mime: String) {
    Html("html", "text/html"),
    Pdf("pdf", "application/pdf")
}

internal data class ExportOptions(
    val start: LocalDate?,
    val end: LocalDate,
    val format: ExportFormat,
    val media: Boolean,
    val history: Boolean
)

internal data class ExportResult(val uri: Uri, val mime: String, val folder: String)

internal class ChatExporter(
    private val context: Context,
    private val client: TdClient,
    private val archive: MessageArchive,
    private val files: FileRepository,
    private val chatId: Long,
    private val title: String,
    private val options: ExportOptions
) {
    private val zone = ZoneId.systemDefault()
    private val clock = MessageClock(context)
    private val start = options.start?.atStartOfDay(zone)?.toEpochSecond() ?: 0L
    private val end = options.end.plusDays(1).atStartOfDay(zone).toEpochSecond()
    private val period = start until end
    private val names = mutableMapOf<SenderKey, String>()
    private val replies = LinkedHashMap<Pair<Long, Long>, ExportText>()
    private val photoFolder = "media/${UUID.randomUUID()}"
    private var photoNumber = 0

    suspend fun export(progress: (Int) -> Unit): ExportResult = withContext(Dispatchers.IO) {
        val temp = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "chat-export-").toFile()
        val dates = options.start?.let { "$it - ${options.end}" }
            ?: context.getString(R.string.export_all_through, options.end.toString())
        val chatTitle = title.ifBlank { context.getString(R.string.export_chat_fallback) }
        val folder = "Documents/SufferedGram/${exportFolderName(chatTitle, context.getString(R.string.export_chat_fallback))} $dates"
        val storage = ExportStorage(context, folder)
        var published = false
        try {
            val heading = ExportHeading(
                chatTitle, dates, context.getString(R.string.export_empty), context.getString(R.string.export_reply),
                context.getString(R.string.export_language)
            )
            val checkCancelled = { coroutineContext.ensureActive() }
            val uri = ExportSpool(File(temp, "history.db")).use { spool ->
                collect(spool, temp, progress)
                checkCancelled()
                spool.read { messages ->
                    storage.write("chat.${options.format.extension}", options.format.mime) { output ->
                        when (options.format) {
                            ExportFormat.Html -> output.bufferedWriter().use { writer ->
                                writeChatHtml(writer, heading, messages, embedPhoto = {
                                    Base64.getEncoder().encodeToString(File(temp, it.fileName).readBytes())
                                }, checkCancelled = checkCancelled)
                            }
                            ExportFormat.Pdf -> writeChatPdf(
                                output, heading, messages, { File(temp, it.fileName) },
                                { context.getString(R.string.export_page, it.grouped()) }, checkCancelled
                            )
                        }
                    }
                }
            }
            if (options.format == ExportFormat.Html && photoNumber > 0) {
                for (file in temp.listFiles().orEmpty()) {
                    checkCancelled()
                    if (file.extension == "jpg") storage.write(file.name, "image/jpeg", photoFolder) {
                        file.inputStream().use { input -> input.copyTo(it) }
                    }
                }
            }
            checkCancelled()
            storage.publish(checkCancelled)
            published = true
            ExportResult(uri, options.format.mime, folder)
        } finally {
            if (!published) storage.remove()
            temp.deleteRecursively()
        }
    }

    private suspend fun collect(spool: ExportSpool, temp: File, progress: (Int) -> Unit) {
        if (options.history) archive.awaitPendingWrites()
        var count = 0
        var cursor = 0L
        while (true) {
            val page = client.send(TdApi.GetChatHistory(chatId, cursor, 0, 100, false)).messages
            val older = page.filter { cursor == 0L || it.id < cursor }
            if (older.isEmpty()) break
            val valid = older.filter { it.date.toLong() in period && it.schedulingState == null &&
                it.sendingState == null }
            val marks = archive.sendMarks(chatId, valid.map { it.id })
            val versions = if (options.history) archive.olderVersions(chatId, valid.map { it.id })
                else emptyMap()
            for (message in valid) {
                currentCoroutineContext().ensureActive()
                val earlier = versions[message.id].orEmpty()
                val date = if (earlier.isNotEmpty() && message.editDate.toLong() in period) message.editDate else message.date
                val row = liveMessage(message, date, marks[message.id] ?: 0, earlier.isNotEmpty(), temp)
                spool.put(message.id, date, row)
                putEarlierVersions(spool, message.id, row.sender, earlier, temp)
                count++
                if (count % 25 == 0) progress(count)
            }
            if (older.last().date < start) break
            cursor = older.last().id
            progress(count)
        }
        if (options.history) {
            archive.awaitPendingWrites()
            var date = 0
            var id = Long.MIN_VALUE
            while (true) {
                val deleted = archive.deletedForExport(chatId, start, end, date, id)
                if (deleted.isEmpty()) break
                val ids = deleted.map { it.id }
                val marks = archive.sendMarks(chatId, ids)
                val versions = archive.olderVersions(chatId, ids)
                val details = archive.exportMetadata(chatId, ids)
                for (message in deleted) {
                    currentCoroutineContext().ensureActive()
                    val event = exportDeletedDate(message.date, message.deletedAt, period) ?: continue
                    val row = deletedMessage(message, event, marks[message.id] ?: 0, details[message.id], temp)
                    spool.put(message.id, event, row)
                    putEarlierVersions(spool, message.id, row.sender, versions[message.id].orEmpty(), temp)
                    count++
                    if (count % 25 == 0) progress(count)
                }
                date = deleted.last().date
                id = deleted.last().id
                progress(count)
            }
        }
        progress(count)
    }

    private suspend fun liveMessage(
        message: TdApi.Message, date: Int, flags: Int, edited: Boolean, temp: File
    ): ExportMessage {
        val content = message.content.archiveContent()
        val body = body(content, temp, label = message.content.takeUnless {
            it is TdApi.MessageText || it is TdApi.MessageRichMessage
        }?.let { it.preview(context) }, permitPhoto = message.selfDestructType == null)
        val sender = message.authorSignature.orEmpty().ifBlank { name(message.senderId.senderKey()) }
        val origin = originName(message.forwardInfo?.origin)
        return ExportMessage(
            day(date), clock.time(date), sender, body,
            reply = reply(message.replyTo as? TdApi.MessageReplyToMessage),
            forwarded = origin?.let { context.getString(R.string.message_forwarded, it) },
            marks = marks(flags, message.editDate > 0 || edited, deleted = false),
            reactions = reactions(message.interactionInfo?.reactions.archiveReactions())
        )
    }

    private suspend fun deletedMessage(
        message: ArchivedMessage, date: Int, flags: Int, details: ArchiveExportMetadata?, temp: File
    ): ExportMessage {
        val origin = details?.forward?.let { it.label.ifBlank { name(SenderKey(it.id, it.user)) } }
        return ExportMessage(
            day(date), clock.time(date),
            message.signature.ifBlank { name(SenderKey(message.senderId, message.senderIsUser)) },
            body(message.content, temp, retained = true, permitPhoto = message.canCopy),
            reply = details?.reply?.let { archivedReply(it) },
            forwarded = origin?.let { context.getString(R.string.message_forwarded, it) },
            marks = marks(flags, message.editDate > 0 || message.contentAt > 0, deleted = true),
            reactions = reactions(details?.reactions.orEmpty())
        )
    }

    private fun reactions(values: List<ArchiveReaction>) = values.map { reaction ->
        val label = when (reaction.type) {
            TdApi.ReactionTypeCustomEmoji.CONSTRUCTOR -> context.getString(R.string.export_custom_reaction)
            TdApi.ReactionTypePaid.CONSTRUCTOR -> context.getString(R.string.export_paid_reaction)
            else -> reaction.emoji
        }
        context.getString(R.string.export_reaction_count, label, reaction.count.grouped())
    }

    private suspend fun putEarlierVersions(
        spool: ExportSpool, id: Long, sender: String, versions: List<ArchivedMessage>, temp: File
    ) {
        for ((revision, version) in versions.withIndex()) {
            currentCoroutineContext().ensureActive()
            val date = version.versionTime
            val row = ExportMessage(
                day(date), clock.time(date), sender,
                body(version.content, temp, retained = true, permitPhoto = version.canCopy),
                marks = listOf(context.getString(R.string.export_earlier_version))
            )
            spool.put(id, date, row, revision)
        }
    }

    private suspend fun body(
        content: ArchiveContent, temp: File, label: String? = archiveLabel(content), retained: Boolean = false,
        permitPhoto: Boolean
    ): ExportBody {
        if (content.kind == TdApi.MessagePoll.CONSTRUCTOR) {
            val question = content.text.toExportText()
            val prefix = context.getString(R.string.poll_preview, "")
            val total = content.pollVoters?.let { context.resources.getQuantityString(R.plurals.poll_voters, it, it.grouped()) }
            return ExportBody(
                text = ExportText(prefix + question.text, question.spans.map {
                    it.copy(start = it.start + prefix.length, end = it.end + prefix.length)
                }),
                pollOptions = content.pollOptions.map { option ->
                    option.voters?.let { context.getString(R.string.poll_export_option, option.text, it.grouped()) } ?: option.text
                },
                pollVoters = total
            )
        }
        val duration = content.media?.duration?.takeIf { it > 0 }?.let {
            if (it >= 3600) context.getString(R.string.message_duration_hours, it / 3600, it / 60 % 60, it % 60)
            else context.getString(R.string.message_duration, it / 60, it % 60)
        }
        val detail = listOfNotNull(label, content.title.takeIf(String::isNotBlank), duration)
            .distinct().joinToString(" · ").takeIf(String::isNotBlank)
        val image = if (options.media && permitPhoto && content.kind == TdApi.MessagePhoto.CONSTRUCTOR) {
            content.media?.let { media ->
                val cached = listOfNotNull(media.localPath, media.sourcePath).firstOrNull {
                    it.originalUri() != null || File(it).isFile
                }
                val path = cached ?: if (!retained && media.fileId > 0) {
                    files.availableMedia(media.fileId) ?: downloadPhoto(media.fileId)
                } else null
                path?.let { preparePhoto(it, temp) }
            }
        } else null
        return ExportBody(content.text.toExportText(), detail, image, content.spoiler)
    }

    private suspend fun downloadPhoto(id: Int) = try {
        withTimeoutOrNull(30_000) { client.send(TdApi.DownloadFile(id, 8, 0, 0, true)).downloadedPath() }
    } catch (_: TdException) {
        null
    }

    private fun preparePhoto(path: String, temp: File): ExportPhoto? {
        val file = File(temp, "photo-${++photoNumber}.jpg")
        try {
            val source = path.originalUri()?.let { ImageDecoder.createSource(context.contentResolver, it) }
                ?: ImageDecoder.createSource(File(path))
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val width = info.size.width
                val height = info.size.height
                val limit = if (options.format == ExportFormat.Html) 1600 else 1060
                val scale = limit.toFloat() / maxOf(width, height)
                if (scale < 1f) decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1),
                    (height * scale).toInt().coerceAtLeast(1))
            }
            try {
                file.outputStream().use {
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) throw IOException("Could not encode photo")
                }
            } finally {
                bitmap.recycle()
            }
        } catch (_: ImageDecoder.DecodeException) {
            file.delete()
            return null
        } catch (_: java.io.FileNotFoundException) {
            file.delete()
            return null
        } catch (_: SecurityException) {
            file.delete()
            return null
        }
        return ExportPhoto(file.name, "$photoFolder/${file.name}")
    }

    private suspend fun reply(reply: TdApi.MessageReplyToMessage?): ExportText? {
        reply ?: return null
        val quote = reply.quote?.text
        if (!quote?.text.isNullOrBlank()) return quote.toExportText()
        reply.content?.let { return replyContent(it) }
        return lookupReply(if (reply.chatId == 0L) chatId else reply.chatId, reply.messageId)
    }

    private suspend fun archivedReply(reply: ArchiveReply): ExportText {
        val quote = reply.quote ?: return lookupReply(reply.chatId, reply.id)
        return quote.text.toExportText().takeIf { it.text.isNotBlank() }
            ?: ExportText(archiveLabel(quote) ?: context.getString(R.string.export_reply_unavailable))
    }

    private suspend fun lookupReply(chat: Long, id: Long): ExportText {
        val key = chat to id
        replies[key]?.let { return it }
        val preview = try {
            replyContent(client.send(TdApi.GetMessage(key.first, key.second)).content)
        } catch (_: TdException) {
            ExportText(context.getString(R.string.export_reply_unavailable))
        }
        replies[key] = preview
        if (replies.size > 512) replies.remove(replies.keys.first())
        return preview
    }

    private fun replyContent(content: TdApi.MessageContent): ExportText {
        val text = content.archiveContent().text
        if (text?.text.isNullOrBlank()) return ExportText(content.preview(context))
        val rich = text.toExportText()
        if (rich.text.length <= 280) return rich
        val end = if (rich.text[279].isHighSurrogate()) 279 else 280
        return ExportText(context.getString(R.string.export_truncated_quote, rich.text.take(end)),
            rich.spans.mapNotNull { it.takeIf { span -> span.start < end }?.copy(end = minOf(it.end, end)) })
    }

    private suspend fun name(key: SenderKey?): String {
        if (key == null || key.id == 0L) return context.getString(R.string.sender_unknown)
        return names.getOrPut(key) {
            try {
                if (key.user) {
                    val user = client.send(TdApi.GetUser(key.id))
                    listOf(user.firstName.orEmpty(), user.lastName.orEmpty()).filter(String::isNotBlank).joinToString(" ")
                } else client.send(TdApi.GetChat(key.id)).title
            } catch (_: TdException) {
                ""
            }.ifBlank { context.getString(if (key.user) R.string.user_unknown else R.string.sender_unknown) }
        }
    }

    private suspend fun originName(origin: TdApi.MessageOrigin?): String? = when (origin) {
        is TdApi.MessageOriginUser -> name(SenderKey(origin.senderUserId, true))
        is TdApi.MessageOriginHiddenUser -> origin.senderName
        is TdApi.MessageOriginChat -> origin.authorSignature.orEmpty().ifBlank { name(SenderKey(origin.senderChatId, false)) }
        is TdApi.MessageOriginChannel -> origin.authorSignature.orEmpty().ifBlank { name(SenderKey(origin.chatId, false)) }
        else -> null
    }

    private fun day(date: Int) = Instant.ofEpochSecond(date.toLong()).atZone(zone).toLocalDate()

    private fun marks(flags: Int, edited: Boolean, deleted: Boolean) = buildList {
        if (edited) add(context.getString(R.string.message_edited))
        if (deleted) add(context.getString(R.string.archive_deleted))
        if (flags and SILENT_MARK != 0) add(context.getString(R.string.message_sent_silently))
        if (flags and SCHEDULED_MARK != 0) add(context.getString(R.string.message_was_scheduled))
    }

    private fun archiveLabel(content: ArchiveContent): String? =
        when (content.kind) {
            TdApi.MessageText.CONSTRUCTOR, TdApi.MessageRichMessage.CONSTRUCTOR -> null
            else -> context.getString(messageContentLabel(content.kind) ?: R.string.message_unavailable)
        }
}

private fun TdApi.FormattedText?.toExportText(): ExportText {
    val value = this?.text.orEmpty()
    val spans = this?.entities.orEmpty().mapNotNull { entity ->
        val start = entity.offset
        val end = (start.toLong() + entity.length).coerceAtMost(value.length.toLong()).toInt()
        if (start !in value.indices || end <= start) return@mapNotNull null
        val type = entity.type
        val style = when (type) {
            is TdApi.TextEntityTypeBold -> ExportStyle.Bold
            is TdApi.TextEntityTypeItalic -> ExportStyle.Italic
            is TdApi.TextEntityTypeUnderline -> ExportStyle.Underline
            is TdApi.TextEntityTypeStrikethrough -> ExportStyle.Strike
            is TdApi.TextEntityTypeCode, is TdApi.TextEntityTypePre, is TdApi.TextEntityTypePreCode -> ExportStyle.Code
            is TdApi.TextEntityTypeBlockQuote, is TdApi.TextEntityTypeExpandableBlockQuote -> ExportStyle.Quote
            is TdApi.TextEntityTypeSpoiler -> ExportStyle.Spoiler
            is TdApi.TextEntityTypeTextUrl, is TdApi.TextEntityTypeUrl -> ExportStyle.Link
            else -> return@mapNotNull null
        }
        val url = when (type) {
            is TdApi.TextEntityTypeTextUrl -> safeExportUrl(type.url)
            is TdApi.TextEntityTypeUrl -> safeExportUrl(value.substring(start, end))
            else -> null
        }
        if (style == ExportStyle.Link && url == null) null else ExportSpan(start, end, style, url)
    }
    return ExportText(value, spans)
}
