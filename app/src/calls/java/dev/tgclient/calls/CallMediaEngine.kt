package dev.tgclient.calls

import org.drinkless.tdlib.TdApi

internal interface CallMediaEngine {
    val libraryVersions: List<String>

    fun start(ready: TdApi.CallStateReady, outgoing: Boolean, signaling: (ByteArray) -> Unit)
    fun onSignaling(data: ByteArray)
    fun setMuted(muted: Boolean)
    fun stop()
}

internal object SilentCallMediaEngine : CallMediaEngine {
    // TODO(phase 2): Advertise only the tgcalls versions supported by the audio engine.
    override val libraryVersions = emptyList<String>()

    override fun start(ready: TdApi.CallStateReady, outgoing: Boolean, signaling: (ByteArray) -> Unit) = Unit
    override fun onSignaling(data: ByteArray) = Unit
    override fun setMuted(muted: Boolean) = Unit
    override fun stop() = Unit
}
