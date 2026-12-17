package dev.tgclient.messages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.archive.ArchivedMessage
import dev.tgclient.files.FileRepository
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.SoundBubble
import dev.tgclient.media.VideoNoteBubble

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditHistorySheet(
    session: MessageSession,
    ids: List<Long>,
    files: FileRepository,
    playback: MediaPlaybackController,
    onDismiss: () -> Unit,
    onMedia: (MediaTap) -> Unit
) {
    val versions by produceState<List<List<ArchivedMessage>>?>(null, session, ids) {
        value = ids.map { session.editHistory(it) }.filter { it.isNotEmpty() }
    }
    val context = LocalContext.current
    val formatting = remember(context, files) { MessageFormatting(context, files) }
    val clock = remember(context) { MessageClock(context) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            stringResource(R.string.archive_edit_history),
            Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
            style = MaterialTheme.typography.titleLarge
        )
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            val width = maxWidth
            val entries = versions
            when {
                entries == null -> Text(stringResource(R.string.archive_loading), Modifier.padding(bottom = 20.dp))
                entries.isEmpty() -> Text(stringResource(R.string.archive_history_empty), Modifier.padding(bottom = 20.dp))
                else -> LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    entries.forEachIndexed { part, history ->
                        if (entries.size > 1) item {
                            Text(
                                stringResource(R.string.archive_album_item, part + 1),
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        itemsIndexed(history) { index, version ->
                            if (index > 0) HorizontalDivider(Modifier.padding(bottom = 12.dp))
                            val time = stringResource(
                                R.string.archive_version_time, clock.dayLabel(clock.day(version.versionTime)),
                                clock.time(version.versionTime)
                            )
                            Text(
                                if (index == history.lastIndex) stringResource(R.string.archive_current_version, time) else time,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge
                            )
                            var revealed by remember(version) { mutableStateOf(emptySet<Int>()) }
                            val body = remember(version, formatting, revealed) {
                                formatting.archivedBody(version.content, revealed) { revealed = revealed + it }
                            }
                            val note = body.notePlaybackItem(version.chatId, version.id) { version.signature }
                            if (note != null) {
                                val queue = { listOf(note) }
                                val voice = body.voice
                                val video = body.videoNote
                                if (voice != null) {
                                    SoundBubble(note, voice.waveform, false, width, playback, queue, null, null)
                                } else if (video != null) {
                                    VideoNoteBubble(note, video, version.outgoing, width, files, playback, queue, null, null)
                                }
                            }
                            val visual = body.image?.takeIf {
                                body.archivedPath != null && body.kind in archiveViewerKinds
                            }
                            val display = if (visual != null) body.copy(image = visual.copy(viewerMessageId = version.id)) else body
                            BodyContent(
                                display.copy(attachment = display.attachment?.copy(canExport = version.canCopy)),
                                width, MaterialTheme.colorScheme.onSurface, files, showImage = body.videoNote == null,
                                onOpen = if (visual == null) null else { image, path ->
                                    onDismiss()
                                    onMedia(MediaTap(version.id, emptyList(), image, path, archivedVersion = version))
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

private val archiveViewerKinds = setOf(MessageKind.Photo, MessageKind.Video, MessageKind.Animation)
