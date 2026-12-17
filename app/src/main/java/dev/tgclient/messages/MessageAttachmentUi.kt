package dev.tgclient.messages

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.files.FileRepository

@Composable
internal fun AttachmentMenu(state: ComposerState, onPick: (List<Uri>, Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) {
        if (it.isNotEmpty()) onPick(it, true)
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) onPick(it, false)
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
        IconButton(onClick = { session.cancelUpload(upload.messageId) }) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.attachment_cancel))
        }
    }
}
