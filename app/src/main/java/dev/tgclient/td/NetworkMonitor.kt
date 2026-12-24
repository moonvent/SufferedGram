package dev.tgclient.td

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.drinkless.tdlib.TdApi

internal enum class NetworkKind { None, Mobile, Roaming, WiFi, Other }

/** [changes] counts the networks since the app started: moving to another Wi-Fi network is a change too. */
internal data class NetworkState(val kind: NetworkKind, val changes: Int)

/**
 * Tells TDLib about network changes. Without this it keeps waiting on connections of a network that is gone, and pauses
 * for seconds between attempts after the phone was offline.
 */
internal class NetworkMonitor(private val context: Context) {
    private val tracker = NetworkTracker<Network>()
    private val mutableState = MutableStateFlow(tracker.state)
    val state = mutableState.asStateFlow()

    fun start() {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val active = manager.activeNetwork
        tracker.start(active, active?.let(manager::getNetworkCapabilities)?.kind ?: NetworkKind.Other)
        mutableState.value = tracker.state
        // The system calls these one after another, on one thread.
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                update { available(network, capabilities.kind) }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = update { blocked(network, blocked) }

            override fun onLost(network: Network) = update { lost(network) }
        })
    }

    private fun update(change: NetworkTracker<Network>.() -> Unit) {
        tracker.change()
        mutableState.value = tracker.state
    }

    private val NetworkCapabilities.kind
        get() = when {
            hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkKind.WiFi
            !hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkKind.Other
            hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) -> NetworkKind.Mobile
            else -> NetworkKind.Roaming
        }
}

/** Counts the changes that TDLib has to know about. The system repeats its reports, for example with each new signal strength. */
internal class NetworkTracker<N : Any> {
    private var network: N? = null
    private var kind = NetworkKind.Other
    private var blocked = false
    var state = NetworkState(NetworkKind.Other, 0)
        private set

    /** The network that TDLib started with needs no report. Being offline does. */
    fun start(network: N?, kind: NetworkKind) {
        this.network = network
        this.kind = kind
        state = if (network == null) NetworkState(NetworkKind.None, 1) else NetworkState(kind, 0)
    }

    fun available(network: N, kind: NetworkKind) {
        val changed = network != this.network
        if (changed) blocked = false
        this.network = network
        this.kind = kind
        report(changed)
    }

    /** The system can cut the app off from a network that works, for example in Doze. */
    fun blocked(network: N, blocked: Boolean) {
        if (network != this.network) return
        this.blocked = blocked
        report(changed = false)
    }

    fun lost(network: N) {
        if (network != this.network) return
        this.network = null
        report(changed = false)
    }

    private fun report(changed: Boolean) {
        val current = if (network == null || blocked) NetworkKind.None else kind
        if (current == state.kind && (!changed || current == NetworkKind.None)) return
        state = NetworkState(current, state.changes + 1)
    }
}

internal val NetworkKind.tdType: TdApi.NetworkType
    get() = when (this) {
        NetworkKind.None -> TdApi.NetworkTypeNone()
        NetworkKind.Mobile -> TdApi.NetworkTypeMobile()
        NetworkKind.Roaming -> TdApi.NetworkTypeMobileRoaming()
        NetworkKind.WiFi -> TdApi.NetworkTypeWiFi()
        NetworkKind.Other -> TdApi.NetworkTypeOther()
    }
