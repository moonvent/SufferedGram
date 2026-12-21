package dev.tgclient.td

import android.util.Log
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi

class TdException(val code: Int, override val message: String) : Exception(message)

internal interface TdBackend {
    fun start(update: (TdApi.Update) -> Unit)
    suspend fun send(function: TdApi.Function<*>): TdApi.Object
}

class TdClient internal constructor(
    internal val slot: AccountSlot = AccountSlot.Production,
    private val backend: TdBackend = NativeTdBackend()
) {
    internal val environment get() = slot.environment

    // Retain ordered deltas until subscribers catch up without suspending producers.
    private val mutableUpdates = MutableSharedFlow<TdApi.Update>(extraBufferCapacity = Int.MAX_VALUE)
    val updates: SharedFlow<TdApi.Update> = mutableUpdates.asSharedFlow()

    private val accountId = MutableStateFlow(0L)
    internal val ownUserId = accountId.asStateFlow()
    internal val myUserId get() = accountId.value
    @Volatile
    internal var repliesBotChatId = 0L
        private set

    internal fun start() = backend.start(::onUpdate)

    internal fun onUpdate(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateOption -> when (update.name) {
                "my_id" -> accountId.value = (update.value as? TdApi.OptionValueInteger)?.value ?: 0L
                "replies_bot_chat_id" -> repliesBotChatId = (update.value as? TdApi.OptionValueInteger)?.value ?: 0L
            }
            is TdApi.UpdateAuthorizationState -> when (update.authorizationState) {
                is TdApi.AuthorizationStateLoggingOut -> accountId.value = 0L
                is TdApi.AuthorizationStateClosed -> {
                    accountId.value = 0L
                }
            }
        }
        check(mutableUpdates.tryEmit(update)) { "TDLib update buffer exhausted" }
    }

    suspend fun <R : TdApi.Object> send(fn: TdApi.Function<R>): R {
        val result = backend.send(fn)
        if (result is TdApi.Error) throw TdException(result.code, result.message)
        @Suppress("UNCHECKED_CAST")
        return result as R
    }
}

private class NativeTdBackend : TdBackend {
    @Volatile
    private var client: Client? = null

    override fun start(update: (TdApi.Update) -> Unit) {
        try {
            Client.execute(TdApi.SetLogVerbosityLevel(1))
        } catch (error: Client.ExecutionException) {
            throw TdException(error.error.code, error.error.message)
        }
        client = Client.create(
            { result ->
                if (result is TdApi.UpdateAuthorizationState && result.authorizationState is TdApi.AuthorizationStateClosed) {
                    client = null
                }
                if (result is TdApi.Update) update(result)
            },
            { Log.e("TdClient", "TDLib update callback failed", it) },
            { Log.e("TdClient", "TDLib result callback failed", it) }
        )
    }

    override suspend fun send(function: TdApi.Function<*>): TdApi.Object =
        suspendCancellableCoroutine { continuation ->
            val active = client
            if (active == null) {
                continuation.resume(TdApi.Error(500, "TDLib client is closed"))
            } else {
                active.send(function) { result -> continuation.resume(result) }
            }
        }
}
