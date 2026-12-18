package dev.tgclient.td

import java.io.File
import org.drinkless.tdlib.TdApi

internal enum class TdEnvironment(val key: String) {
    Production("production"),
    Test("test"),
    Demo("demo");

    companion object {
        fun fromKey(key: String?): TdEnvironment = entries.firstOrNull { it.key == key } ?: Production

        fun forPhoneNumber(phone: String): TdEnvironment =
            if (normalizePhoneNumber(phone).startsWith("99966")) Test else Production
    }
}

internal fun normalizePhoneNumber(phone: String): String = phone.filter { it in '0'..'9' }

internal data class AccountSlot(val id: Int, val environment: TdEnvironment) {
    fun localName(name: String): String = when {
        this == Production -> name
        this == LegacyTest -> if (name == "td_files") "td_test_files" else "${name}_test"
        environment == TdEnvironment.Test -> "${name}_a${id}_test"
        environment == TdEnvironment.Demo -> "${name}_a${id}_demo"
        else -> "${name}_a$id"
    }

    fun mediaDirectory(filesDir: File, name: String): File {
        if (environment == TdEnvironment.Demo) return File(demoDirectory(filesDir), name)
        val root = if (this == Production || this == LegacyTest) filesDir else File(filesDir, "account_media")
        return File(root, localName(name))
    }

    fun demoDirectory(filesDir: File) = File(File(filesDir, "demo"), id.toString())

    fun demoMediaDirectory(filesDir: File) = File(File(filesDir, "demo/media"), id.toString())

    fun parameters(filesDir: File) = TdApi.SetTdlibParameters().apply {
        useTestDc = environment == TdEnvironment.Test
        databaseDirectory = File(filesDir, localName("td")).absolutePath
        filesDirectory = mediaDirectory(filesDir, "td_files").absolutePath
    }

    companion object {
        const val FirstNewId = 2
        val Production = AccountSlot(0, TdEnvironment.Production)
        val LegacyTest = AccountSlot(1, TdEnvironment.Test)
    }
}
