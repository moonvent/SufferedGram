package dev.tgclient.media

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import dev.tgclient.R

internal enum class VoiceMicrophone(val label: Int, private vararg val deviceTypes: Int) {
    Automatic(R.string.settings_voice_microphone_auto),
    Phone(R.string.settings_voice_microphone_phone, AudioDeviceInfo.TYPE_BUILTIN_MIC),
    Bluetooth(R.string.settings_voice_microphone_bluetooth, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
    Wired(R.string.settings_voice_microphone_wired, AudioDeviceInfo.TYPE_WIRED_HEADSET),
    Usb(R.string.settings_voice_microphone_usb, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE);

    fun find(devices: Array<AudioDeviceInfo>): AudioDeviceInfo? =
        deviceTypes.asSequence().firstNotNullOfOrNull { type -> devices.firstOrNull { it.type == type } }

    fun applyTo(recorder: MediaRecorder, audioManager: AudioManager): Boolean {
        if (this == Bluetooth) openHeadset(audioManager)
        // Keep the requested device as the preference even when Android must use its default route.
        return recorder.setPreferredDevice(find(audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)))
    }
}

// A classic Bluetooth headset sends its microphone only over the call link, which the app has to ask for.
private fun openHeadset(audio: AudioManager) {
    if (audio.mode != AudioManager.MODE_NORMAL) return
    val headset = audio.availableCommunicationDevices.firstOrNull {
        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
    } ?: return
    audio.setCommunicationDevice(headset)
}

/** Gives the headset back to music after a recording. During a call the link belongs to the call. */
internal fun closeHeadset(audio: AudioManager) {
    if (audio.mode == AudioManager.MODE_NORMAL) audio.clearCommunicationDevice()
}

internal class RecordingAudioInputs(private val audio: AudioManager) {
    fun devices(): List<AudioDeviceInfo> = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()

    fun observe(onChange: (List<AudioDeviceInfo>) -> Unit): AudioDeviceCallback {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) = onChange(devices())
            override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) = onChange(devices())
        }
        audio.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        return callback
    }

    fun remove(callback: AudioDeviceCallback) = audio.unregisterAudioDeviceCallback(callback)
}
