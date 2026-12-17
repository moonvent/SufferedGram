package dev.tgclient.search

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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.files.FileRepository
import dev.tgclient.messages.isTagQuery
import dev.tgclient.td.TdException
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchScreen(
    repository: SearchRepository,
    files: FileRepository,
    initialQuery: String,
    sourceChatId: Long,
    onBack: () -> Unit,
    onOpen: (chatId: Long, title: String, anchor: Long) -> Unit
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var requestedFocus by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        if (!requestedFocus && initialQuery.isEmpty()) {
            requestedFocus = true
            focus.requestFocus()
        }
    }

    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val openError = stringResource(R.string.search_open_failed)
    var opening by remember { mutableStateOf(false) }
    fun open(chat: SearchChat, anchor: Long) {
        if (opening) return
        opening = true
        scope.launch {
            try {
                val id = repository.resolveChatId(chat)
                if (id == null) {
                    snackbar.showSnackbar(openError)
                } else {
                    keyboard?.hide()
                    repository.recordOpenedChat(id)
                    onOpen(id, chat.title, anchor)
                }
            } finally {
                opening = false
            }
        }
    }

    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
                title = {
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().padding(end = 8.dp).focusRequester(focus),
                        placeholder = { Text(stringResource(R.string.search_title)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        trailingIcon = if (query.isEmpty()) null else {
                            {
                                IconButton(onClick = {
                                    query = ""
                                    focus.requestFocus()
                                }) {
                                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.search_clear))
                                }
                            }
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent
                        )
                    )
                }
            )
        }
    ) { insets ->
        val term = query.trim()
        Box(Modifier.fillMaxSize().padding(insets)) {
            key(term) {
                when {
                    term.isEmpty() -> RecentResults(repository, files) { open(it, 0) }
                    sourceChatId != 0L -> TagResults(term, sourceChatId, repository, files, ::open)
                    else -> SearchResults(term, repository, files, ::open)
                }
            }
        }
    }
}

@Composable
private fun TagResults(
    term: String,
    chatId: Long,
    repository: SearchRepository,
    files: FileRepository,
    onOpen: (SearchChat, Long) -> Unit
) {
    val inChat = rememberTagSection(term, chatId, MessageSearchScope.ThisChat, repository)
    val allChats = rememberTagSection(term, chatId, MessageSearchScope.AllChats, repository)
    var publicEnabled by remember { mutableStateOf(false) }
    LaunchedEffect(repository, chatId) {
        publicEnabled = isTagQuery(term) && repository.supportsPublicTagSearch(chatId)
    }
    val public = if (publicEnabled) rememberTagSection(term, chatId, MessageSearchScope.PublicPosts, repository) else null
    LazyColumn(Modifier.fillMaxSize()) {
        tagSection(R.string.search_in_this_chat, inChat, files, onOpen)
        tagSection(R.string.search_all_chats, allChats, files, onOpen)
        if (public != null) tagSection(R.string.search_public_posts, public, files, onOpen)
    }
}

private data class TagSection(
    val messages: List<SearchMessage>,
    val loading: Boolean,
    val failed: Boolean,
    val hasMore: Boolean,
    val load: () -> Unit
)

@Composable
private fun rememberTagSection(
    term: String,
    chatId: Long,
    kind: MessageSearchScope,
    repository: SearchRepository
): TagSection {
    val search = remember(repository, term, kind, chatId) { repository.messageSearch(term, kind, chatId) }
    val usedOffsets = remember(search) { HashSet<String>() }
    val seen = remember(search) { HashSet<String>() }
    var messages by remember(search) { mutableStateOf(persistentListOf<SearchMessage>()) }
    var nextOffset by remember(search) { mutableStateOf<String?>("") }
    var loading by remember(search) { mutableStateOf(true) }
    var failed by remember(search) { mutableStateOf(false) }
    var request by remember(search) { mutableIntStateOf(0) }
    LaunchedEffect(search, request) {
        val offset = nextOffset ?: return@LaunchedEffect
        if (request == 0) delay(250)
        try {
            val page = search.page(offset)
            usedOffsets.add(offset)
            messages = messages.addingAll(page.rows.filter { seen.add(it.key) })
            nextOffset = page.nextOffset.takeIf { it.isNotEmpty() && it !in usedOffsets }
        } catch (_: TdException) {
            failed = true
        } finally {
            loading = false
        }
    }
    return TagSection(messages, loading, failed, nextOffset != null) {
        if (!loading && nextOffset != null) {
            loading = true
            failed = false
            request++
        }
    }
}

private fun LazyListScope.tagSection(
    title: Int,
    section: TagSection,
    files: FileRepository,
    onOpen: (SearchChat, Long) -> Unit
) {
    item("$title-title") { SearchHeading(title) }
    items(section.messages, key = { "$title-${it.key}" }, contentType = { "message" }) { message ->
        SearchResultRow(message.chat, files, message, onClick = { onOpen(message.chat, message.id) })
    }
    item("$title-status") {
        when {
            section.loading -> SearchLoading()
            section.failed -> SearchError(section.load)
            section.hasMore -> TextButton(section.load, Modifier.padding(horizontal = 12.dp)) {
                Text(stringResource(R.string.search_load_more))
            }
            section.messages.isEmpty() -> SearchStatus(R.string.search_no_results)
        }
    }
}

@Composable
private fun RecentResults(repository: SearchRepository, files: FileRepository, onOpen: (SearchChat) -> Unit) {
    var recent by remember { mutableStateOf<SearchChatSection?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(repository, retry) {
        recent = null
        recent = repository.recentChats()
    }
    val result = recent
    LazyColumn(Modifier.fillMaxSize()) {
        item("recent-title") { SearchHeading(R.string.search_recent) }
        when {
            result == null -> item("recent-loading") { SearchLoading() }
            result.failed -> item("recent-error") { SearchError { retry++ } }
            result.rows.isEmpty() -> item("recent-empty") { SearchStatus(R.string.search_no_recent) }
            else -> items(result.rows, key = { it.key }) { chat ->
                SearchResultRow(chat, files, onClick = { onOpen(chat) })
            }
        }
    }
}

@Composable
private fun SearchResults(
    term: String,
    repository: SearchRepository,
    files: FileRepository,
    onOpen: (SearchChat, Long) -> Unit
) {
    val list = rememberLazyListState()
    var local by remember { mutableStateOf<SearchChatSection?>(null) }
    var global by remember { mutableStateOf<SearchChatSection?>(null) }
    var chatRetry by remember { mutableIntStateOf(0) }

    var messages by remember { mutableStateOf(persistentListOf<SearchMessage>()) }
    var nextOffset by remember { mutableStateOf<String?>(null) }
    var messageFailed by remember { mutableStateOf(false) }
    var messageRetry by remember { mutableIntStateOf(0) }
    var firstPageLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(repository, term, chatRetry) {
        if (chatRetry == 0) delay(250)
        if (local == null || local?.failed == true) launch { local = repository.localChats(term) }
        if (global == null || global?.failed == true) launch { global = repository.globalChats(term) }
    }

    LaunchedEffect(repository, term) {
        delay(250)
        val search = repository.messageSearch(term)
        val seenMessages = HashSet<String>()
        val usedOffsets = HashSet<String>()
        nextOffset = ""
        snapshotFlow {
            val offset = nextOffset ?: return@snapshotFlow null
            if (messageFailed) return@snapshotFlow null
            val visible = offset.isEmpty() || list.layoutInfo.visibleItemsInfo.any { it.key == pageKey(offset) }
            if (visible) offset to messageRetry else null
        }.filterNotNull().collect { (offset) ->
            try {
                val page = search.page(offset)
                usedOffsets.add(offset)
                val newRows = page.rows.filter { seenMessages.add(it.key) }
                if (newRows.isNotEmpty()) messages = messages.addingAll(newRows)
                nextOffset = page.nextOffset.takeIf { it.isNotEmpty() && it !in usedOffsets }
                firstPageLoaded = true
            } catch (_: TdException) {
                messageFailed = true
            }
        }
    }

    val localRows = local?.rows.orEmpty()
    val globalRows = remember(localRows, global) {
        global?.rows.orEmpty().filterNot { row -> localRows.any(row::duplicates) }
    }
    val chatsLoading = local == null || global == null
    val chatsFailed = local?.failed == true || global?.failed == true
    val offset = nextOffset

    LazyColumn(Modifier.fillMaxSize(), state = list) {
        if (chatsLoading) item("chats-loading") { SearchLoading() }
        if (localRows.isNotEmpty()) {
            item("local-title") { SearchHeading(R.string.search_local) }
            items(localRows, key = { it.key }, contentType = { "chat" }) { chat ->
                SearchResultRow(chat, files, onClick = { onOpen(chat, 0) })
            }
        }
        if (globalRows.isNotEmpty()) {
            item("global-title") { SearchHeading(R.string.search_global) }
            items(globalRows, key = { it.key }, contentType = { "chat" }) { chat ->
                SearchResultRow(chat, files, onClick = { onOpen(chat, 0) })
            }
        }
        if (chatsFailed) {
            item("chat-error") {
                SearchError {
                    chatRetry++
                }
            }
        }
        if (messages.isNotEmpty() || offset != null || messageFailed) {
            item("messages-title") { SearchHeading(R.string.search_messages) }
            items(messages, key = { it.key }, contentType = { "message" }) { message ->
                SearchResultRow(message.chat, files, message, onClick = { onOpen(message.chat, message.id) })
            }
        }
        if (offset != null) {
            item(pageKey(offset)) {
                if (messageFailed) {
                    SearchError {
                        messageRetry++
                        messageFailed = false
                    }
                } else SearchLoading()
            }
        }
        if (firstPageLoaded && offset == null && !chatsLoading && !chatsFailed &&
            localRows.isEmpty() && globalRows.isEmpty() && messages.isEmpty()
        ) {
            item("no-results") { SearchStatus(R.string.search_no_results) }
        }
    }
}

private fun pageKey(offset: String): String = "messages-page:$offset"

@Composable
private fun SearchHeading(label: Int) {
    Text(
        stringResource(label), Modifier.padding(start = 16.dp, top = 14.dp, bottom = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun SearchResultRow(
    chat: SearchChat,
    files: FileRepository,
    message: SearchMessage? = null,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(chat.avatar, files, 44.dp)
        Column(Modifier.weight(1f)) {
            Text(chat.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (message != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val style = MaterialTheme.typography.labelSmall
                    val color = MaterialTheme.colorScheme.onSurfaceVariant
                    Text(
                        message.sender, Modifier.weight(1f), style = style, color = color,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(message.date, style = style, color = color, maxLines = 1)
                }
                HighlightedSnippet(message.snippet)
            }
        }
    }
}

@Composable
private fun HighlightedSnippet(snippet: SearchSnippet) {
    val accent = MaterialTheme.colorScheme.primary
    val ellipsis = stringResource(R.string.search_ellipsis)
    val text = remember(snippet, accent, ellipsis) {
        buildAnnotatedString {
            if (snippet.hasEarlierText) append(ellipsis)
            val start = length
            append(snippet.text)
            for (hit in snippet.highlights) {
                addStyle(SpanStyle(color = accent, fontWeight = FontWeight.Bold), start + hit.first, start + hit.last + 1)
            }
            if (snippet.hasLaterText) append(ellipsis)
        }
    }
    Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun SearchStatus(label: Int) {
    Text(
        stringResource(label), Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun SearchLoading() {
    Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun SearchError(onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.search_failed), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}
