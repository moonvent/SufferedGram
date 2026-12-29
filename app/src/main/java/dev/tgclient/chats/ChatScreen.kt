package dev.tgclient.chats

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import dev.tgclient.newchat.NewChatScreen
import dev.tgclient.settings.LocalHighContrast
import dev.tgclient.settings.LocalSpokenFeedback
import dev.tgclient.settings.spokenSummary
import dev.tgclient.ui.LocalSemanticColours
import androidx.compose.ui.semantics.contentDescription
import dev.tgclient.settings.LocalReduceMotion
import dev.tgclient.ui.ReadingScale
import androidx.compose.animation.core.snap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Scale
import dev.tgclient.AccountGraph
import dev.tgclient.R
import dev.tgclient.account.AccountPage
import dev.tgclient.account.AccountPageScreen
import dev.tgclient.startupTrace
import dev.tgclient.accounts.AccountRegistry
import dev.tgclient.settings.AccountSwitcherSheet
import dev.tgclient.files.FileRepository
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.MiniPlayer
import dev.tgclient.notifications.NotificationOpenTarget
import dev.tgclient.messages.MessageScreen
import dev.tgclient.messages.MessageThread
import dev.tgclient.messages.LocalMessageTagSearch
import dev.tgclient.search.SearchScreen
import dev.tgclient.settings.DeleteAccountScreen
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.TdException
import dev.tgclient.settings.FolderPosition
import dev.tgclient.settings.LicensesScreen
import dev.tgclient.settings.DisclaimerReviewScreen
import dev.tgclient.settings.WhatsNewScreen
import dev.tgclient.settings.releaseNotes
import dev.tgclient.settings.SettingsScreen
import dev.tgclient.profile.EditProfileScreen
import dev.tgclient.profile.LocalOpenProfile
import dev.tgclient.profile.ProfileDestination
import dev.tgclient.sharing.ShareRequest
import dev.tgclient.settings.SettingsPreferences
import java.io.File
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val listRoute = "chats"
private const val settingsRoute = "settings"
private const val settingsEntryRoute = "$settingsRoute?entry={entry}"
private const val newGroupRoute = "newGroup"
private const val newChannelRoute = "newChannel"
private const val editProfileRoute = "editProfile"
private fun accountRoute(page: AccountPage) = "account/${page.name}"

private const val foldersRoute = "folders"
private const val fontLicensesRoute = "fontLicenses"
private const val disclaimerRoute = "disclaimer"
private const val whatsNewRoute = "whatsNew"
private const val deleteAccountRoute = "deleteAccount"
private const val searchRoute = "search"
private const val detailRoute = "chat/{id}?title={title}&anchor={anchor}&notification={notification}"
private const val threadRoute = "thread/{id}/{message}?title={title}&anchor={anchor}"
private const val shareRoute = "share/{id}?title={title}&anchor={anchor}&notification={notification}&request={request}"
private const val chatContentType = "chat"

private fun folderRoute(id: Int?, addChats: Set<Long> = emptySet()) = "folder/${id ?: "new"}?chats=${addChats.joinToString(",")}"

@Composable
internal fun ChatNavigation(
    graph: AccountGraph,
    requestedMessage: NotificationOpenTarget?,
    profileOpen: Boolean,
    onNotificationOpened: () -> Unit,
    onLinkOpened: () -> Unit,
    requestedSetting: String?,
    onSettingOpened: () -> Unit,
    onListShown: (Boolean) -> Unit,
    share: ShareRequest?,
    onShareClosed: (ShareRequest) -> Unit,
    onShareReopen: (ShareRequest) -> Unit,
    onFirstChatListDraw: () -> Unit
) {
    val navigation = rememberNavController()
    var accountsOpen by remember { mutableStateOf(false) }
    val isProfileOpen by rememberUpdatedState(profileOpen)
    val currentShare by rememberUpdatedState(share)
    val destination by navigation.currentBackStackEntryAsState()
    val browsing = destination?.destination?.route.let { it == null || it == listRoute }
    val state by graph.chats.state.collectAsStateWithLifecycle()
    val authState by graph.auth.state.collectAsStateWithLifecycle()
    val position by graph.settings.folderPosition.collectAsStateWithLifecycle()
    LaunchedEffect(share?.id, share?.destination) {
        val existing = try {
            navigation.getBackStackEntry(shareRoute).arguments?.getString("request")
        } catch (_: IllegalArgumentException) {
            null
        }
        val target = share?.destination?.takeIf { it.slotId == graph.slot.id }
        if (existing != null && (existing != share?.id || target == null)) navigation.popBackStack(shareRoute, inclusive = true)
        if (share != null && target != null && existing != share.id) {
            navigation.navigate("share/${target.chatId}?title=${Uri.encode(target.title)}&request=${share.id}")
        }
    }
    LaunchedEffect(requestedMessage) {
        requestedMessage?.let { target ->
            navigation.navigate("chat/${target.chatId}?anchor=${target.messageId}&notification=${!target.reaction}") {
                if (!target.keepScreens) popUpTo(listRoute)
            }
            onNotificationOpened()
        }
    }
    LaunchedEffect(requestedSetting) {
        requestedSetting?.let {
            navigation.navigate("$settingsRoute?entry=${Uri.encode(it)}") { launchSingleTop = true }
            onSettingOpened()
        }
    }
    LaunchedEffect(browsing) { onListShown(browsing) }
    LaunchedEffect(graph) {
        graph.webApps.openChats.collect { target ->
            navigation.navigate("chat/${target.chatId}?anchor=${target.id}")
            onLinkOpened()
        }
    }
    val openProfile = LocalOpenProfile.current
    val scope = rememberCoroutineScope()
    val openOwnProfile: (Boolean) -> Unit = { qr ->
        scope.launch {
            val chatId = graph.profiles.ownChat() ?: return@launch
            openProfile(ProfileDestination(
                graph.profiles.session(chatId), "", onSearchTag = null, outsideChat = true, ownPerson = true, qr = qr
            ) { navigation.navigate("chat/$it") })
        }
    }
    if (accountsOpen) AccountSwitcherSheet(graph.accounts, onProfile = openOwnProfile) { accountsOpen = false }
    Box(Modifier.fillMaxSize()) {
        if (share?.cold != true) Box(if (browsing && share == null) Modifier else Modifier.clearAndSetSemantics {}) {
            ChatListScreen(
                settings = graph.settings,
                state = state,
                files = graph.files,
                playback = graph.playback,
                onOpenPlayback = { chatId, messageId ->
                    navigation.navigate("chat/$chatId?anchor=$messageId")
                },
                logoutBusy = authState.busy,
                logoutError = authState.error,
                folderPosition = position ?: FolderPosition.default,
                browsing = browsing,
                avatarsVisible = browsing && !profileOpen && share == null,
                accountRegistry = graph.accounts.registry,
                accountId = graph.slot.id,
                hideDemoBadge = graph.storageSettings.hideDemoBadge,
                onSelectFolder = graph.chats::select,
                onShowPages = graph.chats::showPages,
                onRetry = graph.chats::retry,
                onLogout = graph.auth::logout,
                onNewChat = { channel ->
                    navigation.navigate(if (channel) newChannelRoute else newGroupRoute) { launchSingleTop = true }
                },
                onSettings = { navigation.navigate(settingsRoute) },
                onAccounts = { accountsOpen = true },
                onSearch = { navigation.navigate(searchRoute) },
                onSelectionAction = graph.chats::applySelection,
                onFirstDraw = onFirstChatListDraw,
                chatFolders = graph.folders,
                onFolders = { navigation.navigate(foldersRoute) { launchSingleTop = true } },
                onEditFolder = { id, add -> navigation.navigate(folderRoute(id, add)) { launchSingleTop = true } },
                onChat = { chat ->
                    navigation.navigate("chat/${chat.id}?title=${Uri.encode(chat.title)}") {
                        launchSingleTop = true
                    }
                }
            )
        }
        NavHost(navController = navigation, startDestination = listRoute) {
            composable(listRoute) {}
            composable(settingsEntryRoute, listOf(navArgument("entry") {
                type = NavType.StringType
                nullable = true
            })) { entry ->
                SettingsScreen(
                    graph.settings, graph.storageSettings, graph.auth, graph.backgroundConnection, graph.archive, graph.channelMediaCache, graph.playback,
                    graph.videoNoteCamera, graph.accounts, graph.profiles,
                    onEditProfile = { navigation.navigate(editProfileRoute) { launchSingleTop = true } },
                    onProfile = openOwnProfile,
                    onOpen = { navigation.navigate(accountRoute(it)) { launchSingleTop = true } },
                    onFolders = { navigation.navigate(foldersRoute) { launchSingleTop = true } },
                    onDisclaimer = { navigation.navigate(disclaimerRoute) },
                    onDeleteAccount = {
                        if (graph.slot.environment == TdEnvironment.Demo) graph.auth.logout()
                        else navigation.navigate(deleteAccountRoute) { launchSingleTop = true }
                    },
                    onFontLicenses = { navigation.navigate(fontLicensesRoute) },
                    onWhatsNew = { navigation.navigate(whatsNewRoute) { launchSingleTop = true } },
                    onDemoLogout = if (graph.slot.environment == TdEnvironment.Demo) graph.auth::logout else null,
                    shownEntry = entry.arguments?.getString("entry"),
                    onBack = { navigation.popBackStack() }
                )
            }
            composable("account/{page}") { entry ->
                AccountPageScreen(
                    AccountPage.valueOf(requireNotNull(entry.arguments?.getString("page"))), graph.account, graph.profiles, graph.files,
                    onBack = { navigation.popBackStack() }
                )
            }
            composable(foldersRoute) {
                FoldersScreen(
                    state.folders, onOpen = { navigation.navigate(folderRoute(it)) { launchSingleTop = true } },
                    onCreate = { navigation.navigate(folderRoute(null)) { launchSingleTop = true } },
                    onBack = { navigation.popBackStack() }
                )
            }
            composable("folder/{id}?chats={chats}", listOf(navArgument("chats") { defaultValue = "" })) { entry ->
                val chats = entry.arguments?.getString("chats").orEmpty().split(',').mapNotNull(String::toLongOrNull)
                FolderEditScreen(
                    entry.arguments?.getString("id")?.toIntOrNull(), chats.toLongArray(), graph.folders, graph.profiles, graph.files,
                    onBack = { navigation.popBackStack() }
                )
            }
            composable(editProfileRoute) {
                EditProfileScreen(
                    graph.profiles, graph.files, onOpen = { navigation.navigate(accountRoute(it)) { launchSingleTop = true } },
                    onBack = { navigation.popBackStack() }
                )
            }
            for (route in listOf(newGroupRoute, newChannelRoute)) composable(route) {
                NewChatScreen(
                    route == newChannelRoute, graph.newChats, graph.files, onBack = { navigation.popBackStack() },
                    onCreated = { chat ->
                        navigation.navigate("chat/${chat.id}?title=${Uri.encode(chat.title)}") { popUpTo(listRoute) }
                    }
                )
            }
            composable(whatsNewRoute) {
                WhatsNewScreen(releaseNotes.first().items, afterUpdate = false, onDone = { navigation.popBackStack() })
            }
            composable(fontLicensesRoute) {
                LicensesScreen(onBack = { navigation.popBackStack() })
            }
            composable(deleteAccountRoute) {
                DeleteAccountScreen(graph.auth, onBack = { navigation.popBackStack() })
            }
            composable(disclaimerRoute) {
                DisclaimerReviewScreen(onBack = { navigation.popBackStack() })
            }
            composable(
                route = "$searchRoute?tag={tag}&sourceChat={sourceChat}",
                arguments = listOf(
                    navArgument("tag") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument("sourceChat") {
                        type = NavType.LongType
                        defaultValue = 0L
                    }
                )
            ) { entry ->
                SearchScreen(
                    graph.search, graph.files,
                    initialQuery = entry.arguments?.getString("tag").orEmpty(),
                    sourceChatId = entry.arguments?.getLong("sourceChat") ?: 0L,
                    onBack = { navigation.popBackStack() },
                    onOpen = { chatId, title, anchor ->
                        navigation.navigate("chat/$chatId?title=${Uri.encode(title)}&anchor=$anchor")
                    }
                )
            }
            for (route in listOf(detailRoute, shareRoute, threadRoute)) composable(
                route = route,
                arguments = listOf(
                    navArgument("id") { type = NavType.LongType },
                    navArgument("title") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument("anchor") {
                        type = NavType.LongType
                        defaultValue = 0L
                    },
                    navArgument("notification") {
                        type = NavType.BoolType
                        defaultValue = false
                    }
                ) + when (route) {
                    shareRoute -> listOf(navArgument("request") { type = NavType.StringType })
                    threadRoute -> listOf(navArgument("message") { type = NavType.LongType })
                    else -> emptyList()
                }
            ) { entry ->
                val arguments = entry.arguments ?: return@composable
                val sourceChatId = arguments.getLong("id")
                val sourceTitle = arguments.getString("title").orEmpty()
                val anchor = arguments.getLong("anchor")
                val fromReplies = route == threadRoute && anchor != 0L
                val thread = if (route == threadRoute) {
                    val messageId = arguments.getLong("message")
                    var result by remember(entry) { mutableStateOf<MessageThread?>(null) }
                    var failed by remember(entry) { mutableStateOf(false) }
                    var attempt by remember(entry) { mutableStateOf(0) }
                    LaunchedEffect(graph, entry, attempt) {
                        failed = false
                        result = graph.messages.thread(sourceChatId, messageId, sourceTitle, fromReplies)
                        failed = result == null
                    }
                    val resolved = result
                    if (resolved == null && !(fromReplies && failed)) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (failed) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.comments_unavailable))
                                TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.retry)) }
                                TextButton(onClick = { navigation.popBackStack() }) { Text(stringResource(R.string.back)) }
                            } else CircularProgressIndicator()
                        }
                        return@composable
                    }
                    resolved
                } else null
                val chatId = thread?.key?.chatId ?: sourceChatId
                val shareRequest = if (route == shareRoute) currentShare?.takeIf { it.id == arguments.getString("request") }
                    else null
                val closeShare: () -> Unit = {
                    // Until something is sent, the way back leads to the choice of the chat.
                    if (shareRequest?.sent == false) onShareReopen(shareRequest)
                    else if (shareRequest != null) {
                        navigation.popBackStack(shareRoute, inclusive = true)
                        onShareClosed(shareRequest)
                    }
                }
                if (route == shareRoute) {
                    BackHandler(enabled = !isProfileOpen && shareRequest != null, onBack = closeShare)
                    if (shareRequest?.draft == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        return@composable
                    }
                }
                val searchTag: (String) -> Unit = remember(navigation, chatId) {
                    { tag -> navigation.navigate("$searchRoute?tag=${Uri.encode(tag)}&sourceChat=$chatId") }
                }
                CompositionLocalProvider(LocalMessageTagSearch provides searchTag) {
                    MessageScreen(
                        repository = graph.messages,
                        chatId = chatId,
                        title = thread?.subtitle ?: sourceTitle,
                        anchor = anchor,
                        showBotCommandButton = !fromReplies,
                        fromNotification = arguments.getBoolean("notification"),
                        files = graph.files,
                        playback = graph.playback,
                        videoNoteCamera = graph.videoNoteCamera,
                        settings = graph.settings,
                        onSwipeBack = {
                            when {
                                route == threadRoute -> navigation.popBackStack()
                                shareRequest != null -> closeShare()
                                currentShare?.destination != null -> navigation.popBackStack()
                                else -> navigation.popBackStack(listRoute, inclusive = false)
                            }
                        },
                        swipeBackEnabled = !isProfileOpen,
                        chatLists = graph.chats.state,
                        onNextChannel = { channel ->
                            navigation.navigate("chat/${channel.id}?title=${Uri.encode(channel.title)}") {
                                if (shareRequest == null) popUpTo(entry.destination.id) { inclusive = true }
                            }
                        },
                        onOpenMessage = { target ->
                            if (target.openInThread) navigation.navigate("thread/${target.chatId}/${target.id}?anchor=${target.id}")
                            else navigation.navigate("chat/${target.chatId}?anchor=${target.id}")
                        },
                        onOpenThread = { messageId, chatTitle ->
                            navigation.navigate("thread/$chatId/$messageId?title=${Uri.encode(chatTitle)}")
                        },
                        shareDraft = shareRequest?.draft,
                        thread = thread
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatListScreen(
    settings: SettingsPreferences,
    state: ChatListState,
    files: FileRepository,
    playback: MediaPlaybackController,
    onOpenPlayback: (Long, Long) -> Unit,
    logoutBusy: Boolean,
    logoutError: String?,
    folderPosition: FolderPosition,
    browsing: Boolean,
    avatarsVisible: Boolean,
    accountRegistry: StateFlow<AccountRegistry?>,
    accountId: Int,
    hideDemoBadge: StateFlow<Boolean?>,
    onSelectFolder: (ChatListId) -> Unit,
    onShowPages: (Set<ChatListId>) -> Unit,
    onRetry: (ChatListId) -> Unit,
    onLogout: () -> Unit,
    onNewChat: (Boolean) -> Unit,
    onSettings: () -> Unit,
    onAccounts: () -> Unit,
    onSearch: () -> Unit,
    onSelectionAction: suspend (ChatListId, Set<Long>, ChatAction, Int) -> Boolean,
    onFirstDraw: () -> Unit,
    chatFolders: ChatFolders,
    onFolders: () -> Unit,
    onEditFolder: (Int?, Set<Long>) -> Unit,
    onChat: (ChatRow) -> Unit
) {
    val reduceMotion = LocalReduceMotion.current
    val newestAtBottom by settings.newestAtBottom.collectAsStateWithLifecycle()
    val listReady = state.page.rows.isNotEmpty() || !state.page.loading
    ReportDrawnWhen { listReady }
    var firstDrawReported by remember { mutableStateOf(false) }
    LaunchedEffect(browsing, listReady) {
        if (browsing && listReady && !firstDrawReported) {
            // The first callback precedes layout and drawing. Resume after that frame.
            withFrameNanos { }
            withFrameNanos { }
            startupTrace("tg:ChatList.firstDraw") { onFirstDraw() }
            firstDrawReported = true
        }
    }
    var menuOpen by remember { mutableStateOf(false) }
    var addingToFolder by remember { mutableStateOf<Set<Long>?>(null) }
    val editFolder: (ChatListId) -> Unit = { if (it.value > 0) onEditFolder(it.value, emptySet()) else onFolders() }
    val listStates = rememberSaveableStateHolder()
    val folderIds = remember(state.folders) { state.folders.map(ChatFolderTab::id) }
    val showRail = folderIds.isNotEmpty() && folderPosition.isRail
    val railAtStart = (folderPosition == FolderPosition.LeftRail) == (LocalLayoutDirection.current == LayoutDirection.Ltr)
    // The page count and the page keys read the same state. Captured lists would change at different moments,
    // and the pager would ask for the key of a folder that its list doesn't have yet.
    val pageIds = rememberUpdatedState(folderIds)
    val pager = if (folderIds.isNotEmpty() && !showRail) {
        rememberPagerState(initialPage = folderIds.indexOf(state.selected).coerceAtLeast(0)) { pageIds.value.size }
    } else null
    // The folders beside the open one wait until the start is over, unless a swipe asks for them sooner.
    // Three lists in the first frame would triple its rows and the avatars to decode.
    var sidePages by remember { mutableIntStateOf(0) }
    if (pager != null) {
        LaunchedEffect(pager, firstDrawReported) {
            if (sidePages == 2) return@LaunchedEffect
            val swiped = withTimeoutOrNull(if (firstDrawReported) sidePagesDelayMs else Long.MAX_VALUE) {
                snapshotFlow { pager.isScrollInProgress }.first { it }
            } != null
            if (!swiped) {
                sidePages = 1
                // One list per frame. The first callback runs before the layout of the frame that adds it.
                repeat(3) { withFrameNanos { } }
            }
            sidePages = 2
        }
    }
    var selectedIds by remember(state.selected) { mutableStateOf(persistentSetOf<Long>()) }
    val selection = if (selectedIds.isEmpty()) null else remember(selectedIds, state.page.rows) {
        ChatSelection(state.page.rows.filter { it.id in selectedIds }).takeIf { it.count > 0 }
    }
    val snackbar = remember { SnackbarHostState() }
    val actionScope = rememberCoroutineScope()
    val actionError = stringResource(R.string.chat_action_error)
    var actionInProgress by remember { mutableStateOf(false) }
    var removal by remember { mutableStateOf<ChatRemoval?>(null) }
    val selecting = selection != null
    fun clearSelection() { selectedIds = persistentSetOf() }
    BackHandler(enabled = browsing && selecting, onBack = ::clearSelection)
    val tabsScope = rememberCoroutineScope()
    val onTabSelect: (ChatListId) -> Unit = { id ->
        val index = folderIds.indexOf(id)
        if (pager != null && index >= 0) tabsScope.launch {
            if (reduceMotion) pager.scrollToPage(index) else pager.animateToFolder(index)
        }
    }
    val resources = LocalResources.current
    // Stops at the first action that failed, so a chat is not deleted when blocking its person did not work.
    fun runActions(ids: Set<Long>, actions: List<ChatAction>, muteFor: Int = 0) {
        clearSelection()
        actionInProgress = true
        val list = state.selected
        actionScope.launch {
            val success = try {
                actions.all { onSelectionAction(list, ids, it, muteFor) }
            } finally {
                actionInProgress = false
            }
            val done = when {
                ChatAction.Block in actions -> R.plurals.chat_blocked
                ChatAction.Unblock in actions -> R.plurals.chat_unblocked
                else -> null
            }
            if (!success) snackbar.showSnackbar(actionError)
            else if (done != null) snackbar.showSnackbar(resources.getQuantityString(done, ids.size, ids.size))
        }
    }
    removal?.let { prompt ->
        ChatRemovalDialog(prompt, onDismiss = { removal = null }) { actions ->
            removal = null
            runActions(prompt.selection.ids, actions)
        }
    }
    addingToFolder?.let { ids ->
        AddToFolderDialog(
            ids, state.folders.editable(), chatFolders, onDismiss = { addingToFolder = null },
            onCreate = {
                addingToFolder = null
                clearSelection()
                onEditFolder(null, ids)
            }
        ) { into, outOf ->
            addingToFolder = null
            clearSelection()
            actionInProgress = true
            actionScope.launch {
                try {
                    chatFolders.move(ids, into, outOf)
                } catch (_: TdException) {
                    snackbar.showSnackbar(actionError)
                } finally {
                    actionInProgress = false
                }
            }
        }
    }
    Scaffold(
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                MiniPlayer(playback, onOpenMessage = onOpenPlayback)
                if (selection != null) {
                    ChatSelectionBar(
                        settings, selection, !actionInProgress, ::clearSelection, onFolders = { addingToFolder = selection.ids },
                        onPrompt = { removal = ChatRemoval(selection, it) }
                    ) { action, muteFor -> runActions(selection.ids, listOf(action), muteFor) }
                } else if (pager != null && folderPosition == FolderPosition.BottomTabs) {
                    ChatFolderTabs(state.folders, pager, enabled = browsing, onSelect = onTabSelect, onEdit = editFolder)
                }
            }
        },
        topBar = {
            TopAppBar(
                title = {
                    val folder = pager?.let { state.folders.getOrNull(it.currentPage) }
                        ?: state.folders.firstOrNull { it.id == state.selected }
                    ChatListHeader(
                        folder, state.selected, state.connectionStatus, accountRegistry, accountId, files,
                        hideDemoBadge = hideDemoBadge,
                        accountsEnabled = browsing && !logoutBusy, onAccounts = onAccounts
                    )
                },
                actions = {
                    IconButton(onClick = onSearch, enabled = !logoutBusy) {
                        Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search_title))
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }, enabled = !logoutBusy) {
                            if (logoutBusy) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(painterResource(R.drawable.ic_overflow), stringResource(R.string.menu))
                            }
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            for (channel in listOf(false, true)) DropdownMenuItem(
                                text = { Text(stringResource(if (channel) R.string.new_channel else R.string.new_group)) },
                                onClick = {
                                    menuOpen = false
                                    onNewChat(channel)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.settings_title)) },
                                onClick = {
                                    menuOpen = false
                                    onSettings()
                                }
                            )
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
            if (logoutError != null) {
                Text(
                    text = logoutError,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            val openRow: (ChatRow) -> Unit = { row ->
                if (selecting) {
                    selectedIds = if (row.id in selectedIds) selectedIds.removing(row.id)
                    else selectedIds.adding(row.id)
                } else onChat(row)
            }
            val selectRow: (ChatRow) -> Unit = { row ->
                selectedIds = selectedIds.adding(row.id)
            }
            if (pager != null) {
                val ids = folderIds
                DisposableEffect(onShowPages) { onDispose { onShowPages(emptySet()) } }
                LaunchedEffect(pager, ids) {
                    val initial = ids.indexOf(state.selected)
                    if (initial >= 0 && pager.settledPage != initial) pager.scrollToPage(initial)
                    snapshotFlow { pager.settledPage }.collect { index ->
                        ids.getOrNull(index)?.let(onSelectFolder)
                    }
                }
                LaunchedEffect(pager, ids) {
                    snapshotFlow {
                        val page = pager.currentPage.coerceIn(ids.indices)
                        val target = pager.targetPage.coerceIn(ids.indices)
                        val before = if (sidePages == 2) 1 else 0
                        val after = if (sidePages > 0) 1 else 0
                        val start = (minOf(page, target) - before).coerceAtLeast(0)
                        val end = (maxOf(page, target) + after + 1).coerceAtMost(ids.size)
                        start until end
                    }.collect { pages ->
                        onShowPages(ids.subList(pages.first, pages.last + 1).toSet())
                    }
                }
                if (folderPosition == FolderPosition.TopTabs) {
                    ChatFolderTabs(
                        state.folders, pager, enabled = browsing && !selecting, onSelect = onTabSelect, onEdit = editFolder
                    )
                }
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxSize(),
                    key = { pageIds.value[it].value },
                    beyondViewportPageCount = 1,
                    flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = if (reduceMotion) snap() else folderPageSpring),
                    userScrollEnabled = browsing && !selecting
                ) { index ->
                    val nearViewport by remember(pager, index) {
                        derivedStateOf {
                            val current = pager.currentPage
                            index == current || index == current + 1 && sidePages > 0 || index == current - 1 && sidePages == 2
                        }
                    }
                    if (!nearViewport) return@HorizontalPager
                    val pageVisible by remember(pager, index) {
                        derivedStateOf { pager.layoutInfo.visiblePagesInfo.any { it.index == index } }
                    }
                    val id = pageIds.value.getOrNull(index) ?: return@HorizontalPager
                    val active = browsing && id == state.selected && !pager.isScrollInProgress
                    listStates.SaveableStateProvider(id.value) {
                        ChatRows(
                            state.page(id), files, { onRetry(id) },
                            if (id == state.selected) selectedIds else persistentSetOf(),
                            selecting && id == state.selected,
                            avatarsVisible && pageVisible,
                            fromBottom = newestAtBottom != false,
                            onTap = { if (active) openRow(it) },
                            onLongPress = { if (active) selectRow(it) }
                        )
                    }
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    if (showRail && railAtStart) {
                        ChatFolderRail(state.folders, state.selected, onSelectFolder, editFolder)
                    }
                    Box(Modifier.weight(1f).fillMaxSize()) {
                        listStates.SaveableStateProvider(state.selected.value) {
                            ChatRows(
                                state.page, files, { onRetry(state.selected) }, selectedIds, selecting,
                                avatarsVisible, newestAtBottom != false, openRow, selectRow
                            )
                        }
                    }
                    if (showRail && !railAtStart) {
                        ChatFolderRail(state.folders, state.selected, onSelectFolder, editFolder)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatRows(
    state: ChatFolderPage,
    files: FileRepository,
    onRetry: () -> Unit,
    selectedIds: ImmutableSet<Long>,
    selecting: Boolean,
    downloadAvatars: Boolean,
    fromBottom: Boolean,
    onTap: (ChatRow) -> Unit,
    onLongPress: (ChatRow) -> Unit
) {
    val list = rememberLazyListState()
    val currentRows by rememberUpdatedState(state.rows)
    LaunchedEffect(list, files, downloadAvatars) {
        if (!downloadAvatars) return@LaunchedEffect
        snapshotFlow {
            list.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                val row = currentRows.getOrNull(item.index)
                row?.avatar?.fileId?.takeIf { row.id == item.key && !row.avatar.saved }
            }.toSet()
        }.collectLatest { ids ->
            coroutineScope {
                for (id in ids) launch { files.loadChatListAvatar(id) }
            }
        }
    }
    val firstChat = state.rows.firstOrNull()?.id
    val wasAtStart = remember(firstChat) {
        list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
    }
    LaunchedEffect(firstChat) {
        // Keep new arrivals visible at the list's start and preserve the anchor while browsing.
        if (firstChat != null && wasAtStart) list.requestScrollToItem(0)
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
        ReadingScale {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().testTag("chat_list"),
                reverseLayout = fromBottom,
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                itemsIndexed(state.rows, key = { _, chat -> chat.id }, contentType = { _, _ -> chatContentType }) { index, chat ->
                    val tag = when (index) {
                        0 -> "chat_row_first"
                        1 -> "chat_row_second"
                        else -> null
                    }
                    ChatRowItem(chat, tag, files, if (selecting) chat.id in selectedIds else null, onTap, onLongPress)
                }
                if (state.error != null) {
                    item(key = "loadError", contentType = "status") { LoadError(state.error, onRetry) }
                }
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
private fun ChatRowItem(
    row: ChatRow,
    tag: String?,
    files: FileRepository,
    isSelected: Boolean?,
    onTap: (ChatRow) -> Unit,
    onLongPress: (ChatRow) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val rowTag = if (tag != null) Modifier.testTag(tag) else Modifier
    val selection = if (isSelected != null) Modifier.semantics { selected = isSelected } else Modifier
    val fontPadding = PlatformTextStyle(includeFontPadding = true)
    val spoken = LocalSpokenFeedback.current
    val summary = if (spoken) {
        val unread = when {
            row.unreadCount > 0 -> pluralStringResource(R.plurals.accessibility_chat_unread, row.unreadCount, row.unreadCount)
            row.unread != null && row.unreadMentions == 0 -> stringResource(R.string.accessibility_incoming_unread)
            else -> null
        }
        val mentions = if (row.unreadMentions > 0) {
            pluralStringResource(R.plurals.accessibility_chat_mentions, row.unreadMentions, row.unreadMentions)
        } else null
        val reactions = if (row.unreadReactions > 0) {
            pluralStringResource(R.plurals.unread_reactions_badge, row.unreadReactions, row.unreadReactions)
        } else null
        val muted = if (row.muted) stringResource(R.string.chat_muted) else null
        val pinned = if (row.pinned) stringResource(R.string.pinned) else null
        remember(row, unread, mentions, reactions, muted, pinned) {
            spokenSummary(row.title, row.previewThumbnail?.label, row.preview, row.time, unread, mentions, muted, pinned, reactions)
        }
    } else null
    Row(
        modifier = rowTag.fillMaxWidth().heightIn(min = 76.dp).then(selection)
            .then(if (summary == null) Modifier else Modifier.semantics { contentDescription = summary })
            .background(if (isSelected == true) colors.secondaryContainer else Color.Transparent)
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.chat_select),
                onLongClick = { onLongPress(row) },
                onClick = { onTap(row) }
            )
            .padding(horizontal = 16.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(row.avatar, files, downloadPhoto = false)
        if (isSelected == true) {
            Icon(painterResource(R.drawable.ic_tick), null, Modifier.size(18.dp), tint = colors.primary)
        }
        Column(
            Modifier.weight(1f).then(if (spoken) Modifier.clearAndSetSemantics {} else Modifier),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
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
                        style = type.titleMedium.copy(platformStyle = fontPadding),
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
                    Text(
                        row.time, style = type.labelMedium.copy(platformStyle = fontPadding),
                        color = colors.onSurfaceVariant, maxLines = 1
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                row.previewThumbnail?.let { thumbnail ->
                    val context = LocalContext.current
                    val pixels = with(LocalDensity.current) { 18.dp.roundToPx() }
                    val request = remember(context, thumbnail, pixels) {
                        ImageRequest.Builder(context).size(pixels).scale(Scale.FILL)
                            .data(thumbnail.path?.let(::File) ?: thumbnail.miniature?.coilData())
                            .apply { thumbnail.miniature?.let { memoryCacheKey("${it.cacheKey}:preview:$pixels") } }
                            .build()
                    }
                    AsyncImage(
                        model = request, contentDescription = thumbnail.label,
                        modifier = Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)),
                        contentScale = ContentScale.Crop
                    )
                }
                val accent = colors.primary
                val preview = remember(row.preview, row.previewAccent, accent) {
                    buildAnnotatedString {
                        append(row.preview)
                        row.previewAccent?.let { addStyle(SpanStyle(color = accent), it.first, it.last + 1) }
                    }
                }
                Text(
                    text = preview,
                    modifier = Modifier.weight(1f),
                    style = type.bodyMedium.copy(platformStyle = fontPadding),
                    fontSize = 14.sp,
                    color = if (row.draft) colors.primary else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (hasUnreadReactions(row.unreadReactions)) {
                    Box(
                        Modifier.size(22.dp)
                            .background(if (row.muted) colors.surfaceVariant else LocalSemanticColours.current.reaction, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_unread_reaction),
                            pluralStringResource(R.plurals.unread_reactions_badge, row.unreadReactions, row.unreadReactions),
                            Modifier.size(14.dp),
                            tint = if (row.muted) colors.onSurfaceVariant else LocalSemanticColours.current.onReaction
                        )
                    }
                }
                if (row.unread != null) {
                    Box(
                        Modifier.widthIn(min = 22.dp).heightIn(min = 22.dp)
                            .background(if (row.muted) colors.surfaceVariant else colors.primary, CircleShape)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            row.unread,
                            color = if (row.muted) colors.onSurfaceVariant else colors.onPrimary,
                            style = type.labelMedium.copy(platformStyle = fontPadding),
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

private const val sidePagesDelayMs = 700L

private val avatarInitialsSmall = TextAutoSize.StepBased(minFontSize = 4.sp, maxFontSize = 11.sp)
private val avatarInitialsLarge = TextAutoSize.StepBased(minFontSize = 4.sp, maxFontSize = 16.sp)

@Composable
internal fun Avatar(avatar: ChatAvatar, files: FileRepository, diameter: Dp = 52.dp, downloadPhoto: Boolean = true) {
    val highContrast = LocalHighContrast.current
    val colors = MaterialTheme.colorScheme
    val tint = if (highContrast) colors.onPrimary else Color.White
    val background = if (highContrast) colors.primary else avatarColors[avatar.colorIndex]
    Box(
        Modifier.size(diameter).clip(CircleShape).background(background),
        contentAlignment = Alignment.Center
    ) {
        if (avatar.saved) {
            Icon(painterResource(R.drawable.ic_bookmark), null, Modifier.size(diameter * 0.53f), tint = tint)
        } else {
            val small = diameter < 40.dp
            val typography = MaterialTheme.typography
            BasicText(
                avatar.initials, Modifier.padding(horizontal = 3.dp),
                style = (if (small) typography.labelSmall else typography.titleMedium).copy(color = tint),
                maxLines = 1,
                autoSize = if (LocalDensity.current.fontScale <= 1.3f) null
                    else if (small) avatarInitialsSmall else avatarInitialsLarge
            )
        }
        val id = avatar.fileId.takeUnless { avatar.saved }
        if (id != null) {
            val pathFlow = remember(files, id) { files.localPath(id) }
            val path by pathFlow.collectAsStateWithLifecycle()
            if (path == null && downloadPhoto) {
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
        ImageRequest.Builder(context).data(File(path)).size(size, size).scale(Scale.FILL)
            // A graphics buffer for every tiny picture costs more than drawing it from memory.
            .allowHardware(false).build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        modifier = Modifier.fillMaxSize(),
        contentScale = ContentScale.Crop
    )
}
