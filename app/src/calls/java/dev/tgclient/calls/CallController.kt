package dev.tgclient.calls

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.profile.displayName
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

internal const val DEMO_CALLS_UNAVAILABLE = "DEMO_CALLS_UNAVAILABLE"

internal data class CallPeer(val name: String, val photoId: Int?)

internal data class CurrentCall(
    val userId: Long,
    val outgoing: Boolean,
    val status: CallStatus,
    val token: String = UUID.randomUUID().toString(),
    val id: Int? = null,
    val peer: CallPeer? = null,
    val accepted: Boolean = false,
    val muted: Boolean = false,
    val speaker: Boolean = false,
    val hasAudio: Boolean = false
) {
    val incoming get() = status.phase == CallPhase.Incoming
    val ongoing get() = (outgoing || accepted) && !status.phase.terminal
}

internal class CallController(
    private val client: TdClient,
    val files: FileRepository,
    private val scope: CoroutineScope,
    context: Context
) {
    private val currentState = MutableStateFlow<CurrentCall?>(null)
    val current = currentState.asStateFlow()

    private val commands = Channel<() -> Unit>(Channel.UNLIMITED)
    private val ignoredIds = LinkedHashSet<Int>()
    private var mediaId: Int? = null
    private val earlySignals = ArrayDeque<Pair<Int, ByteArray>>()
    private val media = NativeCallMediaEngine(context)
    private val route = CallAudioRoute(context, ::dispatch)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                when (update) {
                    is TdApi.UpdateCall -> dispatch { onCall(update.call) }
                    is TdApi.UpdateNewCallSignalingData -> dispatch {
                        receiveSignal(update.callId, update.data)
                    }
                    is TdApi.UpdateAuthorizationState -> when (update.authorizationState) {
                        is TdApi.AuthorizationStateLoggingOut, is TdApi.AuthorizationStateClosed -> dispatch { clear() }
                    }
                }
            }
        }
        scope.launch(callWorker) {
            for (command in commands) command()
        }
    }

    fun start(userId: Long) = dispatch {
        if (currentState.value?.status?.phase?.terminal == false) return@dispatch
        val protocol = protocol()
        val call = CurrentCall(
            userId, outgoing = true, CallStatus(CallPhase.Connecting, R.string.call_connecting),
            hasAudio = protocol.libraryVersions.isNotEmpty()
        )
        if (call.hasAudio && !openRoute()) {
            finish(call.copy(status = CallStatus(CallPhase.Error, R.string.call_audio_failed)))
            return@dispatch
        }
        currentState.value = call
        loadPeer(call)
        request(call, TdApi.CreateCall(userId, protocol, false)) { active, result ->
            if (active.id == null) {
                val identified = active.copy(id = result.id)
                currentState.value = identified
                if (identified.status.phase == CallPhase.Ending) discard(identified)
            }
        }
    }

    fun accept(token: String) = dispatch {
        val call = currentState.value?.takeIf { it.token == token && it.incoming } ?: return@dispatch
        val id = call.id ?: return@dispatch
        val protocol = protocol()
        val connecting = call.copy(
            accepted = true, status = CallStatus(CallPhase.Connecting, R.string.call_connecting),
            hasAudio = protocol.libraryVersions.isNotEmpty()
        )
        if (connecting.hasAudio && !openRoute()) {
            discardInBackground(id)
            finish(connecting.copy(status = CallStatus(CallPhase.Error, R.string.call_audio_failed)))
            return@dispatch
        }
        currentState.value = connecting
        request(connecting, TdApi.AcceptCall(id, protocol), onError = { active, error ->
            discardInBackground(id)
            finish(active.copy(status = errorStatus(active, error)))
        }) { _, _ -> }
    }

    fun decline(token: String) = dispatch {
        currentState.value?.takeIf { it.token == token && it.incoming }?.let(::end)
    }

    fun hangUp(token: String) = dispatch {
        currentState.value?.takeIf { it.token == token && it.ongoing }?.let(::end)
    }

    fun toggleMute(token: String) = dispatch {
        val call = currentState.value?.takeIf { it.token == token && it.ongoing && it.hasAudio } ?: return@dispatch
        currentState.value = call.copy(muted = !call.muted)
        media.setMuted(!call.muted)
    }

    fun toggleSpeaker(token: String) = dispatch {
        val call = currentState.value?.takeIf { it.token == token && it.ongoing && it.hasAudio } ?: return@dispatch
        if (route.setSpeaker(!call.speaker)) currentState.value = call.copy(speaker = !call.speaker)
    }

    // The account scope has been cancelled and joined before the graph calls this.
    suspend fun close() = withContext(callWorker) {
        commands.cancel()
        clear()
    }

    private fun dispatch(command: () -> Unit) {
        commands.trySend(command)
    }

    private fun protocol() = TdApi.CallProtocol(true, true, 65, 92, media.libraryVersions.toTypedArray())

    private fun onCall(update: TdApi.Call) {
        if (update.isVideo || update.id in ignoredIds) return
        val active = currentState.value
        val existing = active?.takeIf {
            it.id == update.id || (it.id == null && it.outgoing && update.isOutgoing && it.userId == update.userId)
        }
        if (existing == null) {
            if (update.isOutgoing || update.state !is TdApi.CallStatePending) return
            if (active != null && !active.status.phase.terminal) {
                ignore(update.id)
                discardInBackground(update.id)
                return
            }
            val incoming = CurrentCall(
                update.userId, outgoing = false, callStatus(update, null, SystemClock.elapsedRealtime()), id = update.id
            )
            currentState.value = incoming
            loadPeer(incoming)
            return
        }

        val status = callStatus(update, existing.status, SystemClock.elapsedRealtime(), existing.hasAudio)
        val changed = existing.copy(id = update.id, status = status)
        if (status.phase.terminal) {
            finish(changed)
        } else if (existing.status.phase == CallPhase.Ending) {
            if (existing.id == null) {
                val ending = existing.copy(id = update.id)
                currentState.value = ending
                discard(ending)
            }
        } else {
            currentState.value = changed
            val ready = update.state as? TdApi.CallStateReady
            if (ready != null && mediaId != update.id) {
                mediaId = update.id
                media.start(
                    ready, update.isOutgoing, changed.muted,
                    signaling = { data ->
                        dispatch {
                            if (mediaId == update.id) scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                sendOrLog(TdApi.SendCallSignalingData(update.id, data))
                            }
                        }
                    },
                    update = { state -> dispatch { onMediaState(update.id, state) } }
                )
                for ((id, data) in earlySignals) {
                    if (id == update.id) media.onSignaling(data)
                }
                earlySignals.clear()
            }
            if (status.phase == CallPhase.Ending) stopMedia()
        }
    }

    private fun receiveSignal(id: Int, data: ByteArray) {
        if (mediaId == id) {
            media.onSignaling(data)
            return
        }
        val call = currentState.value ?: return
        if (!call.hasAudio || !call.ongoing || call.status.phase == CallPhase.Ending) return
        if (call.id != null && call.id != id) return
        if (earlySignals.size == 64) earlySignals.removeFirst()
        earlySignals.addLast(id to data)
    }

    private fun onMediaState(id: Int, state: CallMediaState) {
        val call = currentState.value?.takeIf { mediaId == id && it.id == id } ?: return
        val status = call.status
        when (state) {
            CallMediaState.Connecting -> Unit
            CallMediaState.Connected -> currentState.value = call.copy(status = status.copy(
                phase = CallPhase.Connected, label = R.string.call_connected,
                connectedAt = status.connectedAt ?: SystemClock.elapsedRealtime()
            ))
            CallMediaState.Reconnecting -> if (status.connectedAt != null) {
                currentState.value = call.copy(status = status.copy(
                    phase = CallPhase.Reconnecting, label = R.string.call_reconnecting
                ))
            }
            CallMediaState.Failed, CallMediaState.Incompatible -> {
                val label = if (state == CallMediaState.Incompatible) R.string.call_audio_incompatible
                    else R.string.call_audio_failed
                val duration = callDuration(status.connectedAt, SystemClock.elapsedRealtime())
                val relay = stopMedia()
                finish(call.copy(status = status.copy(phase = CallPhase.Error, label = label)))
                scope.launch { sendOrLog(TdApi.DiscardCall(id, true, "", duration, false, relay)) }
            }
        }
    }

    private fun loadPeer(call: CurrentCall) {
        scope.launch {
            val user = sendOrLog(TdApi.GetUser(call.userId)) ?: return@launch
            val photo = user.profilePhoto?.small
            photo?.let(files::track)
            val peer = CallPeer(user.displayName(), photo?.id)
            dispatch {
                currentState.value?.takeIf { it.token == call.token }?.let { currentState.value = it.copy(peer = peer) }
            }
        }
    }

    private fun end(call: CurrentCall) {
        if (call.status.phase == CallPhase.Ending) return
        val ending = call.copy(status = call.status.copy(phase = CallPhase.Ending, label = R.string.call_ending))
        currentState.value = ending
        val relay = stopMedia()
        if (call.id != null) discard(ending, declined = call.incoming, relay)
    }

    private fun discard(call: CurrentCall, declined: Boolean = false, relay: Long = 0L) {
        val id = requireNotNull(call.id)
        val duration = callDuration(call.status.connectedAt, SystemClock.elapsedRealtime())
        request(call, TdApi.DiscardCall(id, false, "", duration, false, relay)) { _, _ ->
            // The final update can be queued behind the reply. Give TDLib time to report its reason.
            scope.launch {
                delay(1_000)
                dispatch {
                    currentState.value?.takeIf { it.token == call.token && !it.status.phase.terminal }?.let {
                        val label = if (declined) R.string.call_ended_declined else R.string.call_ended_hung_up
                        finish(it.copy(status = CallStatus(CallPhase.Ended, label, call.status.connectedAt)))
                    }
                }
            }
        }
    }

    private fun discardInBackground(id: Int) {
        scope.launch { sendOrLog(TdApi.DiscardCall(id, false, "", 0, false, 0L)) }
    }

    private fun finish(call: CurrentCall) {
        call.id?.let(::ignore)
        stopMedia()
        currentState.value = call
        scope.launch {
            delay(3_000)
            dispatch { if (currentState.value?.token == call.token) currentState.value = null }
        }
    }

    private fun ignore(id: Int) {
        ignoredIds.add(id)
        if (ignoredIds.size > 32) ignoredIds.remove(ignoredIds.first())
    }

    private fun clear() {
        stopMedia()
        currentState.value = null
        ignoredIds.clear()
    }

    private fun stopMedia(): Long {
        earlySignals.clear()
        val active = mediaId
        mediaId = null
        return try {
            if (active == null) 0L else media.stop()
        } finally {
            route.stop()
        }
    }

    private fun openRoute(): Boolean = try {
        route.start(speaker = false)
    } catch (error: RuntimeException) {
        Log.w("CallController", "No audio route", error)
        false
    }

    private fun errorStatus(call: CurrentCall, error: TdException): CallStatus {
        val label = if (error.message == DEMO_CALLS_UNAVAILABLE) R.string.call_demo_unavailable else R.string.call_error
        return CallStatus(CallPhase.Error, label, call.status.connectedAt)
    }

    private fun <T : TdApi.Object> request(
        call: CurrentCall,
        function: TdApi.Function<T>,
        onError: (CurrentCall, TdException) -> Unit = { active, error ->
            finish(active.copy(status = errorStatus(active, error)))
        },
        onResult: (CurrentCall, T) -> Unit
    ) {
        scope.launch {
            try {
                val result = client.send(function)
                dispatch {
                    currentState.value?.takeIf { it.token == call.token && !it.status.phase.terminal }?.let {
                        onResult(it, result)
                    }
                }
            } catch (error: TdException) {
                logFailure(function, error)
                dispatch {
                    currentState.value?.takeIf { it.token == call.token && !it.status.phase.terminal }?.let {
                        onError(it, error)
                    }
                }
            }
        }
    }

    private suspend fun <T : TdApi.Object> sendOrLog(function: TdApi.Function<T>): T? = try {
        client.send(function)
    } catch (error: TdException) {
        logFailure(function, error)
        null
    }

    private fun logFailure(function: TdApi.Function<*>, error: TdException) {
        Log.w("CallController", "${function.javaClass.simpleName} failed (${error.code})")
    }
}
