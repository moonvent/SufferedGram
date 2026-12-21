package dev.tgclient.files

import dev.tgclient.td.TdBackend
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRangeTest {
    private val partial = TdApi.File().apply {
        local = TdApi.LocalFile().apply {
            path = "partial"
            downloadOffset = 1024
            downloadedPrefixSize = 512
        }
    }

    private fun client(answer: (TdApi.Function<*>) -> TdApi.Object) = TdClient(backend = object : TdBackend {
        override fun start(update: (TdApi.Update) -> Unit) = Unit
        override suspend fun send(function: TdApi.Function<*>) = answer(function)
    })

    @Test
    fun readsGrowingFileWithoutReplacingSave() = runBlocking {
        var requests = 0
        val client = client {
            check(it is TdApi.GetFile)
            requests++
            partial
        }
        assertEquals("partial", client.mediaRange(1, 1280, 256) { true })
        assertEquals(1, requests)
    }

    @Test
    fun seekRequestsOnlyMissingRangeAndRetryPreservesTheCause() = runBlocking {
        var attempts = 0
        val client = client {
            when (it) {
                is TdApi.GetFile -> partial
                is TdApi.GetFileDownloadedPrefixSize -> TdApi.FileDownloadedPrefixSize(0)
                is TdApi.DownloadFile -> {
                    assertEquals(8192L, it.offset)
                    assertEquals(512L, it.limit)
                    assertTrue(it.synchronous)
                    if (++attempts == 1) TdApi.Error(400, "File not found") else partial
                }
                else -> error("Unexpected request")
            }
        }
        val error = runCatching { client.mediaRange(1, 8192, 512) { false } }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(400, (error?.cause as TdException).code)
        assertEquals("partial", client.mediaRange(1, 8192, 512) { false })
        assertEquals(2, attempts)
    }
}
