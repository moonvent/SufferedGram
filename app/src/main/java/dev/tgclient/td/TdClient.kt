package dev.tgclient.td

import android.util.Log
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi

class TdException(val code: Int, override val message: String) : Exception(message)

class TdClient internal constructor(internal val slot: AccountSlot = AccountSlot.Production) {
    internal val environment get() = slot.environment

    // TDLib updates are ordered deltas. Retain them until subscribers catch up, without
    // suspending the native callback thread or dropping events during a burst.
    private val mutableUpdates = MutableSharedFlow<TdApi.Update>(extraBufferCapacity = Int.MAX_VALUE)
    val updates: SharedFlow<TdApi.Update> = mutableUpdates.asSharedFlow()

    private val accountId = MutableStateFlow(0L)
    internal val ownUserId = accountId.asStateFlow()
    internal val myUserId get() = accountId.value

    @Volatile
    private var nativeClient: Client? = null

    // Called on the app's TDLib dispatcher after subscribing, or after the old client closes.
    internal fun start() {
        try {
            Client.execute(TdApi.SetLogVerbosityLevel(1))
        } catch (error: Client.ExecutionException) {
            throw TdException(error.error.code, error.error.message)
        }
        nativeClient = Client.create(
            { result -> if (result is TdApi.Update) onUpdate(result) },
            { Log.e("TdClient", "TDLib update callback failed", it) },
            { Log.e("TdClient", "TDLib result callback failed", it) }
        )
    }

    internal fun onUpdate(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateOption -> if (update.name == "my_id") {
                accountId.value = (update.value as? TdApi.OptionValueInteger)?.value ?: 0L
            }
            is TdApi.UpdateAuthorizationState -> when (update.authorizationState) {
                is TdApi.AuthorizationStateLoggingOut -> accountId.value = 0L
                is TdApi.AuthorizationStateClosed -> {
                    nativeClient = null
                    accountId.value = 0L
                }
            }
        }
        check(mutableUpdates.tryEmit(update)) { "TDLib update buffer exhausted" }
    }

    suspend fun <R : TdApi.Object> send(fn: TdApi.Function<R>): R =
        suspendCancellableCoroutine { continuation ->
            val client = nativeClient
            if (client == null) {
                continuation.resumeWithException(TdException(500, "TDLib client is closed"))
                return@suspendCancellableCoroutine
            }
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
