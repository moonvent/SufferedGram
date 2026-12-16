package dev.tgclient.td

import android.util.Log
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi

class TdException(val code: Int, override val message: String) : Exception(message)

class TdClient(scope: CoroutineScope) {
    // TDLib invokes every callback on its receiver thread. A slow collector must not block it.
    private val pendingUpdates = Channel<TdApi.Update>(Channel.UNLIMITED)
    private val mutableUpdates = MutableSharedFlow<TdApi.Update>()
    val updates: SharedFlow<TdApi.Update> = mutableUpdates.asSharedFlow()

    @Volatile
    private var nativeClient: Client? = null

    init {
        scope.launch {
            for (update in pendingUpdates) mutableUpdates.emit(update)
        }
    }

    // Called on the app's TDLib dispatcher after subscribing, or after the old client closes.
    internal fun start() {
        try {
            Client.execute(TdApi.SetLogVerbosityLevel(1))
        } catch (error: Client.ExecutionException) {
            throw TdException(error.error.code, error.error.message)
        }
        nativeClient = Client.create(
            { result ->
                if (result is TdApi.Update) pendingUpdates.trySend(result).getOrThrow()
            },
            { Log.e("TdClient", "TDLib update callback failed", it) },
            { Log.e("TdClient", "TDLib result callback failed", it) }
        )
    }

    suspend fun <R : TdApi.Object> send(fn: TdApi.Function<R>): R =
        suspendCancellableCoroutine { continuation ->
            val client = checkNotNull(nativeClient) { "TDLib has not started" }
            client.send(fn) { result ->
                if (result is TdApi.Error) {
                    continuation.resumeWithException(TdException(result.code, result.message))
                } else {
                    @Suppress("UNCHECKED_CAST")
                    continuation.resume(result as R)
                }
            }
        }
}
