package dev.tgclient.messages

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import dev.tgclient.R
import dev.tgclient.td.AccountSlot
import dev.tgclient.sharing.ShareRequirements
import java.io.File
import java.io.IOException

/** Captures belong to one account, so that removing it removes them too. */
internal fun Context.attachmentCameraDirectory(slot: AccountSlot) = File(cacheDir, "attachment-camera/" + slot.localName("slot"))

@Composable
internal fun rememberAttachmentCamera(
    slot: AccountSlot,
    onError: (Int) -> Unit,
    onPick: (StagedAttachments) -> Unit
): (Boolean) -> Unit {
    val context = LocalContext.current
    val directory = context.attachmentCameraDirectory(slot)
    var pendingFile by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedVideo by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val finish: (Boolean, Boolean) -> Unit = { success, video ->
        val file = pendingFile?.let { File(directory, it) }
        pendingFile = null
        if (success && file != null && file.length() > 0) {
            val mime = if (video) "video/mp4" else "image/jpeg"
            onPick(StagedAttachments(
                listOf(AttachmentSource.Copied(file, mime, capture = true)), fromMediaPicker = true,
                shareRequirements = ShareRequirements(hasText = false, photos = !video, videos = video)
            ))
        } else {
            file?.delete()
            if (success) onError(R.string.attachment_camera_failed)
        }
    }
    val photoCapture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { finish(it, false) }
    val videoCapture = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { finish(it, true) }
    val launch = { video: Boolean ->
        try {
            directory.mkdirs()
            val expiry = System.currentTimeMillis() - 86_400_000L
            directory.listFiles()?.filter { it.lastModified() < expiry }?.forEach { it.delete() }
            val file = File.createTempFile("capture-", if (video) ".mp4" else ".jpg", directory)
            pendingFile = file.name
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.viewer", file)
            if (video) videoCapture.launch(uri) else photoCapture.launch(uri)
        } catch (_: ActivityNotFoundException) {
            finish(false, video)
            onError(R.string.attachment_camera_failed)
        } catch (_: SecurityException) {
            finish(false, video)
            onError(R.string.attachment_camera_failed)
        } catch (_: IOException) {
            onError(R.string.attachment_camera_failed)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val video = requestedVideo
        requestedVideo = null
        if (granted && video != null) launch(video)
        else if (!granted) onError(R.string.attachment_camera_permission)
    }
    return { video ->
        if (pendingFile == null && requestedVideo == null) {
            if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) launch(video)
            else {
                requestedVideo = video
                permission.launch(Manifest.permission.CAMERA)
            }
        }
    }
}
