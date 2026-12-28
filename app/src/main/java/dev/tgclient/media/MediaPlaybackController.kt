package dev.tgclient.media

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.compose.runtime.Stable
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import dev.tgclient.files.TdVideoDataSource
import dev.tgclient.files.FileRepository
import dev.tgclient.files.mediaUri
import dev.tgclient.messages.MediaImage
import dev.tgclient.settings.SettingsPreferences
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.merge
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
    val instance: Long = 0,
    // A hold on the right of a video note or on +1s plays faster until the finger lifts.
    val boosted: Boolean = false,
    // Started by itself after the previous item ended.
    val continued: Boolean = false
) {
    val shownSpeed: Float get() = if (boosted) boostSpeed(speed) else speed
}

/** The chat a playing message comes from, for the player bar. */
internal data class PlaybackSource(val chatId: Long, val title: String)

/** A video note shown over the whole screen; [thumbnail] covers the circle until the first frame. */
internal data class VideoNoteFullscreen(val key: PlaybackKey, val thumbnail: MediaImage?)

/** The speed while a finger holds the right side: double, or triple when double or more is already chosen. */
internal fun boostSpeed(chosen: Float): Float = if (chosen < 2f) 2f else 3f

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

private val speechAttributes =
    AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()

@MainThread
@Stable
@OptIn(UnstableApi::class)
internal class MediaPlaybackController(
    private val context: Context,
    private val files: FileRepository,
    private val client: TdClient,
    private val settings: SettingsPreferences,
    private val noteVolume: NoteVolumeKeeper,
    parent: Job
) {
    private val scope = CoroutineScope(SupervisorJob(parent) + Dispatchers.Main.immediate)
    private val mutableControls = MutableStateFlow(PlaybackControls())
    val controls = mutableControls.asStateFlow()
    val playingVoice: Boolean
        get() = controls.value.let { it.item?.key?.kind == PlaybackKind.Voice && it.playRequested &&
            (it.phase == PlaybackPhase.Ready || it.phase == PlaybackPhase.Buffering) }
    private val mutableSpeedOptions = MutableStateFlow(PlaybackSpeedOptions())
    val speedOptions = mutableSpeedOptions.asStateFlow()
    private val mutableState = MutableStateFlow(PlaybackState(controls.value, 0, 0))
    val state = mutableState.asStateFlow()
    private val mutableSource = MutableStateFlow<PlaybackSource?>(null)
    val source = mutableSource.asStateFlow()
    private val mutableFullscreen = MutableStateFlow<VideoNoteFullscreen?>(null)
    val fullscreen = mutableFullscreen.asStateFlow()

    private val lazyPlayer = lazy(LazyThreadSafetyMode.NONE) {
        ExoPlayer.Builder(context)
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMsForStreaming(4000, 12_000, 600, 1500)
                .build())
            .setAudioAttributes(speechAttributes, false)
            .setHandleAudioBecomingNoisy(true)
            .build().apply {
                setPlaybackSpeed(controls.value.speed)
                addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        if (prepared) syncPlayer(player)
                    }
                })
                focus = PlaybackFocus(
                    context, scope, this, speech = true, enabled = { pausesOthers(controls.value.item) },
                    hold = {
                        rewinding != null || replyPauseOwner != null ||
                            controls.value.let { it.phase == PlaybackPhase.Downloading && it.playRequested }
                    }
                )
            }
    }
    private val player by lazyPlayer
    fun videoPlayer(): Player = player
    private var focus: PlaybackFocus? = null
    private val interrupted get() = focus?.interrupted == true
    private var playbackInstance = 0L
    private var replyPauseOwner: Any? = null
    private var prepared = false
    private var recording = false
    /** The playback a recording paused. It goes on when the recording is over. */
    private var pausedByRecording: Long? = null
    private var queue = emptyList<PlaybackItem>()
    private var loading: Job? = null
    private var ticking: Job? = null
    private var sourceLoading: Job? = null
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val recordingFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(
            android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()
        )
        .setOnAudioFocusChangeListener {}
        .build()
    private var pauseAfterBoost = false
    private var rewinding: Job? = null
    private var playAfterRewind = false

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
            merge(settings.pauseMusicForVoice, settings.pauseMusicForMedia).collect {
                focus?.update()
            }
        }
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

    /** Plays at [speed] while the speed dial is turned, without saving it (setSpeed saves the final one). */
    fun previewSpeed(speed: Float) {
        if (speed !in PlaybackSpeedOptions.supportedRange) return
        scope.launch {
            loadSpeed.join()
            applySpeed(speed)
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
        if (lazyPlayer.isInitialized()) player.setPlaybackSpeed(controls.value.shownSpeed)
    }

    fun play(item: PlaybackItem, queue: List<PlaybackItem>, positionMs: Long = 0) {
        if (!recording) start(item, queue, positionMs, continued = false)
    }

    private fun start(item: PlaybackItem, queue: List<PlaybackItem>, positionMs: Long, continued: Boolean) {
        resetPlayer()
        this.queue = queue
        publish(
            PlaybackControls(
                item, PlaybackPhase.Downloading, playRequested = true,
                speed = controls.value.speed, instance = ++playbackInstance, continued = continued
            ),
            positionMs, item.durationMs
        )
        loadSource(item.key.chatId)
        loading = scope.launch {
            val local = item.archivedPath ?: files.availableMedia(item.fileId)
            val size = if (local == null) files.streamSize(item.fileId) else null
            val path = local ?: if (size == null) loadMedia(item.fileId) else null
            if (path == null && size == null) {
                fail()
                return@launch
            }
            loadSpeed.join()
            val requested = controls.value.playRequested
            publish(controls.value.copy(phase = PlaybackPhase.Buffering, downloadPercent = null))
            if (size != null) {
                val source = ProgressiveMediaSource.Factory {
                    TdVideoDataSource(files, item.fileId, size)
                }.createMediaSource(MediaItem.fromUri("tdlib://media/${item.fileId}"))
                player.setMediaSource(source, state.value.positionMs)
            } else {
                player.setMediaItem(MediaItem.fromUri(checkNotNull(path).mediaUri()), state.value.positionMs)
            }
            player.playWhenReady = requested
            prepared = true
            player.prepare()
        }
    }

    private fun loadSource(chatId: Long) {
        if (mutableSource.value?.chatId == chatId) return
        mutableSource.value = null
        sourceLoading?.cancel()
        sourceLoading = scope.launch {
            val title = try {
                client.send(TdApi.GetChat(chatId)).title
            } catch (_: TdException) {
                return@launch
            }
            mutableSource.value = PlaybackSource(chatId, title)
        }
    }

    fun openFullscreen(thumbnail: MediaImage?) {
        val key = controls.value.item?.key?.takeIf { it.kind == PlaybackKind.VideoNote } ?: return
        mutableFullscreen.value = VideoNoteFullscreen(key, thumbnail ?: fullscreen.value?.takeIf { it.key == key }?.thumbnail)
    }

    fun closeFullscreen() {
        mutableFullscreen.value = null
    }

    /** Plays faster while a finger holds; [endBoost] restores the chosen speed. */
    fun startBoost(instance: Long) {
        val current = controls.value
        if (current.instance != instance || current.boosted || rewinding != null || recording || !prepared) return
        pauseAfterBoost = !player.playWhenReady
        player.setPlaybackSpeed(boostSpeed(current.speed))
        publish(current.copy(boosted = true))
        if (pauseAfterBoost) {
            replyPauseOwner = null
            player.play()
        }
    }

    fun endBoost() {
        val current = controls.value
        if (!current.boosted) return
        if (lazyPlayer.isInitialized()) player.setPlaybackSpeed(current.speed)
        publish(current.copy(boosted = false))
        if (pauseAfterBoost && prepared) pause()
        pauseAfterBoost = false
    }

    /** Moves back at twice real time while a finger holds; [endRewind] plays on if it was playing. */
    fun startRewind(instance: Long) {
        val current = controls.value
        if (current.instance != instance || current.boosted || rewinding != null || recording || !prepared) return
        playAfterRewind = player.playWhenReady
        replyPauseOwner = null
        player.pause()
        rewinding = scope.launch { player.rewindWhileHeld() }
    }

    fun endRewind() {
        val job = rewinding ?: return
        job.cancel()
        rewinding = null
        if (playAfterRewind && prepared) player.play()
        playAfterRewind = false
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

    /** Pauses for the message input: a tap into it stops a video note the person was watching. */
    fun pauseForInput(instance: Long) {
        val current = controls.value
        if (current.instance != instance || !current.playRequested && !interrupted || recording) return
        replyPauseOwner = null
        pause()
    }

    fun seekCurrent(item: PlaybackItem, fraction: Float) {
        if (controls.value.item?.key == item.key) seek(item, queue, fraction)
    }

    fun beginRecording(): Boolean {
        if (recording) return false
        recording = true
        if (settings.pauseMusicForVoice.value != false) audioManager.requestAudioFocus(recordingFocus)
        return true
    }

    fun pauseForRecording() {
        val current = controls.value
        // A held finger can play what was paused before it.
        if (recording && (current.playRequested || interrupted) && !pauseAfterBoost) pausedByRecording = current.instance
        pause()
    }

    fun endRecording() {
        recording = false
        resumeAfterRecording()
        // Only now, so that music does not come in between.
        audioManager.abandonAudioFocusRequest(recordingFocus)
    }

    private fun resumeAfterRecording() {
        val paused = pausedByRecording ?: return
        pausedByRecording = null
        val current = controls.value
        if (current.instance != paused || current.playRequested || current.item == null) return
        if (prepared) player.play()
        else if (current.phase != PlaybackPhase.Failed) publish(current.copy(playRequested = true))
    }

    /** Voice messages stop for a call, and a recording that the call interrupts brings nothing back. */
    fun pauseForCall() {
        pausedByRecording = null
        if (playingVoice || interrupted && controls.value.item?.key?.kind == PlaybackKind.Voice) pause()
    }

    fun stop() {
        resetPlayer()
        queue = emptyList()
        publish(PlaybackControls(speed = controls.value.speed), 0, 0)
    }

    /** Pauses other apps for a video that is not played here, as the setting says. The caller closes it. */
    fun movieFocus(player: Player, hold: () -> Boolean): PlaybackFocus =
        PlaybackFocus(context, scope, player, speech = false, enabled = { settings.pauseMusicForMedia.value != false }, hold)

    fun release() {
        prepared = false
        noteVolume.ended(this, now = true)
        focus?.close(now = true)
        if (lazyPlayer.isInitialized()) player.release()
    }

    /** Whether other apps stop playing for this item. Without audio focus both sounds are mixed. */
    private fun pausesOthers(item: PlaybackItem?): Boolean {
        val setting = if (item?.key?.kind == PlaybackKind.Voice) settings.pauseMusicForVoice else settings.pauseMusicForMedia
        return setting.value != false
    }

    private fun pause() {
        if (prepared) {
            player.pause()
            focus?.forgetInterruption()
        } else publish(controls.value.copy(playRequested = false))
    }

    private fun resetPlayer() {
        replyPauseOwner = null
        pausedByRecording = null
        rewinding?.cancel()
        rewinding = null
        playAfterRewind = false
        pauseAfterBoost = false
        if (controls.value.boosted && lazyPlayer.isInitialized()) player.setPlaybackSpeed(controls.value.speed)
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
            if (next != null && !recording) start(next, queue, 0, continued = true)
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
        val note = controls.item?.key?.kind.let { it == PlaybackKind.Voice || it == PlaybackKind.VideoNote }
        if (note && controls.playing) noteVolume.started(this)
        else if (!note || !controls.playRequested) {
            noteVolume.ended(this, now = controls.item != null && !note) { rewinding != null || replyPauseOwner != null }
        }
        if (fullscreen.value?.let { it.key != controls.item?.key } == true) mutableFullscreen.value = null
    }
}
