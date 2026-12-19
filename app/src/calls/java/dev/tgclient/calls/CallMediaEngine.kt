package dev.tgclient.calls

import org.drinkless.tdlib.TdApi

internal enum class CallMediaState { Connecting, Connected, Reconnecting, Failed, Incompatible }

internal interface CallMediaEngine {
    val libraryVersions: List<String>

    fun start(
        ready: TdApi.CallStateReady,
        outgoing: Boolean,
        muted: Boolean,
        speaker: Boolean,
        signaling: (ByteArray) -> Unit,
        update: (CallMediaState) -> Unit
    )
    fun onSignaling(data: ByteArray)
    fun setMuted(muted: Boolean)
    fun setSpeaker(speaker: Boolean): Boolean
    fun stop(): Long
}

internal object SilentCallMediaEngine : CallMediaEngine {
    override val libraryVersions = emptyList<String>()

    override fun start(
        ready: TdApi.CallStateReady,
        outgoing: Boolean,
        muted: Boolean,
        speaker: Boolean,
        signaling: (ByteArray) -> Unit,
        update: (CallMediaState) -> Unit
    ) = Unit

    override fun onSignaling(data: ByteArray) = Unit
    override fun setMuted(muted: Boolean) = Unit
    override fun setSpeaker(speaker: Boolean) = false
    override fun stop() = 0L
}
