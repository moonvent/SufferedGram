package dev.tgclient.media

import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import dev.tgclient.R
import kotlin.math.roundToInt

/**
 * The phone's media volume in the player bar: a tap mutes or unmutes it, holding opens the same dial as the
 * speed button. It is the system media volume, so the volume keys and this button always agree.
 */
@Composable
internal fun VolumeButton() {
    val context = LocalContext.current
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
    if (audio == null || audio.isVolumeFixed) return
    val stream = AudioManager.STREAM_MUSIC
    val min = remember(audio) { audio.getStreamMinVolume(stream) }
    val max = remember(audio) { audio.getStreamMaxVolume(stream) }
    if (max <= min) return
    var level by remember(audio) { mutableIntStateOf(audio.getStreamVolume(stream)) }
    var muted by remember(audio) { mutableStateOf(audio.isStreamMute(stream)) }
    // The volume keys and other apps change it too: Settings.System is notified on every volume change.
    DisposableEffect(audio) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                level = audio.getStreamVolume(stream)
                muted = audio.isStreamMute(stream)
            }
        }
        context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    val range = max - min
    fun percent(value: Float) = ((value - min) * 100f / range).roundToInt()
    val scale = remember(min, max) {
        DialScale(
            min.toFloat(), max.toFloat(), 1f, majorEvery = (range / 5).coerceAtLeast(1),
            degreesPerStep = (160f / range).coerceIn(4f, 14f)
        ) { "${percent(it)}%" }
    }
    var dialLevel by remember { mutableStateOf<Float?>(null) }
    var anchor by remember { mutableStateOf(IntRect.Zero) }
    val windowHeight = LocalWindowInfo.current.containerSize.height
    fun set(value: Float) {
        audio.setStreamVolume(stream, value.roundToInt(), 0)
        level = audio.getStreamVolume(stream)
        muted = audio.isStreamMute(stream)
    }
    fun toggleMute() {
        audio.adjustStreamVolume(stream, AudioManager.ADJUST_TOGGLE_MUTE, 0)
        muted = audio.isStreamMute(stream)
        level = audio.getStreamVolume(stream)
    }
    val silent = muted || level <= min
    val title = stringResource(R.string.media_volume)
    val description = stringResource(R.string.media_volume_state, if (muted) stringResource(R.string.media_volume_muted) else "${percent(level.toFloat())}%")
    val tapLabel = stringResource(if (muted) R.string.media_volume_unmute else R.string.media_volume_mute)
    Box(
        Modifier.size(40.dp, 48.dp)
            .onGloballyPositioned { anchor = it.boundsInWindow().roundToIntRect() }
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick(tapLabel) { toggleMute(); true }
                progressBarRangeInfo = ProgressBarRangeInfo(level.toFloat(), min.toFloat()..max.toFloat(), range - 1)
                setProgress { set(it); true }
            }
            .holdForDial(
                scale, windowHeight, { anchor }, { level.toFloat() },
                onTap = ::toggleMute,
                onOpen = { dialLevel = it },
                onChange = {
                    dialLevel = it
                    set(it)
                },
                onRelease = {
                    dialLevel = null
                    set(it)
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(painterResource(if (silent) R.drawable.ic_volume_off else R.drawable.ic_volume), null)
        dialLevel?.let { ArcDial(anchor, scale, it, title) }
    }
}
