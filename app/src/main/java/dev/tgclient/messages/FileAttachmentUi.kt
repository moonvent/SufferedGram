package dev.tgclient.messages

import android.content.ActivityNotFoundException
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

private enum class FileAction { Open, Save, Share }

@Composable
internal fun FileAttachmentRow(
    attachment: FileAttachment,
    files: FileRepository,
    foreground: Color,
    modifier: Modifier = Modifier,
    onSelect: (() -> Unit)? = null,
    onQuickReaction: (() -> Unit)? = null,
    playbackControl: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val id = attachment.fileId
    val livePath = if (id == null) null else {
        val path by remember(files, id) { files.localPath(id) }.collectAsStateWithLifecycle()
        path
    }
    val path = attachment.path ?: livePath
    val progress = if (id == null || path != null) null else {
        val percent by remember(files, id) { files.downloadProgress(id) }.collectAsStateWithLifecycle()
        percent
    }
    val name = attachment.name.ifBlank { path?.substringAfterLast('/').orEmpty() }
        .ifBlank { stringResource(R.string.file) }
    val localSize by produceState(0L, path, attachment.size) {
        value = if (attachment.size <= 0 && path != null) withContext(Dispatchers.IO) { File(path).length() } else 0
    }
    val sizeBytes = attachment.size.takeIf { it > 0 } ?: localSize
    val size = remember(sizeBytes, context) {
        sizeBytes.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(context, it) }
    }
    val icon = remember(attachment) { attachment.icon }
    var menu by remember(attachment) { mutableStateOf(false) }
    var busy by remember(attachment) { mutableStateOf(false) }
    fun perform(action: FileAction, downloadOnTap: Boolean = false) {
        if (busy) return
        busy = true
        menu = false
        scope.launch {
            var source = attachment.path
            try {
                if (downloadOnTap && id != null) {
                    source = files.availableMedia(id)
                    if (source == null) {
                        files.downloadAttachment(id)
                        return@launch
                    }
                }
                if (!attachment.canExport) {
                    Toast.makeText(context, R.string.file_restricted, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                if (source == null && id != null) source = files.loadForPlayback(id)
                val local = source ?: throw IOException("Attachment could not be downloaded")
                when (action) {
                    FileAction.Open -> attachment.openOrShare(context, local, share = false)
                    FileAction.Share -> attachment.openOrShare(context, local, share = true)
                    FileAction.Save -> {
                        attachment.saveToDownloads(context, local)
                        Toast.makeText(context, R.string.file_saved_to_downloads, Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: ActivityNotFoundException) {
                val label = if (action == FileAction.Open) R.string.file_no_app else R.string.file_action_error
                Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                if (id != null && source != null) files.invalidateMissing(id, source)
                Toast.makeText(context, R.string.file_action_error, Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
            }
        }
    }

    val actionLabel = stringResource(when {
        path != null -> R.string.file_open_with
        progress != null -> R.string.file_cancel_download
        else -> R.string.file_download
    })
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f, fill = false).combinedClickable(
                onClickLabel = actionLabel,
                onClick = {
                    when {
                        path != null -> perform(FileAction.Open)
                        id != null && progress != null -> files.cancelAttachmentDownload(id)
                        id != null -> perform(FileAction.Open, downloadOnTap = true)
                    }
                },
                onLongClick = onSelect,
                onLongClickLabel = stringResource(R.string.message_select),
                onDoubleClick = onQuickReaction
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val colors = MaterialTheme.colorScheme
            Box(Modifier.size(42.dp).background(colors.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), null, Modifier.size(22.dp), tint = colors.onSecondaryContainer)
                if (progress != null) {
                    if (progress == 0) CircularProgressIndicator(Modifier.matchParentSize(), strokeWidth = 2.dp)
                    else CircularProgressIndicator(
                        progress = { progress / 100f }, modifier = Modifier.matchParentSize(), strokeWidth = 2.dp
                    )
                }
            }
            Column(Modifier.weight(1f, fill = false)) {
                Text(name, color = foreground, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                size?.let { Text(it, color = foreground.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall) }
                if (attachment.detail.isNotBlank()) {
                    Text(
                        attachment.detail, color = foreground.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        playbackControl?.invoke()
        if (attachment.canExport) {
            Box {
                IconButton(onClick = { menu = true }, enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_media_more), stringResource(R.string.file_actions), tint = foreground)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    FileAttachmentActions { perform(it) }
                }
            }
        }
    }
}

@Composable
private fun FileAttachmentActions(onAction: (FileAction) -> Unit) {
    DropdownMenuItem(text = { Text(stringResource(R.string.file_save_to_downloads)) }, onClick = { onAction(FileAction.Save) })
    DropdownMenuItem(text = { Text(stringResource(R.string.media_share)) }, onClick = { onAction(FileAction.Share) })
    DropdownMenuItem(text = { Text(stringResource(R.string.file_open_with)) }, onClick = { onAction(FileAction.Open) })
}
