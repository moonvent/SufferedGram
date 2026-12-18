package dev.tgclient.files

import android.util.Log
import dev.tgclient.archive.MessageArchive
import dev.tgclient.auth.AuthRepository
import dev.tgclient.auth.AuthState
import dev.tgclient.auth.AuthStep
import dev.tgclient.settings.AccountStoragePreferences
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.drinkless.tdlib.TdApi

internal class ChannelMediaCache(
    private val client: TdClient,
    private val auth: AuthRepository,
    private val settings: AccountStoragePreferences,
    private val archive: MessageArchive,
    scope: CoroutineScope
) {
    private val cleanup = Mutex()
    private val mutableRevision = MutableStateFlow(0L)
    val revision = mutableRevision.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            auth.state.map(::isReady).distinctUntilChanged().collectLatest { ready ->
                if (!ready) return@collectLatest
                delay(60_000)
                while (true) {
                    try {
                        val cache = settings.channelCache.filterNotNull().first()
                        cleanup.withLock { optimize(cache.days * SECONDS_PER_DAY, maintenance = true) }
                    } catch (failure: TdException) {
                        Log.w("ChannelMediaCache", "Channel cache cleanup failed", failure)
                    }
                    delay(SECONDS_PER_DAY * 1_000L)
                }
            }
        }
    }

    suspend fun storageUsed(): Long? = withContext(Dispatchers.IO) {
        if (!isReady(auth.state.value)) return@withContext null
        try {
            val stats = client.send(TdApi.GetStorageStatisticsFast())
            stats.filesSize + stats.databaseSize + stats.languagePackDatabaseSize + stats.logSize
        } catch (_: TdException) {
            null
        }
    }

    suspend fun clearNow() = withContext(Dispatchers.IO) {
        cleanup.withLock {
            if (!isReady(auth.state.value)) return@withLock
            optimize(ttl = 0)
            archive.clearChannelMedia()
        }
    }

    private fun isReady(state: AuthState) = state.step == AuthStep.Ready && state.environment == client.environment

    private suspend fun optimize(ttl: Int, maintenance: Boolean = false) {
        // OptimizeStorage has no TDLib priority field. Yield between maintenance requests.
        if (maintenance) yield()
        // The per-chat statistics also include cached media from channels outside the chat lists.
        val stats = client.send(TdApi.GetStorageStatistics(-1))
        val owners = stats.byChat.asSequence().map { it.chatId }.filter { it < 0 }.distinct().toList()
        val chatTypes = buildMap {
            for (id in owners) {
                if (maintenance) yield()
                try {
                    put(id, client.send(TdApi.GetChat(id)).type)
                } catch (_: TdException) {
                    // TDLib may still own files for a chat it can no longer resolve.
                }
            }
        }
        if (maintenance) yield()
        channelCacheRequest(chatTypes, ttl)?.let { client.send(it) }
        mutableRevision.value++
    }

    private companion object {
        const val SECONDS_PER_DAY = 24 * 60 * 60
    }
}

internal fun channelCacheRequest(chatTypes: Map<Long, TdApi.ChatType>, ttl: Int): TdApi.OptimizeStorage? {
    val channels = chatTypes.filter { (id, type) ->
        id != 0L && (type as? TdApi.ChatTypeSupergroup)?.isChannel == true
    }.keys.toLongArray()
    // An empty chatIds filter would apply to every chat.
    if (channels.isEmpty()) return null
    val mediaTypes = arrayOf<TdApi.FileType>(
        TdApi.FileTypePhoto(), TdApi.FileTypeVideo(), TdApi.FileTypeVideoNote(),
        TdApi.FileTypeVoiceNote(), TdApi.FileTypeDocument(), TdApi.FileTypeAudio(),
        TdApi.FileTypeAnimation(), TdApi.FileTypeThumbnail(), TdApi.FileTypeLivePhotoVideo()
    )
    val clear = ttl == 0
    return TdApi.OptimizeStorage(
        if (clear) 0L else 9_007_199_254_740_991L, ttl, if (clear) 0 else Int.MAX_VALUE, 0,
        mediaTypes, channels, longArrayOf(), true, 0
    )
}
