package dev.tgclient.calls

import androidx.annotation.Keep
import org.drinkless.tdlib.TdApi

internal val callAudioVersions = listOf("11.0.0", "10.0.0")

// The server puts the negotiated version first. Both peers must use that version.
internal fun negotiatedCallVersion(protocol: TdApi.CallProtocol, supported: List<String>): String? =
    protocol.libraryVersions?.firstOrNull()?.takeIf(supported::contains)

@Keep
internal class CallIceServer(
    @JvmField val host: String,
    @JvmField val port: Int,
    @JvmField val username: String = "",
    @JvmField val password: String = "",
    @JvmField val turn: Boolean = false,
    @JvmField val tcp: Boolean = false,
    @JvmField val reflectorId: Int = 0
)

internal class CallMediaConfig(
    val version: String,
    val key: ByteArray,
    val outgoing: Boolean,
    val p2p: Boolean,
    val tcp: Boolean,
    val maxLayer: Int,
    val serverConfig: String,
    val customParameters: String,
    val servers: Array<CallIceServer>
)

@OptIn(ExperimentalStdlibApi::class)
internal fun callMediaConfig(
    ready: TdApi.CallStateReady,
    outgoing: Boolean,
    versions: List<String>
): CallMediaConfig? {
    val protocol = ready.protocol ?: return null
    val version = negotiatedCallVersion(protocol, versions) ?: return null
    val key = ready.encryptionKey?.takeIf { it.size == 256 } ?: return null
    val servers = ready.servers.orEmpty()
    val reflectorIds = servers.asSequence().filter { it.type is TdApi.CallServerTypeTelegramReflector }
        .map { it.id }.distinct().sorted().withIndex().associate { it.value to it.index + 1 }

    val ice = buildList {
        for (server in servers) {
            if (server.port !in 1..65_535) continue
            val hosts = listOfNotNull(server.ipAddress, server.ipv6Address).filter(String::isNotBlank).distinct()
            for (host in hosts) {
                when (val type = server.type) {
                    is TdApi.CallServerTypeTelegramReflector -> {
                        val id = reflectorIds.getValue(server.id)
                        val tag = type.peerTag
                        if (id > 255 || tag?.size != 16) continue
                        add(CallIceServer(host, server.port, "reflector", tag.toHexString(), true, type.isTcp, id))
                    }
                    is TdApi.CallServerTypeWebrtc -> {
                        if (type.supportsStun) add(CallIceServer(host, server.port))
                        if (type.supportsTurn && !type.username.isNullOrEmpty() && !type.password.isNullOrEmpty()) {
                            add(CallIceServer(host, server.port, type.username, type.password, turn = true))
                        }
                    }
                }
            }
        }
    }
    return CallMediaConfig(
        version, key, outgoing, ready.allowP2p && protocol.udpP2p, ice.any { it.tcp },
        protocol.maxLayer, ready.config.orEmpty(), ready.customParameters.orEmpty(), ice.toTypedArray()
    )
}
