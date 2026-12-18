package dev.tgclient.demo

import android.content.Context
import dev.tgclient.R
import dev.tgclient.media.VoiceWaveform
import dev.tgclient.td.AccountSlot
import java.io.File as DiskFile
import java.io.IOException
import org.drinkless.tdlib.TdApi.*

internal data class DemoText(
    val people: List<String>,
    val titles: List<String>,
    val folders: List<String>,
    val conversation: List<String>,
    val posts: List<String>,
    val details: List<String>,
    val replies: List<String>
)

internal fun createDemoBackend(
    context: Context, slot: AccountSlot, scope: kotlinx.coroutines.CoroutineScope, inBackground: () -> Boolean
): DemoBackend {
    val directory = slot.demoDirectory(context.filesDir)
    val media = slot.demoMediaDirectory(context.filesDir)
    val storage = DemoStorage(directory)
    return DemoBackend(scope, DemoFiles(media), storage, inBackground = inBackground, log = {
        android.util.Log.d("DemoBackend", it)
    }) {
        for (path in listOf(directory, media)) {
            if (!path.isDirectory && !path.mkdirs()) throw IOException("Could not create demo directory")
        }
        val assets = context.assets
        for (name in assets.list("demo").orEmpty()) {
            val file = DiskFile(media, name)
            if (file.isFile) continue
            val temporary = DiskFile(media, "$name.tmp")
            assets.open("demo/$name").use { input -> temporary.outputStream().use { input.copyTo(it) } }
            if (!temporary.renameTo(file)) throw IOException("Could not unpack demo asset")
        }
        fun strings(id: Int) = context.resources.getStringArray(id).toList()
        DemoText(
            strings(R.array.demo_people), strings(R.array.demo_chat_titles), strings(R.array.demo_folder_names),
            strings(R.array.demo_conversation), strings(R.array.demo_posts), strings(R.array.demo_details),
            strings(R.array.demo_replies)
        )
    }
}

internal class DemoSeed(private val files: DemoFiles, val text: DemoText, now: Int) {
    val users: Map<Long, User> = text.people.mapIndexed { index, name ->
        val id = index + 1L
        val avatarNumber = when (id) {
            DemoMe -> 7
            5L -> 3
            else -> index
        }
        val avatar = files.asset(avatarNumber, "avatar_$avatarNumber.jpg")
        val (first, last) = name.split(' ', limit = 2)
        id to User().apply {
            this.id = id
            firstName = first
            lastName = last
            phoneNumber = "999000000$id"
            usernames = demoUsernames(first, last)
            status = UserStatusOffline(now - index * 1900)
            profilePhoto = ProfilePhoto(id, avatar, avatar, null, false, false)
            isContact = id != DemoMe
            isMutualContact = isContact
            haveAccess = true
            type = UserTypeRegular()
            languageCode = "en"
        }
    }.toMap()
    val chats: Map<Long, DemoChat>
    val folders = text.folders.mapIndexed { index, name ->
        ChatFolderInfo(index + 1, ChatFolderName(formatted(name), false), ChatFolderIcon(listOf("Private", "Groups", "Channels")[index]), -1, false, false)
    }.toTypedArray()
    val group = BasicGroup(DemoTrip, 4, ChatMemberStatusMember(), true, 0)
    val groupInfo = BasicGroupFullInfo().apply {
        description = text.details[14]
        creatorUserId = DemoMe
        members = (DemoMe..4L).map { ChatMember(MessageSenderUser(it), "", DemoMe, now - 86400 * 10, ChatMemberStatusMember()) }.toTypedArray()
        botCommands = emptyArray()
    }
    val channels = (DemoUpdates..DemoPhotos).associateWith { channel ->
        Supergroup().apply {
            id = channel
            usernames = demoUsernames(text.titles[(channel - DemoTrip).toInt()])
            date = now - 86400 * 90
            memberCount = if (channel == DemoUpdates) 348 else 85
            status = ChatMemberStatusMember()
            isChannel = true
        }
    }

    init {
        val mountains = files.asset(11, "photo_mountains.jpg")
        val beach = files.asset(12, "photo_beach.jpg")
        val abstract = files.asset(13, "photo_abstract.jpg")
        val poster = files.asset(14, "photo_poster.jpg")
        val clip = files.asset(15, "video_clip.mp4")
        val videoNote = files.asset(16, "video_note.mp4")
        val voice = files.asset(17, "voice.ogg")
        val voice2 = files.asset(18, "voice2.ogg")
        val notes = files.asset(19, "notes.txt")
        val clipThumbnail = Thumbnail(ThumbnailFormatJpeg(), 256, 144, files.asset(20, "video_clip_thumbnail.jpg"))
        val noteThumbnail = Thumbnail(ThumbnailFormatJpeg(), 192, 192, files.asset(21, "video_note_thumbnail.jpg"))
        val tripVideo = demoVideo(clip, 8, 640, 360, formatted(text.details[6]), thumbnail = clipThumbnail, streaming = true)
        val waveform = VoiceWaveform.encode(IntArray(96) { index -> 4 + (index * 17 + index / 3 * 11) % 25 })
        val privateChats = users.values.map { user ->
            DemoChat(user.id, ChatTypePrivate(user.id), "${user.firstName} ${user.lastName}", user.profilePhoto.small)
        }
        val publicChats = text.titles.mapIndexed { index, title ->
            val id = DemoTrip + index
            val avatar = files.asset(index + 4, "avatar_${index + 4}.jpg")
            DemoChat(id, if (index == 0) ChatTypeBasicGroup(id) else ChatTypeSupergroup(id, true), title, avatar)
        }
        chats = (privateChats + publicChats).associateBy { it.id }

        fun seed(chat: Long, count: Int, unread: Int = 0, message: (index: Int, date: Int) -> DemoMessage) {
            val target = chats.getValue(chat)
            repeat(count) { index ->
                val date = now - (count - index - 1) * (86400 * 4 / count) - (chat % 10).toInt() * 210
                target.messages += message(index, date).copy(id = seedId(chat, index), date = date)
            }
            target.readInbox = target.messages[count - unread - 1].id
        }

        seed(DemoMe, 2) { index, _ ->
            DemoMessage(0, DemoMe, 0, textMessage(text.details[index]))
        }
        seed(DemoAlex, 24, 2) { index, _ ->
            val line = text.conversation[index % text.conversation.size]
            val content = when (index) {
                5 -> demoPhoto(mountains, 1280, 960, formatted(text.details[2]))
                12 -> textMessage("☀️ 🥾")
                16 -> demoVoice(voice, 8, waveform, formatted()) // 8.156 s in the bundled Opus stream.
                23 -> demoVideoNote(videoNote, 6, 384, noteThumbnail)
                else -> textMessage(line)
            }
            DemoMessage(
                0, if (index % 2 == 0 && index !in setOf(16, 22)) DemoMe else DemoAlex, 0, content,
                reply = if (index == 7) seedId(DemoAlex, 5) else 0,
                reactions = when (index) {
                    5 -> mapOf("👍" to listOf(DemoMe))
                    12 -> mapOf("❤" to listOf(DemoAlex))
                    else -> emptyMap()
                }
            )
        }
        seed(3, 21) { index, date ->
            val content = when (index) {
                8 -> demoPhoto(beach, 1280, 960, formatted(text.details[3]))
                9 -> demoPhoto(abstract, 960, 1280, formatted())
                13 -> demoVoice(voice2, 4, waveform, formatted()) // 4.412 s in the bundled Opus stream.
                16 -> demoDocument(notes, "notes.txt", formatted())
                20 -> textMessage(text.details[4])
                else -> textMessage(if (index == 5) text.posts.first() else text.conversation[(index + 4) % text.conversation.size])
            }
            DemoMessage(
                0, if (index % 2 == 0) DemoMe else 3, 0, content,
                album = if (index in 8..9) seedId(3, 8) else 0,
                editDate = if (index == 20) date + 30 else 0,
                forward = if (index == 5) DemoForward(DemoUpdates, seedId(DemoUpdates, 0), 0, date, true) else null
            )
        }
        seed(4, 15) { index, _ ->
            DemoMessage(0, if (index % 2 == 0) 4 else DemoMe, 0,
                textMessage(if (index == 11) text.details[5] else text.conversation[(index + 8) % text.conversation.size]), pinned = index == 11)
        }
        chats.getValue(4).muteUntil = Long.MAX_VALUE
        seed(5, 5) { index, _ -> DemoMessage(0, 5, 0, textMessage(text.conversation[index])) }
        chats.getValue(5).archived = true

        seed(DemoTrip, 38, 5) { index, _ ->
            val sender = if (index >= 33) 2L + index % 3 else 1L + index % 4
            val content = when (index) {
                14 -> demoPhoto(mountains, 1280, 960, formatted(text.details[2]))
                28 -> tripVideo
                35 -> demoPoll(seedId(DemoTrip, index), formatted(text.details[7]), listOf(
                    demoPollOption(0, formatted(text.details[8]), listOf(2L)),
                    demoPollOption(1, formatted(text.details[9]), listOf(3L, 4L)),
                    demoPollOption(2, formatted(text.details[10]))
                ))
                36 -> MessageText(FormattedText(
                    "@demo_reviewer ${text.conversation[10]}",
                    arrayOf(TextEntity(0, 14, TextEntityTypeMention()))
                ), null, null)
                else -> textMessage(text.conversation[(index * 5 + 2) % text.conversation.size])
            }
            DemoMessage(0, sender, 0, content, reply = if (index in listOf(8, 15, 26)) seedId(DemoTrip, index - 1) else 0,
                mention = index == 36)
        }
        seed(DemoUpdates, 20, 3) { index, _ ->
            val content = when (index) {
                10 -> demoPhoto(poster, 1280, 720, formatted(text.details[11]))
                18 -> tripVideo
                19 -> {
                    val post = text.posts.last()
                    val tag = post.indexOf('#')
                    MessageText(FormattedText(post, arrayOf(
                        TextEntity(0, 13, TextEntityTypeBold()),
                        TextEntity(0, 13, TextEntityTypeTextUrl("https://example.invalid/release-notes")),
                        TextEntity(tag, post.length - tag, TextEntityTypeHashtag())
                    )), null, null)
                }
                else -> textMessage(text.posts[index % text.posts.size])
            }
            DemoMessage(0, 0, 0, content, views = 80 + index * 7,
                reactions = if (index % 3 == 1) mapOf("👍" to listOf(2L, 3L), "❤" to listOf(4L)) else emptyMap())
        }
        seed(DemoPhotos, 12, 4) { index, _ ->
            val photo = listOf(mountains, beach, abstract)[index % 3]
            val portrait = photo == abstract
            DemoMessage(0, 0, 0, demoPhoto(photo, if (portrait) 960 else 1280, if (portrait) 1280 else 960,
                formatted(text.details[12])), views = 40 + index * 3)
        }
    }

    private fun seedId(chat: Long, index: Int) = (index + 1) * 1024L + chat * 2
}

private fun demoUsernames(vararg names: String): Usernames {
    val username = names.joinToString("_").lowercase().replace(' ', '_')
    return Usernames(arrayOf(username), emptyArray(), "", emptyArray(), "")
}
