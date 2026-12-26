package dev.tgclient.messages

import dev.tgclient.ui.grouped
import dev.tgclient.td.toFormattedText
import android.content.Context
import dev.tgclient.R
import dev.tgclient.archive.ArchiveContent
import dev.tgclient.chats.messageContentLabel
import dev.tgclient.chats.summaryLabel
import dev.tgclient.chats.preview
import dev.tgclient.chats.previewText
import dev.tgclient.chats.stickerLabel
import dev.tgclient.stickers.StickerContent
import dev.tgclient.stickers.toStickerContent
import dev.tgclient.chats.singleLine
import dev.tgclient.files.FileRepository
import dev.tgclient.media.loopingMedia
import dev.tgclient.media.VoiceSamples
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import dev.tgclient.ui.ClockFormat
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.collections.immutable.toPersistentList
import org.drinkless.tdlib.TdApi

internal class MessageClock(
    private val context: Context,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val locale: Locale = context.resources.configuration.locales[0]
) {
    private val today = LocalDate.now(zone)
    private val time = ClockFormat.timeFormatter(locale).withZone(zone)
    private val weekday = DateTimeFormatter.ofPattern("EEEE", locale)
    private val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)

    fun day(seconds: Int): LocalDate = Instant.ofEpochSecond(seconds.toLong()).atZone(zone).toLocalDate()
    fun time(seconds: Int): String = time.format(Instant.ofEpochSecond(seconds.toLong()))

    fun dateTime(seconds: Int): String =
        context.getString(R.string.media_date_time, date.format(day(seconds)), time(seconds))

    fun dayLabel(day: LocalDate): String = when {
        day == today -> context.getString(R.string.message_today)
        day == today.minusDays(1) -> context.getString(R.string.message_yesterday)
        day > today.minusDays(7) && day < today -> weekday.format(day)
        else -> date.format(day)
    }
}

internal class MessageFormatting(
    private val context: Context,
    private val files: FileRepository,
    private val dispatchRichAction: (() -> Unit) -> Unit = { it() }
) {
    private val spoilerMask = context.getString(R.string.message_spoiler_mask).first()

    fun preview(content: TdApi.MessageContent): String =
        singleLine(content.formattedText()?.previewText(context).orEmpty()).ifBlank { content.preview(context) }

    fun quotePreview(quote: TdApi.TextQuote?): String = singleLine(quote?.text?.previewText(context).orEmpty())

    /** The shown text (spoilers stay hidden) and the plain fragment to find in the original. */
    fun quote(quote: TdApi.TextQuote): Pair<String, QuoteRange>? {
        val rich = quote.richTexts.orEmpty()
        val text = if (rich.isEmpty()) quote.text else rich.map { it.toFormattedText() }.reduce { joined, part ->
            val shift = joined.text.length + 1
            TdApi.FormattedText(joined.text + "\n" + part.text, joined.entities + part.entities.map {
                TdApi.TextEntity(it.offset + shift, it.length, it.type)
            })
        }
        if (text?.text.isNullOrBlank()) return null
        return text.previewText(context).trim() to QuoteRange(text.text, quote.position)
    }

    fun quote(quote: TdApi.InputTextQuote): Pair<String, QuoteRange> =
        quote.text.previewText(context) to QuoteRange(quote.text.text, quote.position)

    fun body(
        content: TdApi.MessageContent,
        album: Boolean,
        revealed: Set<Int>,
        messageId: Long? = null,
        reveal: (Int) -> Unit
    ): MessageBody {
        val service = serviceLabel(content)
        if (service != null) return MessageBody(MessageKind.Service, title = service)

        val formatted = content.formattedText()
        val copy = formatted?.text.orEmpty()
        if (content is TdApi.MessageRichMessage) {
            val mapper = RichBlockMapper({ RichBlockText(it, spoilerMask, dispatchRichAction) }, ::viewerImage, files::track)
            return MessageBody(MessageKind.Text, copyText = copy, richPage = mapper.map(content.message))
        }
        if (content is TdApi.MessagePaidMedia && content.media.isNotEmpty() && content.media.none { it is TdApi.PaidMediaPreview }) {
            val mapper = RichBlockMapper({ RichBlockText(it, spoilerMask, dispatchRichAction) }, ::viewerImage, files::track)
            return MessageBody(MessageKind.Text, copyText = copy, richPage = mapper.map(content))
        }
        val blocks = formatMessageText(formatted, spoilerMask, revealed, timestampSourceId = messageId, reveal = reveal)
        return when (content) {
            is TdApi.MessagePaidMedia -> MessageBody(MessageKind.Other, blocks, copyText = copy, locked = lockedMedia(content))
            is TdApi.MessageText -> MessageBody(
                MessageKind.Text, blocks, web = content.linkPreview?.let(::webPreview), copyText = copy
            )
            is TdApi.MessagePhoto -> MessageBody(
                MessageKind.Photo, blocks, image = viewerImage(content, album), copyText = copy
            )
            is TdApi.MessageVideo -> MessageBody(
                MessageKind.Video, blocks, image = viewerImage(content, album), copyText = copy
            )
            is TdApi.MessageAnimation -> MessageBody(
                MessageKind.Animation, blocks, image = viewerImage(content, album), copyText = copy
            )
            is TdApi.MessageVoiceNote -> with(content.voiceNote) {
                files.track(voice)
                MessageBody(
                    MessageKind.Voice, blocks, copyText = copy,
                    voice = VoiceContent(voice.id, duration * 1000L, VoiceSamples(waveform), content.isListened)
                )
            }
            is TdApi.MessageVideoNote -> with(content.videoNote) {
                if (content.isSecret) {
                    MessageBody(MessageKind.Circle, title = context.getString(R.string.video_note))
                } else {
                    files.track(video)
                    MessageBody(
                        MessageKind.Circle,
                        videoNote = VideoNoteContent(
                            video.id, duration * 1000L,
                            image(length, length, thumbnail?.file, minithumbnail, R.string.video_note),
                            content.isViewed
                        )
                    )
                }
            }
            is TdApi.MessageSticker -> MessageBody(
                MessageKind.Sticker, sticker = content.sticker.toStickerContent(files)
            )
            is TdApi.MessageAnimatedEmoji -> {
                val animated = content.animatedEmoji
                val sticker = animated.sticker?.toStickerContent(files)
                    ?: StickerContent(content.emoji, 0, 0, 0L, null, null)
                MessageBody(
                    MessageKind.Sticker,
                    copyText = content.emoji,
                    sticker = sticker.copy(
                        emoji = content.emoji,
                        width = animated.stickerWidth.takeIf { it > 0 } ?: sticker.width,
                        height = animated.stickerHeight.takeIf { it > 0 } ?: sticker.height,
                        setId = 0L,
                        animatedEmoji = true
                    )
                )
            }
            is TdApi.MessageDocument -> with(content.document) {
                MessageBody(
                    MessageKind.Document, blocks, copyText = copy, image = viewerImage(content, album),
                    attachment = attachment(document, fileName, mimeType)
                )
            }
            is TdApi.MessageAudio -> with(content.audio) {
                val attribution = listOf(title.takeUnless { it == fileName }.orEmpty(), performer)
                    .filter(String::isNotBlank).joinToString(" - ")
                val detail = if (attribution.isBlank()) duration(duration) else {
                    context.getString(R.string.message_audio_detail, attribution, duration(duration))
                }
                MessageBody(
                    MessageKind.Audio, blocks, copyText = copy,
                    attachment = attachment(audio, fileName, mimeType).copy(detail = detail),
                    audioDurationMs = duration * 1000L, sourceMessageId = messageId ?: 0L
                )
            }
            is TdApi.MessageLocation -> location(content.location.latitude, content.location.longitude)
            is TdApi.MessageLiveLocation -> MessageBody(
                MessageKind.Location, title = content.summaryLabel(context), summaryIcon = R.drawable.ic_profile_place,
                detail = with(content.location.location) {
                    context.getString(R.string.message_location_coordinates, latitude, longitude)
                }
            )
            is TdApi.MessageVenue -> MessageBody(MessageKind.Location, title = content.summaryLabel(context), summaryIcon = R.drawable.ic_profile_place)
            is TdApi.MessageContact -> MessageBody(MessageKind.Contact, title = content.summaryLabel(context), summaryIcon = R.drawable.ic_profile_person)
            is TdApi.MessagePoll -> MessageBody(
                MessageKind.Poll, copyText = content.poll.question.text,
                poll = content.toPollState { formatMessageText(it, spoilerMask, revealed, reveal = reveal) }
            )
            else -> MessageBody(
                MessageKind.Other, blocks, title = content.summaryLabel(context), copyText = copy,
                summaryIcon = summaryIcon(content.constructor)
            )
        }
    }

    private fun lockedMedia(content: TdApi.MessagePaidMedia): LockedMedia {
        val previews = content.media.filterIsInstance<TdApi.PaidMediaPreview>()
        val first = previews.firstOrNull()
        val aspect = if (first != null && first.width > 0 && first.height > 0) first.width.toFloat() / first.height else 1.4f
        return LockedMedia(
            content.starCount,
            MediaImage(null, first?.minithumbnail?.data?.let(::MiniImage), aspect, R.string.paid_media),
            listOfNotNull(
                content.media.size.takeIf { it > 1 }?.let {
                    context.resources.getQuantityString(R.plurals.stars_media_items, it, it.grouped())
                },
                first?.duration?.takeIf { it > 0 && content.media.size == 1 }?.let(::duration)
            ).joinToString(" · ")
        )
    }

    fun archivedBody(content: ArchiveContent, revealed: Set<Int>, reveal: (Int) -> Unit): MessageBody {
        if (content.kind == TdApi.MessagePoll.CONSTRUCTOR) {
            val original = content.text
            val prefix = context.getString(R.string.poll_preview, "")
            val text = TdApi.FormattedText(
                prefix + original?.text.orEmpty(), original?.entities?.map {
                    TdApi.TextEntity(it.offset + prefix.length, it.length, it.type)
                }?.toTypedArray() ?: emptyArray()
            )
            val blocks = formatMessageText(text, spoilerMask, revealed, reveal = reveal).toPersistentList().builder()
            for (option in content.pollOptions) {
                val label = option.voters?.let { context.getString(R.string.poll_export_option, option.text, it.grouped()) }
                    ?: option.text
                blocks.addAll(formatMessageText(TdApi.FormattedText(label, emptyArray()), spoilerMask, revealed, reveal = reveal))
            }
            return MessageBody(MessageKind.Poll, blocks.build(), copyText = original?.text.orEmpty())
        }
        val (kind, label) = when (content.kind) {
            TdApi.MessageText.CONSTRUCTOR, TdApi.MessageRichMessage.CONSTRUCTOR -> MessageKind.Text to null
            TdApi.MessagePhoto.CONSTRUCTOR, TdApi.MessageExpiredPhoto.CONSTRUCTOR -> MessageKind.Photo to R.string.photo
            TdApi.MessageVideo.CONSTRUCTOR, TdApi.MessageExpiredVideo.CONSTRUCTOR -> MessageKind.Video to R.string.video
            TdApi.MessageAnimation.CONSTRUCTOR -> MessageKind.Animation to R.string.animation
            TdApi.MessageVoiceNote.CONSTRUCTOR, TdApi.MessageExpiredVoiceNote.CONSTRUCTOR ->
                MessageKind.Voice to R.string.voice_note
            TdApi.MessageVideoNote.CONSTRUCTOR, TdApi.MessageExpiredVideoNote.CONSTRUCTOR ->
                MessageKind.Circle to R.string.video_note
            TdApi.MessageDocument.CONSTRUCTOR -> MessageKind.Document to R.string.file
            TdApi.MessageAudio.CONSTRUCTOR -> MessageKind.Audio to R.string.audio
            TdApi.MessageSticker.CONSTRUCTOR -> MessageKind.Sticker to R.string.sticker
            TdApi.MessageLocation.CONSTRUCTOR, TdApi.MessageLiveLocation.CONSTRUCTOR, TdApi.MessageVenue.CONSTRUCTOR ->
                MessageKind.Location to R.string.location
            TdApi.MessageContact.CONSTRUCTOR -> MessageKind.Contact to R.string.contact
            TdApi.MessageStory.CONSTRUCTOR -> MessageKind.Other to R.string.story
            TdApi.MessageGame.CONSTRUCTOR -> MessageKind.Other to R.string.game
            TdApi.MessagePaidMedia.CONSTRUCTOR -> MessageKind.Other to R.string.paid_media
            else -> MessageKind.Other to (messageContentLabel(content.kind) ?: R.string.message_unavailable)
        }
        val media = content.media
        val path = media?.localPath
        val hasViewer = kind == MessageKind.Photo || kind == MessageKind.Video || kind == MessageKind.Animation
        val image = if (media != null && label != null &&
            (media.minithumbnail != null || path != null && (hasViewer || kind == MessageKind.Circle))
        ) {
            val aspect = if (media.width > 0 && media.height > 0) media.width.toFloat() / media.height else 1f
            MediaImage(
                null, media.minithumbnail?.let(::MiniImage), aspect.coerceIn(0.65f, 2.4f), label,
                hasSpoiler = content.spoiler,
                archivedPath = path.takeIf { kind == MessageKind.Photo },
                archivedVideo = path.takeIf {
                    kind == MessageKind.Circle || kind == MessageKind.Video || kind == MessageKind.Animation
                },
                originalAspectRatio = aspect
            )
        } else null
        return MessageBody(
            kind, formatMessageText(content.text, spoilerMask, revealed, reveal = reveal), image,
            title = when {
                kind == MessageKind.Sticker -> stickerLabel(context, content.title)
                content.title.isNotBlank() -> content.title
                image == null && label != null && !(path != null && kind == MessageKind.Voice) -> context.getString(label)
                else -> ""
            },
            detail = media?.duration?.takeIf { it > 0 }?.let(::duration).orEmpty(),
            copyText = content.text?.text.orEmpty(),
            voice = media?.takeIf { path != null && kind == MessageKind.Voice }?.let {
                VoiceContent(it.fileId, it.duration * 1000L, it.waveform?.let(::VoiceSamples), listened = true)
            },
            videoNote = media?.takeIf { path != null && kind == MessageKind.Circle }?.let {
                VideoNoteContent(it.fileId, it.duration * 1000L, checkNotNull(image), viewed = true)
            },
            archivedPath = path,
            attachment = media?.localPath?.takeIf { kind == MessageKind.Document || kind == MessageKind.Audio }
                ?.let { path -> FileAttachment(name = content.title, path = path) },
            summaryIcon = if (kind == MessageKind.Other) summaryIcon(content.kind) else null
        )
    }

    private fun location(latitude: Double, longitude: Double) = MessageBody(
        MessageKind.Location, title = context.getString(R.string.message_location_coordinates, latitude, longitude),
        summaryIcon = R.drawable.ic_profile_place
    )

    fun viewerImage(content: TdApi.MessageContent, album: Boolean): MediaImage? = when (content) {
        is TdApi.MessagePhoto -> photo(content.photo, album, content.hasSpoiler, content.isSecret)
        is TdApi.MessageVideo -> with(content.video) {
            image(
                width, height, thumbnail?.file.takeUnless { content.isSecret },
                minithumbnail, R.string.video, duration(duration), content.hasSpoiler || content.isSecret
            )
        }
        is TdApi.MessageAnimation -> with(content.animation) {
            image(
                width, height, thumbnail?.takeIf { !content.isSecret && it.format !is TdApi.ThumbnailFormatMpeg4 }?.file,
                minithumbnail, R.string.animation, duration(duration), content.hasSpoiler || content.isSecret
            ).copy(loop = if (content.isSecret) null else loopingMedia(files))
        }
        is TdApi.MessageDocument -> with(content.document) {
            thumbnail?.let { image(it.width, it.height, it.file, minithumbnail, R.string.file) }
                ?: minithumbnail?.let { image(it.width, it.height, null, it, R.string.file) }
        }
        else -> null
    }

    private fun webPreview(preview: TdApi.LinkPreview): WebPreview? {
        val image = when (val type = preview.type) {
            is TdApi.LinkPreviewTypeArticle -> type.photo?.let { photo(it, album = false, spoiler = false, secret = false) }
            is TdApi.LinkPreviewTypePhoto -> photo(type.photo, album = false, spoiler = false, secret = false)
            is TdApi.LinkPreviewTypeApp -> photo(type.photo, album = false, spoiler = false, secret = false)
            is TdApi.LinkPreviewTypeVideo -> type.cover?.let { photo(it, album = false, spoiler = false, secret = false) }
                ?: type.video.thumbnail?.let { thumbnail(it, type.video.minithumbnail) }
            is TdApi.LinkPreviewTypeAnimation -> type.animation.thumbnail?.let { thumbnail(it, type.animation.minithumbnail) }
            is TdApi.LinkPreviewTypeEmbeddedVideoPlayer ->
                type.thumbnail?.let { photo(it, album = false, spoiler = false, secret = false) }
            is TdApi.LinkPreviewTypeEmbeddedAnimationPlayer ->
                type.thumbnail?.let { photo(it, album = false, spoiler = false, secret = false) }
            is TdApi.LinkPreviewTypeChat -> type.photo?.let { chatPhoto(it) }
            is TdApi.LinkPreviewTypeUser -> type.photo?.let { chatPhoto(it) }
            else -> null
        }
        val description = preview.description?.text.orEmpty().trim()
        val result = WebPreview(
            singleLine(preview.siteName), singleLine(preview.title), browserUrl(preview.url), description, image,
            largeImage = image != null && preview.hasLargeMedia && preview.showLargeMedia,
            imageAbove = preview.showMediaAboveDescription
        )
        return result.takeIf { it.site.isNotEmpty() || it.title.isNotEmpty() || it.description.isNotEmpty() || image != null }
    }

    private fun thumbnail(thumbnail: TdApi.Thumbnail, mini: TdApi.Minithumbnail?): MediaImage? = when (thumbnail.format) {
        is TdApi.ThumbnailFormatJpeg, is TdApi.ThumbnailFormatPng, is TdApi.ThumbnailFormatWebp ->
            image(thumbnail.width, thumbnail.height, thumbnail.file, mini, R.string.photo)
        else -> null // Video and animated thumbnails are not decoded here.
    }

    private fun chatPhoto(photo: TdApi.ChatPhoto): MediaImage? {
        val size = photo.sizes.maxByOrNull { it.width } ?: return null
        return image(size.width, size.height, size.photo, photo.minithumbnail, R.string.photo)
    }

    private fun photo(photo: TdApi.Photo, album: Boolean, spoiler: Boolean, secret: Boolean): MediaImage {
        val largest = photo.sizes.maxByOrNull { it.width.toLong() * it.height }
        val displayWidth = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
        fun fileForWidth(target: Int): TdApi.File? = photo.sizes.asSequence()
            .filter { it.width >= target }
            .minByOrNull { it.width }?.photo ?: largest?.photo
        val wide = fileForWidth(displayWidth * 82 / 100).takeUnless { secret }
        val tile = if (album) fileForWidth(displayWidth * 45 / 100).takeUnless { secret } else wide
        val full = largest?.photo?.takeIf { it.id == tile?.id || it.id == wide?.id }
        if (full != null) files.track(full)
        return image(
            largest?.width ?: photo.minithumbnail?.width ?: 1,
            largest?.height ?: photo.minithumbnail?.height ?: 1,
            tile, photo.minithumbnail, R.string.photo,
            hasSpoiler = spoiler || secret, wideFileId = if (album) track(wide) else null,
            fullSizeFileId = full?.id
        )
    }

    private fun attachment(file: TdApi.File, name: String, mime: String): FileAttachment {
        files.track(file)
        return FileAttachment(
            fileId = file.id,
            name = name,
            mime = mime,
            size = file.size.takeIf { it > 0 } ?: file.expectedSize
        )
    }

    fun trackUpload(file: TdApi.File): Int {
        files.track(file)
        return file.id
    }

    private fun track(file: TdApi.File?): Int? {
        if (file == null) return null
        if (file.local.isDownloadingCompleted) files.track(file)
        return file.id.takeIf { file.local.canBeDownloaded || file.local.isDownloadingCompleted }
    }

    private fun image(
        width: Int,
        height: Int,
        file: TdApi.File?,
        mini: TdApi.Minithumbnail?,
        description: Int,
        duration: String? = null,
        hasSpoiler: Boolean = false,
        wideFileId: Int? = null,
        fullSizeFileId: Int? = null
    ): MediaImage {
        val ratio = width.coerceAtLeast(1).toFloat() / height.coerceAtLeast(1)
        return MediaImage(
            track(file), mini?.let { MiniImage(it.data) }, ratio.coerceIn(0.65f, 1.9f),
            description, duration, hasSpoiler, wideFileId, originalAspectRatio = ratio, fullSizeFileId = fullSizeFileId
        )
    }

    private fun duration(seconds: Int): String {
        if (seconds < 3600) return context.getString(R.string.message_duration, seconds / 60, seconds % 60)
        return context.getString(R.string.message_duration_hours, seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    private fun serviceLabel(content: TdApi.MessageContent): String? {
        val id = when (content) {
            is TdApi.MessageChatChangeTitle ->
                return context.getString(R.string.message_title_changed, singleLine(content.title))
            is TdApi.MessageChatJoinByLink, is TdApi.MessageChatJoinByRequest,
            is TdApi.MessageChatJoinFromCommunity -> R.string.message_joined
            is TdApi.MessageChatAddMembers -> if (content.memberUserIds.size == 1) R.string.message_joined else R.string.chat_joined
            is TdApi.MessageChatDeleteMember -> R.string.chat_left
            is TdApi.MessageBasicGroupChatCreate, is TdApi.MessageSupergroupChatCreate -> R.string.chat_created
            is TdApi.MessageChatChangePhoto -> R.string.chat_photo_changed
            is TdApi.MessageChatDeletePhoto -> R.string.message_photo_removed
            is TdApi.MessagePollOptionAdded -> return context.getString(
                R.string.poll_option_added, singleLine(content.text.previewText(context))
            )
            is TdApi.MessagePollOptionDeleted -> return context.getString(
                R.string.poll_option_deleted, singleLine(content.text.previewText(context))
            )
            is TdApi.MessagePinMessage -> R.string.message_pinned
            is TdApi.MessageChatUpgradeFrom, is TdApi.MessageChatUpgradeTo -> R.string.message_chat_upgraded
            is TdApi.MessageChatSetBackground -> R.string.message_background_changed
            is TdApi.MessageChatSetTheme -> R.string.message_theme_changed
            is TdApi.MessageChatSetMessageAutoDeleteTime -> R.string.message_auto_delete_changed
            is TdApi.MessageForumTopicCreated -> R.string.message_topic_created
            is TdApi.MessageForumTopicEdited, is TdApi.MessageForumTopicIsClosedToggled,
            is TdApi.MessageForumTopicIsHiddenToggled -> R.string.message_topic_changed
            is TdApi.MessageContactRegistered -> R.string.message_contact_registered
            is TdApi.MessageVideoChatStarted -> R.string.message_video_chat_started
            is TdApi.MessageVideoChatEnded -> R.string.message_video_chat_ended
            is TdApi.MessageScreenshotTaken -> R.string.message_screenshot
            else -> return null
        }
        return context.getString(id)
    }
}

internal fun TdApi.MessageContent.formattedText(): TdApi.FormattedText? = when (this) {
    is TdApi.MessageText -> text
    is TdApi.MessageRichMessage -> message.toFormattedText()
    is TdApi.MessagePhoto -> caption
    is TdApi.MessageVideo -> caption
    is TdApi.MessageAnimation -> caption
    is TdApi.MessageAudio -> caption
    is TdApi.MessageDocument -> caption
    is TdApi.MessageVoiceNote -> caption
    is TdApi.MessagePaidMedia -> caption
    is TdApi.MessageWidget -> caption
    is TdApi.MessageInvoice -> paidMediaCaption
    else -> null
}

private fun summaryIcon(kind: Int): Int = when (kind) {
    TdApi.MessageCall.CONSTRUCTOR, TdApi.MessageGroupCall.CONSTRUCTOR -> R.drawable.ic_profile_phone
    TdApi.MessageVideoChatScheduled.CONSTRUCTOR, TdApi.MessageInviteVideoChatParticipants.CONSTRUCTOR,
    TdApi.MessageExpiredVideo.CONSTRUCTOR, TdApi.MessageExpiredVideoNote.CONSTRUCTOR -> R.drawable.ic_video_note
    TdApi.MessageExpiredVoiceNote.CONSTRUCTOR -> R.drawable.ic_audio
    TdApi.MessageExpiredPhoto.CONSTRUCTOR, TdApi.MessageSuggestProfilePhoto.CONSTRUCTOR -> R.drawable.ic_attach
    TdApi.MessageDice.CONSTRUCTOR, TdApi.MessageStakeDice.CONSTRUCTOR,
    TdApi.MessageGame.CONSTRUCTOR, TdApi.MessageGameScore.CONSTRUCTOR -> R.drawable.ic_folder_game
    TdApi.MessageGift.CONSTRUCTOR, TdApi.MessageUpgradedGift.CONSTRUCTOR,
    TdApi.MessageGiftedStars.CONSTRUCTOR, TdApi.MessageGiftedGrams.CONSTRUCTOR,
    TdApi.MessageGiftedPremium.CONSTRUCTOR, TdApi.MessagePremiumGiftCode.CONSTRUCTOR,
    TdApi.MessageGiveaway.CONSTRUCTOR, TdApi.MessageGiveawayCreated.CONSTRUCTOR,
    TdApi.MessageGiveawayCompleted.CONSTRUCTOR, TdApi.MessageGiveawayWinners.CONSTRUCTOR,
    TdApi.MessageGiveawayPrizeStars.CONSTRUCTOR -> R.drawable.ic_folder_party
    TdApi.MessageInvoice.CONSTRUCTOR, TdApi.MessagePaymentSuccessful.CONSTRUCTOR,
    TdApi.MessagePaymentSuccessfulBot.CONSTRUCTOR, TdApi.MessagePaymentRefunded.CONSTRUCTOR,
    TdApi.MessagePaidMedia.CONSTRUCTOR, TdApi.MessageTonWalletTransfer.CONSTRUCTOR -> R.drawable.ic_folder_money
    TdApi.MessageStory.CONSTRUCTOR -> R.drawable.ic_folder_note
    TdApi.MessagePollOptionAdded.CONSTRUCTOR, TdApi.MessagePollOptionDeleted.CONSTRUCTOR,
    TdApi.MessageChecklist.CONSTRUCTOR, TdApi.MessageChecklistTasksDone.CONSTRUCTOR,
    TdApi.MessageChecklistTasksAdded.CONSTRUCTOR -> R.drawable.ic_folder_unread
    TdApi.MessageAnimatedEmoji.CONSTRUCTOR -> R.drawable.ic_folder_favorite
    else -> R.drawable.ic_profile_info
}
