package dev.tgclient.calls

import android.content.Context
import androidx.compose.runtime.Composable
import dev.tgclient.files.FileRepository
import dev.tgclient.profile.ProfileSession
import dev.tgclient.settings.SettingsEntry
import dev.tgclient.td.TdClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.drinkless.tdlib.TdApi

@Suppress("UNUSED_PARAMETER", "NOTHING_TO_INLINE")
internal class CallsFeature(context: Context, foreground: StateFlow<Boolean>, scope: CoroutineScope) {
    val audioBusy: Flow<Boolean> = flowOf(false)

    object Account {
        fun close() = Unit
    }

    fun createAccount(
        client: TdClient,
        files: FileRepository,
        accountNames: Flow<String?>,
        scope: CoroutineScope
    ): Account = Account

    @Composable
    inline fun Host(content: @Composable () -> Unit) = content()

    companion object {
        const val available = false

        @Composable
        inline fun ProvideAccount(account: Account, content: @Composable () -> Unit) = content()

        @Composable
        inline fun ChatAction(profile: ProfileSession) = Unit

        @Composable
        inline fun ProfileAction(user: TdApi.User?, ownId: Long, onLaunch: () -> Unit) = Unit

        @Composable
        inline fun lockScreenSetting(): SettingsEntry? = null

        fun demoResponse(function: TdApi.Function<*>): TdApi.Error? = null
    }
}
