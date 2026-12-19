package dev.tgclient.files

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChannelMediaCacheTest {
    private val ordinaryChats = mapOf(
        12L to TdApi.ChatTypePrivate(12L),
        -24L to TdApi.ChatTypeBasicGroup(24L),
        -1_000_000_000_036L to TdApi.ChatTypeSupergroup(36L, false)
    )

    @Test
    fun noChannelsSkipsOptimization() {
        assertNull(channelCacheRequest(emptyMap(), 0))
        assertNull(channelCacheRequest(ordinaryChats, 86_400))
    }

    @Test
    fun cleanupAndClearBothOnlyTargetChannels() {
        val channelId = -1_000_000_000_048L
        val chats = ordinaryChats + (channelId to TdApi.ChatTypeSupergroup(48L, true))
        val periodic = checkNotNull(channelCacheRequest(chats, 172_800))
        val clear = checkNotNull(channelCacheRequest(chats, 0))
        assertArrayEquals(longArrayOf(channelId), periodic.chatIds)
        assertArrayEquals(longArrayOf(channelId), clear.chatIds)
        assertEquals(172_800, periodic.ttl)
        assertEquals(0, clear.ttl)
        assertEquals(0L, clear.size)
        assertEquals(0, clear.immunityDelay)
    }
}
