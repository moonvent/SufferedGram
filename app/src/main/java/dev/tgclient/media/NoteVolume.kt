package dev.tgclient.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import dev.tgclient.settings.SettingsPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** After the last message, but before other apps get the sound back (see [PlaybackFocus]): music starts at its own volume. */
private const val RESTORE_DELAY_MS = 450L

/** Android switches to a new device a little after telling about it. */
private const val ROUTING_DELAY_MS = 600L

/** The phone's media volume. Android keeps one level per kind of output and changes only that of the current one. */
internal interface MediaVolume {
    /** The kind of output in use, null when it is unknown or its volume cannot be changed. */
    val output: String?
    val minimum: Int
    /** The current level, [minimum] while muted. */
    var level: Int
}

/** The levels chosen for voice and video messages, one per kind of output. */
internal interface NoteLevels {
    operator fun get(output: String): Int?
    operator fun set(output: String, level: Int)
}

/** Gives voice messages a volume of their own, and puts the earlier one back after them. */
internal class NoteVolume(private val volume: MediaVolume, private val levels: NoteLevels) {
    private class Change(val before: Int, val applied: Int)

    // The headphones can be unplugged in the middle of a message: their level is put back when they return.
    private val changes = mutableMapOf<String, Change>()

    fun start() {
        val output = volume.output ?: return
        if (output in changes) return
        val before = volume.level
        val chosen = levels[output]
        // Silence is what the person asked for: a message does not end it.
        if (before > volume.minimum && chosen != null && chosen != before) volume.level = chosen
        changes[output] = Change(before, volume.level)
    }

    fun finish() {
        val output = volume.output ?: return
        val change = changes.remove(output) ?: return
        val level = volume.level
        if (level <= volume.minimum) return
        if (level != change.applied) levels[output] = level
        if (level != change.before) volume.level = change.before
    }
}

private class SystemMediaVolume(private val audio: AudioManager) : MediaVolume {
    private val stream = AudioManager.STREAM_MUSIC
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()

    override val output: String?
        get() {
            if (audio.isVolumeFixed) return null
            val type = if (Build.VERSION.SDK_INT >= 33) audio.getAudioDevicesForAttributes(media).firstOrNull()?.type
            else audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.let { present ->
                externalOutputs.firstOrNull { it in present } ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }
            return type?.toString()
        }
    override val minimum = audio.getStreamMinVolume(stream)
    override var level: Int
        get() = if (audio.isStreamMute(stream)) minimum else audio.getStreamVolume(stream)
        set(value) = try {
            audio.setStreamVolume(stream, value, 0)
        } catch (refused: SecurityException) {
            Log.d("TgVolume", "The volume cannot be changed now", refused)
            Unit
        }

    private companion object {
        /** Before Android 13 the output is a guess: whatever is connected gets the sound, in this order. */
        val externalOutputs = listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        )
    }
}

/** One for the whole app: the volume belongs to the phone, not to an account. */
@MainThread
internal class NoteVolumeKeeper(context: Context, private val settings: SettingsPreferences) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val note by lazy(LazyThreadSafetyMode.NONE) {
        audio.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = outputChanged()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = outputChanged()
        }, Handler(Looper.getMainLooper()))
        val preferences = context.getSharedPreferences("note_volume", Context.MODE_PRIVATE)
        NoteVolume(SystemMediaVolume(audio), object : NoteLevels {
            override fun get(output: String) = preferences.getInt(output, -1).takeIf { it >= 0 }
            override fun set(output: String, level: Int) = preferences.edit().putInt(output, level).apply()
        })
    }
    private var used = false
    private var player: Any? = null
    private var restoring: Job? = null
    private var rerouting: Job? = null

    /** A voice or video message is heard from [owner]. */
    fun started(owner: Any) {
        restoring?.cancel()
        restoring = null
        if (player === owner || settings.noteVolume.value == false) return
        player = owner
        used = true
        note.start()
    }

    /** Nothing plays in [owner] any more. While [hold] is true it is only a short pause. */
    fun ended(owner: Any, now: Boolean = false, hold: () -> Boolean = { false }) {
        if (player !== owner) return
        if (now) finish()
        else if (restoring == null) restoring = scope.launch {
            do delay(RESTORE_DELAY_MS) while (hold())
            finish()
        }
    }

    private fun finish() {
        restoring?.cancel()
        restoring = null
        player = null
        note.finish()
    }

    private fun outputChanged() {
        if (!used) return
        rerouting?.cancel()
        rerouting = scope.launch {
            delay(ROUTING_DELAY_MS)
            if (player != null) note.start() else note.finish()
        }
    }
}
