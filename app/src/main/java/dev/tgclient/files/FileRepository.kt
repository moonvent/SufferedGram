package dev.tgclient.files

import androidx.compose.runtime.Stable
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

@Stable
class FileRepository internal constructor(
    private val client: TdClient,
    private val scope: CoroutineScope,
    private val originals: SentOriginals,
    private val awaitFinalization: suspend (String) -> Unit
) {
    private class Entry {
        val path = MutableStateFlow<String?>(null)
        val localPath = path.asStateFlow()
        val progress = MutableStateFlow<Int?>(null)
        val downloadProgress = progress.asStateFlow()
        val upload = MutableStateFlow<Int?>(null)
        val uploadProgress = upload.asStateFlow()
        @Volatile var completedFile: TdApi.File? = null

        var uniqueId: String? = null
        var revision = 0
        var receivedFile = false
        var download: Deferred<Result<String?>>? = null
        var priority = 0
        @Volatile var size = 0L
        var exportLock: Mutex? = null
        var exportFile: MutableStateFlow<TdApi.File?>? = null
    }

    private val entries = ConcurrentHashMap<Int, Entry>()
    private val visibleDownloads = Semaphore(6)
    private val avatarDownloads = Semaphore(3)
    private val videoNoteDownloads = Semaphore(3)
    private val completions = MutableSharedFlow<TdApi.File>(extraBufferCapacity = Int.MAX_VALUE)
    internal val completed = completions.asSharedFlow()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                when (update) {
                    is TdApi.UpdateFile -> {
                        entries[update.file.id]?.applyFile(update.file)
                        if (update.file.downloadedPath() != null) completions.tryEmit(update.file)
                    }
                    is TdApi.UpdateAuthorizationState -> when (update.authorizationState) {
                        is TdApi.AuthorizationStateLoggingOut,
                        is TdApi.AuthorizationStateClosing,
                        is TdApi.AuthorizationStateClosed -> clear()
                    }
                }
            }
        }
    }

    internal fun streamSize(fileId: Int): Long? = entries[fileId]?.size?.takeIf { it > 0 }

    internal fun completedFile(fileId: Int): TdApi.File? = entries[fileId]?.completedFile

    fun localPath(fileId: Int): StateFlow<String?> =
        entries.computeIfAbsent(fileId) { Entry() }.localPath

    internal fun downloadProgress(fileId: Int): StateFlow<Int?> =
        entries.computeIfAbsent(fileId) { Entry() }.downloadProgress

    internal fun uploadProgress(fileId: Int): StateFlow<Int?> =
        entries.computeIfAbsent(fileId) { Entry() }.uploadProgress

    internal suspend fun refreshUpload(fileId: Int) = withContext(scope.coroutineContext.minusKey(Job)) {
        val entry = entries.computeIfAbsent(fileId) { Entry() }
        val revision = entry.revision
        try {
            val file = client.send(TdApi.GetFile(fileId))
            if (entry.revision == revision) entry.applyFile(file)
        } catch (_: TdException) {
            // Subsequent UpdateFile events can still supply progress.
        }
    }

    internal suspend fun awaitSentMedia(uniqueId: String) = awaitFinalization(uniqueId)

    // Archive work already runs on IO.
    internal fun hasOriginal(uniqueId: String): Boolean =
        uniqueId.isNotBlank() && originals.hasMapping(uniqueId)

    internal fun resolveOriginal(uniqueId: String): String? =
        uniqueId.takeIf(String::isNotBlank)?.let(originals::resolve)

    internal suspend fun availableMedia(fileId: Int): String? =
        withContext(scope.coroutineContext.minusKey(Job)) {
            val entry = entries.computeIfAbsent(fileId) { Entry() }
            availableMedia(fileId, entry)
        }

    internal suspend fun refreshMedia(fileId: Int) = withContext(scope.coroutineContext.minusKey(Job)) {
        val entry = entries.computeIfAbsent(fileId) { Entry() }
        val revision = entry.revision
        val file = client.send(TdApi.GetFile(fileId))
        if (entry.revision == revision) entry.applyFile(file)
    }

    private suspend fun refreshIfNeeded(fileId: Int, entry: Entry) {
        if (!entry.receivedFile) {
            try {
                refreshMedia(fileId)
            } catch (_: TdException) {
                // A download can still provide the file state.
            }
        }
    }

    private suspend fun availableMedia(fileId: Int, entry: Entry): String? {
        refreshIfNeeded(fileId, entry)
        val uniqueId = entry.uniqueId
        if (uniqueId != null) awaitFinalization(uniqueId)
        val path = entry.path.value
        val source = withContext(Dispatchers.IO) {
            preferredMediaSource(
                local = { entry.path.value?.takeIf { File(it).isFile } },
                original = { uniqueId?.let(originals::resolve) }
            )
        }
        if (path != null && source != path && entry.path.value == path) {
            entry.path.value = null
            entry.progress.value = null
        }
        return source
    }

    internal suspend fun loadForPlayback(fileId: Int, reportFailure: Boolean = false): String? =
        withContext(scope.coroutineContext.minusKey(Job)) {
            val entry = entries.computeIfAbsent(fileId) { Entry() }
            availableMedia(fileId, entry)?.let { return@withContext it }
            val download = entry.download
            val result = if (download != null && download.isActive && entry.priority == 32) download.await()
                else startDownload(fileId, entry, 32).await()
            if (reportFailure) result.getOrThrow() else result.getOrNull()
        }

    // The viewer's loading thread reads only a range confirmed by TDLib.
    internal suspend fun streamRangePath(fileId: Int, offset: Long, length: Int): String =
        withContext(scope.coroutineContext.minusKey(Job)) {
            val entry = entries.computeIfAbsent(fileId) { Entry() }
            entry.path.value?.let { return@withContext it }
            client.mediaRange(fileId, offset, length) {
                entry.download?.isActive == true || entry.exportFile != null
            }
        }

    internal suspend fun readStreamRange(fileId: Int, offset: Long, length: Int): ByteArray =
        try {
            client.send(TdApi.ReadFilePart(fileId, offset, length.toLong())).data
        } catch (error: TdException) {
            throw IOException("Video range unavailable", error)
        }

    // The photo supplied with a chat includes the initial local file state.
    internal fun track(file: TdApi.File) {
        val entry = entries.computeIfAbsent(file.id) { Entry() }
        if (!entry.receivedFile) entry.applyFile(file)
        else if (entry.uniqueId == null) entry.uniqueId = file.remote?.uniqueId?.takeIf(String::isNotBlank)
    }

    internal fun invalidateMissing(fileId: Int, path: String) {
        scope.launch {
            val entry = entries[fileId] ?: return@launch
            if (entry.path.value != path) return@launch
            val missing = withContext(Dispatchers.IO) { !File(path).isFile }
            if (missing && entry.path.value == path) {
                entry.path.value = null
                entry.progress.value = null
            }
        }
    }

    fun requestDownload(fileId: Int) {
        scope.launch {
            val entry = entries.computeIfAbsent(fileId) { Entry() }
            if (entry.path.value == null && entry.download?.isActive != true) startDownload(fileId, entry, 16)
        }
    }

    internal fun downloadAttachment(fileId: Int) {
        scope.launch {
            val entry = entries.computeIfAbsent(fileId) { Entry() }
            if (entry.path.value == null && entry.download?.isActive != true) startDownload(fileId, entry, 32)
        }
    }

    internal fun cancelAttachmentDownload(fileId: Int) {
        scope.launch {
            val entry = entries[fileId] ?: return@launch
            if (entry.path.value != null) return@launch
            entry.download?.cancel()
            entry.download = null
            entry.progress.value = null
            val revision = entry.revision
            try {
                client.send(TdApi.CancelDownloadFile(fileId, false))
            } catch (_: TdException) {
                try {
                    val file = client.send(TdApi.GetFile(fileId))
                    if (entry.revision == revision && entry.download == null) entry.applyFile(file)
                } catch (_: TdException) {
                    // A subsequent file update can restore progress.
                }
            }
        }
    }

    // Offscreen rows stop waiting for a slot. Transfers already started fill the disk cache.
    suspend fun loadVisible(fileId: Int) = loadVisible(fileId, 16)

    internal suspend fun prefetchVideoNote(fileId: Int): Unit = withContext(scope.coroutineContext.minusKey(Job)) {
        val entry = entries.computeIfAbsent(fileId) { Entry() }
        val completed = entry.completedFile
        if (completed != null) completions.tryEmit(completed)
        // A page of history can bring dozens of clips. They go below what is on screen (16) and a few at a time.
        else scope.launch { loadVisible(fileId, 12, videoNoteDownloads) }
    }

    internal suspend fun prefetchMedia(fileId: Int) = withContext(scope.coroutineContext.minusKey(Job)) {
        val entry = entries.computeIfAbsent(fileId) { Entry() }
        if (entry.download?.isActive == true) return@withContext
        refreshIfNeeded(fileId, entry)
        // GetFile can discover completed media without delivering an UpdateFile.
        entry.completedFile?.let {
            completions.tryEmit(it)
            return@withContext
        }
        val uniqueId = entry.uniqueId
        if (uniqueId != null) {
            awaitFinalization(uniqueId)
            // Opening a provider can be expensive. Validate it when the user opens the media.
            if (withContext(Dispatchers.IO) { hasOriginal(uniqueId) }) return@withContext
        }
        loadVisible(fileId, 8)
    }

    internal suspend fun loadChatListAvatar(fileId: Int) = loadVisible(fileId, 4, avatarDownloads)

    internal suspend fun loadForExport(fileId: Int): String? =
        withContext(scope.coroutineContext.minusKey(Job)) {
            val entry = entries.computeIfAbsent(fileId) { Entry() }
            val lock = entry.exportLock ?: Mutex().also { entry.exportLock = it }
            lock.withLock {
                if (entries[fileId] !== entry) return@withLock null
                availableMedia(fileId, entry)?.let { return@withLock it }
                entry.download?.takeIf { it.isActive }?.join()

                val initial = client.send(TdApi.GetFile(fileId))
                initial.downloadedPath()?.takeIf { File(it).isFile }?.let { return@withLock it }
                entry.download?.takeIf { it.isActive }?.join()
                entry.path.value?.takeIf { File(it).isFile }?.let { return@withLock it }
                if (entries[fileId] !== entry) return@withLock null

                val state = MutableStateFlow<TdApi.File?>(initial)
                entry.exportFile = state
                var ownsDownload = false
                try {
                    val revision = entry.revision
                    // Finish the asynchronous request before a cancellation can send CancelDownloadFile.
                    withContext(NonCancellable) {
                        val file = client.send(TdApi.DownloadFile(fileId, 1, 0, 0, false))
                        ownsDownload = !initial.local.isDownloadingActive && file.local.isDownloadingActive
                        if (entry.revision == revision && entries[fileId] === entry) entry.applyFile(file)
                    }
                    coroutineContext.ensureActive()
                    state.first { file ->
                        file == null || !file.local.isDownloadingActive || file.downloadedPath() != null
                    }?.downloadedPath()
                } finally {
                    entry.exportFile = null
                    if (ownsDownload && state.value?.local?.isDownloadingActive == true &&
                        entries[fileId] === entry && entry.download?.isActive != true
                    ) withContext(NonCancellable) {
                        try {
                            client.send(TdApi.CancelDownloadFile(fileId, false))
                        } catch (_: TdException) {
                            // TDLib may already have canceled the request.
                        }
                    }
                }
            }
        }

    private suspend fun loadVisible(fileId: Int, priority: Int, slots: Semaphore = visibleDownloads) =
        withContext(scope.coroutineContext.minusKey(Job)) {
            val entry = entries.computeIfAbsent(fileId) { Entry() }
            if (entry.path.value != null || entry.download?.isActive == true) return@withContext
            slots.acquire()
            var releaseSlot = true
            try {
                if (entry.path.value == null && entry.download?.isActive != true) {
                    val download = startDownload(fileId, entry, priority)
                    download.invokeOnCompletion { slots.release() }
                    releaseSlot = false
                    download.join()
                }
            } finally {
                if (releaseSlot) slots.release()
            }
        }

    private fun startDownload(fileId: Int, entry: Entry, priority: Int): Deferred<Result<String?>> {
        entry.download?.cancel()
        entry.priority = priority
        if (entry.path.value == null) entry.progress.value = entry.progress.value ?: 0
        return scope.async(start = CoroutineStart.LAZY) {
            try {
                val file = client.send(TdApi.DownloadFile(fileId, priority, 0, 0, true))
                if (file.downloadedPath() != null) {
                    entry.applyFile(file)
                    completions.tryEmit(file)
                }
                Result.success(entry.path.value)
            } catch (error: TdException) {
                Result.failure(error)
            } finally {
                if (entry.download === coroutineContext[Job] && entry.path.value == null) {
                    entry.progress.value = null
                }
            }
        }.also { download ->
            entry.download = download
            download.start()
        }
    }

    private fun Entry.applyFile(file: TdApi.File) {
        receivedFile = true
        if (file.size > 0) size = file.size
        file.remote?.uniqueId?.takeIf(String::isNotBlank)?.let { uniqueId = it }
        revision++
        exportFile?.value = file
        val local = file.local
        val completedPath = file.downloadedPath()
        completedFile = file.takeIf { completedPath != null }
        path.value = completedPath
        val total = file.size.takeIf { it > 0 } ?: file.expectedSize
        val remote = file.remote
        upload.value = when {
            remote.isUploadingCompleted -> 100
            total > 0 && remote.uploadedSize > 0 ->
                (remote.uploadedSize.toDouble() / total * 100).toInt().coerceIn(0, 99)
            else -> null
        }
        val downloading = local.isDownloadingActive || download?.isActive == true
        progress.value = when {
            local.isDownloadingCompleted -> 100
            downloading && total > 0 -> (local.downloadedSize.toDouble() / total * 100).toInt().coerceIn(0, 99)
            downloading -> 0
            else -> null
        }
    }

    private fun clear() {
        for (entry in entries.values) {
            entry.download?.cancel()
            entry.exportFile?.value = null
            entry.path.value = null
            entry.progress.value = null
            entry.upload.value = null
        }
        entries.clear()
    }
}

internal fun TdApi.File.downloadedPath(): String? =
    local?.takeIf { it.isDownloadingCompleted }?.path?.takeIf(String::isNotBlank)

// TDLib cancels the previous DownloadFile when the offset or limit changes.
// Read a growing full download as soon as the requested bytes are available.
internal suspend fun TdClient.mediaRange(
    fileId: Int, offset: Long, length: Int, saving: () -> Boolean
): String {
    try {
        var hurried = false
        while (true) {
            val file = send(TdApi.GetFile(fileId))
            file.downloadedPath()?.let { return it }
            val local = file.local
            if (local.path.isNotEmpty()) {
                val relative = offset - local.downloadOffset
                if (relative >= 0 && local.downloadedPrefixSize - relative >= length ||
                    send(TdApi.GetFileDownloadedPrefixSize(fileId, offset)).size >= length
                ) return local.path
            }
            if (!saving()) break
            // The same full range only changes the priority: the player waits for a download that was in no hurry.
            if (!hurried) {
                hurried = true
                send(TdApi.DownloadFile(fileId, 32, 0, 0, false))
            }
            kotlinx.coroutines.delay(100)
        }
        return send(TdApi.DownloadFile(fileId, 32, offset, length.toLong(), true)).local.path
            .takeIf(String::isNotEmpty) ?: throw IOException("TDLib returned no media path")
    } catch (error: TdException) {
        throw IOException("Media range unavailable", error)
    }
}
