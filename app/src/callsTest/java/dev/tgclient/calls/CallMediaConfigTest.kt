package dev.tgclient.calls

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallMediaConfigTest {
    @Test
    fun usesTheServerSelectedVersionOnly() {
        assertEquals(listOf("11.0.0", "10.0.0"), callAudioVersions)
        assertEquals("10.0.0", negotiatedCallVersion(protocol("10.0.0", "11.0.0"), callAudioVersions))
        assertNull(negotiatedCallVersion(protocol("13.0.0", "11.0.0"), callAudioVersions))
        assertNull(negotiatedCallVersion(protocol(), callAudioVersions))
        assertNull(negotiatedCallVersion(protocol("11.0.0"), SilentCallMediaEngine.libraryVersions))
    }

    @Test
    fun passesTheKeyDirectionPermissionsAndJson() {
        val ready = ready()
        val config = requireNotNull(callMediaConfig(ready, true, callAudioVersions))
        assertArrayEquals(ready.encryptionKey, config.key)
        assertTrue(config.outgoing)
        assertTrue(config.p2p)
        assertEquals(92, config.maxLayer)
        assertEquals(ready.config, config.serverConfig)
        assertEquals(ready.customParameters, config.customParameters)

        ready.allowP2p = false
        assertFalse(requireNotNull(callMediaConfig(ready, false, callAudioVersions)).p2p)
        ready.allowP2p = true
        ready.protocol.udpP2p = false
        assertFalse(requireNotNull(callMediaConfig(ready, false, callAudioVersions)).p2p)
        ready.encryptionKey = ByteArray(255)
        assertNull(callMediaConfig(ready, false, callAudioVersions))
    }

    @Test
    fun mapsBothAddressFamiliesAndStableReflectorIds() {
        val ready = ready(
            TdApi.CallServer(909L, "192.0.2.1", "2001:db8::1", 443,
                TdApi.CallServerTypeTelegramReflector(ByteArray(16) { 0xA5.toByte() }, true)),
            TdApi.CallServer(12L, "", "2001:db8::2", 3478, TdApi.CallServerTypeTelegramReflector(ByteArray(16), false)),
            TdApi.CallServer(100L, "relay.example.test", "", 3478,
                TdApi.CallServerTypeWebrtc("user", "password", true, true)),
            TdApi.CallServer(200L, "", "", 0, TdApi.CallServerTypeWebrtc("", "", true, true))
        )
        val config = requireNotNull(callMediaConfig(ready, false, callAudioVersions))
        val ice = config.servers.toList()
        assertFalse(config.outgoing)
        assertTrue(config.tcp)
        assertEquals(listOf("192.0.2.1", "2001:db8::1", "2001:db8::2", "relay.example.test", "relay.example.test"),
            ice.map { it.host })
        assertEquals(listOf(2, 2, 1, 0, 0), ice.map { it.reflectorId })
        assertEquals(listOf(true, true, true, false, true), ice.map { it.turn })
        assertEquals(listOf(true, true, false, false, false), ice.map { it.tcp })
        assertEquals("reflector", ice.first().username)
        assertEquals("a5".repeat(16), ice.first().password)
        assertEquals("user", ice.last().username)
        assertEquals("password", ice.last().password)
    }

    private fun protocol(vararg versions: String) = TdApi.CallProtocol(true, true, 65, 92, arrayOf(*versions))

    private fun ready(vararg servers: TdApi.CallServer) = TdApi.CallStateReady(
        protocol("11.0.0"), arrayOf(*servers), """{"use_system_ns":true}""", ByteArray(256) { it.toByte() },
        emptyArray(), true, false, """{"audio_dred":false}"""
    )
}
