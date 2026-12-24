package dev.tgclient.messages

import dev.tgclient.ui.grouped
import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.archive.ArchivedMessage
import dev.tgclient.files.FileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal val MessageRow.hasMediaToSave: Boolean
    get() = when (kind) {
        MessageKind.Photo, MessageKind.Album, MessageKind.Video, MessageKind.Animation,
        MessageKind.Circle, MessageKind.Voice, MessageKind.Audio, MessageKind.Document -> true
        else -> false
    }

internal data class SelectedMediaMessage(
    val id: Long,
    val archived: Boolean,
    val message: TdApi.Message? = null
)

internal sealed interface SelectedMediaFile {
    data class Download(val file: TdApi.File, val name: String, val mime: String, val gallery: Boolean) :
        SelectedMediaFile

    data class Retained(val path: String, val name: String, val mime: String, val gallery: Boolean) :
        SelectedMediaFile

    data object Protected : SelectedMediaFile
}

internal fun TdApi.MessageContent.selectedMediaFile(): SelectedMediaFile.Download? = when (this) {
    is TdApi.MessagePhoto, is TdApi.MessageVideo, is TdApi.MessageAnimation ->
        viewerSource()?.let { SelectedMediaFile.Download(it.file, it.name, it.mime, gallery = true) }
    is TdApi.MessageVideoNote -> if (isSecret) null else
        SelectedMediaFile.Download(videoNote.video, "", "video/mp4", gallery = true)
    is TdApi.MessageVoiceNote -> with(voiceNote) {
        SelectedMediaFile.Download(voice, "", mimeType, gallery = false)
    }
    is TdApi.MessageAudio -> with(audio) {
        SelectedMediaFile.Download(audio, fileName, mimeType, gallery = false)
    }
    is TdApi.MessageDocument -> with(document) {
        SelectedMediaFile.Download(document, fileName, mimeType, gallery = false)
    }
    else -> null
}

internal fun ArchivedMessage.recoverableVideoNoteId(): String? {
    if (!canCopy || content.kind != TdApi.MessageVideoNote.CONSTRUCTOR) return null
    return content.media?.remoteId?.takeIf { it.isNotBlank() && !it.startsWith("unique:") }
}

internal fun ArchivedMessage.selectedMediaFile(): SelectedMediaFile? {
    if (!canCopy) return SelectedMediaFile.Protected
    val media = content.media ?: return null
    val path = media.localPath ?: return null
    val sourceName = media.sourcePath?.let(::safeFileName).orEmpty()
    val kind = content.kind
    val mime = when (kind) {
        TdApi.MessagePhoto.CONSTRUCTOR -> "image/jpeg"
        TdApi.MessageVideo.CONSTRUCTOR, TdApi.MessageVideoNote.CONSTRUCTOR -> "video/mp4"
        TdApi.MessageAnimation.CONSTRUCTOR -> if (path.endsWith(".gif", ignoreCase = true)) "image/gif" else "video/mp4"
        else -> ""
    }
    val name = if (kind == TdApi.MessageDocument.CONSTRUCTOR) content.title.ifBlank { sourceName } else sourceName
    return SelectedMediaFile.Retained(path, name, mime, gallery = mime.isNotBlank())
}

private data class MediaSaveProgress(val processed: Int, val total: Int)
private enum class MediaSaveOutcome { Saved, Failed, Protected, AlreadyInGallery }

internal class SelectedMediaSave {
    private var job: Job? = null
    private var progress by mutableStateOf<MediaSaveProgress?>(null)
    val busy by derivedStateOf { progress != null }

    fun start(
        scope: CoroutineScope,
        context: Context,
        session: MessageSession,
        files: FileRepository,
        snackbar: SnackbarHostState,
        rows: List<MessageRow>
    ) {
        if (busy) return
        val mediaRows = rows.filter(MessageRow::hasMediaToSave)
        if (mediaRows.isEmpty()) return
        progress = MediaSaveProgress(0, mediaRows.sumOf { it.messageIds.size })
        job?.cancel()
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val result = try {
                val messages = session.selectedMedia.messages(mediaRows)
                progress = MediaSaveProgress(0, messages.size)
                saveFiles(context, session, files, messages)
            } finally {
                progress = null
            }
            snackbar.showSnackbar(result, duration = SnackbarDuration.Short)
        }
    }

    fun cancel() {
        job?.cancel()
    }

    @Composable
    fun ProgressSnackbar() {
        val current = progress ?: return
        Snackbar(modifier = Modifier.padding(12.dp), action = {
            TextButton(onClick = ::cancel) { Text(stringResource(R.string.save_selected_media_cancel)) }
        }) {
            Text(stringResource(R.string.save_selected_media_progress, current.processed.grouped(), current.total.grouped()))
        }
    }

    private suspend fun saveFiles(
        context: Context,
        session: MessageSession,
        files: FileRepository,
        messages: List<SelectedMediaMessage>
    ): String = coroutineScope {
        val remaining = messages.iterator()
        var saved = 0
        var failed = 0
        var protectedCount = 0
        var alreadyInGallery = 0
        // Workers resume on the screen scope. TDLib and MediaStore work use their own dispatchers.
        List(minOf(3, messages.size)) {
            launch {
                while (remaining.hasNext()) {
                    when (saveOne(context, session, files, remaining.next())) {
                        MediaSaveOutcome.Saved -> saved++
                        MediaSaveOutcome.Failed -> failed++
                        MediaSaveOutcome.Protected -> protectedCount++
                        MediaSaveOutcome.AlreadyInGallery -> alreadyInGallery++
                    }
                    progress = MediaSaveProgress(saved + failed + protectedCount + alreadyInGallery, messages.size)
                }
            }
        }.joinAll()
        val result = if (saved == 0 && failed == 0 && alreadyInGallery == 1) {
            context.getString(R.string.original_already_in_gallery)
        } else if (failed > 0) context.getString(R.string.save_selected_media_failed, saved.grouped(), failed.grouped())
            else context.resources.getQuantityString(R.plurals.save_selected_media_saved, saved, saved.grouped())
        val withExisting = if (alreadyInGallery > 0 && (saved > 0 || failed > 0 || alreadyInGallery > 1)) {
            context.getString(R.string.original_gallery_save_result, result, alreadyInGallery.grouped())
        } else result
        if (protectedCount > 0) context.getString(R.string.save_selected_media_protected, withExisting, protectedCount.grouped())
        else withExisting
    }

    private suspend fun saveOne(
        context: Context,
        session: MessageSession,
        files: FileRepository,
        selected: SelectedMediaMessage
    ): MediaSaveOutcome = try {
        when (val media = session.selectedMedia.file(selected)) {
            is SelectedMediaFile.Download -> {
                val path = files.loadForExport(media.file.id)
                if (path == null) MediaSaveOutcome.Failed else {
                    saveFile(context, path, media.name, media.mime, media.gallery)
                }
            }
            is SelectedMediaFile.Retained -> {
                saveFile(context, media.path, media.name, media.mime, media.gallery)
            }
            SelectedMediaFile.Protected -> MediaSaveOutcome.Protected
            null -> MediaSaveOutcome.Failed
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        MediaSaveOutcome.Failed
    }

    private suspend fun saveFile(context: Context, path: String, name: String, mime: String, gallery: Boolean): MediaSaveOutcome {
        val alreadyInGallery = if (gallery) {
            val displayName = safeFileName(name) ?: safeFileName(path) ?: "media"
            saveMediaFile(context, path, displayName, mime, gallery = true)
        } else {
            FileAttachment(name = name, mime = mime, path = path).saveToDownloads(context, path)
            false
        }
        return if (alreadyInGallery) MediaSaveOutcome.AlreadyInGallery else MediaSaveOutcome.Saved
    }
}
