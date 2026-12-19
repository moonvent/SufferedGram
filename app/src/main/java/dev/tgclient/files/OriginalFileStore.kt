package dev.tgclient.files

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class OriginalFile(val uri: String, val size: Long)

// Android grants belong to the app. A URI can be referenced by several sends or slots.
// Android keeps at most 512 persisted grants per app and drops the oldest beyond that: a dropped grant only means
// the file downloads again, and the limit keeps this map from outgrowing the grants.
internal class OriginalFileStore(
    private val directory: File,
    private val takeRead: (String) -> Boolean,
    private val releaseRead: (String) -> Unit,
    private val limit: Int = 500
) {
    private val slots = mutableMapOf<String, LinkedHashMap<String, OriginalFile>>()

    @Synchronized
    fun stage(slot: String, token: String, original: OriginalFile) {
        val entries = read(slot)
        if (!takeRead(original.uri)) return
        try {
            replace(slot, LinkedHashMap(entries).apply { put(pending(token), original) })
        } catch (failure: Exception) {
            releaseUnused(setOf(original.uri))
            throw failure
        }
    }

    @Synchronized
    fun finish(slot: String, token: String, uniqueId: String?) {
        val entries = read(slot)
        val original = entries[pending(token)] ?: return
        val next = LinkedHashMap(entries)
        next.remove(pending(token))
        if (!uniqueId.isNullOrBlank()) {
            val key = sent(uniqueId)
            next.remove(key)
            next[key] = original
            val excess = next.keys.count { it.startsWith(SENT) } - limit
            if (excess > 0) next.keys.filter { it.startsWith(SENT) }.take(excess).forEach(next::remove)
        }
        replace(slot, next)
    }

    @Synchronized
    fun lookup(slot: String, uniqueId: String): OriginalFile? = read(slot)[sent(uniqueId)]

    fun resolve(slot: String, uniqueId: String, readableSize: (String) -> Long?): String? {
        val original = lookup(slot, uniqueId) ?: return null
        if (readableSize(original.uri) == original.size) return original.uri
        remove(slot, uniqueId, original)
        return null
    }

    @Synchronized
    private fun remove(slot: String, uniqueId: String, expected: OriginalFile) {
        val entries = read(slot)
        val key = sent(uniqueId)
        if (entries[key] == expected) replace(slot, LinkedHashMap(entries).apply { remove(key) })
    }

    @Synchronized
    fun prunePending(slot: String, keep: Set<String>) {
        val entries = read(slot)
        val next = LinkedHashMap(entries)
        if (next.keys.removeAll { it.startsWith(PENDING) && it.removePrefix(PENDING) !in keep }) replace(slot, next)
    }

    @Synchronized
    fun wipe(slot: String) {
        if (read(slot).isNotEmpty()) replace(slot, linkedMapOf())
        Files.deleteIfExists(File(directory, "$slot.tmp").toPath())
    }

    private fun read(slot: String): LinkedHashMap<String, OriginalFile> = slots.getOrPut(slot) {
        val file = File(directory, slot)
        if (!file.isFile) return@getOrPut linkedMapOf()
        DataInputStream(file.inputStream().buffered()).use { input ->
            val count = input.readInt()
            linkedMapOf<String, OriginalFile>().apply {
                repeat(count) { put(input.readUTF(), OriginalFile(input.readUTF(), input.readLong())) }
            }
        }
    }

    private fun replace(slot: String, next: LinkedHashMap<String, OriginalFile>) {
        val previous = read(slot)
        val file = File(directory, slot)
        if (next.isEmpty()) {
            Files.deleteIfExists(file.toPath())
        } else {
            Files.createDirectories(directory.toPath())
            val temporary = File(directory, "$slot.tmp")
            try {
                DataOutputStream(temporary.outputStream().buffered()).use { output ->
                    output.writeInt(next.size)
                    for ((key, original) in next) {
                        output.writeUTF(key)
                        output.writeUTF(original.uri)
                        output.writeLong(original.size)
                    }
                }
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temporary.toPath())
            }
        }
        slots[slot] = next
        val retained = next.values.toHashSet()
        releaseUnused(previous.values.asSequence().filter { it !in retained }.map { it.uri }.toSet())
    }

    private fun releaseUnused(uris: Set<String>) {
        if (uris.isEmpty()) return
        val remaining = uris.toMutableSet()
        directory.list()?.filter { it.startsWith("slot") && !it.endsWith(".tmp") }?.forEach { slot ->
            for (original in read(slot).values) remaining.remove(original.uri)
        }
        remaining.forEach(releaseRead)
    }

    private companion object {
        const val PENDING = "pending/"
        const val SENT = "sent/"
        fun pending(token: String) = PENDING + token
        fun sent(uniqueId: String) = SENT + uniqueId
    }
}

internal suspend fun preferredMediaSource(
    local: () -> String?,
    original: suspend () -> String?
): String? = local() ?: original() ?: local()
