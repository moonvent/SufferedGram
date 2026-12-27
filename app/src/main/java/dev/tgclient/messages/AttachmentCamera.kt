package dev.tgclient.messages

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import dev.tgclient.R
import dev.tgclient.td.AccountSlot
import java.io.File

/** Captures belong to one account, so that removing it removes them too. */
internal fun Context.attachmentCameraDirectory(slot: AccountSlot) = File(cacheDir, "attachment-camera/" + slot.localName("slot"))

/** Runs [onOpen] once the camera may be used and there is a place for its files. */
@Composable
internal fun rememberAttachmentCamera(slot: AccountSlot, onError: (Int) -> Unit, onOpen: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val open = {
        val directory = context.attachmentCameraDirectory(slot)
        directory.mkdirs()
        val expiry = System.currentTimeMillis() - 86_400_000L
        directory.listFiles()?.filter { it.lastModified() < expiry }?.forEach { it.delete() }
        onOpen()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) open() else onError(R.string.attachment_camera_permission)
    }
    return {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) open()
        else permission.launch(Manifest.permission.CAMERA)
    }
}
