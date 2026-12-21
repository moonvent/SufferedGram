package dev.tgclient.media

import android.content.Context
import android.media.AudioManager
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf

internal val LocalCallAudioBusy = staticCompositionLocalOf { flowOf(false) }

internal fun systemCallAudioBusy(context: Context) = callbackFlow {
    val audio = context.getSystemService(AudioManager::class.java)
    fun update(mode: Int) {
        trySend(mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION)
    }
    val listener = AudioManager.OnModeChangedListener(::update)
    audio.addOnModeChangedListener(context.mainExecutor, listener)
    update(audio.mode)
    awaitClose { audio.removeOnModeChangedListener(listener) }
}
