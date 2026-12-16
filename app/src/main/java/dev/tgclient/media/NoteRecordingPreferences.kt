package dev.tgclient.media

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Stable
internal class NoteRecordingPreferences private constructor(
    private val preferences: SharedPreferences,
    video: Boolean,
    private val requested: MutableSet<String>
) {
    var preferVideo by mutableStateOf(video)
        private set

    fun setVideoMode(video: Boolean) {
        preferVideo = video
        preferences.edit().putBoolean("video_mode", video).apply()
    }

    fun wasRequested(permission: String): Boolean = permission in requested

    fun markRequested(permissions: List<String>) {
        requested.addAll(permissions)
        preferences.edit().apply {
            permissions.forEach { putBoolean(it, true) }
        }.apply()
    }

    companion object {
        suspend fun load(context: Context): NoteRecordingPreferences = withContext(Dispatchers.IO) {
            val preferences = context.getSharedPreferences("note_recording", Context.MODE_PRIVATE)
            val requested = mutableSetOf<String>()
            for (permission in listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)) {
                if (preferences.getBoolean(permission, false)) requested.add(permission)
            }
            NoteRecordingPreferences(preferences, preferences.getBoolean("video_mode", false), requested)
        }
    }
}
