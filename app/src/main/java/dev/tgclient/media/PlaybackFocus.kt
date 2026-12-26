package dev.tgclient.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.annotation.MainThread
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Long enough to go from one message to the next without a sound of music between them. */
private const val RELEASE_DELAY_MS = 700L

/**
 * Pauses other apps while [player] plays and lets them play on afterwards. ExoPlayer's own handling asks for the focus for
 * good when the usage is media, and a music app that lost it for good never comes back by itself.
 *
 * [scope] outlives the player. While [hold] is true a pause is only a short one, and other apps stay silent.
 */
@MainThread
internal class PlaybackFocus(
    context: Context,
    private val scope: CoroutineScope,
    private val player: Player,
    private val speech: Boolean,
    private val enabled: () -> Boolean,
    private val hold: () -> Boolean = { false }
) : Player.Listener {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var requested = false
    private var focused = false
    private var releasing: Job? = null
    private var closed = false

    /** Another app took over for a while: a call, a voice prompt. The player goes on when it ends. */
    var interrupted = false
        private set

    private val request = request(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)

    private fun request(gain: Int) = AudioFocusRequest.Builder(gain)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(
                if (speech) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_MOVIE
            ).build()
        )
        .setWillPauseWhenDucked(speech)
        .setOnAudioFocusChangeListener(::onFocusChange)
        .build()

    init {
        player.addListener(this)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY || !requested) {
            // onEvents comes a moment later, when a recording has already given its own focus back.
            update()
            return
        }
        // The headphones are gone. Music must not come back through the loudspeaker, so it loses the focus for good.
        val forGood = request(AudioManager.AUDIOFOCUS_GAIN)
        audio.requestAudioFocus(forGood)
        release()
        audio.abandonAudioFocusRequest(forGood)
    }

    override fun onEvents(player: Player, events: Player.Events) = update()

    /** Asks for the focus or gives it back, as the player and the setting now need it. */
    fun update() {
        val loaded = player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_READY
        if (!enabled()) {
            interrupted = false
            release()
        } else if (loaded && player.playWhenReady) {
            interrupted = false
            releasing?.cancel()
            releasing = null
            if (focused) return
            requested = true
            focused = audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!focused) {
                release()
                player.pause()
            }
        } else {
            if (!loaded) interrupted = false
            if (!interrupted) releaseSoon()
        }
    }

    /** The person paused, so the end of an interruption starts nothing. */
    fun forgetInterruption() {
        interrupted = false
        update()
    }

    /** The player is gone. The next one may ask for the focus at once, so it is given back a little later, or [now]. */
    fun close(now: Boolean = false) {
        closed = true
        player.removeListener(this)
        interrupted = false
        if (now) release() else releaseSoon()
    }

    private fun onFocusChange(change: Int) {
        if (closed) return
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                focused = true
                if (interrupted) player.play()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                release()
                player.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> interrupt()
            // The system turns other sounds than speech down by itself.
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> if (speech) interrupt()
        }
    }

    private fun interrupt() {
        focused = false
        if (!player.playWhenReady) return
        interrupted = true
        player.pause()
    }

    private fun releaseSoon() {
        if (!requested || releasing != null) return
        releasing = scope.launch {
            do delay(RELEASE_DELAY_MS) while (!closed && hold())
            releasing = null
            release()
        }
    }

    private fun release() {
        releasing?.cancel()
        releasing = null
        focused = false
        if (!requested) return
        requested = false
        audio.abandonAudioFocusRequest(request)
    }
}
