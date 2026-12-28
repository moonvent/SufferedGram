package dev.tgclient.demo

import android.util.AtomicFile
import android.util.Log
import dev.tgclient.archive.ArchiveCodec
import dev.tgclient.archive.ArchiveContent
import java.io.File as DiskFile
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Base64
import org.drinkless.tdlib.TdApi.*
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class DemoStorage(directory: DiskFile) {
    private val snapshot = AtomicFile(DiskFile(directory, "state.json"))

    data class Metadata(val nextId: Long = 0, val recent: List<Long> = emptyList())

    fun restore(seed: DemoSeed, files: DemoFiles): Metadata {
        return try {
            val root = JSONObject(snapshot.readFully().decodeToString())
            require(root.getInt("version") == 1)
            for (file in root.getJSONArray("files").objects()) files.register(file.getInt("id"), file.getString("name"))
            val chats = root.getJSONArray("chats").objects().map { chat ->
                val data = seed.chats.getValue(chat.getLong("id"))
                Triple(data, chat, chat.getJSONArray("messages").objects().map { readMessage(it, files) })
            }
            for ((chat, json, messages) in chats) {
                chat.archived = json.getBoolean("archived")
                chat.removed = json.optBoolean("removed")
                chat.folderPins = json.getJSONArray("pins").longs().map(Long::toInt).toMutableSet()
                chat.manualUnread = json.getBoolean("unread")
                chat.readInbox = json.getLong("read")
                chat.muteUntil = json.getLong("muteUntil")
                chat.blocked = json.optBoolean("blocked")
                chat.draft = readDraft(json.optJSONObject("draft"))
                chat.threadDraft = readDraft(json.optJSONObject("threadDraft"))
                chat.messages.clear()
                chat.messages.addAll(messages)
            }
            Metadata(root.optLong("nextId"), root.getJSONArray("recent").longs())
        } catch (_: FileNotFoundException) {
            Metadata()
        } catch (failure: Exception) {
            if (failure !is IOException && failure !is JSONException &&
                failure !is IllegalArgumentException && failure !is NoSuchElementException
            ) throw failure
            Log.w("DemoBackend", "Could not read the demo snapshot", failure)
            Metadata()
        }
    }

    @Throws(IOException::class)
    fun save(seed: DemoSeed, files: DemoFiles, nextId: Long, recent: Collection<Long>) {
        val root = JSONObject().put("version", 1).put("nextId", nextId).put("recent", JSONArray(recent)).put("files", JSONArray(
            files.all().filter { it.id >= 100 }.map { JSONObject().put("id", it.id).put("name", DiskFile(it.local.path).name) }
        )).put("chats", JSONArray(seed.chats.values.filter { !it.temporary }.map { chat ->
            val json = JSONObject().put("id", chat.id).put("archived", chat.archived).put("removed", chat.removed)
                .put("pins", JSONArray(chat.folderPins)).put("unread", chat.manualUnread)
                .put("read", chat.readInbox).put("muteUntil", chat.muteUntil)
                .put("blocked", chat.blocked)
                .put("messages", JSONArray(chat.messages.map(::writeMessage)))
            writeDraft(chat.draft)?.let { json.put("draft", it) }
            writeDraft(chat.threadDraft)?.let { json.put("threadDraft", it) }
            json
        }))
        val output = snapshot.startWrite()
        try {
            output.write(root.toString().encodeToByteArray())
            snapshot.finishWrite(output)
        } catch (failure: IOException) {
            snapshot.failWrite(output)
            throw failure
        }
    }

    private fun readDraft(json: JSONObject?): DraftMessage? = json?.let {
        val replyId = it.optLong("reply")
        DraftMessage(
            replyId.takeIf { id -> id != 0L }?.let { id -> InputMessageReplyToMessage(id, null, 0, "") },
            it.getInt("date"), DraftMessageContentText(decodeText(it.getString("text")), null), 0, null
        )
    }

    private fun writeDraft(draft: DraftMessage?): JSONObject? {
        val content = draft?.content as? DraftMessageContentText ?: return null
        return JSONObject().put("text", encodeText(content.text)).put("date", draft.date)
            .put("reply", (draft.replyTo as? InputMessageReplyToMessage)?.messageId ?: 0)
    }

    private fun writeMessage(message: DemoMessage): JSONObject = with(message) {
        JSONObject().put("id", id).put("sender", sender).put("date", date).put("reply", reply)
            .put("quote", quote?.let { JSONObject().put("text", encodeText(it.text)).put("position", it.position) })
            .put("album", album).put("edited", editDate).put("views", views).put("mention", mention)
            .put("pinned", pinned).put("schedule", schedule).put("content", writeContent(content))
            .put("thread", thread).put("unreadReaction", unreadReaction)
            .put("reactions", JSONArray(reactions.map { (emoji, people) -> JSONObject().put("emoji", emoji).put("people", JSONArray(people)) }))
            .apply {
                forward?.let {
                    put("forward", JSONObject().put("chat", it.chat).put("id", it.id).put("sender", it.sender)
                        .put("date", it.date).put("channel", it.channel))
                }
            }
    }

    private fun readMessage(json: JSONObject, files: DemoFiles) = with(json) {
        val forward = optJSONObject("forward")?.let {
            DemoForward(it.getLong("chat"), it.getLong("id"), it.getLong("sender"), it.getInt("date"), it.getBoolean("channel"))
        }
        DemoMessage(
            id = getLong("id"), sender = getLong("sender"), date = getInt("date"), content = readContent(getJSONObject("content"), files),
            reply = getLong("reply"),
            quote = optJSONObject("quote")?.let { TextQuote(decodeText(it.getString("text")), emptyArray(), it.getInt("position"), true) },
            forward = forward, album = getLong("album"), editDate = getInt("edited"),
            views = getInt("views"), mention = getBoolean("mention"), pinned = getBoolean("pinned"),
            reactions = getJSONArray("reactions").objects().associate { it.getString("emoji") to it.getJSONArray("people").longs() },
            schedule = optInt("schedule"), thread = optLong("thread"), unreadReaction = optBoolean("unreadReaction")
        )
    }

    private fun writeContent(content: MessageContent): JSONObject {
        val json = JSONObject().put("kind", content.constructor).put("text", encodeText(content.demoText() ?: formatted()))
        return with(json) {
            fun thumbnail(value: Thumbnail?) {
                if (value != null) put("thumbnail", JSONObject().put("file", value.file.id)
                    .put("width", value.width).put("height", value.height))
            }
            when (content) {
                is MessagePhoto -> {
                    val photo = content.photo.sizes.last()
                    put("file", photo.photo.id).put("width", photo.width).put("height", photo.height).put("spoiler", content.hasSpoiler)
                }
                is MessageVideo -> with(content.video) {
                    put("file", video.id).put("width", width).put("height", height).put("duration", duration)
                        .put("spoiler", content.hasSpoiler).put("streaming", supportsStreaming)
                    thumbnail(thumbnail)
                }
                is MessageAnimation -> with(content.animation) {
                    put("file", animation.id).put("width", width).put("height", height).put("duration", duration)
                    thumbnail(thumbnail)
                }
                is MessageVideoNote -> with(content.videoNote) {
                    put("file", video.id).put("width", length).put("duration", duration)
                    thumbnail(thumbnail)
                }
                is MessageVoiceNote -> with(content.voiceNote) {
                    put("file", voice.id).put("duration", duration).put("waveform", Base64.getEncoder().encodeToString(waveform))
                }
                is MessageDocument -> with(content.document) { put("file", document.id).put("name", fileName) }
                is MessageContact -> with(content.contact) {
                    put("phone", phoneNumber).put("first", firstName).put("last", lastName).put("user", userId)
                }
                is MessageLocation -> put("latitude", content.location.latitude).put("longitude", content.location.longitude)
                is MessageVenue -> with(content.venue) {
                    put("latitude", location.latitude).put("longitude", location.longitude).put("title", title).put("address", address)
                }
                is MessagePoll -> with(content.poll) {
                    val quiz = type as? PollTypeQuiz
                    put("id", id).put("description", encodeText(content.description))
                        .put("anonymous", isAnonymous).put("multiple", allowsMultipleAnswers).put("revote", allowsRevoting)
                        .put("add", content.canAddOption).put("closed", isClosed)
                        .put("options", JSONArray(options.map { option ->
                            JSONObject().put("id", option.id).put("text", encodeText(option.text))
                                .put("voters", JSONArray(option.recentVoterIds.map { (it as MessageSenderUser).userId }))
                        }))
                    if (quiz != null) {
                        put("answers", JSONArray(quiz.correctOptionIds.toList())).put("explanation", encodeText(quiz.explanation))
                    }
                }
            }
            this
        }
    }

    private fun readContent(json: JSONObject, files: DemoFiles): MessageContent = with(json) {
        val text = decodeText(getString("text"))
        fun file() = requireNotNull(files.get(getInt("file")))
        fun thumbnail() = optJSONObject("thumbnail")?.let {
            Thumbnail(ThumbnailFormatJpeg(), it.getInt("width"), it.getInt("height"), requireNotNull(files.get(it.getInt("file"))))
        }
        fun location() = Location(getDouble("latitude"), getDouble("longitude"), 0.0)
        when (getInt("kind")) {
            MessageText.CONSTRUCTOR -> MessageText(text, null, null)
            MessagePhoto.CONSTRUCTOR -> demoPhoto(file(), getInt("width"), getInt("height"), text, optBoolean("spoiler"))
            MessageVideo.CONSTRUCTOR -> demoVideo(file(), getInt("duration"), getInt("width"), getInt("height"), text,
                optBoolean("spoiler"), thumbnail(), optBoolean("streaming"))
            MessageAnimation.CONSTRUCTOR ->
                demoAnimation(file(), getInt("duration"), getInt("width"), getInt("height"), text, thumbnail())
            MessageVideoNote.CONSTRUCTOR -> demoVideoNote(file(), getInt("duration"), getInt("width"), thumbnail())
            MessageVoiceNote.CONSTRUCTOR -> demoVoice(file(), getInt("duration"), Base64.getDecoder().decode(getString("waveform")), text)
            MessageDocument.CONSTRUCTOR -> demoDocument(file(), getString("name"), text)
            MessageContact.CONSTRUCTOR -> MessageContact(Contact(getString("phone"), getString("first"), getString("last"), "", getLong("user")))
            MessageLocation.CONSTRUCTOR -> MessageLocation(location())
            MessageVenue.CONSTRUCTOR -> MessageVenue(Venue(location(), getString("title"), getString("address"), "", "", ""))
            MessagePoll.CONSTRUCTOR -> {
                val options = getJSONArray("options").objects().map {
                    demoPollOption(it.getString("id").toInt(), decodeText(it.getString("text")), it.getJSONArray("voters").longs())
                }
                val answers = optJSONArray("answers")
                demoPoll(
                    getLong("id"), text, options, decodeText(getString("description")), getBoolean("anonymous"),
                    getBoolean("multiple"), getBoolean("revote"),
                    if (answers == null) PollTypeRegular() else PollTypeQuiz(
                        answers.longs().map(Long::toInt).toIntArray(), decodeText(getString("explanation")), null
                    ),
                    getBoolean("add"), getBoolean("closed")
                )
            }
            else -> throw IllegalArgumentException("Unknown demo message content")
        }
    }

    private fun encodeText(text: FormattedText) =
        Base64.getEncoder().encodeToString(ArchiveCodec.encode(ArchiveContent(0, text)))

    private fun decodeText(text: String) = requireNotNull(ArchiveCodec.decode(Base64.getDecoder().decode(text)).text)

    private fun JSONArray.objects() = List(length(), ::getJSONObject)
    private fun JSONArray.longs() = List(length(), ::getLong)
}
