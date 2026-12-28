package dev.tgclient.settings

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class WhatsNewItem(@param:DrawableRes val icon: Int, @param:StringRes val title: Int, @param:StringRes val body: Int)

internal data class ReleaseNotes(val id: Int, val items: List<WhatsNewItem>)

/**
 * Newest first. For an update worth telling about, add notes with the next id at the top: the id only grows and is
 * independent of versionCode. Users who already saw the previous notes then get the new ones once.
 */
internal val releaseNotes = listOf(
    ReleaseNotes(
        6, listOf(
            WhatsNewItem(R.drawable.ic_profile_place, R.string.whats_new_location_title, R.string.whats_new_location_body),
            WhatsNewItem(R.drawable.ic_audio, R.string.whats_new_volume_title, R.string.whats_new_volume_body),
            WhatsNewItem(R.drawable.ic_qr, R.string.whats_new_qr_title, R.string.whats_new_qr_body),
            WhatsNewItem(R.drawable.ic_archive_trash, R.string.whats_new_erase_title, R.string.whats_new_erase_body)
        )
    ),
    ReleaseNotes(
        5, listOf(
            WhatsNewItem(R.drawable.ic_add, R.string.whats_new_camera_title, R.string.whats_new_camera_body),
            WhatsNewItem(R.drawable.ic_message_forward, R.string.whats_new_change_chat_title, R.string.whats_new_change_chat_body),
            WhatsNewItem(R.drawable.ic_file_image, R.string.whats_new_content_title, R.string.whats_new_content_body),
            WhatsNewItem(R.drawable.ic_folder_archive, R.string.whats_new_archive_title, R.string.whats_new_archive_body)
        )
    ),
    ReleaseNotes(
        4, listOf(
            WhatsNewItem(R.drawable.ic_down, R.string.whats_new_bottom_title, R.string.whats_new_bottom_body),
            WhatsNewItem(R.drawable.ic_video_note, R.string.whats_new_circles_title, R.string.whats_new_circles_body),
            WhatsNewItem(R.drawable.ic_audio, R.string.whats_new_music_title, R.string.whats_new_music_body),
            WhatsNewItem(R.drawable.ic_profile_link, R.string.whats_new_links_title, R.string.whats_new_links_body)
        )
    ),
    ReleaseNotes(
        3, listOf(
            WhatsNewItem(R.drawable.ic_profile_groups, R.string.whats_new_chats_title, R.string.whats_new_chats_body),
            WhatsNewItem(R.drawable.ic_profile_person, R.string.whats_new_mentions_title, R.string.whats_new_mentions_body),
            WhatsNewItem(R.drawable.ic_folder_money, R.string.whats_new_stars_title, R.string.whats_new_stars_body)
        )
    ),
    ReleaseNotes(
        2, listOf(
            WhatsNewItem(R.drawable.ic_reply, R.string.whats_new_quote_title, R.string.whats_new_quote_body),
            WhatsNewItem(R.drawable.ic_play, R.string.whats_new_gifs_title, R.string.whats_new_gifs_body),
            WhatsNewItem(R.drawable.ic_bot_grid, R.string.whats_new_web_apps_title, R.string.whats_new_web_apps_body),
            WhatsNewItem(R.drawable.ic_edit, R.string.whats_new_profile_title, R.string.whats_new_profile_body)
        )
    ),
    ReleaseNotes(
        1, listOf(
            WhatsNewItem(R.drawable.ic_clock, R.string.whats_new_timecode_title, R.string.whats_new_timecode_body),
            WhatsNewItem(R.drawable.ic_play, R.string.whats_new_seek_title, R.string.whats_new_seek_body),
            WhatsNewItem(R.drawable.ic_search, R.string.whats_new_settings_title, R.string.whats_new_settings_body),
            WhatsNewItem(R.drawable.ic_document, R.string.whats_new_files_title, R.string.whats_new_files_body)
        )
    )
)

private const val MaxItems = 8

/**
 * The items to show. [seen] is the id of the last notes shown, null when none was ever stored: then an [updated]
 * install (from a version before this screen) gets the newest notes and a fresh install gets nothing.
 */
internal fun pendingNotes(seen: Int?, updated: Boolean, notes: List<ReleaseNotes> = releaseNotes): List<WhatsNewItem> {
    val newest = notes.firstOrNull() ?: return emptyList()
    val unseen = when {
        seen != null -> notes.filter { it.id > seen }
        updated -> listOf(newest)
        else -> emptyList()
    }
    return unseen.flatMap { it.items }.distinct().take(MaxItems)
}

/** Decides once per process, after the first chat-list frame, whether this launch follows an update with notes. */
internal class WhatsNewStore(
    private val context: Context,
    private val scope: CoroutineScope,
    initialDisplay: Deferred<Unit>
) {
    private val preferences by lazy { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    private val newest = releaseNotes.first().id
    private val mutablePending = MutableStateFlow<List<WhatsNewItem>>(emptyList())
    val pending = mutablePending.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            initialDisplay.await()
            val seen = preferences.getInt(SEEN, -1).takeIf { it >= 0 }
            val items = pendingNotes(seen, updated = wasUpdated())
            if (items.isNotEmpty()) mutablePending.value = items
            else if (seen != newest) preferences.edit().putInt(SEEN, newest).apply()
        }
    }

    fun dismiss() {
        mutablePending.value = emptyList()
        scope.launch(Dispatchers.IO) { preferences.edit().putInt(SEEN, newest).apply() }
    }

    // A fresh install has both times equal; any later install over it moves lastUpdateTime.
    private fun wasUpdated(): Boolean = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.lastUpdateTime > info.firstInstallTime
    }.getOrDefault(false)

    private companion object {
        const val SEEN = "whats_new_seen"
    }
}

internal const val WhatsNewDoneTag = "whats_new_done"

@Composable
internal fun WhatsNewScreen(items: List<WhatsNewItem>, afterUpdate: Boolean = true, onDone: () -> Unit) {
    BackHandler(onBack = onDone)
    Surface(Modifier.fillMaxSize().testTag("whats_new")) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                item {
                    Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 32.dp, bottom = 16.dp)) {
                        if (afterUpdate) {
                            Text(
                                stringResource(R.string.whats_new_label),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                        Text(
                            stringResource(R.string.whats_new_title),
                            Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineMedium
                        )
                    }
                }
                itemsIndexed(items) { index, item ->
                    if (index > 0) HorizontalDivider(Modifier.padding(start = 80.dp, end = 24.dp))
                    WhatsNewRow(item)
                }
            }
            HorizontalDivider()
            Button(
                onClick = onDone,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp).testTag(WhatsNewDoneTag)
            ) {
                Text(stringResource(R.string.whats_new_done))
            }
        }
    }
}

@Composable
private fun WhatsNewRow(item: WhatsNewItem) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painterResource(item.icon), contentDescription = null, modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(item.title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(item.body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
