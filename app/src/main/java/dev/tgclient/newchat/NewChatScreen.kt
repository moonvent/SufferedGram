package dev.tgclient.newchat

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.chatInitials
import dev.tgclient.files.FileRepository
import dev.tgclient.profile.PhotoCropDialog
import dev.tgclient.profile.ProfileTopBar
import dev.tgclient.td.TdException
import dev.tgclient.ui.LimitedTextField
import dev.tgclient.ui.grouped
import dev.tgclient.ui.overflowStart
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TitleLimit = 128
private const val DescriptionLimit = 255

/** Creates a group with chosen people, or a channel with an optional public link. */
@Composable
internal fun NewChatScreen(
    channel: Boolean, chats: NewChats, files: FileRepository, onBack: () -> Unit, onCreated: (CreatedChat) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val colors = MaterialTheme.colorScheme
    var title by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var photo by rememberSaveable { mutableStateOf<String?>(null) }
    var picked by rememberSaveable { mutableStateOf<Uri?>(null) }
    var members by rememberSaveable { mutableStateOf(longArrayOf()) }
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let { uri -> picked = uri } }

    var link by remember { mutableStateOf<PublicLinkState?>(null) }
    LaunchedEffect(username) {
        link = null
        if (username.isEmpty()) return@LaunchedEffect
        delay(400)
        link = try {
            chats.linkState(username)
        } catch (_: TdException) {
            PublicLinkState.Unknown
        }
    }

    val changed = title.isNotBlank() || description.isNotBlank() || username.isNotEmpty() || photo != null || members.isNotEmpty()
    val leave = {
        photo?.let { path -> scope.launch(Dispatchers.IO) { File(path).delete() } }
        onBack()
    }
    val back = { if (busy) Unit else if (changed) discarding = true else leave() }
    BackHandler(onBack = back)
    val ready = title.isNotBlank() && overflowStart(title, TitleLimit) == null &&
        overflowStart(description, DescriptionLimit) == null && (username.isEmpty() || link == PublicLinkState.Free)

    fun create() {
        if (busy || !ready) return
        busy = true
        scope.launch {
            try {
                val created = chats.create(NewChatDraft(
                    channel, title.trim(), description.trim(), username, photo?.let(::File), members.asList()
                ))
                val notes = created.problems.map(context::getString).toMutableList()
                if (created.notAdded > 0) notes += context.resources.getQuantityString(
                    R.plurals.new_chat_not_added, created.notAdded, created.notAdded
                )
                if (notes.isNotEmpty()) Toast.makeText(context, notes.joinToString("\n"), Toast.LENGTH_LONG).show()
                onCreated(created)
            } catch (failure: TdException) {
                busy = false
                snackbar.showSnackbar(context.getString(when {
                    failure.code == 429 -> R.string.profile_save_wait
                    failure.message.orEmpty().contains("USER_RESTRICTED") -> R.string.new_chat_restricted
                    failure.message.orEmpty().contains("CHANNELS_TOO_MUCH") -> R.string.new_chat_too_many
                    channel -> R.string.new_channel_error
                    else -> R.string.new_group_error
                }))
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            ProfileTopBar(stringResource(if (channel) R.string.new_channel else R.string.new_group), back) {
                if (busy) CircularProgressIndicator(Modifier.padding(horizontal = 16.dp).size(24.dp), strokeWidth = 2.dp)
                else TextButton(enabled = ready, onClick = ::create) { Text(stringResource(R.string.new_chat_create)) }
            }
        }
    ) { insets ->
        var people by remember { mutableStateOf<List<PersonRow>?>(null) }
        var chosen by remember { mutableStateOf(emptyMap<Long, PersonRow>()) }
        var failed by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }
        if (!channel) LaunchedEffect(query, attempt) {
            failed = false
            if (query.isNotBlank()) delay(250)
            try {
                people = chats.people(query.trim())
            } catch (_: TdException) {
                failed = true
            }
        }
        LazyColumn(Modifier.fillMaxSize().padding(insets).imePadding()) {
            item(key = "about") {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
                    ) {
                        val pick = {
                            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                        Box(
                            Modifier.size(72.dp).clip(CircleShape).background(colors.secondaryContainer)
                                .clickable(enabled = !busy, role = Role.Button, onClick = pick),
                            contentAlignment = Alignment.Center
                        ) {
                            val label = stringResource(if (photo == null) R.string.new_chat_photo else R.string.profile_photo_change)
                            if (photo == null) Icon(
                                painterResource(R.drawable.ic_file_image), label, tint = colors.onSecondaryContainer
                            ) else AsyncImage(File(photo.orEmpty()), label, Modifier.fillMaxSize())
                        }
                        LimitedTextField(
                            title, { title = it }, TitleLimit,
                            stringResource(if (channel) R.string.new_channel_name else R.string.new_group_name),
                            Modifier.weight(1f), enabled = !busy, singleLine = true
                        )
                    }
                    LimitedTextField(
                        description, { description = it }, DescriptionLimit, stringResource(R.string.new_chat_description),
                        enabled = !busy, maxLines = 4
                    )
                    if (channel) OutlinedTextField(
                        username, { username = linkName(it) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                        label = { Text(stringResource(R.string.new_channel_link)) }, prefix = { Text("t.me/") },
                        isError = link != null && link != PublicLinkState.Free,
                        supportingText = {
                            Text(stringResource(when {
                                username.isEmpty() -> R.string.new_channel_link_hint
                                link == null -> R.string.new_chat_link_checking
                                else -> link?.message ?: R.string.new_chat_link_free
                            }))
                        }
                    )
                }
            }
            if (!channel) {
                item(key = "members") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        Text(
                            if (members.isEmpty()) stringResource(R.string.new_group_members)
                            else pluralStringResource(R.plurals.new_group_selected, members.size, members.size.grouped()),
                            Modifier.semantics { heading() }, color = colors.primary, style = MaterialTheme.typography.titleSmall
                        )
                        OutlinedTextField(
                            query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 6.dp), enabled = !busy, singleLine = true,
                            label = { Text(stringResource(R.string.new_group_search)) }
                        )
                        if (failed) TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.retry)) }
                        else if (people == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        else if (people.isNullOrEmpty()) Text(stringResource(R.string.new_group_nobody))
                    }
                }
                // People already chosen stay on top of whatever the search shows.
                val found = people.orEmpty()
                val selected = chosen.values.filter { it.id in members } + found.filter { it.id in members && it.id !in chosen }
                items(selected + found.filter { it.id !in members }, key = PersonRow::id) { person ->
                    PersonItem(person, files, person.id in members, !busy) {
                        if (person.id in members) members = members.filter { it != person.id }.toLongArray() else {
                            members += person.id
                            chosen = chosen + (person.id to person)
                        }
                    }
                }
            }
        }
    }

    picked?.let { uri ->
        PhotoCropDialog(
            uri,
            onFailed = {
                picked = null
                scope.launch { snackbar.showSnackbar(context.getString(R.string.profile_photo_open_error)) }
            },
            onDismiss = { picked = null }
        ) { file ->
            picked = null
            val old = photo
            photo = file.absolutePath
            if (old != null) scope.launch { withContext(Dispatchers.IO) { File(old).delete() } }
        }
    }
    if (discarding) AlertDialog(
        onDismissRequest = { discarding = false },
        text = { Text(stringResource(R.string.profile_discard_question)) },
        confirmButton = {
            TextButton(onClick = { discarding = false; leave() }) {
                Text(stringResource(R.string.profile_discard), color = colors.error)
            }
        },
        dismissButton = { TextButton(onClick = { discarding = false }) { Text(stringResource(R.string.message_actions_cancel)) } }
    )
}

@Composable
private fun PersonItem(person: PersonRow, files: FileRepository, selected: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val context = LocalContext.current
    val avatar = remember(person) {
        ChatAvatar(person.photoId, chatInitials(context, person.name), Math.floorMod(person.id.hashCode(), 8), false)
    }
    Row(
        Modifier.fillMaxWidth().toggleable(selected, enabled = enabled, role = Role.Checkbox) { onToggle() }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(avatar, files, 40.dp)
        Column(Modifier.weight(1f)) {
            Text(person.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            person.username?.let {
                Text(
                    "@$it", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        Checkbox(checked = selected, onCheckedChange = null, enabled = enabled)
    }
}
