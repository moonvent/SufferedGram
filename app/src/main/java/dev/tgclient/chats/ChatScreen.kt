package dev.tgclient.chats

import androidx.compose.ui.res.stringResource
import android.net.Uri
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Scale
import dev.tgclient.R
import dev.tgclient.auth.AuthRepository
import dev.tgclient.files.FileRepository
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.MiniPlayer
import dev.tgclient.messages.MessageRepository
import dev.tgclient.messages.MessageScreen
import java.io.File

private const val listRoute = "chats"
private const val detailRoute = "chat/{id}?title={title}&anchor={anchor}"
private const val chatContentType = "chat"

@Composable
internal fun ChatNavigation(
    chats: ChatRepository,
    files: FileRepository,
    auth: AuthRepository,
    messages: MessageRepository,
    playback: MediaPlaybackController
) {
    val navigation = rememberNavController()
    NavHost(navController = navigation, startDestination = listRoute) {
        composable(listRoute) {
            val state by chats.state.collectAsStateWithLifecycle()
            val authState by auth.state.collectAsStateWithLifecycle()
            ChatListScreen(
                state = state,
                files = files,
                playback = playback,
                onOpenPlayback = { chatId, messageId ->
                    navigation.navigate("chat/$chatId?anchor=$messageId")
                },
                logoutBusy = authState.busy,
                logoutError = authState.error,
                onSelectFolder = chats::select,
                onRetry = chats::retry,
                onLogout = auth::logout,
                onChat = { chat ->
                    navigation.navigate("chat/${chat.id}?title=${Uri.encode(chat.title)}") {
                        launchSingleTop = true
                    }
                }
            )
        }
        composable(
            route = detailRoute,
            arguments = listOf(
                navArgument("id") { type = NavType.LongType },
                navArgument("title") {
                    type = NavType.StringType
                    defaultValue = ""
                },
                navArgument("anchor") {
                    type = NavType.LongType
                    defaultValue = 0L
                }
            )
        ) { entry ->
            val arguments = entry.arguments
            MessageScreen(
                repository = messages,
                chatId = arguments?.getLong("id") ?: return@composable,
                title = arguments.getString("title").orEmpty(),
                anchor = arguments.getLong("anchor"),
                files = files,
                playback = playback,
                onBack = { navigation.popBackStack() },
                onOpenMessage = { target -> navigation.navigate("chat/${target.chatId}?anchor=${target.id}") }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatListScreen(
    state: ChatListState,
    files: FileRepository,
    playback: MediaPlaybackController,
    onOpenPlayback: (Long, Long) -> Unit,
    logoutBusy: Boolean,
    logoutError: String?,
    onSelectFolder: (ChatListId) -> Unit,
    onRetry: () -> Unit,
    onLogout: () -> Unit,
    onChat: (ChatRow) -> Unit
) {
    ReportDrawnWhen { state.rows.isNotEmpty() || !state.loading }
    var menuOpen by remember { mutableStateOf(false) }
    val listStates = rememberSaveableStateHolder()
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.chats_title))
                        state.connectionStatus?.let { status ->
                            Text(
                                stringResource(status),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }, enabled = !logoutBusy) {
                            if (logoutBusy) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(painterResource(R.drawable.ic_overflow), stringResource(R.string.menu))
                            }
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            dev.tgclient.notifications.BackgroundConnectionMenuItem { menuOpen = false }
                            dev.tgclient.archive.ArchiveMenuItems()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.sign_out)) },
                                onClick = {
                                    menuOpen = false
                                    onLogout()
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets)) {
            MiniPlayer(playback, onOpenPlayback)
            if (logoutError != null) {
                Text(
                    text = logoutError,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            Row(Modifier.fillMaxSize()) {
                if (state.folders.isNotEmpty()) {
                    ChatFolderRail(state.folders, state.selected, onSelectFolder)
                }
                Box(Modifier.weight(1f).fillMaxSize()) {
                    listStates.SaveableStateProvider(state.selected.value) {
                        ChatRows(state, files, onRetry, onChat)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatRows(state: ChatListState, files: FileRepository, onRetry: () -> Unit, onChat: (ChatRow) -> Unit) {
    val list = rememberLazyListState()
    val firstChat = state.rows.firstOrNull()?.id
    val wasAtTop = remember(firstChat) {
        list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
    }
    LaunchedEffect(firstChat) {
        // Keep new arrivals visible at the top and preserve the anchor while browsing.
        if (firstChat != null && wasAtTop) list.requestScrollToItem(0)
    }
    if (state.rows.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            when {
                state.error != null -> LoadError(state.error, onRetry)
                state.loading -> CircularProgressIndicator(Modifier.size(28.dp))
                else -> Text(stringResource(R.string.chats_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } else {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().testTag("chat_list"),
            contentPadding = PaddingValues(bottom = 8.dp)
        ) {
            itemsIndexed(state.rows, key = { _, chat -> chat.id }, contentType = { _, _ -> chatContentType }) { index, chat ->
                val tag = when (index) {
                    0 -> "chat_row_first"
                    1 -> "chat_row_second"
                    else -> null
                }
                ChatRowItem(chat, tag, files, onChat)
            }
            if (state.error != null) {
                item(key = "loadError", contentType = "status") { LoadError(state.error, onRetry) }
            }
        }
    }
}

@Composable
private fun LoadError(error: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
private fun ChatRowItem(row: ChatRow, tag: String?, files: FileRepository, onChat: (ChatRow) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val rowTag = if (tag != null) Modifier.testTag(tag) else Modifier
    Row(
        modifier = rowTag.fillMaxWidth().height(72.dp).clickable { onChat(row) }.padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(row.avatar, files)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = row.title,
                        modifier = Modifier.weight(1f, fill = false),
                        style = type.titleMedium,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (row.muted) {
                        Icon(
                            painterResource(R.drawable.ic_muted), stringResource(R.string.chat_muted),
                            Modifier.size(14.dp), tint = colors.onSurfaceVariant
                        )
                    }
                }
                if (row.time.isNotEmpty()) {
                    Text(row.time, style = type.labelMedium, color = colors.onSurfaceVariant, maxLines = 1)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.height(22.dp)
            ) {
                Text(
                    text = row.preview,
                    modifier = Modifier.weight(1f),
                    style = type.bodyMedium,
                    fontSize = 14.sp,
                    color = if (row.draft) colors.primary else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (row.unread != null) {
                    Box(
                        Modifier.widthIn(min = 22.dp).height(22.dp)
                            .background(if (row.muted) colors.surfaceVariant else colors.primary, CircleShape)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            row.unread,
                            color = if (row.muted) colors.onSurfaceVariant else colors.onPrimary,
                            style = type.labelMedium,
                            maxLines = 1
                        )
                    }
                } else if (row.pinned) {
                    Icon(painterResource(R.drawable.ic_pin), stringResource(R.string.pinned), tint = colors.onSurfaceVariant)
                }
            }
        }
    }
}

internal val avatarColors = listOf(
    Color(0xFF3B7773), Color(0xFF8A586D), Color(0xFF4E6F95), Color(0xFF8B603D),
    Color(0xFF5D7352), Color(0xFF765F90), Color(0xFF49737F), Color(0xFF8A5652)
)

@Composable
internal fun Avatar(avatar: ChatAvatar, files: FileRepository, diameter: Dp = 52.dp) {
    Box(
        Modifier.size(diameter).clip(CircleShape).background(avatarColors[avatar.colorIndex]),
        contentAlignment = Alignment.Center
    ) {
        Text(
            avatar.initials,
            style = if (diameter < 40.dp) MaterialTheme.typography.labelSmall else MaterialTheme.typography.titleMedium,
            color = Color.White,
            maxLines = 1
        )
        val id = avatar.fileId
        if (id != null) {
            val pathFlow = remember(files, id) { files.localPath(id) }
            val path by pathFlow.collectAsStateWithLifecycle()
            if (path == null) {
                LaunchedEffect(files, id) { files.requestDownload(id) }
            }
            path?.let { AvatarImage(it, diameter) }
        }
    }
}

@Composable
private fun AvatarImage(path: String, diameter: Dp) {
    val context = LocalContext.current
    val size = with(LocalDensity.current) { diameter.roundToPx() }
    val request = remember(context, path, size) {
        ImageRequest.Builder(context).data(File(path)).size(size, size).scale(Scale.FILL).build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        modifier = Modifier.fillMaxSize(),
        contentScale = ContentScale.Crop
    )
}
