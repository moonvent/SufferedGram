package dev.tgclient.profile

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.files.FileRepository
import dev.tgclient.ui.QrCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/** The link to a profile as a QR code for another phone's camera. Without a [username] the server makes a link through [load]. */
@Composable
internal fun ProfileQrScreen(
    title: String,
    avatar: ChatAvatar,
    username: String?,
    files: FileRepository,
    load: suspend () -> TdApi.UserLink?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var made by remember { mutableStateOf<TdApi.UserLink?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val link = username?.let(::profileLink) ?: made?.url
    if (username == null) LaunchedEffect(attempt) {
        failed = false
        do {
            val received = load()
            if (received == null) {
                made = null
                failed = true
                break
            }
            made = received
            // Such a link works for a few minutes: the next one is ready before it ends.
            delay((received.expiresIn - 5).coerceAtLeast(5) * 1000L)
        } while (received.expiresIn > 0)
    }
    Scaffold(topBar = { ProfileTopBar(stringResource(R.string.profile_qr), onBack) }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
        ) {
            Surface(Modifier.widthIn(max = 340.dp), RoundedCornerShape(28.dp), color = Color.White, contentColor = Color.Black) {
                Column(
                    Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Avatar(avatar, files, 56.dp)
                    Text(
                        title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
                        if (link != null) QrCode(link, stringResource(R.string.profile_qr), Modifier.fillMaxSize())
                        else if (failed) Text(stringResource(R.string.profile_qr_error), textAlign = TextAlign.Center)
                        else CircularProgressIndicator()
                    }
                    if (username != null) Text(
                        stringResource(R.string.profile_username_value, username), style = MaterialTheme.typography.titleMedium
                    )
                }
            }
            Text(
                stringResource(if ((made?.expiresIn ?: 0) > 0) R.string.profile_qr_temporary else R.string.profile_qr_hint),
                Modifier.widthIn(max = 340.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center
            )
            if (failed) Button(onClick = { attempt++ }) { Text(stringResource(R.string.retry)) }
            if (link != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val copied = stringResource(R.string.profile_qr)
                Button(onClick = { shareLink(context, link) }) { Text(stringResource(R.string.profile_share_link)) }
                TextButton(onClick = {
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(copied, link))) }
                }) { Text(stringResource(R.string.profile_copy_link)) }
            }
        }
    }
}
