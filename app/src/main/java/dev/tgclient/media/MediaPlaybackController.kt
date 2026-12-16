package dev.tgclient.media

import android.content.Context
import android.net.Uri
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.compose.runtime.Stable
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import dev.tgclient.files.FileRepository
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal enum class PlaybackKind { Voice, VideoNote }

internal data class PlaybackKey(val chatId: Long, val messageId: Long, val kind: PlaybackKind)

internal data class PlaybackItem(
    val key: PlaybackKey,
    val fileId: Int,
    val durationMs: Long,
    val sender: String
)

internal enum class PlaybackPhase { Idle, Downloading, Buffering, Ready, Failed }

internal data class PlaybackControls(
    val item: PlaybackItem? = null,
    val phase: PlaybackPhase = PlaybackPhase.Idle,
    val playRequested: Boolean = false,
    val playing: Boolean = false,
    val started: Boolean = false,
    val downloadPercent: Int? = null,
    val speed: Float = 1f
)

internal data class PlaybackState(
    val controls: PlaybackControls,
    val positionMs: Long,
    val durationMs: Long
)

@MainThread
@Stable
@OptIn(UnstableApi::class)
internal class MediaPlaybackController(
    private val context: Context,
    private val files: FileRepository,
    private val client: TdClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableControls = MutableStateFlow(PlaybackControls())
    val controls = mutableControls.asStateFlow()
    private val mutableState = MutableStateFlow(PlaybackState(controls.value, 0, 0))
    val state = mutableState.asStateFlow()

    private val lazyPlayer = lazy(LazyThreadSafetyMode.NONE) {
        ExoPlayer.Builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build().apply {
                setPlaybackSpeed(controls.value.speed)
                addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        if (prepared) syncPlayer(player)
                    }
                })
            }
    }
    private val player by lazyPlayer
    fun videoPlayer(): Player = player
    private var prepared = false
    private var recording = false
    private var queue = emptyList<PlaybackItem>()
    private var loading: Job? = null
    private var ticking: Job? = null

    private val playbackPreferences = scope.async(Dispatchers.IO) {
        val preferences = context.getSharedPreferences("media_playback", Context.MODE_PRIVATE)
        val speed = preferences.getFloat("speed", 1f).takeIf { it == 1.5f || it == 2f } ?: 1f
        preferences to speed
    }
    private val loadSpeed = scope.launch {
        val (_, speed) = playbackPreferences.await()
        if (speed != controls.value.speed) setSpeed(speed)
    }

    init {
        scope.launch {
            client.updates.collect { update ->
                if (update is TdApi.UpdateAuthorizationState) {
                    when (update.authorizationState) {
                        is TdApi.AuthorizationStateLoggingOut,
                        is TdApi.AuthorizationStateClosing,
                        is TdApi.AuthorizationStateClosed -> scope.launch(Dispatchers.Main) { stop() }
                    }
                }
            }
        }
    }

    fun cycleSpeed() {
        scope.launch {
            loadSpeed.join()
            val (preferences) = playbackPreferences.await()
            val speed = when (controls.value.speed) {
                1f -> 1.5f
                1.5f -> 2f
                else -> 1f
            }
            preferences.edit().putFloat("speed", speed).apply()
            setSpeed(speed)
        }
    }

    private fun setSpeed(speed: Float) {
        publish(controls.value.copy(speed = speed))
        if (lazyPlayer.isInitialized()) player.setPlaybackSpeed(speed)
    }

    fun play(item: PlaybackItem, queue: List<PlaybackItem>, positionMs: Long = 0) {
        if (recording) return
        resetPlayer()
        this.queue = queue
        publish(
            PlaybackControls(item, PlaybackPhase.Downloading, playRequested = true, speed = controls.value.speed),
            positionMs, item.durationMs
        )
        loading = scope.launch {
            val progress = launch {
                files.downloadProgress(item.fileId).collect { percent ->
                    publish(controls.value.copy(downloadPercent = percent))
                }
            }
            val path = try {
                files.loadForPlayback(item.fileId)
            } finally {
                progress.cancel()
            }
            if (path == null) {
                fail()
                return@launch
            }
            loadSpeed.join()
            val requested = controls.value.playRequested
            publish(controls.value.copy(phase = PlaybackPhase.Buffering, downloadPercent = null))
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))), state.value.positionMs)
            player.playWhenReady = requested
            prepared = true
            player.prepare()
        }
    }

    fun updateQueue(chatId: Long, queue: List<PlaybackItem>) {
        val item = controls.value.item ?: return
        if (item.key.chatId != chatId) return
        val updatedItem = queue.firstOrNull { it.key == item.key } ?: return
        this.queue = queue
        if (item.sender != updatedItem.sender) publish(controls.value.copy(item = item.copy(sender = updatedItem.sender)))
    }

    fun toggle() {
        val current = controls.value
        val item = current.item ?: return
        if (recording) return
        if (current.phase == PlaybackPhase.Failed) {
            play(item, queue, state.value.positionMs)
        } else if (current.playRequested) {
            pause()
        } else if (prepared) {
            player.play()
        } else {
            publish(current.copy(playRequested = true))
        }
    }

    fun seek(item: PlaybackItem, queue: List<PlaybackItem>, fraction: Float) {
        if (recording) return
        val current = controls.value
        if (current.item?.key != item.key || current.phase == PlaybackPhase.Failed) {
            play(item, queue, (item.durationMs * fraction).toLong())
        } else {
            val position = (state.value.durationMs * fraction).toLong()
            if (prepared) player.seekTo(position)
            else publish(current, position)
        }
    }

    fun beginRecording(): Boolean {
        if (recording) return false
        recording = true
        pause()
        return true
    }

    fun endRecording() {
        recording = false
    }

    fun stop() {
        resetPlayer()
        queue = emptyList()
        publish(PlaybackControls(speed = controls.value.speed), 0, 0)
    }

    private fun pause() {
        if (prepared) player.pause()
        else publish(controls.value.copy(playRequested = false))
    }

    private fun resetPlayer() {
        loading?.cancel()
        ticking?.cancel()
        ticking = null
        prepared = false
        if (lazyPlayer.isInitialized()) {
            player.stop()
            player.clearMediaItems()
        }
    }

    private fun fail() {
        prepared = false
        ticking?.cancel()
        ticking = null
        publish(controls.value.copy(phase = PlaybackPhase.Failed, playing = false, playRequested = false))
    }

    private fun syncPlayer(source: Player) {
        val current = controls.value
        val item = current.item ?: return
        if (source.playerError != null) {
            fail()
            return
        }
        if (source.playbackState == Player.STATE_ENDED) {
            val next = queue.firstOrNull {
                it.key.chatId == item.key.chatId && it.key.messageId > item.key.messageId
            }
            if (next != null && !recording) play(next, queue)
            else stop()
            return
        }
        if (source.isPlaying && !current.started) {
            scope.launch {
                try {
                    client.send(TdApi.OpenMessageContent(item.key.chatId, item.key.messageId))
                } catch (_: TdException) {
                    // TDLib may have removed the message since the timeline was loaded.
                }
            }
        }
        publish(
            current.copy(
                phase = if (source.playbackState == Player.STATE_BUFFERING) PlaybackPhase.Buffering else PlaybackPhase.Ready,
                playRequested = source.playWhenReady,
                playing = source.isPlaying,
                started = current.started || source.isPlaying
            ),
            source.currentPosition,
            source.duration.takeIf { it > 0 } ?: item.durationMs
        )
        if (source.isPlaying && ticking == null) {
            ticking = scope.launch {
                while (true) {
                    delay(34)
                    mutableState.value = state.value.copy(positionMs = source.currentPosition)
                }
            }
        } else if (!source.isPlaying) {
            ticking?.cancel()
            ticking = null
        }
    }

    private fun publish(
        controls: PlaybackControls,
        position: Long = state.value.positionMs,
        duration: Long = state.value.durationMs
    ) {
        mutableState.value = PlaybackState(controls, position, duration)
        mutableControls.value = controls
    }
}
