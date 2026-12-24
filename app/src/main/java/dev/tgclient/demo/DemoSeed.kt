package dev.tgclient.demo

import android.content.Context
import dev.tgclient.R
import dev.tgclient.media.VoiceWaveform
import dev.tgclient.td.AccountSlot
import dev.tgclient.webapps.DEMO_WEB_APP
import java.io.File as DiskFile
import java.io.IOException
import org.drinkless.tdlib.TdApi.*

internal class DemoText(strings: (Int) -> List<String>) {
    val people = strings(R.array.demo_people)
    val titles = strings(R.array.demo_chat_titles)
    val folders = strings(R.array.demo_folder_names)
    val details = strings(R.array.demo_details)
    val replies = strings(R.array.demo_replies)
    private val bot = strings(R.array.demo_bot_text)
    val botName = bot[0]
    val botDescription = bot[1]
    val botInlineMessage = bot[2]
    val botReplyMessage = bot[3]
    val botPlaceholder = bot[4]
    val botCallback = bot[5]
    val botAlert = bot[6]
    val botCopy = bot[7]
    val botReply = bot[8]
    val botButtons = strings(R.array.demo_bot_buttons)
    val botCommandDescriptions = strings(R.array.demo_bot_command_descriptions)
    val conversations = listOf(
        DemoMe to R.array.demo_saved,
        DemoAlex to R.array.demo_alex,
        3L to R.array.demo_sam,
        4L to R.array.demo_jordan,
        5L to R.array.demo_taylor,
        6L to R.array.demo_rowan,
        7L to R.array.demo_casey,
        DemoTrip to R.array.demo_walks,
        DemoUpdates to R.array.demo_updates,
        DemoPhotos to R.array.demo_photos,
        DemoNews to R.array.demo_news,
        DemoStudio to R.array.demo_studio,
        DemoReading to R.array.demo_reading,
        DemoDiscussion to R.array.demo_discussion
    ).associate { (id, resource) -> id to strings(resource) }
}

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
        DemoText { context.resources.getStringArray(it).toList() }
    }
}

internal class DemoSeed(private val files: DemoFiles, val text: DemoText, private val now: Int) {
    val users = text.people.mapIndexed { index, name ->
        val id = index + 1L
        val avatar = files.asset(index + 1, "avatar_${index + 1}.jpg")
        id to User().apply {
            this.id = id
            firstName = name.substringBefore(' ')
            lastName = name.substringAfter(' ')
            phoneNumber = ""
            // The last person has none, as many real accounts do.
            usernames = if (index == text.people.lastIndex) null else demoUsernames(name)
            status = if (id in 1L..3L) UserStatusOnline(now + 3600) else UserStatusOffline(now - index * 1900)
            profilePhoto = ProfilePhoto(id, avatar, avatar, null, false, false)
            isContact = id != DemoMe
            isMutualContact = isContact
            haveAccess = true
            type = UserTypeRegular()
            languageCode = "en"
        }
    }.toMap() + (DemoBot to User().apply {
        id = DemoBot
        firstName = text.botName
        lastName = ""
        phoneNumber = ""
        usernames = demoUsernames("demo_bot")
        status = UserStatusEmpty()
        haveAccess = true
        type = UserTypeBot()
        languageCode = "en"
    })
    val createdDescriptions = mutableMapOf<Long, String>()
    private val groupMembers = mapOf(
        DemoTrip to listOf(1L, 2L, 3L, 4L),
        DemoStudio to listOf(1L, 3L, 4L, 6L),
        DemoReading to listOf(1L, 2L, 5L, 7L),
        DemoDiscussion to listOf(1L, 2L, 6L, 7L)
    )
    val groups = groupMembers.mapValues { (id, members) ->
        BasicGroup(id, members.size, ChatMemberStatusMember(), true, 0)
    }.toMutableMap()
    val groupInfo = groupMembers.mapValues { (id, members) ->
        BasicGroupFullInfo().apply {
            description = description(id)
            creatorUserId = DemoMe
            this.members = members.map {
                ChatMember(MessageSenderUser(it), "", DemoMe, now - 86_400 * 10, ChatMemberStatusMember())
            }.toTypedArray()
            botCommands = emptyArray()
        }
    }.toMutableMap()
    val channels = mapOf(DemoUpdates to 348, DemoPhotos to 126, DemoNews to 582).mapValues { (id, audience) ->
        Supergroup().apply {
            this.id = id
            usernames = demoUsernames(title(id))
            date = now - 86_400 * 90
            memberCount = audience
            status = ChatMemberStatusMember()
            isChannel = true
            hasLinkedChat = id == DemoNews
        }
    }.toMutableMap()
    var folders = text.folders.zip(listOf("Private", "Work", "Channels")).mapIndexed { index, (name, icon) ->
        ChatFolderInfo(index + 1, ChatFolderName(formatted(name), false), ChatFolderIcon(icon), -1, false, false)
    }.toTypedArray()
    val chats: MutableMap<Long, DemoChat> = linkedMapOf<Long, DemoChat>().apply {
        for (user in users.values) {
            val folder = if (user.id == 6L) 2 else 1
            put(user.id, DemoChat(user.id, ChatTypePrivate(user.id), title(user.id), user.profilePhoto?.small, folder))
        }
        for (id in DemoTrip..DemoDiscussion) {
            val type = if (id in channels) ChatTypeSupergroup(id, true) else ChatTypeBasicGroup(id)
            val index = (id - DemoTrip).toInt() + 1
            put(id, DemoChat(id, type, title(id), files.asset(index + 30, "chat_$index.jpg"), if (id in channels) 3 else 2))
        }
    }

    private val mountains = files.asset(11, "photo_mountains.jpg")
    private val beach = files.asset(12, "photo_beach.jpg")
    private val abstract = files.asset(13, "photo_abstract.jpg")
    private val poster = files.asset(14, "photo_poster.jpg")
    private val clip = files.asset(15, "video_clip.mp4")
    private val videoNote = files.asset(16, "video_note.mp4")
    private val voice = files.asset(17, "voice.ogg")
    private val voice2 = files.asset(18, "voice2.ogg")
    private val clipThumbnail = Thumbnail(ThumbnailFormatJpeg(), 256, 144, files.asset(20, "video_clip_thumbnail.jpg"))
    private val noteThumbnail = Thumbnail(ThumbnailFormatJpeg(), 192, 192, files.asset(21, "video_note_thumbnail.jpg"))
    private val dusk = files.asset(22, "photo_dusk.jpg")
    private val shore = files.asset(23, "photo_shore.jpg")
    private val notes = files.asset(24, "layout-notes.pdf")
    private val gallery = listOf(abstract, mountains, beach, abstract, dusk, shore)
    private val waveform = VoiceWaveform.encode(IntArray(96) { index -> 4 + (index * 17 + index / 3 * 11) % 25 })
    private val walks = text.conversations.getValue(DemoTrip)

    val commentThread: DemoCommentThread
    val previousEdit: DemoMessage
    val deletedExample: DemoMessage

    init {
        // File ID 19 remains available to snapshots from the original demo.
        files.asset(19, "notes.txt")
        seedBot()
        seed(DemoMe, ago = 7200, senders = listOf(DemoMe))
        seed(DemoAlex, ago = 240, unread = 2, senders = listOf(2L, 1L), overrides = { index, line, msg ->
            when (index) {
                5 -> msg.copy(sender = DemoAlex, content = demoPhoto(mountains, 1280, 960, formatted(line)))
                7 -> msg.copy(reply = seedId(DemoAlex, 5))
                16 -> msg.copy(content = demoVoice(voice, 8, waveform, formatted()))
                17 -> msg.copy(
                    reply = seedId(DemoAlex, 16),
                    content = MessageText(FormattedText(line, arrayOf(TextEntity(0, 4, TextEntityTypeMediaTimestamp(4)))), null, null),
                    reactions = mapOf("❤" to listOf(DemoAlex)), unreadReaction = true
                )
                19 -> msg.copy(reply = seedId(DemoAlex, 18), quote = text.conversations.getValue(DemoAlex)[18].let { source ->
                    val part = source.substringAfter("was ").removeSuffix(".")
                    TextQuote(formatted(part), emptyArray(), source.indexOf(part), true)
                })
                20 -> msg.copy(content = demoAnimation(clip, 8, 640, 360, formatted(line), clipThumbnail))
                22 -> msg.copy(sender = DemoAlex)
                23 -> msg.copy(sender = DemoAlex, content = demoVideoNote(videoNote, 6, 384, noteThumbnail))
                else -> msg
            }
        })
        seed(3L, ago = 840, senders = listOf(3L, 1L), overrides = { index, line, msg ->
            when (index) {
                5 -> msg.copy(content = textMessage(text.conversations.getValue(DemoNews).first()), forward =
                    DemoForward(DemoNews, seedId(DemoNews, 0), 0, dateOf(DemoNews, 0, 540), true))
                8 -> msg.copy(content = demoPhoto(beach, 1280, 960, formatted(line)), album = msg.id)
                9 -> msg.copy(sender = 3L, content = demoPhoto(abstract, 960, 1280, formatted()), album = seedId(3L, 8))
                13 -> msg.copy(content = demoVoice(voice2, 4, waveform, formatted()))
                16 -> msg.copy(content = demoDocument(notes, "layout-notes.pdf", formatted(line)))
                else -> msg
            }
        })
        seed(4L, ago = 4320, senders = listOf(4L, 1L)) { index, _, msg -> msg.copy(pinned = index == 4) }
        seed(5L, ago = 2 * 86_400, senders = listOf(5L, 1L))
        seed(6L, ago = 360, unread = 1, senders = listOf(1L, 6L))
        seed(7L, ago = 86_400, senders = listOf(7L, 1L))

        seed(DemoTrip, ago = 120, unread = 5, senders = listOf(2L, 3L, 4L, 1L)) { index, line, msg ->
            when (index) {
                14 -> msg.copy(content = demoPhoto(mountains, 1280, 960, formatted(line)))
                15 -> msg.copy(reply = seedId(DemoTrip, 14))
                28 -> msg.copy(content = demoVideo(clip, 8, 640, 360, formatted(line), thumbnail = clipThumbnail, streaming = true))
                35 -> msg.copy(sender = DemoAlex, content = demoPoll(msg.id, formatted(line), listOf(
                    demoPollOption(0, formatted(text.details[8]), listOf(2L)),
                    demoPollOption(1, formatted(text.details[9]), listOf(3L, 4L)),
                    demoPollOption(2, formatted(text.details[10]))
                )))
                36 -> msg.copy(mention = true, content = styled(line, TextEntityTypeMention(), line.indexOf(' ')))
                37 -> msg.copy(sender = 4L)
                else -> msg
            }
        }
        seed(DemoUpdates, ago = 1440, unread = 2, senders = listOf(0L)) { index, line, msg ->
            val content = when (index) {
                5 -> demoPhoto(poster, 1280, 720, formatted(line))
                7 -> styled(line, TextEntityTypeTextUrl("https://example.invalid/release-notes"), line.indexOf(" ·"))
                else -> textMessage(line)
            }
            msg.copy(content = content, views = 120 + index * 17, reactions = mapOf("👍" to listOf(2L, 3L), "❤" to listOf(4L)))
        }
        seed(DemoPhotos, ago = 1920, unread = 2, senders = listOf(0L)) { index, line, msg ->
            val photo = gallery[index]
            val portrait = photo == abstract
            msg.copy(content = demoPhoto(photo, if (portrait) 960 else 1280, if (portrait) 1280 else 960, formatted(line)),
                views = 70 + index * 9, reactions = mapOf("❤" to listOf(2L, 6L)))
        }
        seed(DemoNews, ago = 540, unread = 1, senders = listOf(0L)) { index, _, msg ->
            msg.copy(views = 210 + index * 35, reactions = mapOf("👍" to listOf(2L, 6L, 7L)))
        }
        seed(DemoStudio, ago = 2100, senders = listOf(6L, 3L, 4L, 1L)) { index, line, msg ->
            when (index) {
                1 -> msg.copy(content = styled(line, TextEntityTypeBold()), pinned = true)
                2 -> msg.copy(content = styled(line, TextEntityTypeItalic()))
                3 -> msg.copy(content = styled(line, TextEntityTypeCode()))
                4 -> msg.copy(content = styled(line, TextEntityTypeSpoiler()))
                5 -> msg.copy(content = styled(line, TextEntityTypeBlockQuote()))
                6 -> msg.copy(content = styled(line, TextEntityTypeTextUrl("https://example.invalid/layout-guide")))
                10 -> msg.copy(sender = DemoMe, editDate = msg.date + 120)
                else -> msg
            }
        }
        val studio = chats.getValue(DemoStudio)
        val edited = studio.messages.last()
        previousEdit = edited.copy(content = textMessage(text.details[16]), editDate = 0)
        // Leave a gap between the last two live messages for the archive example.
        deletedExample = studio.messages[9].copy(
            id = studio.messages[9].id + 2, date = studio.messages[9].date + 30, content = textMessage(text.details[17])
        )
        seed(DemoReading, ago = 4680, senders = listOf(5L, 7L, 2L, 5L, 7L)) { index, _, msg ->
            if (index != 2) msg else msg.copy(content = demoPoll(msg.id, formatted(text.details[11]),
                (0..2).map { demoPollOption(it, formatted(text.details[12 + it])) },
                revote = false, type = PollTypeQuiz(intArrayOf(0), formatted(text.details[15]), null)))
        }

        val news = chats.getValue(DemoNews)
        val post = checkNotNull(news.last)
        val discussion = chats.getValue(DemoDiscussion)
        val root = seedId(DemoDiscussion, 1)
        seed(DemoDiscussion, ago = 1020, senders = listOf(6L, 2L, 7L, 2L, 6L)) { index, _, msg ->
            when (index) {
                0 -> msg
                1 -> msg.copy(content = post.content, forward = DemoForward(news.id, post.id, 0, post.date, true))
                else -> msg.copy(thread = root, reply = root)
            }
        }
        // The channel post precedes its linked copy and its replies.
        for (index in 1 until discussion.messages.size) {
            val msg = discussion.messages[index]
            discussion.messages[index] = msg.copy(date = post.date + index * 80)
        }
        commentThread = DemoCommentThread(news.id, post.id, discussion, root)
        news.commentThread = commentThread
        discussion.commentThread = commentThread
        discussion.readInbox = root

        chats.getValue(DemoAlex).folderPins += listOf(0, 1)
        chats.getValue(DemoTrip).folderPins += listOf(0, 2)
        studio.folderPins += 2
        chats.getValue(4L).muteUntil = Long.MAX_VALUE
        chats.getValue(5L).archived = true
        chats.getValue(7L).draft = DraftMessage(null, now - 710, DraftMessageContentText(formatted(text.details[18]), null), 0, null)
    }

    fun title(id: Long) = when {
        id == DemoBot -> text.botName
        id < DemoTrip -> text.people[(id - 1).toInt()]
        else -> text.titles[(id - DemoTrip).toInt()]
    }

    private fun seedBot() {
        val chat = chats.getValue(DemoBot)
        val inline = seedId(DemoBot, 0)
        val reply = seedId(DemoBot, 1)
        val labels = text.botButtons
        fun button(index: Int, type: InlineKeyboardButtonType) = InlineKeyboardButton(labels[index], 0, null, type)
        val website = "https://example.com/"
        chat.replyMarkups = mapOf(
            inline to ReplyMarkupInlineKeyboard(arrayOf(
                arrayOf(button(0, InlineKeyboardButtonTypeCallback(byteArrayOf(1))),
                    button(1, InlineKeyboardButtonTypeCallback(byteArrayOf(2)))),
                arrayOf(button(2, InlineKeyboardButtonTypeUrl(website)), button(3, InlineKeyboardButtonTypeCopyText(text.botCopy))),
                arrayOf(button(4, InlineKeyboardButtonTypeWebApp(DEMO_WEB_APP)))
            ), false),
            reply to ReplyMarkupShowKeyboard(
                labels.drop(5).chunked(2).map { row ->
                    row.map { KeyboardButton(it, 0, null, KeyboardButtonTypeText()) }.toTypedArray()
                }.toTypedArray(), true, true, false, true, false, text.botPlaceholder
            )
        )
        val line = text.botInlineMessage
        val command = "/help"
        val offset = line.indexOf(command)
        val entities = if (offset >= 0) arrayOf(TextEntity(offset, command.length, TextEntityTypeBotCommand())) else emptyArray()
        chat.messages += DemoMessage(inline, DemoBot, now - 480, MessageText(FormattedText(line, entities), null, null))
        chat.messages += DemoMessage(reply, DemoBot, now - 450, textMessage(text.botReplyMessage))
        chat.readInbox = reply
    }
    fun description(id: Long) = createdDescriptions[id] ?: text.details[(id - DemoTrip).toInt() + 1]

    private fun seed(
        id: Long, ago: Int, senders: List<Long>, unread: Int = 0,
        overrides: (Int, String, DemoMessage) -> DemoMessage = { _, _, message -> message }
    ) {
        val chat = chats.getValue(id)
        text.conversations.getValue(id).forEachIndexed { index, line ->
            chat.messages += overrides(index, line, DemoMessage(
                seedId(id, index), senders[index % senders.size], dateOf(id, index, ago), textMessage(line)
            ))
        }
        chat.readInbox = chat.messages[chat.messages.lastIndex - unread].id
    }

    private fun dateOf(chat: Long, index: Int, ago: Int): Int {
        val count = text.conversations.getValue(chat).size
        val interval = if (chat == DemoNews) 86_400 else minOf(86_400 * 3 / count, 5400)
        return now - ago - (count - 1 - index) * interval
    }

    private fun seedId(chat: Long, index: Int) = (index + 1) * 1024L + chat * 2

    private fun styled(line: String, type: TextEntityType, length: Int = line.length) =
        MessageText(FormattedText(line, arrayOf(TextEntity(0, length, type))), null, null)
}

private fun demoUsernames(name: String): Usernames =
    Usernames(arrayOf(name.lowercase().replace(' ', '_')), emptyArray(), "", emptyArray(), "")
