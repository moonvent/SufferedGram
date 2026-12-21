package dev.tgclient.media

import android.media.AudioDeviceInfo
import dev.tgclient.R

internal enum class VoiceMicrophone(val label: Int, private vararg val deviceTypes: Int) {
    Automatic(R.string.settings_voice_microphone_auto),
    Phone(R.string.settings_voice_microphone_phone, AudioDeviceInfo.TYPE_BUILTIN_MIC),
    Bluetooth(R.string.settings_voice_microphone_bluetooth, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
    Wired(R.string.settings_voice_microphone_wired, AudioDeviceInfo.TYPE_WIRED_HEADSET),
    Usb(R.string.settings_voice_microphone_usb, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE);

    fun find(devices: Array<AudioDeviceInfo>): AudioDeviceInfo? =
        deviceTypes.asSequence().firstNotNullOfOrNull { type -> devices.firstOrNull { it.type == type } }
}
