package dev.tgclient.settings

import android.content.Context
import dev.tgclient.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class FolderPosition(val key: String, val label: Int) {
    LeftRail("left_rail", R.string.settings_folders_left),
    TopTabs("top_tabs", R.string.settings_folders_top)
}

internal class SettingsPreferences(context: Context, private val scope: CoroutineScope) {
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val preferences by lazy { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    private val mutableFolderPosition = MutableStateFlow<FolderPosition?>(null)
    val folderPosition = mutableFolderPosition.asStateFlow()

    init {
        scope.launch(io) {
            val saved = preferences.getString(FOLDER_POSITION, null)
            val position = FolderPosition.entries.firstOrNull { it.key == saved } ?: FolderPosition.LeftRail
            mutableFolderPosition.compareAndSet(null, position)
        }
    }

    fun setFolderPosition(position: FolderPosition) {
        mutableFolderPosition.value = position
        scope.launch(io) { preferences.edit().putString(FOLDER_POSITION, position.key).apply() }
    }

    private companion object {
        const val FOLDER_POSITION = "folder_position"
    }
}
