package dev.tgclient.demo

import java.io.File as DiskFile
import java.io.IOException
import org.drinkless.tdlib.TdApi.*

internal class DemoFiles(private val directory: DiskFile) {
    private val byId = mutableMapOf<Int, File>()
    private var nextId = 100

    fun get(id: Int) = byId[id]
    fun all() = byId.values.toList()

    fun asset(id: Int, name: String): File = register(id, name)

    fun register(id: Int, name: String): File {
        require(name == DiskFile(name).name)
        val disk = DiskFile(directory, name)
        val size = disk.length()
        nextId = maxOf(nextId, id + 1)
        return File(
            id, size, size,
            LocalFile(disk.absolutePath, false, false, false, true, 0, size, size),
            RemoteFile("demo-$id", "demo-$id", false, true, size)
        ).also { byId[id] = it }
    }

    fun map(request: GetMapThumbnailFile): File {
        val id = nextId++
        val name = "map-$id.png"
        drawDemoMap(request, DiskFile(directory, name))
        return register(id, name)
    }

    // Only the app's staged recordings and picker copies reach this path.
    fun import(input: InputFile): File? = when (input) {
        is InputFileId -> get(input.id)
        is InputFileLocal -> {
            val source = DiskFile(input.path)
            val id = nextId++
            val name = "upload-$id" + source.extension.take(12).takeIf { it.isNotBlank() }?.let { ".$it" }.orEmpty()
            val destination = DiskFile(directory, name)
            try {
                source.copyTo(destination, overwrite = true)
                register(id, name)
            } catch (_: IOException) {
                destination.delete()
                null
            }
        }
        else -> null
    }
}

internal fun demoPhoto(file: File, width: Int, height: Int, caption: FormattedText, spoiler: Boolean = false) =
    MessagePhoto(Photo(false, null, arrayOf(PhotoSize("x", file, width, height, intArrayOf()))), null, caption, false, spoiler, false)

internal fun demoVideo(
    file: File, duration: Int, width: Int, height: Int, caption: FormattedText, spoiler: Boolean = false,
    thumbnail: Thumbnail? = null, streaming: Boolean = false
) =
    MessageVideo(
        Video(duration, width, height, DiskFile(file.local.path).name, "video/mp4", false, streaming, null, thumbnail, file),
        emptyArray(), emptyArray(), null, 0, caption, false, spoiler, false
    )

internal fun demoAnimation(
    file: File, duration: Int, width: Int, height: Int, caption: FormattedText, thumbnail: Thumbnail? = null
) = MessageAnimation(
    Animation(duration, width, height, DiskFile(file.local.path).name, "video/mp4", false, null, thumbnail, file), caption, false, false, false
)

internal fun demoVoice(file: File, duration: Int, waveform: ByteArray, caption: FormattedText) =
    MessageVoiceNote(VoiceNote(duration, waveform, "audio/ogg", null, file), caption, true)

internal fun demoVideoNote(file: File, duration: Int, length: Int, thumbnail: Thumbnail? = null) =
    MessageVideoNote(VideoNote(duration, byteArrayOf(), length, null, thumbnail, null, file), true, false)

internal fun demoDocument(file: File, name: String, caption: FormattedText): MessageDocument {
    val mimeType = if (name.endsWith(".pdf", ignoreCase = true)) "application/pdf" else ""
    return MessageDocument(Document(name, mimeType, null, null, file), caption)
}

internal fun demoPoll(
    id: Long, question: FormattedText, options: List<PollOption>, description: FormattedText = formatted(),
    anonymous: Boolean = false, multiple: Boolean = false, revote: Boolean = true,
    type: PollType = PollTypeRegular(), addOptions: Boolean = false,
    closed: Boolean = false
): MessagePoll {
    val total = options.flatMap { option -> option.recentVoterIds.map { (it as MessageSenderUser).userId } }.distinct().size
    val counted = options.map { option ->
        PollOption(
            option.id, option.text, null, option.recentVoterIds.size,
            if (total == 0) 0 else option.recentVoterIds.size * 100 / total,
            option.recentVoterIds, option.isChosen, false, null, 0
        )
    }
    val poll = Poll().apply {
        this.id = id
        this.question = question
        this.options = counted.toTypedArray()
        totalVoterCount = total
        recentVoterIds = emptyArray()
        canGetVoters = !anonymous
        canSeeResults = true
        isAnonymous = anonymous
        allowsMultipleAnswers = multiple
        allowsRevoting = revote
        countryCodes = emptyArray()
        optionOrder = intArrayOf()
        this.type = type
        isClosed = closed
    }
    return MessagePoll(poll, description, null, addOptions)
}

internal fun demoPollOption(id: Int, text: FormattedText, voters: List<Long> = emptyList()) =
    PollOption(id.toString(), text, null, voters.size, 0, voters.map(::MessageSenderUser).toTypedArray(), DemoMe in voters, false, null, 0)
