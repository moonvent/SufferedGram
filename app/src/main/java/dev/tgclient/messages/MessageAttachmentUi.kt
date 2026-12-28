package dev.tgclient.messages

import dev.tgclient.ui.grouped
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.files.FileRepository

@Composable
internal fun AttachmentMenu(
    state: ComposerState, onPoll: () -> Unit, onLocation: () -> Unit, onCapture: () -> Unit,
    /** Adds to pictures that are already chosen, so only pictures and videos fit. */
    more: Boolean = false,
    onPick: (StagedAttachments) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) {
        if (it.isNotEmpty()) onPick(StagedAttachments(it.map(AttachmentSource::Picked), fromMediaPicker = true))
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) onPick(StagedAttachments(it.map(AttachmentSource::Picked), fromMediaPicker = false))
    }
    Box {
        IconButton(onClick = { open = true }, enabled = !state.sending) {
            Icon(
                painterResource(if (more) R.drawable.ic_add else R.drawable.ic_attach),
                stringResource(if (more) R.string.arrange_add else R.string.attachment_open)
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (state.photosAllowed || state.videosAllowed) {
                DropdownMenuItem(text = { Text(stringResource(R.string.attachment_media)) }, onClick = {
                    open = false
                    val type = when {
                        !state.videosAllowed -> ActivityResultContracts.PickVisualMedia.ImageOnly
                        !state.photosAllowed -> ActivityResultContracts.PickVisualMedia.VideoOnly
                        else -> ActivityResultContracts.PickVisualMedia.ImageAndVideo
                    }
                    media.launch(PickVisualMediaRequest(type))
                })
            }
            if (state.photosAllowed || state.videosAllowed) {
                DropdownMenuItem(text = { Text(stringResource(R.string.camera_title)) }, onClick = {
                    open = false
                    onCapture()
                })
            }
            if (state.pollsAllowed && !more) {
                DropdownMenuItem(text = { Text(stringResource(R.string.poll)) }, onClick = {
                    open = false
                    onPoll()
                })
            }
            if (state.allowed && state.edit == null && !more) {
                DropdownMenuItem(text = { Text(stringResource(R.string.location)) }, onClick = {
                    open = false
                    onLocation()
                })
            }
            if (state.documentsAllowed && !more) {
                DropdownMenuItem(text = { Text(stringResource(R.string.attachment_file)) }, onClick = {
                    open = false
                    documents.launch(arrayOf("*/*"))
                })
            }
        }
    }
}

@Composable
internal fun StagedAttachmentsRow(
    selection: StagedAttachments, state: ComposerState, onModeChange: (Boolean) -> Unit,
    onArrange: () -> Unit, onChangeChat: (() -> Unit)?, add: @Composable () -> Unit, onRemove: () -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(start = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val count = selection.sources.size
            val albums = remember(selection) { if (selection.asMedia) selection.albums().size else 0 }
            Column(Modifier.weight(1f)) {
                Text(pluralStringResource(R.plurals.attachment_selected, count, count.grouped()))
                if (albums > 1) Text(
                    pluralStringResource(R.plurals.arrange_albums, albums, albums.grouped()),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (onChangeChat != null) TextButton(onClick = onChangeChat, enabled = !state.sending) {
                Text(stringResource(R.string.change_chat))
            }
            IconButton(onClick = onRemove, enabled = !state.sending) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.attachment_remove_selection))
            }
        }
        if (selection.fromMediaPicker) {
            LazyRow(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                itemsIndexed(selection.sources) { index, source ->
                    val starts = selection.asMedia && index > 0 && source in selection.albumStarts
                    val label = stringResource(R.string.arrange_item, (index + 1).grouped())
                    AttachmentPicture(
                        source, 160,
                        Modifier.padding(start = if (starts) 10.dp else 0.dp).size(56.dp).clip(RoundedCornerShape(8.dp))
                            .clickable(
                                enabled = !state.sending, onClickLabel = stringResource(R.string.arrange_open), onClick = onArrange
                            )
                            .semantics { contentDescription = label }
                    )
                }
                item { add() }
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(end = 12.dp)) {
                SegmentedButton(
                    selected = selection.asMedia,
                    onClick = { onModeChange(true) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    enabled = !state.sending && selection.canSendAsMedia(state)
                ) {
                    Text(stringResource(R.string.attachment_as_media))
                }
                SegmentedButton(
                    selected = !selection.asMedia,
                    onClick = { onModeChange(false) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    enabled = !state.sending && state.documentsAllowed
                ) {
                    Text(stringResource(R.string.attachment_as_files))
                }
            }
        }
    }
}

@Composable
internal fun AttachmentUpload(upload: PendingUpload, files: FileRepository, session: MessageSession) {
    val progress by remember(files, upload.fileId) { files.uploadProgress(upload.fileId) }.collectAsStateWithLifecycle()
    LaunchedEffect(files, upload.fileId) { files.refreshUpload(upload.fileId) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val percent = progress
        if (percent == null) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            CircularProgressIndicator({ percent / 100f }, Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        Text(
            if (percent == null) stringResource(R.string.attachment_uploading)
            else stringResource(R.string.attachment_upload_percent, percent),
            style = MaterialTheme.typography.labelMedium
        )
        IconButton(onClick = { session.outbox.cancelUpload(upload.messageId) }) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.attachment_cancel))
        }
    }
}
