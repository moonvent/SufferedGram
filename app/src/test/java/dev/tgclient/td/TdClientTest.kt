package dev.tgclient.td

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Test

class TdClientTest {
    @Test
    fun slowSubscriberDoesNotBlockOrLoseUpdates() = runBlocking {
        val client = TdClient()
        val updates = listOf(
            TdApi.UpdateConnectionState(TdApi.ConnectionStateConnecting()),
            TdApi.UpdateConnectionState(TdApi.ConnectionStateUpdating()),
            TdApi.UpdateConnectionState(TdApi.ConnectionStateReady())
        )
        val slowStarted = CompletableDeferred<Unit>()
        val resumeSlow = CompletableDeferred<Unit>()
        val slowReceived = mutableListOf<TdApi.Update>()
        val fastReceived = mutableListOf<TdApi.Update>()
        val slow = launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.take(updates.size).collect { update ->
                slowStarted.complete(Unit)
                resumeSlow.await()
                slowReceived += update
            }
        }
        val fast = launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.take(updates.size).toList(fastReceived)
        }

        try {
            withTimeout(5_000) {
                client.onUpdate(updates.first())
                slowStarted.await()
                updates.drop(1).forEach(client::onUpdate)
                fast.join()
                assertEquals(updates, fastReceived)

                resumeSlow.complete(Unit)
                slow.join()
                assertEquals(updates, slowReceived)
            }
        } finally {
            fast.cancelAndJoin()
            slow.cancelAndJoin()
        }
    }
}
