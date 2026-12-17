package dev.tgclient.archive

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.drinkless.tdlib.TdApi
import org.drinkless.tdlib.TdApi.*

internal object ArchiveCodec {
    fun encode(content: ArchiveContent): ByteArray {
        val bytes = ByteArrayOutputStream()
        val hasPollSnapshot = content.pollOptions.isNotEmpty() || content.pollVoters != null
        DataOutputStream(bytes).use { out ->
            val waveform = content.media?.waveform
            out.writeByte(when {
                waveform != null -> 3
                hasPollSnapshot -> 2
                else -> 1
            })
            out.writeInt(content.kind)
            out.writeString(content.title)
            out.writeBoolean(content.spoiler)
            val text = content.text
            out.writeString(text?.text)
            if (text != null) {
                out.writeInt(text.entities.size)
                for (entity in text.entities) out.writeEntity(entity)
            }
            val media = content.media
            out.writeBoolean(media != null)
            if (media != null) with(out) {
                writeInt(media.width)
                writeInt(media.height)
                writeInt(media.duration)
                writeInt(media.fileId)
                writeString(media.remoteId)
                writeBytesOrNull(media.minithumbnail)
                writeString(media.sourcePath)
                writeString(media.localPath)
                writeInt(media.alternates.size)
                for (file in media.alternates) {
                    writeString(file.remoteId)
                    writeString(file.sourcePath)
                }
            }
            if (waveform != null) out.writeBytesOrNull(waveform)
            if (hasPollSnapshot || waveform != null) with(out) {
                writeInt(content.pollVoters ?: -1)
                writeInt(content.pollOptions.size)
                for (option in content.pollOptions) {
                    writeString(option.text)
                    writeInt(option.voters ?: -1)
                }
            }
        }
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): ArchiveContent = DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        val version = input.readUnsignedByte()
        require(version in 1..3)
        val kind = input.readInt()
        val title = input.readString().orEmpty()
        val spoiler = input.readBoolean()
        val text = input.readString()?.let { FormattedText(it, Array(input.readInt()) { input.readEntity() }) }
        val media = if (input.readBoolean()) with(input) {
            ArchiveMedia(
                readInt(), readInt(), readInt(), readInt(), readString().orEmpty(),
                readBytesOrNull(), readString(), readString(),
                List(readInt()) { ArchiveFile(readString().orEmpty(), readString()) },
                waveform = if (version == 3) readBytesOrNull() else null
            )
        } else null
        val total = if (version >= 2) input.readInt().takeIf { it >= 0 } else null
        val options = if (version >= 2) List(input.readInt()) {
            ArchivePollOption(input.readString().orEmpty(), input.readInt().takeIf { it >= 0 })
        } else emptyList()
        ArchiveContent(kind, text, media, title, spoiler, options, total)
    }

    private fun DataOutputStream.writeEntity(entity: TdApi.TextEntity) {
        writeInt(entity.offset)
        writeInt(entity.length)
        writeInt(entity.type.constructor)
        when (val type = entity.type) {
            is TextEntityTypePreCode -> writeString(type.language)
            is TextEntityTypeTextUrl -> writeString(type.url)
            is TextEntityTypeMentionName -> writeLong(type.userId)
            is TextEntityTypeCustomEmoji -> writeLong(type.customEmojiId)
            is TextEntityTypeMediaTimestamp -> writeInt(type.mediaTimestamp)
            is TextEntityTypeDateTime -> {
                writeInt(type.unixTime)
                val format = type.formattingType as? DateTimeFormattingTypeAbsolute
                writeBoolean(format != null)
                if (format != null) {
                    writeInt(format.timePrecision.constructor)
                    writeInt(format.datePrecision.constructor)
                    writeBoolean(format.showDayOfWeek)
                }
            }
        }
    }

    private fun DataInputStream.readEntity(): TdApi.TextEntity {
        val offset = readInt()
        val length = readInt()
        val type = when (val kind = readInt()) {
            TextEntityTypeMention.CONSTRUCTOR -> TextEntityTypeMention()
            TextEntityTypeHashtag.CONSTRUCTOR -> TextEntityTypeHashtag()
            TextEntityTypeCashtag.CONSTRUCTOR -> TextEntityTypeCashtag()
            TextEntityTypeBotCommand.CONSTRUCTOR -> TextEntityTypeBotCommand()
            TextEntityTypeUrl.CONSTRUCTOR -> TextEntityTypeUrl()
            TextEntityTypeEmailAddress.CONSTRUCTOR -> TextEntityTypeEmailAddress()
            TextEntityTypePhoneNumber.CONSTRUCTOR -> TextEntityTypePhoneNumber()
            TextEntityTypeBankCardNumber.CONSTRUCTOR -> TextEntityTypeBankCardNumber()
            TextEntityTypeTonAddress.CONSTRUCTOR -> TextEntityTypeTonAddress()
            TextEntityTypeBold.CONSTRUCTOR -> TextEntityTypeBold()
            TextEntityTypeItalic.CONSTRUCTOR -> TextEntityTypeItalic()
            TextEntityTypeUnderline.CONSTRUCTOR -> TextEntityTypeUnderline()
            TextEntityTypeStrikethrough.CONSTRUCTOR -> TextEntityTypeStrikethrough()
            TextEntityTypeSpoiler.CONSTRUCTOR -> TextEntityTypeSpoiler()
            TextEntityTypeCode.CONSTRUCTOR -> TextEntityTypeCode()
            TextEntityTypePre.CONSTRUCTOR -> TextEntityTypePre()
            TextEntityTypePreCode.CONSTRUCTOR -> TextEntityTypePreCode(readString().orEmpty())
            TextEntityTypeBlockQuote.CONSTRUCTOR -> TextEntityTypeBlockQuote()
            TextEntityTypeExpandableBlockQuote.CONSTRUCTOR -> TextEntityTypeExpandableBlockQuote()
            TextEntityTypeTextUrl.CONSTRUCTOR -> TextEntityTypeTextUrl(readString().orEmpty())
            TextEntityTypeMentionName.CONSTRUCTOR -> TextEntityTypeMentionName(readLong())
            TextEntityTypeCustomEmoji.CONSTRUCTOR -> TextEntityTypeCustomEmoji(readLong())
            TextEntityTypeMediaTimestamp.CONSTRUCTOR -> TextEntityTypeMediaTimestamp(readInt())
            TextEntityTypeDateTime.CONSTRUCTOR -> {
                val time = readInt()
                val formatting = if (readBoolean()) {
                    DateTimeFormattingTypeAbsolute(readPrecision(), readPrecision(), readBoolean())
                } else DateTimeFormattingTypeRelative()
                TextEntityTypeDateTime(time, formatting)
            }
            else -> error("Unknown archived text entity: $kind")
        }
        return TdApi.TextEntity(offset, length, type)
    }

    private fun DataInputStream.readPrecision() = when (val precision = readInt()) {
        DateTimePartPrecisionNone.CONSTRUCTOR -> DateTimePartPrecisionNone()
        DateTimePartPrecisionShort.CONSTRUCTOR -> DateTimePartPrecisionShort()
        DateTimePartPrecisionLong.CONSTRUCTOR -> DateTimePartPrecisionLong()
        else -> error("Unknown archived date precision: $precision")
    }

    private fun DataOutputStream.writeString(value: String?) = writeBytesOrNull(value?.encodeToByteArray())
    private fun DataInputStream.readString() = readBytesOrNull()?.decodeToString()

    private fun DataOutputStream.writeBytesOrNull(value: ByteArray?) {
        writeInt(value?.size ?: -1)
        if (value != null) write(value)
    }

    private fun DataInputStream.readBytesOrNull(): ByteArray? {
        val size = readInt()
        if (size == -1) return null
        require(size in 0..available())
        return ByteArray(size).also(::readFully)
    }
}
