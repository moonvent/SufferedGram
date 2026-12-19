package dev.tgclient.media

import android.content.Context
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
import dev.tgclient.files.mediaUri
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

internal enum class PlaybackKind { Voice, VideoNote, Audio }

internal data class PlaybackKey(
    val chatId: Long,
    val messageId: Long,
    val kind: PlaybackKind,
    val fileId: Int? = null,
    val archivedPath: String? = null
)

internal data class PlaybackItem(
    val key: PlaybackKey,
    val fileId: Int,
    val durationMs: Long,
    val sender: String,
    val archivedPath: String? = null
)

internal enum class PlaybackPhase { Idle, Downloading, Buffering, Ready, Failed }

internal data class PlaybackControls(
    val item: PlaybackItem? = null,
    val phase: PlaybackPhase = PlaybackPhase.Idle,
    val playRequested: Boolean = false,
    val playing: Boolean = false,
    val started: Boolean = false,
    val downloadPercent: Int? = null,
    val speed: Float = 1f,
    val instance: Long = 0
)

internal data class PlaybackState(
    val controls: PlaybackControls,
    val positionMs: Long,
    val durationMs: Long
)

internal fun seekPositionBy(positionMs: Long, durationMs: Long, deltaMs: Long): Long {
    val duration = durationMs.coerceAtLeast(0)
    return when {
        deltaMs > 0 && positionMs > Long.MAX_VALUE - deltaMs -> duration
        deltaMs < 0 && positionMs < Long.MIN_VALUE - deltaMs -> 0
        else -> (positionMs + deltaMs).coerceIn(0, duration)
    }
}

@MainThread
@Stable
@OptIn(UnstableApi::class)
internal class MediaPlaybackController(
    private val context: Context,
    private val files: FileRepository,
    private val client: TdClient,
    parent: Job
) {
    private val scope = CoroutineScope(SupervisorJob(parent) + Dispatchers.Main.immediate)
    private val mutableControls = MutableStateFlow(PlaybackControls())
    val controls = mutableControls.asStateFlow()
    private val mutableSpeedOptions = MutableStateFlow(PlaybackSpeedOptions())
    val speedOptions = mutableSpeedOptions.asStateFlow()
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
    private var playbackInstance = 0L
    private var replyPauseOwner: Any? = null
    private var prepared = false
    private var recording = false
    private var queue = emptyList<PlaybackItem>()
    private var loading: Job? = null
    private var ticking: Job? = null

    private val preferenceIo = Dispatchers.IO.limitedParallelism(1)
    private val playbackPreferences by lazy {
        context.getSharedPreferences(client.slot.localName("media_playback"), Context.MODE_PRIVATE)
    }
    private val loadSpeed = scope.launch {
        val (options, speed) = withContext(preferenceIo) {
            val preferences = playbackPreferences
            val storedStep = preferences.getInt("speed_step", SpeedStep.Half.hundredths)
            val step = SpeedStep.entries.firstOrNull { it.hundredths == storedStep } ?: SpeedStep.Half
            val max = preferences.getFloat("maximum_speed", 3f)
                .takeIf { it in PlaybackSpeedOptions.maximumChoices } ?: 3f
            val speed = preferences.getFloat("speed", 1f)
                .takeIf { it in PlaybackSpeedOptions.supportedRange } ?: 1f
            PlaybackSpeedOptions(step, max) to speed
        }
        mutableSpeedOptions.value = options
        applySpeed(speed)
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
            saveSpeed(speedOptions.value.cycle(controls.value.speed))
        }
    }

    fun setSpeed(speed: Float) {
        if (speed !in PlaybackSpeedOptions.supportedRange) return
        scope.launch {
            loadSpeed.join()
            saveSpeed(speed)
        }
    }

    fun setSpeedStep(step: SpeedStep) {
        scope.launch {
            loadSpeed.join()
            mutableSpeedOptions.value = speedOptions.value.copy(step = step)
            scope.launch(preferenceIo) {
                playbackPreferences.edit().putInt("speed_step", step.hundredths).apply()
            }
        }
    }

    fun setMaximumSpeed(maximum: Float) {
        if (maximum !in PlaybackSpeedOptions.maximumChoices) return
        scope.launch {
            loadSpeed.join()
            mutableSpeedOptions.value = speedOptions.value.copy(maximum = maximum)
            scope.launch(preferenceIo) {
                playbackPreferences.edit().putFloat("maximum_speed", maximum).apply()
            }
        }
    }

    private fun saveSpeed(speed: Float) {
        applySpeed(speed)
        scope.launch(preferenceIo) {
            playbackPreferences.edit().putFloat("speed", speed).apply()
        }
    }

    private fun applySpeed(speed: Float) {
        if (speed == controls.value.speed) return
        publish(controls.value.copy(speed = speed))
        if (lazyPlayer.isInitialized()) player.setPlaybackSpeed(speed)
    }

    fun play(item: PlaybackItem, queue: List<PlaybackItem>, positionMs: Long = 0) {
        if (recording) return
        resetPlayer()
        this.queue = queue
        publish(
            PlaybackControls(
                item, PlaybackPhase.Downloading, playRequested = true,
                speed = controls.value.speed, instance = ++playbackInstance
            ),
            positionMs, item.durationMs
        )
        loading = scope.launch {
            val path = item.archivedPath ?: loadMedia(item.fileId)
            if (path == null) {
                fail()
                return@launch
            }
            loadSpeed.join()
            val requested = controls.value.playRequested
            publish(controls.value.copy(phase = PlaybackPhase.Buffering, downloadPercent = null))
            player.setMediaItem(MediaItem.fromUri(path.mediaUri()), state.value.positionMs)
            player.playWhenReady = requested
            prepared = true
            player.prepare()
        }
    }

    private suspend fun loadMedia(fileId: Int): String? = coroutineScope {
        val progress = launch {
            files.downloadProgress(fileId).collect { percent ->
                publish(controls.value.copy(downloadPercent = percent))
            }
        }
        try {
            files.loadForPlayback(fileId)
        } finally {
            progress.cancel()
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
            replyPauseOwner = null
            pause()
        } else if (prepared) {
            replyPauseOwner = null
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

    fun seekBy(deltaMs: Long): Boolean {
        val current = controls.value
        if (recording || current.item == null || current.phase == PlaybackPhase.Failed) return false
        val snapshot = timecodeSnapshot()
        val position = seekPositionBy(snapshot.positionMs, snapshot.durationMs, deltaMs)
        if (position != snapshot.positionMs) {
            if (prepared) player.seekTo(position)
            else publish(current, position)
        }
        return true
    }

    fun timecodeSnapshot(): PlaybackState =
        if (prepared) state.value.copy(positionMs = player.currentPosition) else state.value

    fun pauseForTimecode(instance: Long, owner: Any) {
        if (controls.value.instance != instance || !prepared || !player.playWhenReady) return
        replyPauseOwner = owner
        player.pause()
        syncPlayer(player)
    }

    fun resumeAfterTimecode(instance: Long, owner: Any) {
        if (controls.value.instance != instance || replyPauseOwner !== owner || !prepared || recording) return
        replyPauseOwner = null
        player.play()
    }

    fun seekCurrent(item: PlaybackItem, fraction: Float) {
        if (controls.value.item?.key == item.key) seek(item, queue, fraction)
    }

    fun beginRecording(): Boolean {
        if (recording) return false
        recording = true
        return true
    }

    fun pauseForRecording() = pause()

    fun endRecording() {
        recording = false
    }

    fun stop() {
        resetPlayer()
        queue = emptyList()
        publish(PlaybackControls(speed = controls.value.speed), 0, 0)
    }

    fun release() {
        prepared = false
        if (lazyPlayer.isInitialized()) player.release()
    }

    private fun pause() {
        if (prepared) player.pause()
        else publish(controls.value.copy(playRequested = false))
    }

    private fun resetPlayer() {
        replyPauseOwner = null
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
        replyPauseOwner = null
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
        // Keep the current item available when a paused seek reaches the end.
        if (source.playbackState == Player.STATE_ENDED && source.playWhenReady) {
            val next = queue.firstOrNull {
                it.key.chatId == item.key.chatId && it.key.messageId > item.key.messageId &&
                    (it.key.kind == PlaybackKind.Audio) == (item.key.kind == PlaybackKind.Audio)
            }
            if (next != null && !recording) play(next, queue)
            else stop()
            return
        }
        if (source.isPlaying && !current.started && item.archivedPath == null) {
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
