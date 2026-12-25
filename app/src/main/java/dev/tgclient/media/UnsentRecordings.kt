package dev.tgclient.media

import android.util.Log
import dev.tgclient.messages.SendMode
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import org.json.JSONException
import org.json.JSONObject

/** Where a recording was going. */
internal data class RecordingTarget(
    val chatId: Long, val threadId: Long?, val topic: TdApi.MessageTopic?, val replyId: Long?, val mode: SendMode
)

/** [voice] is null for a round video. */
internal class UnsentRecording(val id: String, val file: File, val target: RecordingTarget, val voice: RecordedVoice?)

/**
 * Recordings that Telegram refused. They stay in [directory], also after a restart, until the user sends them again or
 * deletes them: nobody can record the same thing twice.
 */
internal class UnsentRecordings(private val directory: File) {
    private val access = Mutex()
    private val mutableItems = MutableStateFlow<List<UnsentRecording>>(emptyList())

    /** Oldest first. */
    val items = mutableItems.asStateFlow()

    suspend fun load() = locked {
        val saved = directory.listFiles { file -> file.extension == "json" }.orEmpty().sortedBy(File::lastModified)
        mutableItems.value = saved.mapNotNull { info ->
            try {
                read(info).takeIf { it.file.isFile }
            } catch (failure: JSONException) {
                Log.w(TAG, "Unreadable description of a recording", failure)
                null
            }
        }
    }

    /** Takes [file] over. */
    suspend fun keep(file: File, target: RecordingTarget, voice: RecordedVoice? = null) = locked {
        if (!file.isFile) return@locked
        try {
            Files.createDirectories(directory.toPath())
            val id = UUID.randomUUID().toString()
            val kept = File(directory, "$id.${file.extension}")
            // The description comes first: a recording without one could not be found again.
            File(directory, "$id.json").writeText(describe(kept, target, voice).toString())
            Files.move(file.toPath(), kept.toPath())
            mutableItems.update { it + UnsentRecording(id, kept, target, voice?.copy(file = kept)) }
        } catch (failure: IOException) {
            Log.w(TAG, "Could not keep a recording", failure)
        }
    }

    /** Moves a recording into [destination] for another attempt. Null if it is not here any more. */
    suspend fun take(item: UnsentRecording, destination: File): File? = locked {
        if (mutableItems.value.none { it.id == item.id }) return@locked null
        try {
            Files.createDirectories(destination.toPath())
            val file = File(destination, item.file.name)
            Files.move(item.file.toPath(), file.toPath())
            forget(item)
            file
        } catch (failure: IOException) {
            Log.w(TAG, "Could not take a recording back", failure)
            null
        }
    }

    suspend fun delete(item: UnsentRecording) = locked { forget(item) }

    private fun forget(item: UnsentRecording) {
        item.file.delete()
        File(directory, "${item.id}.json").delete()
        mutableItems.update { items -> items.filter { it.id != item.id } }
    }

    private suspend fun <T> locked(block: () -> T): T = withContext(Dispatchers.IO + NonCancellable) { access.withLock { block() } }

    private fun describe(file: File, target: RecordingTarget, voice: RecordedVoice?) = JSONObject().apply {
        put("file", file.name)
        put("chat", target.chatId)
        put("thread", target.threadId)
        put("reply", target.replyId)
        put("silent", target.mode.silent)
        when (val topic = target.topic) {
            is TdApi.MessageTopicThread -> put("topicThread", topic.messageThreadId)
            is TdApi.MessageTopicForum -> put("topicForum", topic.forumTopicId)
            is TdApi.MessageTopicDirectMessages -> put("topicDirect", topic.directMessagesChatTopicId)
        }
        when (val schedule = target.mode.schedule) {
            is TdApi.MessageSchedulingStateSendAtDate -> put("sendDate", schedule.sendDate)
            is TdApi.MessageSchedulingStateSendWhenOnline -> put("whenOnline", true)
        }
        if (voice != null) {
            put("duration", voice.duration)
            put("waveform", Base64.getEncoder().encodeToString(voice.waveform))
        }
    }

    private fun read(info: File): UnsentRecording {
        val json = try {
            JSONObject(info.readText())
        } catch (failure: IOException) {
            throw JSONException(failure.toString())
        }
        val file = File(directory, json.getString("file"))
        val topic = when {
            json.has("topicThread") -> TdApi.MessageTopicThread(json.getLong("topicThread"))
            json.has("topicForum") -> TdApi.MessageTopicForum(json.getInt("topicForum"))
            json.has("topicDirect") -> TdApi.MessageTopicDirectMessages(json.getLong("topicDirect"))
            else -> null
        }
        val schedule = when {
            json.has("sendDate") -> TdApi.MessageSchedulingStateSendAtDate(json.getInt("sendDate"), 0)
            json.optBoolean("whenOnline") -> TdApi.MessageSchedulingStateSendWhenOnline()
            else -> null
        }
        fun id(name: String) = if (json.has(name)) json.getLong(name) else null
        val voice = if (json.has("waveform")) {
            val waveform = try {
                Base64.getDecoder().decode(json.getString("waveform"))
            } catch (_: IllegalArgumentException) {
                byteArrayOf()
            }
            RecordedVoice(file, json.getInt("duration"), waveform)
        } else null
        return UnsentRecording(
            info.nameWithoutExtension, file,
            RecordingTarget(json.getLong("chat"), id("thread"), topic, id("reply"), SendMode(json.getBoolean("silent"), schedule)), voice
        )
    }

    private companion object {
        const val TAG = "UnsentRecordings"
    }
}
