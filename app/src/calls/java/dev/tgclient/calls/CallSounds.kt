package dev.tgclient.calls

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [Buzz] is a second call during a conversation, [Ringback] is what the caller hears until the other side answers.
 * [Silence] keeps the route of the call open: Android takes the call mode, and a Bluetooth headset with it, away from an
 * app that has played nothing for a few seconds.
 */
internal enum class CallSound {
    Ring, Buzz, Ringback, Silence;

    val announces get() = this == Ring || this == Buzz
}

internal fun callSound(calls: Collection<CurrentCall>, silenced: String? = null): CallSound? {
    val ringing = calls.any { it.incoming && it.token != silenced }
    return when {
        calls.any { it.ongoing } -> when {
            ringing -> CallSound.Buzz
            calls.any { it.outgoing && it.status.phase == CallPhase.Ringing } -> CallSound.Ringback
            calls.any { it.ongoing && it.hasAudio && it.status.connectedAt == null && it.status.phase != CallPhase.Ending } ->
                CallSound.Silence
            else -> null
        }
        ringing -> CallSound.Ring
        else -> null
    }
}

/**
 * Rings by itself and not through the notification: Android cuts the sound of a notification off when it is updated (the
 * name of the caller comes a moment later), and there is no notification while the app is on screen.
 */
internal class CallSounds(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator

    /** Plays until it is cancelled. */
    suspend fun play(sound: CallSound) {
        if (!sound.announces) {
            playInCall(if (sound == CallSound.Ringback) ringback() else ShortArray(IN_CALL_RATE))
            return
        }
        // Whether a call may break through is only known for notifications, so "Do not disturb" always keeps it quiet.
        val filter = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter
        if (filter > NotificationManager.INTERRUPTION_FILTER_ALL) return
        // The end of the call stops the ringing. The timeout is for the case that this news never comes.
        withTimeoutOrNull(RING_TIMEOUT_MS) { ring(audible = sound == CallSound.Ring) }
    }

    private suspend fun ring(audible: Boolean) {
        val mode = audio.ringerMode
        if (mode == AudioManager.RINGER_MODE_SILENT) return
        val usage = when {
            !audible -> null
            // Reaches the loudspeaker and the headphones.
            mode == AudioManager.RINGER_MODE_NORMAL -> AudioAttributes.USAGE_NOTIFICATION_RINGTONE
            // A vibrating phone stays quiet for everyone else, but headphones may ring.
            hasHeadphones() -> AudioAttributes.USAGE_MEDIA
            else -> null
        }
        val attributes = usage?.let {
            AudioAttributes.Builder().setUsage(it).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        }
        val focus = attributes?.let {
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(it)
                .setOnAudioFocusChangeListener {}.build()
        }
        var ringtone: Ringtone? = null
        try {
            vibrate()
            if (focus != null) {
                audio.requestAudioFocus(focus)
                ringtone = RingtoneManager.getRingtone(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
                ringtone?.audioAttributes = attributes
                ringtone?.isLooping = true
                ringtone?.play()
            }
            awaitCancellation()
        } finally {
            vibrator.cancel()
            ringtone?.stop()
            focus?.let(audio::abandonAudioFocusRequest)
        }
    }

    // As a ringtone it also works from the background and follows the user's vibration settings for calls.
    @Suppress("DEPRECATION")
    private fun vibrate() {
        val pattern = VibrationEffect.createWaveform(longArrayOf(0, 1_000, 1_000), 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(pattern, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_RINGTONE))
        } else {
            vibrator.vibrate(
                pattern, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
            )
        }
    }

    // Goes where the call goes: the earpiece, the loudspeaker or the headphones. Android does not count the sound of a
    // ToneGenerator as a playing call, so it is an ordinary track.
    private suspend fun playInCall(samples: ShortArray) {
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(IN_CALL_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * Short.SIZE_BYTES)
                .build()
        } catch (error: UnsupportedOperationException) {
            Log.w("CallSounds", "No track for the call", error)
            return
        }
        try {
            track.write(samples, 0, samples.size)
            track.setLoopPoints(0, samples.size, -1)
            track.play()
            awaitCancellation()
        } finally {
            track.release()
        }
    }

    /** One second of a tone and four of silence, with soft edges against clicks. */
    private fun ringback() = ShortArray(IN_CALL_RATE * 5).also { samples ->
        val edge = IN_CALL_RATE / 100f
        for (i in 0 until IN_CALL_RATE) {
            val volume = (minOf(i, IN_CALL_RATE - i) / edge).coerceAtMost(1f) * RINGBACK_VOLUME
            samples[i] = (sin(2 * PI * RINGBACK_HZ * i / IN_CALL_RATE) * volume * Short.MAX_VALUE).toInt().toShort()
        }
    }

    private fun hasHeadphones() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type in headsetTypes
    }

    private companion object {
        const val RING_TIMEOUT_MS = 90_000L
        const val IN_CALL_RATE = 16_000
        const val RINGBACK_HZ = 425
        const val RINGBACK_VOLUME = 0.2f
    }
}
