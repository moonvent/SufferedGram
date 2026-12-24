package dev.tgclient.messages

import dev.tgclient.ui.grouped
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.sharing.ShareCache
import dev.tgclient.sharing.ShareRequirements

internal data class StagedAttachments(
    val sources: List<AttachmentSource>,
    val fromMediaPicker: Boolean,
    val asMedia: Boolean = fromMediaPicker,
    val shareCache: ShareCache? = null,
    val shareRequirements: ShareRequirements? = null
) {
    /** Removes camera captures from the cache. Already sent ones have copies of their own. */
    fun deleteCaptures() {
        for (source in sources) if (source is AttachmentSource.Copied && source.capture) source.file.delete()
    }

    fun canSend(state: ComposerState): Boolean =
        if (asMedia) canSendAsMedia(state) else state.documentsAllowed

    fun canSendAsMedia(state: ComposerState): Boolean =
        shareRequirements?.permits(text = false, photo = state.photosAllowed, video = state.videosAllowed, document = false)
            ?: (state.photosAllowed || state.videosAllowed)
}

@Composable
internal fun AttachmentMenu(
    state: ComposerState, onPoll: () -> Unit, onCapture: (Boolean) -> Unit, onPick: (StagedAttachments) -> Unit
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
            Icon(painterResource(R.drawable.ic_attach), stringResource(R.string.attachment_open))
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
            if (state.photosAllowed) {
                DropdownMenuItem(text = { Text(stringResource(R.string.attachment_take_photo)) }, onClick = {
                    open = false
                    onCapture(false)
                })
            }
            if (state.videosAllowed) {
                DropdownMenuItem(text = { Text(stringResource(R.string.attachment_record_video)) }, onClick = {
                    open = false
                    onCapture(true)
                })
            }
            if (state.pollsAllowed) {
                DropdownMenuItem(text = { Text(stringResource(R.string.poll)) }, onClick = {
                    open = false
                    onPoll()
                })
            }
            if (state.documentsAllowed) {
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
    selection: StagedAttachments, state: ComposerState, onModeChange: (Boolean) -> Unit, onRemove: () -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(start = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val count = selection.sources.size
            Text(pluralStringResource(R.plurals.attachment_selected, count, count.grouped()), Modifier.weight(1f))
            IconButton(onClick = onRemove, enabled = !state.sending) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.attachment_remove_selection))
            }
        }
        if (selection.fromMediaPicker) {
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
