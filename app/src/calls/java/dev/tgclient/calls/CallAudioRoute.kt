package dev.tgclient.calls

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers

// Account controllers share one communication audio route and one worker lane.
internal val callWorker = Dispatchers.IO.limitedParallelism(1)

/** The way the sound of a call goes, held from its start to its end. The earlier it opens, the sooner a headset is ready. */
internal class CallAudioRoute(context: Context, private val dispatch: (() -> Unit) -> Unit) {
    private val manager by lazy { context.applicationContext.getSystemService(AudioManager::class.java) }
    private var speaker = false
    private var requested: Int? = null
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        )
        .setOnAudioFocusChangeListener { }
        .build()
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) = refresh()
        private fun refresh() = dispatch { if (owner === this@CallAudioRoute) applyRoute(speaker) }
    }

    fun start(speaker: Boolean): Boolean {
        if (owner != null) return false
        owner = this
        try {
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            manager.requestAudioFocus(focus)
            manager.registerAudioDeviceCallback(devices, Handler(Looper.getMainLooper()))
            setSpeaker(speaker)
            return true
        } catch (error: RuntimeException) {
            stop()
            throw error
        }
    }

    fun setSpeaker(enabled: Boolean): Boolean {
        if (!applyRoute(enabled)) return false
        speaker = enabled
        return true
    }

    fun stop() {
        if (owner !== this) return
        owner = null
        speaker = false
        requested = null
        manager.unregisterAudioDeviceCallback(devices)
        manager.clearCommunicationDevice()
        // Only withdraws the mode of this app. Putting an earlier mode back could keep the headset in call mode.
        manager.mode = AudioManager.MODE_NORMAL
        // Last, so that music comes back when the headphones are ready for it.
        manager.abandonAudioFocusRequest(focus)
    }

    private fun applyRoute(speaker: Boolean): Boolean {
        val routes = manager.availableCommunicationDevices
        val selected = if (speaker) {
            routes.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        } else {
            routes.firstOrNull { it.type in headsetTypes }
                ?: routes.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                ?: routes.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        }
        if (selected == null) return false
        // Asking again for a Bluetooth headset that is still connecting makes Android drop the request.
        if (selected.id == requested) return true
        if (!manager.setCommunicationDevice(selected)) return false
        requested = selected.id
        return true
    }

    private companion object {
        var owner: CallAudioRoute? = null
    }
}

internal val headsetTypes = setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET
)
