package dev.tgclient.files

import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

class FileRepository(private val client: TdClient, private val scope: CoroutineScope) {
    private class Entry {
        val path = MutableStateFlow<String?>(null)
        val localPath = path.asStateFlow()
        var receivedFile = false
        var download: Job? = null
    }

    private val entries = ConcurrentHashMap<Int, Entry>()
    private val visibleDownloads = Semaphore(6)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                when (update) {
                    is TdApi.UpdateFile -> entries[update.file.id]?.applyFile(update.file)
                    is TdApi.UpdateAuthorizationState -> when (update.authorizationState) {
                        is TdApi.AuthorizationStateLoggingOut,
                        is TdApi.AuthorizationStateClosing,
                        is TdApi.AuthorizationStateClosed -> clear()
                    }
                }
            }
        }
    }

    fun localPath(fileId: Int): StateFlow<String?> =
        entries.computeIfAbsent(fileId) { Entry() }.localPath

    // The photo supplied with a chat includes the initial local file state.
    internal fun track(file: TdApi.File) {
        val entry = entries.computeIfAbsent(file.id) { Entry() }
        if (!entry.receivedFile) entry.applyFile(file)
    }

    fun requestDownload(fileId: Int) {
        scope.launch {
            val entry = entries.computeIfAbsent(fileId) { Entry() }
            if (entry.path.value == null && entry.download?.isActive != true) startDownload(fileId, entry)
        }
    }

    // Offscreen rows stop waiting for a slot. Transfers already started fill the disk cache.
    suspend fun loadVisible(fileId: Int) = withContext(scope.coroutineContext.minusKey(Job)) {
        val entry = entries.computeIfAbsent(fileId) { Entry() }
        if (entry.path.value != null || entry.download?.isActive == true) return@withContext
        visibleDownloads.acquire()
        var releaseSlot = true
        try {
            if (entry.path.value == null && entry.download?.isActive != true) {
                val download = startDownload(fileId, entry)
                download.invokeOnCompletion { visibleDownloads.release() }
                releaseSlot = false
                download.join()
            }
        } finally {
            if (releaseSlot) visibleDownloads.release()
        }
    }

    private fun startDownload(fileId: Int, entry: Entry): Job = scope.launch {
        try {
            val file = client.send(TdApi.DownloadFile(fileId, 16, 0, 0, true))
            entry.applyFile(file)
        } catch (_: TdException) {
            // The placeholder stays visible. Showing the item again can retry.
        }
    }.also { entry.download = it }

    private fun Entry.applyFile(file: TdApi.File) {
        receivedFile = true
        val local = file.local
        path.value = local.path.takeIf { local.isDownloadingCompleted && it.isNotBlank() }
    }

    private fun clear() {
        for (entry in entries.values) {
            entry.download?.cancel()
            entry.path.value = null
        }
        entries.clear()
    }
}
