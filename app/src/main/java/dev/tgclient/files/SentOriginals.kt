package dev.tgclient.files

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdEnvironment
import java.io.File
import java.io.IOException
import java.io.InputStream

internal class SentOriginals(private val context: Context, private val slot: AccountSlot) {
    private val slotName = slot.localName("slot")

    fun stage(token: String, uri: Uri, copiedSize: Long?) = attempt {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return@attempt
        val size = copiedSize ?: context.contentResolver.readableSize(uri) ?: return@attempt
        store(context).stage(slotName, token, OriginalFile(uri.toString(), size))
    }

    fun finish(token: String, uniqueId: String?) = attempt { store(context).finish(slotName, token, uniqueId) }

    fun prunePending(keep: Set<String>) = attempt { store(context).prunePending(slotName, keep) }

    fun hasMapping(uniqueId: String): Boolean =
        attempt { store(context).lookup(slotName, uniqueId) != null } == true

    fun resolve(uniqueId: String): String? = attempt {
        store(context).resolve(slotName, uniqueId) { context.contentResolver.readableSize(Uri.parse(it)) }
    }

    private inline fun <T> attempt(action: () -> T): T? {
        if (slot.environment == TdEnvironment.Demo) return null
        return try {
            action()
        } catch (failure: IOException) {
            Log.w("SentOriginals", "Could not update original media references", failure)
            null
        }
    }

    companion object {
        private var shared: OriginalFileStore? = null

        @Synchronized
        private fun store(context: Context): OriginalFileStore = shared ?: run {
            val resolver = context.applicationContext.contentResolver
            val flag = Intent.FLAG_GRANT_READ_URI_PERMISSION
            OriginalFileStore(File(context.noBackupFilesDir, "sent-originals"), { uri ->
                try {
                    resolver.takePersistableUriPermission(Uri.parse(uri), flag)
                    true
                } catch (_: SecurityException) {
                    false
                }
            }, { uri ->
                try {
                    resolver.releasePersistableUriPermission(Uri.parse(uri), flag)
                } catch (_: SecurityException) {
                    // Android may already have revoked the grant.
                }
            }).also { shared = it }
        }

        fun wipe(context: Context, slot: AccountSlot) {
            if (slot.environment != TdEnvironment.Demo) store(context).wipe(slot.localName("slot"))
        }
    }
}

private fun ContentResolver.readableSize(uri: Uri): Long? = try {
    openAssetFileDescriptor(uri, "r")?.use { descriptor ->
        descriptor.createInputStream().use { input ->
            val first = input.read()
            val size = descriptor.length.takeIf { it >= 0 } ?: query(
                uri, arrayOf(OpenableColumns.SIZE), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it >= 0 } else null
            }
            size?.takeIf { (it == 0L) == (first == -1) }
        }
    }
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

internal fun String.originalUri(): Uri? =
    takeIf { it.startsWith("content://") }?.let(Uri::parse)

internal fun String.mediaUri(): Uri = originalUri() ?: Uri.fromFile(File(this))

internal fun String.coilMediaData(): Any = originalUri() ?: File(this)

internal fun Context.openMediaSource(path: String): InputStream =
    path.originalUri()?.let { contentResolver.openInputStream(it) ?: throw IOException("Original media was removed") }
        ?: File(path).inputStream()
