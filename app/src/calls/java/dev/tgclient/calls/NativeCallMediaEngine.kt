package dev.tgclient.calls

import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import org.drinkless.tdlib.TdApi

internal class NativeCallMediaEngine(context: Context, private val route: CallAudioRoute) : CallMediaEngine {
    private val context = context.applicationContext
    private var handle = 0L
    private var routing = false

    override val libraryVersions: List<String>
        get() = if (CallAudioJni.available(context)) callAudioVersions else SilentCallMediaEngine.libraryVersions

    override fun start(
        ready: TdApi.CallStateReady,
        outgoing: Boolean,
        muted: Boolean,
        speaker: Boolean,
        signaling: (ByteArray) -> Unit,
        update: (CallMediaState) -> Unit
    ) {
        val versions = libraryVersions
        if (versions.isEmpty()) {
            SilentCallMediaEngine.start(ready, outgoing, muted, speaker, signaling, update)
            return
        }
        if (negotiatedCallVersion(ready.protocol, versions) == null) {
            update(CallMediaState.Incompatible)
            return
        }
        val config = callMediaConfig(ready, outgoing, versions)
        if (config == null) {
            update(CallMediaState.Failed)
            return
        }
        try {
            routing = route.start(speaker)
            if (routing) {
                handle = CallAudioJni.start(
                    CallAudioCallbacks(signaling, update), Runnable { update(CallMediaState.Failed) },
                    config.version, config.key, config.outgoing, config.p2p, config.tcp, config.maxLayer,
                    config.serverConfig, config.customParameters, muted, config.servers
                )
            }
        } catch (_: RuntimeException) {
            Log.w(TAG, "Call audio startup failed")
        } catch (_: LinkageError) {
            Log.w(TAG, "Call audio bridge is unavailable")
        }
        if (handle == 0L) {
            releaseRoute()
            update(CallMediaState.Failed)
        }
    }

    override fun onSignaling(data: ByteArray) {
        if (handle != 0L) CallAudioJni.signal(handle, data)
    }

    override fun setMuted(muted: Boolean) {
        if (handle != 0L) CallAudioJni.mute(handle, muted)
    }

    override fun setSpeaker(speaker: Boolean): Boolean = !routing || route.setSpeaker(speaker)

    override fun stop(): Long = try {
        val active = handle
        handle = 0
        if (active == 0L) 0L else CallAudioJni.stop(active)
    } finally {
        releaseRoute()
    }

    private fun releaseRoute() {
        if (!routing) return
        routing = false
        route.stop()
    }

    private companion object {
        const val TAG = "CallAudio"
    }
}

@Keep
internal class CallAudioCallbacks(
    private val signaling: (ByteArray) -> Unit,
    private val update: (CallMediaState) -> Unit
) {
    fun signal(data: ByteArray) = signaling(data)
    fun state(state: Int) = update(CallMediaState.entries.getOrElse(state) { CallMediaState.Failed })
}

@Keep
internal object CallAudioJni {
    private var initialized: Boolean? = null

    @Synchronized
    fun available(context: Context): Boolean {
        initialized?.let { return it }
        val loaded = try {
            System.loadLibrary("suffered_tgcalls")
            System.loadLibrary("suffered_call_audio")
            initialize(context)
        } catch (_: LinkageError) {
            false
        }
        initialized = loaded
        return loaded
    }

    private external fun initialize(context: Context): Boolean
    external fun start(
        callback: CallAudioCallbacks,
        audioError: Runnable,
        version: String,
        key: ByteArray,
        outgoing: Boolean,
        p2p: Boolean,
        tcp: Boolean,
        maxLayer: Int,
        serverConfig: String,
        customParameters: String,
        muted: Boolean,
        servers: Array<CallIceServer>
    ): Long

    external fun signal(handle: Long, data: ByteArray)
    external fun mute(handle: Long, muted: Boolean)
    external fun stop(handle: Long): Long
}
