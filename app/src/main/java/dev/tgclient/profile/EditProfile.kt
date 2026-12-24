package dev.tgclient.profile

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.account.AccountPage
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.chatInitials
import dev.tgclient.files.FileRepository
import dev.tgclient.settings.PageRow
import dev.tgclient.td.TdException
import dev.tgclient.ui.LimitedTextField
import dev.tgclient.ui.overflowStart
import java.io.File
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

private const val NameLimit = 64

internal data class OwnProfile(
    val user: TdApi.User, val bio: String, val bioLimit: Int, val birthdate: TdApi.Birthdate?, val channel: ProfileChatRow?
)

/** A bio is one line for Telegram, so line breaks turn into spaces. */
internal fun cleanBio(value: String): String = value.replace(Regex("[\\r\\n]+"), " ")

/** Edits the account's own name, bio and photo. Name and bio wait for Save; a photo is set as soon as it is cropped. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditProfileScreen(repository: ProfileRepository, files: FileRepository, onOpen: (AccountPage) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    val own by repository.ownProfile.collectAsStateWithLifecycle()
    LaunchedEffect(repository, attempt) { failed = !repository.loadOwnProfile() }

    var first by rememberSaveable { mutableStateOf<String?>(null) }
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    var bio by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf<Uri?>(null) }
    var removing by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let { uri -> picked = uri } }

    val profile = own
    val shownFirst = first ?: profile?.user?.firstName.orEmpty()
    val shownLast = last ?: profile?.user?.lastName.orEmpty()
    val shownBio = bio ?: profile?.bio.orEmpty()
    val nameChanged = profile != null &&
        (shownFirst.trim() != profile.user.firstName || shownLast.trim() != profile.user.lastName.orEmpty())
    val bioChanged = profile != null && shownBio.trim() != profile.bio
    val changed = nameChanged || bioChanged
    val back = { if (changed && !busy) discarding = true else onBack() }
    BackHandler(onBack = back)

    fun run(error: Int, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            val message = try {
                action()
                null
            } catch (failure: TdException) {
                if (failure.code == 429) R.string.profile_save_wait else error
            } finally {
                busy = false
            }
            if (message != null) snackbar.showSnackbar(context.getString(message))
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            ProfileTopBar(stringResource(R.string.profile_edit), back) {
                if (busy) CircularProgressIndicator(Modifier.padding(horizontal = 16.dp).size(24.dp), strokeWidth = 2.dp)
                else TextButton(
                    enabled = changed && shownFirst.isNotBlank() && (!bioChanged || overflowStart(shownBio, profile.bioLimit) == null),
                    onClick = {
                        run(R.string.profile_save_error) {
                            if (nameChanged) repository.setName(shownFirst.trim(), shownLast.trim())
                            if (bioChanged) repository.setBio(shownBio.trim())
                            first = null
                            last = null
                            bio = null
                            scope.launch { snackbar.showSnackbar(context.getString(R.string.profile_saved)) }
                        }
                    }
                ) { Text(stringResource(R.string.profile_save)) }
            }
        }
    ) { insets ->
        if (profile == null) {
            Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) {
                if (failed) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.profile_edit_load_error))
                    TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.retry)) }
                } else CircularProgressIndicator()
            }
            return@Scaffold
        }
        Column(
            Modifier.fillMaxSize().padding(insets).imePadding().verticalScroll(rememberScrollState())
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val name = "${profile.user.firstName} ${profile.user.lastName.orEmpty()}".trim()
                val photo = profile.user.profilePhoto
                Avatar(
                    ChatAvatar(photo?.small?.id, chatInitials(context, name), Math.floorMod(profile.user.id.hashCode(), 8), false),
                    files, 116.dp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !busy, onClick = {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }) { Text(stringResource(R.string.profile_photo_change)) }
                    if (photo != null) TextButton(enabled = !busy, onClick = { removing = true }) {
                        Text(stringResource(R.string.profile_photo_remove), color = MaterialTheme.colorScheme.error)
                    }
                }
                val nameKeyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words)
                OutlinedTextField(
                    shownFirst, { first = it.take(NameLimit) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.profile_first_name)) }, isError = shownFirst.isBlank(),
                    keyboardOptions = nameKeyboard
                )
                OutlinedTextField(
                    shownLast, { last = it.take(NameLimit) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.profile_last_name)) }, keyboardOptions = nameKeyboard
                )
                LimitedTextField(
                    shownBio, { bio = cleanBio(it) }, profile.bioLimit, stringResource(R.string.profile_bio),
                    enabled = !busy, hint = stringResource(R.string.profile_edit_bio_hint), maxLines = 4
                )
            }
            val unset = stringResource(R.string.profile_not_set)
            PageRow(
                stringResource(R.string.profile_username), profile.user.usernames?.editableUsername?.ifBlank { null }?.let { "@$it" } ?: unset
            ) { onOpen(AccountPage.Username) }
            PageRow(
                stringResource(R.string.profile_phone_number), profile.user.phoneNumber.ifBlank { null }?.let { "+$it" } ?: unset
            ) { onOpen(AccountPage.Phone) }
            PageRow(
                stringResource(R.string.profile_birthday),
                profile.birthdate?.let { birthdateText(it, LocalConfiguration.current.locales[0]) } ?: unset
            ) { onOpen(AccountPage.Birthday) }
            PageRow(stringResource(R.string.profile_personal_channel), profile.channel?.title ?: unset) {
                onOpen(AccountPage.PersonalChannel)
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
        ) { file: File ->
            picked = null
            run(R.string.profile_photo_change_error) { repository.setPhoto(file) }
        }
    }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        text = { Text(stringResource(R.string.profile_photo_remove_question)) },
        confirmButton = {
            TextButton(onClick = {
                removing = false
                run(R.string.profile_photo_change_error) { repository.removePhoto() }
            }) { Text(stringResource(R.string.profile_photo_remove), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = {
            TextButton(onClick = { removing = false }) { Text(stringResource(R.string.message_actions_cancel)) }
        }
    )
    if (discarding) AlertDialog(
        onDismissRequest = { discarding = false },
        text = { Text(stringResource(R.string.profile_discard_question)) },
        confirmButton = {
            TextButton(onClick = { discarding = false; onBack() }) { Text(stringResource(R.string.profile_discard)) }
        },
        dismissButton = {
            TextButton(onClick = { discarding = false }) { Text(stringResource(R.string.message_actions_cancel)) }
        }
    )
}
