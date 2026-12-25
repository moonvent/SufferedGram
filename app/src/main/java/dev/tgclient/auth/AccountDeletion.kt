package dev.tgclient.auth

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import dev.tgclient.archive.deleteArchiveFiles
import dev.tgclient.crypto.deleteDatabaseKeys
import dev.tgclient.files.SentOriginals
import dev.tgclient.media.UNSENT_RECORDINGS
import dev.tgclient.media.recordingDirectory
import dev.tgclient.messages.attachmentCameraDirectory
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdEnvironment
import dev.tgclient.webapps.WebApps
import java.io.File
import java.io.IOException

internal const val ACCOUNT_DELETE_CONFIRMATION = "DELETE"

internal fun isAccountDeletionConfirmed(input: String): Boolean =
    input.equals(ACCOUNT_DELETE_CONFIRMATION, ignoreCase = true)

internal data class AccountDeletionState(
    val passwordRequired: Boolean = false,
    val error: AccountDeletionError? = null
)

internal data class AccountDeletionError(
    val failure: AccountDeletionFailure,
    val code: Int,
    val detail: String?,
    val triedPassword: Boolean
)

internal enum class AccountDeletionFailure { Password, Scheduled, TooRecent, Other }

private val passwordError = Regex("""\b(PASSWORD_HASH_INVALID|PASSWORD_MISSING|PASSWORD_REQUIRED|SESSION_PASSWORD_NEEDED|SRP_PASSWORD_CHANGED)\b""")
private val scheduledDeletion = Regex("""\b2FA_CONFIRM_WAIT_\d+\b""")
private val recentLogin = Regex("""\b(SESSION_TOO_FRESH|PASSWORD_TOO_FRESH)(?:_\d+)?\b""")

internal fun accountDeletionFailure(message: String): AccountDeletionFailure = when {
    passwordError.containsMatchIn(message) -> AccountDeletionFailure.Password
    scheduledDeletion.containsMatchIn(message) -> AccountDeletionFailure.Scheduled
    recentLogin.containsMatchIn(message) -> AccountDeletionFailure.TooRecent
    else -> AccountDeletionFailure.Other
}

// Run after the account's TDLib client and local writers have stopped.
internal fun Context.wipeAccountData(slot: AccountSlot) {
    SentOriginals.wipe(this, slot)
    val accountPaths = if (slot.environment == TdEnvironment.Demo) {
        listOf(slot.demoDirectory(filesDir), slot.demoMediaDirectory(filesDir), recordingDirectory(slot))
    } else listOf(
        File(filesDir, slot.localName("td")), slot.mediaDirectory(filesDir, "td_files"), recordingDirectory(slot),
        slot.mediaDirectory(filesDir, "archive_media"), slot.mediaDirectory(filesDir, "archive"),
        slot.mediaDirectory(filesDir, UNSENT_RECORDINGS)
    )
    attachmentCameraDirectory(slot).deleteRecursively()
    val preview = slot.localName("video-note-preview") + ".jpg"
    val previewFiles = listOf(preview, "$preview.bak", "$preview.new").map { File(filesDir, it) }
    val archive = getDatabasePath(slot.localName("archive") + ".db")
    SQLiteDatabase.deleteDatabase(archive)
    val databaseFiles = listOf("", "-wal", "-shm", "-journal").map { File(archive.path + it) }
    val pathsCleared = (accountPaths + previewFiles + databaseFiles).map { it.deleteRecursively() }.all { it }

    WebApps.wipePages(this, slot)
    val accountPreferences = listOf("message_archive", "chat_folders", "recorded_files", "media_playback", WebApps.PREFERENCES)
    val preferencesCleared = accountPreferences.map { name ->
        getSharedPreferences(slot.localName(name), Context.MODE_PRIVATE).edit().clear().commit()
    }.all { it }
    val storageCleared = getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
        .remove(slot.localName("save_private_media"))
        .remove(slot.localName("channel_cache_days"))
        .remove(slot.localName("hide_demo_badge"))
        .commit()
    if (!pathsCleared || !preferencesCleared || !storageCleared) throw IOException("Could not remove local account data")
    if (slot.environment != TdEnvironment.Demo) {
        deleteArchiveFiles(File(archive.path + ".encrypting"))
        deleteDatabaseKeys(slot)
    }
}
