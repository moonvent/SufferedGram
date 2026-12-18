package dev.tgclient.td

import java.io.File
import org.drinkless.tdlib.TdApi

internal enum class TdEnvironment(val key: String) {
    Production("production"),
    Test("test");

    fun localName(name: String): String = if (this == Test) "${name}_test" else name

    fun parameters(filesDir: File) = TdApi.SetTdlibParameters().apply {
        useTestDc = this@TdEnvironment == Test
        databaseDirectory = File(filesDir, localName("td")).absolutePath
        filesDirectory = File(filesDir, if (useTestDc) "td_test_files" else "td_files").absolutePath
    }

    companion object {
        fun fromKey(key: String?): TdEnvironment = if (key == Test.key) Test else Production

        fun forPhoneNumber(phone: String): TdEnvironment =
            if (normalizePhoneNumber(phone).startsWith("99966")) Test else Production
    }
}

internal fun normalizePhoneNumber(phone: String): String = phone.filter { it in '0'..'9' }
