package dev.tgclient.messages

import dev.tgclient.stars.BuyMediaDialog
import dev.tgclient.stars.LocalBuyMedia
import dev.tgclient.stars.StarsOfferDialog
import dev.tgclient.stars.starsText
import dev.tgclient.calls.CallsFeature
import dev.tgclient.ui.rememberGuardedUriHandler
import dev.tgclient.ui.grouped
import dev.tgclient.settings.LocalSpokenFeedback
import dev.tgclient.ui.LocalSemanticColours
import dev.tgclient.settings.LocalReduceMotion
import dev.tgclient.ui.ReadingScale
import androidx.compose.animation.EnterTransition
import android.content.ClipData
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import dev.tgclient.ui.AccessibleDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import dev.tgclient.bots.BotActions
import dev.tgclient.bots.BotChatType
import dev.tgclient.bots.BotCommandList
import dev.tgclient.bots.BotDialogs
import dev.tgclient.bots.BotStartButton
import dev.tgclient.bots.LocalBotActions
import dev.tgclient.bots.ReplyKeyboardPanel
import dev.tgclient.bots.filterBotCommands
import dev.tgclient.profile.displayName
import dev.tgclient.R
import dev.tgclient.chats.ChatListState
import dev.tgclient.chats.ChatRow
import dev.tgclient.export.ChatExportDialog
import dev.tgclient.td.TdEnvironment
import dev.tgclient.webapps.LocalWebApps
import dev.tgclient.td.TdException
import dev.tgclient.files.FileRepository
import dev.tgclient.media.FeedPlayback
import dev.tgclient.media.LocalFeedPlayback
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.rememberInputPlaybackPause
import dev.tgclient.media.PlaybackKind
import dev.tgclient.media.spokenMediaTime
import dev.tgclient.media.MiniPlayer
import dev.tgclient.media.RecordingContent
import dev.tgclient.media.NoteRecordButton
import dev.tgclient.media.NoteRecordGesture
import dev.tgclient.media.NoteRecordGestureOverlay
import dev.tgclient.media.RecordingChipExit
import dev.tgclient.media.LocalCallAudioBusy
import dev.tgclient.media.NoteRecordingPreferences
import dev.tgclient.media.VideoNoteCamera
import dev.tgclient.media.VideoNoteRecorder
import dev.tgclient.media.VideoRecordingPreview
import dev.tgclient.settings.SettingsPreferences
import dev.tgclient.sharing.ShareDraft
import androidx.compose.ui.layout.layoutBounds
import dev.tgclient.stickers.StickerViewport
import dev.tgclient.stickers.GifItem
import dev.tgclient.stickers.GifSearchSheet
import dev.tgclient.stickers.StickerPicker
import dev.tgclient.stickers.StickerSuggestions
import dev.tgclient.stickers.StickerSetSheet
import dev.tgclient.media.VoiceMicrophone
import dev.tgclient.media.VoiceRecorder
import dev.tgclient.profile.ChatHeader
import dev.tgclient.notifications.LocalOpenChatTracker
import dev.tgclient.profile.LocalOpenProfile
import dev.tgclient.profile.LocalProfileRepository
import dev.tgclient.profile.OutgoingChatActions
import dev.tgclient.profile.ProfileDestination
import dev.tgclient.profile.ProfileMuteButton
import dev.tgclient.profile.ProfileSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

private const val pagingThreshold = 20

private class ComposerPosition {
    var coordinates: LayoutCoordinates? = null

    fun bounds(): Rect? =
        coordinates?.takeIf { it.isAttached }?.unclippedBoundsInRoot()?.takeUnless { it.isEmpty }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MessageScreen(
    repository: MessageRepository,
    chatId: Long,
    title: String,
    anchor: Long,
    fromNotification: Boolean,
    files: FileRepository,
    playback: MediaPlaybackController,
    videoNoteCamera: VideoNoteCamera,
    settings: SettingsPreferences,
    onSwipeBack: () -> Unit,
    swipeBackEnabled: Boolean,
    onOpenMessage: (MessageRef) -> Unit,
    chatLists: StateFlow<ChatListState>,
    onNextChannel: (ChatRow) -> Unit,
    onOpenThread: (Long, String) -> Unit,
    showBotCommandButton: Boolean = true,
    shareDraft: ShareDraft? = null,
    thread: MessageThread? = null
) {
    val session = remember(repository, chatId, anchor, fromNotification, thread) {
        repository.session(chatId, title, anchor, fromNotification, thread)
    }
    DisposableEffect(session) {
        repository.open(session)
        onDispose { repository.close(session) }
    }
    val openChats = LocalOpenChatTracker.current
    if (thread == null) DisposableEffect(openChats, chatId) {
        openChats?.enterChat(chatId)
        onDispose { openChats?.leaveChat(chatId) }
    }
    val profiles = LocalProfileRepository.current
    val openProfile = LocalOpenProfile.current
    val profile = remember(profiles, chatId) { profiles.session(chatId) }
    LaunchedEffect(profile, thread) { if (thread == null) profile.watch() }
    val senderScope = rememberCoroutineScope()
    val actions = remember(session, profile) { OutgoingChatActions(profiles.actions, chatId, senderScope, session.threadTopic) }
    val context = LocalContext.current.applicationContext
    val composerPosition = remember(session) { ComposerPosition() }
    val callAudioBusy = LocalCallAudioBusy.current
    var inCall by remember(callAudioBusy) { mutableStateOf(false) }
    val voice = remember(session, playback, context, settings) {
        VoiceRecorder(context, session.slot, playback, { settings.voiceMicrophone.value ?: VoiceMicrophone.Automatic }) { recording, mode ->
            session.sendVoice(recording, mode, composerPosition.bounds())
        }
    }
    val owner = LocalLifecycleOwner.current
    val video = remember(session, playback, context, owner, videoNoteCamera, settings) {
        VideoNoteRecorder(context, session.slot, owner, videoNoteCamera, settings, playback) { recording, mode, origin ->
            session.sendVideoNote(recording, mode, origin)
        }
    }
    DisposableEffect(voice, video, actions) {
        onDispose {
            actions.stop()
            voice.cancel()
            video.closeCamera()
        }
    }
    LaunchedEffect(callAudioBusy, voice, video) {
        callAudioBusy.collect { busy ->
            inCall = busy
            if (busy) {
                voice.interrupt()
                video.interrupt()
                if (playback.playingVoice) playback.pauseForRecording()
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        session.flushDeletion()
        actions.stop()
        voice.interrupt()
        voice.clearWarmUp()
        video.interrupt()
    }
    val feed by session.feed.collectAsStateWithLifecycle()
    val composer by session.composer.collectAsStateWithLifecycle()
    val lifecycle by owner.lifecycle.currentStateAsState()
    LaunchedEffect(playback, chatId, feed.playbackQueue) {
        playback.updateQueue(chatId, feed.playbackQueue)
    }

    LaunchedEffect(composer.voiceAllowed, composer.videoNoteAllowed) {
        if (!composer.voiceAllowed) voice.cancel()
        if (composer.videoNoteAllowed) video.warmUp() else video.closeCamera()
    }
    val voiceRecording = voice.state?.let { !it.finishing && it.pausedAt == null } == true
    val videoRecording = video.state?.let { !it.finishing && it.pausedAt == null } == true
    LaunchedEffect(actions, voiceRecording, videoRecording) {
        actions.record(when {
            voiceRecording -> TdApi.ChatActionRecordingVoiceNote()
            videoRecording -> TdApi.ChatActionRecordingVideoNote()
            else -> null
        })
    }
    val scheduledAvailable by remember(session) {
        session.scheduled.map { it.available }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = session.scheduled.value.available)
    var exportOpen by remember(session) { mutableStateOf(false) }
    var headerMenu by remember(session) { mutableStateOf(false) }
    var scheduledOpen by remember(session) { mutableStateOf(false) }
    var pollComposer by remember(session) { mutableStateOf(false) }
    var forcedPollQuiz by remember(session) { mutableStateOf<Boolean?>(null) }
    var stopPoll by remember(session) { mutableStateOf<Long?>(null) }
    var addPollOption by remember(session) { mutableStateOf<Long?>(null) }
    var pollVotes by remember(session) { mutableStateOf<PollVotesTarget?>(null) }
    val showPollVotes: (PollVotesTarget) -> Unit = remember(session) { { pollVotes = it } }
    val showAddPollOption: (Long) -> Unit = remember(session) { { addPollOption = it } }
    val canCompose = composer.pollsAllowed || composer.allowed || composer.voiceAllowed || composer.videoNoteAllowed ||
        composer.attachmentsAllowed || composer.stickersAllowed
    var stickerPanel by remember(session) { mutableStateOf(false) }
    var stickerSetRow by remember(session) { mutableStateOf<MessageRow?>(null) }
    val showStickerSet: (MessageRow) -> Unit = remember(session) { { stickerSetRow = it } }
    val autoplayStickers by settings.autoplayStickers.collectAsStateWithLifecycle()
    val selection = remember(session) { MessageSelection() }
    val screenScope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val clipLabel = stringResource(R.string.message_compose)
    var who by remember(session) { mutableStateOf<ReactionChip?>(null) }
    var pinPrompt by remember(session) { mutableStateOf<PinPrompt?>(null) }
    var media by remember(session) { mutableStateOf<MediaTap?>(null) }
    val showMedia: (MediaTap) -> Unit = remember(session) { { media = it } }
    val openTimestamp: (Long, Int) -> Unit = remember(session, screenScope) { { id, seconds ->
        screenScope.launch { session.openMediaTimestamp(id, seconds, showMedia) }
    } }
    var forward by remember(session) { mutableStateOf<ForwardRequest?>(null) }
    var actionPreparation by remember(session) { mutableStateOf<Job?>(null) }
    val cancelPreparation: () -> Unit = remember(session) {
        {
            actionPreparation?.cancel()
            actionPreparation = null
        }
    }
    val clearSelection: () -> Unit = {
        cancelPreparation()
        selection.clear()
    }
    val toggleSelection: (MessageRow) -> Unit = remember(session) {
        { row -> cancelPreparation(); selection.toggle(row) }
    }
    var allPinned by remember(session) { mutableStateOf(false) }
    var quoting by remember(session) { mutableStateOf<QuoteSource?>(null) }
    val showWho: (ReactionChip) -> Unit = remember(session) { { who = it } }
    val prepareForward: (List<Long>) -> Unit = { ids ->
        if (ids.isNotEmpty() && actionPreparation == null) {
            actionPreparation = screenScope.launch {
                try {
                    val request = session.prepareForward(ids)
                    if (request != null) {
                        media = null
                        forward = request
                    } else {
                        Toast.makeText(context, R.string.message_forward_restricted, Toast.LENGTH_SHORT).show()
                    }
                } catch (_: TdException) {
                    Toast.makeText(context, R.string.message_forward_error, Toast.LENGTH_SHORT).show()
                } finally {
                    if (actionPreparation === coroutineContext[Job]) actionPreparation = null
                }
            }
        }
    }
    LaunchedEffect(session) {
        session.actionErrors.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
    val stickerPanelOpen = stickerPanel && composer.stickersAllowed && composer.edit == null && !selection.active
    BackHandler(enabled = allPinned || selection.active || stickerPanelOpen) {
        when {
            allPinned -> allPinned = false
            selection.active -> clearSelection()
            else -> stickerPanel = false
        }
    }
    val snackbar = remember(session) { SnackbarHostState() }
    val mediaSave = remember(session) { SelectedMediaSave() }
    var albumActions by remember(session) { mutableStateOf<MessageRow?>(null) }
    val showAlbumActions: (MessageRow) -> Unit = remember(session) { { albumActions = it } }
    DisposableEffect(mediaSave) {
        onDispose { mediaSave.cancel() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { mediaSave.cancel() }
    val messageNotFound = stringResource(R.string.message_not_found)
    LaunchedEffect(session, snackbar, messageNotFound) {
        session.missingJumps.collectLatest {
            if (session.pendingDeletion.value == null) snackbar.showSnackbar(messageNotFound)
        }
    }
    val deletion by session.pendingDeletion.collectAsStateWithLifecycle()
    val deletedLabel = stringResource(R.string.message_deleted_snackbar)
    val undoLabel = stringResource(R.string.message_delete_undo)
    LaunchedEffect(session, snackbar, deletion, deletedLabel, undoLabel) {
        val pending = deletion ?: return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        if (snackbar.showSnackbar(deletedLabel, undoLabel, duration = SnackbarDuration.Indefinite) ==
            SnackbarResult.ActionPerformed
        ) session.undoDeletion(pending)
    }
    LaunchedEffect(session, swipeBackEnabled) {
        if (!swipeBackEnabled) {
            session.flushDeletion()
            mediaSave.cancel()
        }
    }
    var deletePrompt by remember(session) { mutableStateOf<Pair<MessageRow, MessageDeletionOptions>?>(null) }
    val replyToRow: (MessageRow) -> Unit = remember(session, screenScope, context) {
        { row ->
            screenScope.launch {
                try {
                    if (!row.actionable || session.messageActions(row.actionId).canReply) session.reply(row.actionId)
                    else Toast.makeText(context, R.string.message_reply_unavailable, Toast.LENGTH_SHORT).show()
                } catch (_: TdException) {
                    Toast.makeText(context, R.string.message_reply_unavailable, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val spokenActions = if (LocalSpokenFeedback.current) {
        val forwardAction by rememberUpdatedState(prepareForward)
        val replyAllowed by rememberUpdatedState(canCompose)
        remember(session, clipboard, clipLabel, screenScope) {
            SpokenMessageActions(
                canReply = { replyAllowed },
                reply = replyToRow,
                forward = { forwardAction(it.messageIds) },
                copy = { row ->
                    screenScope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(clipLabel, row.body.copyText)))
                    }
                },
                delete = { row ->
                    if (actionPreparation == null) actionPreparation = screenScope.launch {
                        try {
                            val options = session.deletionOptions(row.messageIds)
                            if (options != null && (options.forSelf || options.forEveryone)) {
                                deletePrompt = row to options
                            } else Toast.makeText(context, R.string.accessibility_delete_unavailable, Toast.LENGTH_SHORT).show()
                        } catch (_: TdException) {
                            Toast.makeText(context, R.string.accessibility_delete_unavailable, Toast.LENGTH_SHORT).show()
                        } finally {
                            if (actionPreparation === coroutineContext[Job]) actionPreparation = null
                        }
                    }
                }
            )
        }
    } else null
    val searchTag = LocalMessageTagSearch.current
    val accountLinks = LocalUriHandler.current
    val linkHandler = if (session.slot.environment == TdEnvironment.Demo) rememberGuardedUriHandler(accountLinks) else accountLinks
    val openBotProfile by rememberUpdatedState<suspend (Long) -> Unit> { userId ->
        val id = profiles.mentionChat(MessageMention.UserId(userId))
        if (id != null) {
            val name = session.botUser(userId)?.displayName().orEmpty()
            actions.stop()
            openProfile(ProfileDestination(profiles.session(id), name, searchTag, outsideChat = true) { target ->
                onOpenMessage(MessageRef(target, 0L))
            })
        }
    }
    val webApps = LocalWebApps.current
    val botActions = remember(session, screenScope, clipboard, linkHandler) {
        BotActions(
            session, context, screenScope, clipboard, linkHandler, { openBotProfile(it) }, webApps,
            { snackbar.showSnackbar(context.getString(it)) }
        ) { quiz ->
            if (!session.composer.value.pollsAllowed) false else {
                forcedPollQuiz = quiz
                pollComposer = true
                true
            }
        }
    }
    val botInfo by session.bots.info.collectAsStateWithLifecycle()
    val startParameter = webApps?.starts?.collectAsStateWithLifecycle()?.value?.get(session.chatId)
    val startBot = botInfo.privateBot?.takeIf {
        thread == null && (it.blocked || startParameter != null || botInfo.empty && !feed.loading && feed.error == null)
    }
    val overlay = allPinned || forward != null || media != null
    val modalOpen = scheduledOpen || exportOpen || who != null || pinPrompt != null ||
        stickerSetRow != null || pollComposer || stopPoll != null ||
        addPollOption != null || pollVotes != null || albumActions != null || deletePrompt != null || quoting != null || botActions.dialog != null
    val foreground = lifecycle == Lifecycle.State.RESUMED && !overlay
    val reduceMotion = LocalReduceMotion.current
    val animateStickers = !reduceMotion && autoplayStickers == true && foreground && !modalOpen && video.state == null
    val recordGesture = remember(session) { NoteRecordGesture() }
    val recordingOpen = voice.state != null || video.state != null
    val backFromChat = {
        when {
            video.state != null -> video.pause()
            voice.state != null -> voice.interrupt()
            else -> onSwipeBack()
        }
    }
    val openMention: (MessageMention) -> Unit = remember(session, screenScope) {
        { mention ->
            screenScope.launch {
                val target = profiles.mentionTarget(mention)
                when {
                    target == null -> snackbar.showSnackbar(context.getString(R.string.profile_mention_error))
                    target.person -> {
                        media = null
                        allPinned = false
                        actions.stop()
                        openProfile(ProfileDestination(profiles.session(target.chatId), target.title, searchTag, true) { chat ->
                            onOpenMessage(MessageRef(chat, 0L))
                        })
                    }
                    target.chatId != session.chatId -> {
                        media = null
                        allPinned = false
                        onOpenMessage(MessageRef(target.chatId, 0L))
                    }
                }
            }
        }
    }
    var buying by remember(session) { mutableStateOf<Long?>(null) }
    val buyMedia: (Long) -> Unit = remember(session) { { buying = it } }
    CompositionLocalProvider(LocalMentionOpen provides openMention, LocalBuyMedia provides buyMedia) { ChatSwipeBack(
        enabled = swipeBackEnabled && !overlay && !selection.active && !modalOpen && !stickerPanelOpen && !headerMenu &&
            !recordingOpen && !recordGesture.tracking,
        onBack = backFromChat
    ) {
        val openPlaybackMessage: (Long, Long) -> Unit = { targetChatId, messageId ->
            if (targetChatId == session.chatId) session.jump(messageId)
            else onOpenMessage(MessageRef(targetChatId, messageId))
        }
        Scaffold(
            snackbarHost = {
                Column {
                    SnackbarHost(snackbar)
                    mediaSave.ProgressSnackbar()
                }
            },
            topBar = {
                TopAppBar(
                    title = {
                        if (thread == null) {
                            ChatHeader(profile, feed.title, files) {
                                actions.stop()
                                openProfile(ProfileDestination(profile, feed.title, searchTag) { target ->
                                    onOpenMessage(MessageRef(target, 0L))
                                })
                            }
                        } else Column {
                            Text(stringResource(R.string.comments_title))
                            if (feed.title.isNotBlank()) Text(
                                feed.title, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        if (thread != null) IconButton(onClick = backFromChat) {
                            Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                        }
                    },
                    actions = {
                        if (thread == null) CallsFeature.ChatAction(profile)
                        if (thread == null) Box {
                            IconButton(onClick = { headerMenu = true }) {
                                Icon(painterResource(R.drawable.ic_overflow), stringResource(R.string.export_chat_menu))
                            }
                            DropdownMenu(expanded = headerMenu, onDismissRequest = { headerMenu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.export_chat)) }, onClick = {
                                    headerMenu = false
                                    exportOpen = true
                                })
                            }
                        }
                    }
                )
            },
            bottomBar = {
                Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                    MiniPlayer(playback, videoNotes = false, onOpenMessage = openPlaybackMessage)
                    if (composer.videoNoteAllowed) VideoRecordingPreview(video)
                    AnimatedVisibility(
                        visible = selection.active, enter = if (reduceMotion) EnterTransition.None else slideInVertically { it }, exit = ExitTransition.None
                    ) {
                        val rows = selection.rows(feed.rows)
                        MessageSelectionPanel(
                            settings, rows, session, files, canCompose, actionPreparation != null,
                            savingMedia = mediaSave.busy,
                            onClear = clearSelection,
                            onCopy = {
                                val copyable = rows.filter(MessageRow::canCopy)
                                val text = if (rows.size == 1) copyable.firstOrNull()?.body?.copyText.orEmpty() else {
                                    val clock = MessageClock(context)
                                    copyable.joinToString("\n\n") { row ->
                                        val heading = context.getString(
                                            R.string.message_selection_copy_header, row.copySender, clock.dateTime(row.copyDate)
                                        )
                                        "$heading\n${row.body.copyText}"
                                    }
                                }
                                screenScope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(clipLabel, text))) }
                                clearSelection()
                            },
                            onSaveMedia = {
                                clearSelection()
                                mediaSave.start(screenScope, context, session, files, snackbar, rows)
                            },
                            onForward = { prepareForward(rows.flatMap(MessageRow::messageIds)) },
                            onPin = { clearSelection(); pinPrompt = it },
                            onEdit = { edit ->
                                clearSelection()
                                actions.stop()
                                voice.cancel()
                                video.cancel()
                                session.beginEdit(edit)
                            },
                            onDelete = { ids, revoke ->
                                clearSelection()
                                session.queueDeletion(ids, revoke)
                            },
                            onStopPoll = { clearSelection(); stopPoll = it },
                            onSaveGif = { row ->
                                screenScope.launch {
                                    val label = if (session.saveGif(row.actionId)) R.string.gifs_added else R.string.gifs_add_error
                                    Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
                                }
                                clearSelection()
                            },
                            onQuote = { row ->
                                screenScope.launch {
                                    val source = session.quoteSource(row.messageIds)
                                    if (source != null) quoting = source
                                    else Toast.makeText(context, R.string.message_reply_unavailable, Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    }
                    if (!selection.active && composer.ready) {
                        if (startBot != null) {
                            BotStartButton(startBot, botActions)
                        } else if (canCompose || composer.edit != null) {
                            MessageComposer(
                                session, composer, voice, video, playback, actions, composerPosition, scheduledAvailable,
                                files, recordGesture, lifecycle == Lifecycle.State.RESUMED,
                                stickerPanelOpen, { stickerPanel = it }, {
                                    forcedPollQuiz = null
                                    pollComposer = true
                                }, shareDraft, botActions, showBotCommandButton, inCall
                            ) { scheduledOpen = true }
                        } else {
                            if (scheduledAvailable) ScheduledButton { scheduledOpen = true }
                            composer.premiumOnlyPartner?.let { PremiumOnlyNotice(it) }
                            if (thread == null) ChannelMuteBar(profile)
                        }
                    }
                }
            }
        ) { insets ->
            Column(Modifier.fillMaxSize().padding(insets).then(
                if (overlay) Modifier.clearAndSetSemantics {} else Modifier
            )) {
                PinnedMessageBar(session) { allPinned = true }
                val error = feed.error
                if (error != null && feed.rows.isNotEmpty()) MessageError(error, { session.retry() }, { session.dismissError() })
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    when {
                        feed.loading -> CircularProgressIndicator(Modifier.size(28.dp))
                        feed.rows.isEmpty() && startBot != null && botInfo.empty -> {
                            if (startBot.description.isNotBlank()) Text(
                                startBot.description, Modifier.padding(24.dp), textAlign = TextAlign.Center
                            )
                        }
                        feed.rows.isNotEmpty() || error == null -> CompositionLocalProvider(
                            LocalMediaTimestamp provides openTimestamp, LocalBotActions provides botActions,
                            LocalUriHandler provides linkHandler
                        ) {
                            MessageList(
                                session, feed, files, playback, foreground, animateStickers, showStickerSet,
                                channelPullEnabled = swipeBackEnabled,
                                selection, toggleSelection, showWho, showMedia, onOpenMessage, chatLists, onNextChannel,
                                showPollVotes, showAddPollOption, showAlbumActions, spokenActions, onOpenThread,
                                replyToRow.takeIf { canCompose && composer.edit == null && !selection.active && !allPinned },
                                recordingVideo = videoRecording
                            )
                        }
                        else -> MessageError(error, { session.retry() }, { session.dismissError() })
                    }
                    Box(Modifier.align(Alignment.TopCenter)) {
                        MiniPlayer(playback, videoNotes = true, onOpenMessage = openPlaybackMessage)
                    }
                }
            }
        }
        BackHandler(
            enabled = recordingOpen && !overlay && !modalOpen && !selection.active && !stickerPanelOpen,
            onBack = backFromChat
        )
        NoteRecordGestureOverlay(recordGesture)
        if (scheduledOpen) ScheduledMessagesSheet(session) {
            scheduledOpen = false
        }
        if (exportOpen) ChatExportDialog(onDismiss = { exportOpen = false }) { options, progress ->
            session.exportChat(feed.title, options, progress)
        }
        if (allPinned) PinnedMessageList(session) { allPinned = false }
        media?.let { tap ->
            key(tap) {
                CompositionLocalProvider(LocalMediaTimestamp provides openTimestamp) {
                    ChatMediaViewer(tap, session, files, playback) { media = null }
                }
            }
        }
        forward?.let { request ->
            MessageForwardPicker(
                request, session, profiles, files,
                onBack = { forward = null },
                onComplete = { forward = null; selection.clear() }
            )
        }
    } }

    albumActions?.let { row ->
        AlbumActionsSheet(
            savingMedia = mediaSave.busy,
            onSave = {
                albumActions = null
                val current = feed.rows.firstOrNull { it.id == row.id } ?: row
                mediaSave.start(screenScope, context, session, files, snackbar, listOf(current))
            },
            onSelect = { albumActions = null; toggleSelection(row) },
            onDismiss = { albumActions = null }
        )
    }
    stickerSetRow?.let { row ->
        val setId = row.body.sticker?.setId ?: 0L
        if (setId != 0L) StickerSetSheet(session.stickers, files, setId, onDismiss = { stickerSetRow = null }) {
            stickerSetRow = null
            toggleSelection(row)
        }
    }
    deletePrompt?.let { (row, options) ->
        AlertDialog(
            onDismissRequest = { deletePrompt = null },
            title = { Text(stringResource(R.string.message_delete)) },
            text = {
                Column {
                    if (options.forSelf) {
                        val label = if (options.plainLabel) R.string.message_delete else R.string.message_delete_self
                        SelectionAction(label, destructive = true) {
                            session.queueDeletion(row.messageIds, false)
                            deletePrompt = null
                        }
                    }
                    if (options.forEveryone) {
                        val label = if (options.plainLabel) R.string.message_delete else R.string.message_delete_all
                        SelectionAction(label, destructive = true) {
                            session.queueDeletion(row.messageIds, true)
                            deletePrompt = null
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { deletePrompt = null }) { Text(stringResource(R.string.message_actions_cancel)) }
            }
        )
    }
    val starsOffer by session.starsOffer.collectAsStateWithLifecycle()
    starsOffer?.let { offer -> StarsOfferDialog(offer) { accept, remember -> session.answerStars(offer, accept, remember) } }
    buying?.let { id -> key(id) { BuyMediaDialog({ session.mediaPurchase(id) }, session::pay) { buying = null } } }
    quoting?.let { source ->
        QuotePicker(source, onDismiss = { quoting = null }) { quote ->
            quoting = null
            clearSelection()
            session.replyWithQuote(source.messageId, quote)
        }
    }
    who?.let { MessageReactorsSheet(it, session, files) { who = null } }
    pinPrompt?.let { PinMessageDialog(it, session) { pinPrompt = null } }
    BotDialogs(botActions)
    if (pollComposer) PollComposerSheet(session, composer, forcedQuiz = forcedPollQuiz) { pollComposer = false }
    stopPoll?.let { id ->
        AlertDialog(
            onDismissRequest = { stopPoll = null },
            title = { Text(stringResource(R.string.poll_stop)) },
            text = { Text(stringResource(R.string.poll_stop_confirm)) },
            confirmButton = {
                TextButton(onClick = { session.stopPoll(id); stopPoll = null }) {
                    Text(stringResource(R.string.poll_stop))
                }
            },
            dismissButton = {
                TextButton(onClick = { stopPoll = null }) { Text(stringResource(R.string.message_actions_cancel)) }
            }
        )
    }
    addPollOption?.let { AddPollOptionDialog(it, session) { addPollOption = null } }
    pollVotes?.let { target ->
        val poll = feed.rows.firstOrNull { it.actionId == target.messageId }?.body?.poll
        if (poll == null) {
            LaunchedEffect(target) { pollVotes = null }
        } else PollVotesSheet(target, poll, session, files, onProfile = { voter ->
            screenScope.launch {
                val id = if (voter.key.user) profiles.mentionChat(MessageMention.UserId(voter.key.id)) else voter.key.id
                if (id != null && pollVotes == target) {
                    pollVotes = null
                    openProfile(ProfileDestination(profiles.session(id), voter.person.name, searchTag, true) { chat ->
                        onOpenMessage(MessageRef(chat, 0L))
                    })
                }
            }
        }, onDismiss = { pollVotes = null })
    }
}

private data class Viewport(
    val keys: List<Long>,
    val prefetchKeys: List<Long>,
    val atLatest: Boolean,
    val nearOlder: Boolean,
    val nearNewer: Boolean,
    val newestId: Long?,
    val oldestId: Long?
)

internal fun channelPrefetchRange(rowCount: Int, first: Int, last: Int): IntRange {
    if (rowCount == 0 || first !in 0 until rowCount || last < first) return IntRange.EMPTY
    val margin = 2
    val end = last.coerceAtMost(rowCount - 1)
    return (first - margin).coerceAtLeast(0)..end + minOf(margin, rowCount - 1 - end)
}

@Composable
private fun MessageList(
    session: MessageSession,
    feed: MessageFeedState,
    files: FileRepository,
    playback: MediaPlaybackController,
    foreground: Boolean,
    animateStickers: Boolean,
    onStickerSet: (MessageRow) -> Unit,
    channelPullEnabled: Boolean,
    selection: MessageSelection,
    onSelect: (MessageRow) -> Unit,
    onWho: (ReactionChip) -> Unit,
    onMedia: (MediaTap) -> Unit,
    onOpenMessage: (MessageRef) -> Unit,
    chatLists: StateFlow<ChatListState>,
    onNextChannel: (ChatRow) -> Unit,
    onPollVotes: (PollVotesTarget) -> Unit,
    onAddPollOption: (Long) -> Unit,
    onAlbumActions: (MessageRow) -> Unit,
    spokenActions: SpokenMessageActions?,
    onOpenThread: (Long, String) -> Unit,
    swipeReply: ((MessageRow) -> Unit)?,
    recordingVideo: Boolean
) {
    val reduceMotion = LocalReduceMotion.current
    val motionReduced by rememberUpdatedState(reduceMotion)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = feed.scrollTarget?.index ?: 0)
    val atEntranceDestination = remember(list) {
        { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 }
    }
    val latestFeed by rememberUpdatedState(feed)
    val openThread by rememberUpdatedState(onOpenThread)
    val openThreadMessage: (Long) -> Unit = remember(session) { { id -> openThread(id, latestFeed.title) } }
    var appliedScroll by remember(session) { mutableIntStateOf(-1) }
    val endThreshold = with(LocalDensity.current) { 24.dp.roundToPx() }
    val atLatest by remember(list, endThreshold) {
        derivedStateOf {
            list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset <= endThreshold
        }
    }
    LaunchedEffect(session, recordingVideo) {
        if (recordingVideo && (!atLatest || latestFeed.hasNewer)) session.latest()
    }

    val offerChannelPull = feed.channel && foreground && channelPullEnabled && !feed.hasNewer &&
        !selection.active
    val canPull by rememberUpdatedState(offerChannelPull)
    val openChannel by rememberUpdatedState(onNextChannel)
    val pullThreshold = with(LocalDensity.current) { 192.dp.toPx() }
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    val pullScope = rememberCoroutineScope()
    val channelPull = remember(session, list, pullThreshold, pullScope, chatLists) {
        NextChannelPull(
            pullThreshold, pullScope, chatLists, session.chatId,
            canPull = { canPull },
            atEnd = { !list.canScrollBackward },
            reduceMotion = { motionReduced },
            tick = { haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) },
            open = { openChannel(it) },
            log = { Log.d("NextChannel", it) }
        )
    }
    LaunchedEffect(offerChannelPull) {
        if (!offerChannelPull) channelPull.cancel()
    }

    val highlight = remember(session) { Animatable(0f) }
    var highlightRequest by remember(session) { mutableStateOf<ScrollTarget?>(null) }
    var highlightedMessage by remember(session) { mutableStateOf<Long?>(null) }
    val flashColor = MaterialTheme.colorScheme.primary
    val target = feed.scrollTarget
    LaunchedEffect(session, target?.request) {
        if (target == null) return@LaunchedEffect
        channelPull.cancel()
        val index = latestFeed.scrollTarget?.takeIf { it.request == target.request }?.index
            ?: return@LaunchedEffect
        val key = latestFeed.rows.getOrNull(index)?.id
        if (key != null) {
            list.scrollToItem(index)
            if (target.center) {
                val layout = list.layoutInfo
                val item = layout.visibleItemsInfo.firstOrNull { it.key == key }
                if (item != null) {
                    val first = layout.visibleItemsInfo.first()
                    val last = layout.visibleItemsInfo.last()
                    list.scrollBy(messageCenterScrollDelta(
                        item.offset, item.size, layout.viewportStartOffset, layout.viewportEndOffset,
                        firstOffset = first.offset.takeIf { first.index == 0 },
                        lastEnd = (last.offset + last.size).takeIf { last.index == layout.totalItemsCount - 1 },
                        beforePadding = layout.beforeContentPadding,
                        afterPadding = layout.afterContentPadding
                    ))
                }
            }
        }
        appliedScroll = target.request
        if (target.highlightId != null) {
            highlightRequest = target
            session.finishJump(target.request)
        }
    }
    LaunchedEffect(highlightRequest, reduceMotion) {
        val id = highlightRequest?.highlightId ?: return@LaunchedEffect
        highlight.snapTo(1f)
        highlightedMessage = id
        // A marked quote takes longer to find and read than a flashing row.
        delay(if (highlightRequest?.quote == null) 1500 else 3000)
        if (!reduceMotion) highlight.animateTo(0f, tween(1500))
        highlightedMessage = null
        highlightRequest = null
    }

    LaunchedEffect(session, list, foreground, endThreshold) {
        if (!foreground) return@LaunchedEffect
        var firstViewport = true
        try {
            snapshotFlow {
                val state = latestFeed
                val layout = list.layoutInfo
                val pendingScroll = state.scrollTarget?.let { appliedScroll != it.request } == true
                if (pendingScroll || layout.visibleItemsInfo.isEmpty()) {
                    return@snapshotFlow null
                }
                val first = layout.visibleItemsInfo.minOf { it.index }
                val last = layout.visibleItemsInfo.maxOf { it.index }
                val keys = layout.visibleItemsInfo.mapNotNull { it.key as? Long }
                Viewport(
                    keys = keys,
                    prefetchKeys = if (state.channel) {
                        val range = channelPrefetchRange(state.rows.size, first, last)
                        if (!range.isEmpty() && state.rows[first].id in keys) range.map { state.rows[it].id } else keys
                    } else keys,
                    atLatest = atLatest && !state.hasNewer,
                    nearOlder = state.hasOlder && layout.totalItemsCount - 1 - last <= pagingThreshold,
                    nearNewer = state.hasNewer && first <= pagingThreshold,
                    newestId = state.rows.firstOrNull()?.id,
                    oldestId = state.rows.lastOrNull()?.id
                )
            }.collectLatest { viewport ->
                if (viewport == null) {
                    session.visible(emptyList())
                    return@collectLatest
                }
                session.setAtLatest(viewport.atLatest)
                if (viewport.nearNewer || viewport.nearOlder) session.page(viewport.nearOlder, viewport.nearNewer)
                delay(40)
                session.visible(viewport.keys)
                if (firstViewport) {
                    withFrameNanos { }
                    firstViewport = false
                }
                session.prefetchMedia(viewport.prefetchKeys)
            }
        } finally {
            session.visible(emptyList())
        }
    }

    val playbackQueue = remember(session) { { session.feed.value.playbackQueue } }
    var historyIds by remember(session) { mutableStateOf<List<Long>?>(null) }
    val showHistory: (List<Long>) -> Unit = remember(session) { { historyIds = it } }
    val channelAd by session.ad.collectAsStateWithLifecycle()
    val adReport by session.adReport.collectAsStateWithLifecycle()
    adReport?.let { AdReportDialog(it, session) }
    val shownAd = channelAd.takeIf { feed.channel && !feed.hasNewer && session.threadTopic == null }
    historyIds?.let {
        EditHistorySheet(session, it, files, playback, { historyIds = null }, onMedia)
    }

    val stickerViewport = remember(list) { StickerViewport() }
    val stickerPlayback = animateStickers && historyIds == null
    val feedPlayback = remember(stickerViewport, stickerPlayback) { FeedPlayback(stickerViewport, stickerPlayback) }

    val openReply by rememberUpdatedState(onOpenMessage)
    val jump: (MessageRef) -> Unit = remember(session) {
        { ref -> if (ref.chatId == session.chatId) session.jump(ref.id, ref.quote) else openReply(ref) }
    }
    val quoteMark = highlightRequest?.let { request ->
        request.quote?.let { quote -> highlightedMessage?.let { QuoteHighlight(it, quote) } }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().then(
            if (feed.channel) Modifier.clipToBounds() else Modifier
        ).then(
            if (offerChannelPull) Modifier.trackChannelPull(channelPull).nestedScroll(channelPull) else Modifier
        )
    ) {
        val availableWidth = maxWidth - 20.dp
        val viewportHeight = constraints.maxHeight.toFloat()
        val pulledFeed = if (feed.channel) Modifier.graphicsLayer {
            translationY = -channelPull.revealOffset.coerceAtMost(viewportHeight)
            clip = true
        } else Modifier
        if (feed.rows.isEmpty()) {
            Text(
                stringResource(R.string.message_empty), Modifier.align(Alignment.Center).then(pulledFeed),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        ReadingScale { CompositionLocalProvider(LocalQuoteHighlight provides quoteMark, LocalFeedPlayback provides feedPlayback) {
            LazyColumn(
                state = list,
                reverseLayout = true,
                verticalArrangement = if (session.threadTopic == null) Arrangement.Bottom else Arrangement.Top,
                modifier = Modifier.fillMaxSize().testTag("message_feed").then(pulledFeed).layoutBounds(stickerViewport.bounds),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                items(feed.rows, key = { it.id }, contentType = { it.kind }) { row ->
                    val content = @Composable {
                        MessageItemRow(
                            row, files, playback, playbackQueue, availableWidth, session, selection, onSelect, onWho,
                            onJump = jump, onPollVotes = onPollVotes, onAddPollOption = onAddPollOption,
                            onHistory = showHistory, onMedia = onMedia,
                            animateEntrance = foreground && !reduceMotion, playSticker = stickerPlayback,
                            stickerViewport = stickerViewport, onStickerSet = onStickerSet,
                            onAlbumActions = onAlbumActions,
                            spokenActions = spokenActions,
                            incomingRead = spokenActions != null && row.messageIds.first() <= feed.lastReadInbox,
                            atEntranceDestination = atEntranceDestination,
                            onOpenThread = openThreadMessage,
                            modifier = Modifier.swipeToReply(row, swipeReply).drawBehind {
                                if (highlightedMessage in row.messageIds) {
                                    drawRect(flashColor.copy(alpha = 0.25f * highlight.value))
                                }
                            }.padding(horizontal = 10.dp)
                        )
                    }
                    // In channels the newest post always sits in this column, so the ad's arrival
                    // does not recreate it.
                    if (feed.channel && session.threadTopic == null && row.id == feed.rows.first().id) Column {
                        content()
                        shownAd?.let {
                            ChannelAdCard(
                                it, session, files, availableWidth, foreground, Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    } else content()
                }
            }
        } }
        NextChannelHint(
            channelPull, files,
            Modifier.align(Alignment.BottomCenter).graphicsLayer {
                // The footer starts just beyond the viewport and follows the translated feed's bottom edge.
                translationY = size.height - channelPull.revealOffset.coerceAtMost(viewportHeight)
            }.padding(horizontal = 10.dp, vertical = 6.dp)
        )
        Column(
            Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (feed.unreadReactions > 0) {
                JumpToUnreadReaction(
                    feed.unreadReactions,
                    onClick = { session.jumpToUnreadReaction() },
                    onMarkRead = { session.markReactionsRead() }
                )
            }
            if (feed.unreadMentions > 0) {
                JumpToUnreadMention(
                    feed.unreadMentions,
                    onClick = { session.jumpToUnreadMention() },
                    onMarkRead = { session.markMentionsRead() }
                )
            }
            if (feed.hasNewer || !atLatest) {
                JumpToLatest(feed.unread, onClick = { session.latest() }, modifier = Modifier)
            }
        }
    }
}

internal fun messageCenterScrollDelta(
    offset: Int,
    size: Int,
    viewportStart: Int,
    viewportEnd: Int,
    firstOffset: Int? = null,
    lastEnd: Int? = null,
    beforePadding: Int = 0,
    afterPadding: Int = 0
): Float {
    val ideal = offset + size / 2f - (viewportStart + viewportEnd) / 2f
    val backward = firstOffset?.let { (it - viewportStart - beforePadding).coerceAtMost(0).toFloat() }
    val forward = lastEnd?.let { (it + afterPadding - viewportEnd).coerceAtLeast(0).toFloat() }
    return ideal.coerceIn(backward ?: Float.NEGATIVE_INFINITY, forward ?: Float.POSITIVE_INFINITY)
}

@Composable
private fun JumpToUnreadReaction(count: Int, onClick: () -> Unit, onMarkRead: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val semantic = LocalSemanticColours.current
    JumpToUnread(
        count, pluralStringResource(R.plurals.unread_reactions_jump, count, count),
        stringResource(R.string.unread_reactions_mark_read), colors.errorContainer, semantic.reaction, semantic.onReaction,
        onClick, onMarkRead
    ) { Icon(painterResource(R.drawable.ic_unread_reaction), it, tint = colors.onErrorContainer) }
}

@Composable
private fun JumpToUnreadMention(count: Int, onClick: () -> Unit, onMarkRead: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    JumpToUnread(
        count, pluralStringResource(R.plurals.unread_mentions_jump, count, count),
        stringResource(R.string.unread_mentions_mark_read), colors.primaryContainer, colors.primary, colors.onPrimary,
        onClick, onMarkRead
    ) { description ->
        Text(
            stringResource(R.string.mention_badge), Modifier.clearAndSetSemantics { contentDescription = description },
            color = colors.onPrimaryContainer, style = MaterialTheme.typography.titleLarge
        )
    }
}

@Composable
private fun JumpToUnread(
    count: Int, description: String, markReadLabel: String, container: Color, badge: Color, onBadge: Color,
    onClick: () -> Unit, onMarkRead: () -> Unit, symbol: @Composable (String) -> Unit
) {
    Box(contentAlignment = Alignment.TopCenter) {
        Box(
            Modifier.padding(top = 8.dp).size(48.dp).clip(CircleShape)
                .background(container)
                .combinedClickable(
                    role = Role.Button,
                    onClick = onClick,
                    onLongClick = onMarkRead,
                    onLongClickLabel = markReadLabel
                ),
            contentAlignment = Alignment.Center
        ) {
            symbol(description)
        }
        Text(
            stringResource(R.string.message_count, count.grouped()),
            modifier = Modifier.clearAndSetSemantics {}
                .background(badge, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
            color = onBadge, style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
private fun JumpToLatest(unread: UnreadBadge?, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val description = unread?.jumpDescription ?: stringResource(R.string.message_jump_latest)
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        FilledIconButton(onClick = onClick, modifier = Modifier.padding(top = 8.dp)) {
            Icon(painterResource(R.drawable.ic_down), description)
        }
        if (unread != null) {
            Text(
                unread.count,
                modifier = Modifier.clearAndSetSemantics {}
                    .background(colors.tertiaryContainer, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
                color = colors.onTertiaryContainer, style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

@Composable
private fun MessageError(error: Int, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            stringResource(error), Modifier.weight(1f, fill = false),
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium
        )
        if (error == R.string.message_loading_error) {
            TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
        } else {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
        }
    }
}

@Composable
private fun MessageComposer(
    session: MessageSession, state: ComposerState, voice: VoiceRecorder, video: VideoNoteRecorder,
    playback: MediaPlaybackController, actions: OutgoingChatActions, position: ComposerPosition, hasScheduled: Boolean,
    files: FileRepository, recordGesture: NoteRecordGesture, resumed: Boolean,
    stickerPanelOpen: Boolean, setStickerPanel: (Boolean) -> Unit,
    openPoll: () -> Unit, shareDraft: ShareDraft?, botActions: BotActions,
    showBotCommandButton: Boolean, inCall: Boolean, openScheduled: () -> Unit
) {
    DisposableEffect(actions) { onDispose { actions.stop() } }
    var input by rememberSaveable(session, shareDraft, stateSaver = TextFieldValue.Saver) {
        val initial = shareDraft?.text.orEmpty().ifBlank { session.draftText }
        mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
    }
    val text = input.text
    var multiline by remember(session) { mutableStateOf(false) }
    val inputPause = rememberInputPlaybackPause(session.chatId, playback)
    var pickedAttachments by remember(session) { mutableStateOf<StagedAttachments?>(null) }
    var captureError by remember(session) { mutableStateOf<Int?>(null) }
    val capture = rememberAttachmentCamera(session.slot, onError = { captureError = it }) {
        captureError = null
        pickedAttachments = it
    }
    DisposableEffect(session, pickedAttachments?.sources) {
        val held = pickedAttachments
        // While sending, the session still needs the files and removes them itself.
        onDispose { if (!session.composer.value.sending) held?.deleteCaptures() }
    }
    var includeShared by rememberSaveable { mutableStateOf(true) }
    var sharedAsMedia by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val shared = remember(shareDraft) { shareDraft?.attachments() }?.takeIf { includeShared }
    val attachments = pickedAttachments ?: shared?.let {
        it.copy(asMedia = sharedAsMedia ?: (it.fromMediaPicker && (it.canSendAsMedia(state) || !state.documentsAllowed)))
    }
    var submitted by remember(session) { mutableStateOf<String?>(null) }
    val context = LocalContext.current.applicationContext
    val preferences by produceState<NoteRecordingPreferences?>(null, context) {
        value = NoteRecordingPreferences.load(context)
    }
    val videoMode = video.state != null || (
        voice.state == null && state.videoNoteAllowed && (preferences?.preferVideo == true || !state.voiceAllowed)
    )
    val recorder = if (videoMode) video else voice
    val recording = recorder.state
    val warmVoice = resumed && preferences != null && !videoMode && recording == null &&
        state.voiceAllowed && state.edit == null
    DisposableEffect(voice, warmVoice) {
        if (warmVoice) voice.warmUp()
        onDispose { if (warmVoice) voice.clearWarmUp() }
    }
    val gifTab = rememberSaveable(session) { mutableStateOf(false) }
    var searchGifs by remember(session) { mutableStateOf(false) }
    val stickerButton = state.stickersAllowed && recording == null && text.isEmpty() && attachments == null
    LaunchedEffect(stickerButton) {
        if (!stickerButton) setStickerPanel(false)
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val focusRequester = remember(session) { FocusRequester() }
    val replyKeyboard by session.bots.keyboard.collectAsStateWithLifecycle()
    val commandGroups by session.bots.info.collectAsStateWithLifecycle()
    val botKeyboard = replyKeyboard.keyboard
    val showBotKeyboard = replyKeyboard.open && !stickerPanelOpen && state.edit == null && recording == null
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val navigationBars = WindowInsets.navigationBars
    val imeHidden by remember(ime, density) { derivedStateOf { ime.getBottom(density) == 0 } }
    var lastImeHeight by remember { mutableStateOf(0) }
    LaunchedEffect(ime, navigationBars, density) {
        snapshotFlow {
            ime.getBottom(density) - navigationBars.getBottom(density)
        }.collectLatest { height ->
            if (height > 0) {
                kotlinx.coroutines.delay(100)
                lastImeHeight = height
            }
        }
    }
    var commandMenu by remember(session) { mutableStateOf(false) }
    var dismissSuggestions by remember(session) { mutableStateOf(false) }
    val suggest = text.startsWith('/') && text.none(Char::isWhitespace) && !dismissSuggestions
    val matches = remember(commandGroups.commands, text, commandMenu, suggest) {
        when {
            commandMenu -> commandGroups.commands
            suggest -> filterBotCommands(commandGroups.commands, text)
            else -> emptyList()
        }
    }
    val showCommands = matches.isNotEmpty() && state.allowed && state.edit == null && recording == null
    BackHandler(enabled = showCommands || showBotKeyboard) {
        if (showCommands) {
            commandMenu = false
            dismissSuggestions = true
        } else if (botKeyboard != null) session.setBotKeyboardOpen(botKeyboard.messageId, false)
    }
    LaunchedEffect(replyKeyboard.open, botKeyboard?.messageId) {
        if (replyKeyboard.open) {
            setStickerPanel(false)
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    fun insertBotDraft(value: String) {
        commandMenu = false
        dismissSuggestions = true
        input = TextFieldValue(value, TextRange(value.length))
        session.type(value, null)
        actions.edit(value)
        botKeyboard?.let { session.setBotKeyboardOpen(it.messageId, false) }
        focusRequester.requestFocus()
        keyboard?.show()
    }
    val inlineDraft = botActions.inlineDraft
    LaunchedEffect(inlineDraft, state.allowed, state.edit, recording == null) {
        if (inlineDraft != null && state.allowed && state.edit == null && recording == null) {
            insertBotDraft(inlineDraft)
            botActions.inlineDraftUsed()
        }
    }
    val centerControls = recording == null && (text.isEmpty() || !multiline)
    val topPadding = if (centerControls) 4.dp else 0.dp
    val controlPadding = Modifier.padding(top = topPadding, bottom = 4.dp)
    LaunchedEffect(state.accepted) {
        if (submitted != null) {
            if (text == submitted) input = TextFieldValue()
            pickedAttachments = null
            includeShared = false
        }
        submitted = null
    }
    state.edit?.let { edit ->
        EditMessageComposer(session, state, edit, files)
        return
    }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().background(colors.surface)
            .navigationBarsPadding().imePadding()
    ) {
        AccessibleDivider(color = colors.outlineVariant)
        if (showCommands) BotCommandList(
            matches, commandGroups.commands.size > 1, session.bots.chatType == BotChatType.Group,
            send = {
                commandMenu = false
                dismissSuggestions = true
                if (suggest) {
                    input = TextFieldValue()
                    session.type("", null)
                    actions.stop()
                }
                botActions.command(it)
            },
            insert = ::insertBotDraft
        )
        if (state.allowed && recording == null) MentionSuggestions(input, session, files) {
            input = it.input
            session.type(it.input.text, null, it.entity)
            actions.edit(it.input.text)
        }
        state.reply?.let { ComposerReplyBar(it, session) }
        if (state.stickersAllowed && recording == null && attachments == null && !showCommands && !showBotKeyboard) {
            StickerSuggestions(text, session.chatId, session.stickers, files, !state.sending, state.whenOnline) { sticker, mode ->
                actions.stop()
                submitted = text
                session.sendSticker(sticker, mode, text)
            }
        }
        captureError?.let {
            Text(stringResource(it), Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error)
        }
        attachments?.let { selection ->
            StagedAttachmentsRow(selection, state, onModeChange = {
                if (pickedAttachments == null) sharedAsMedia = it
                else pickedAttachments = selection.copy(asMedia = it)
            }) {
                if (pickedAttachments == null) includeShared = false else pickedAttachments = null
            }
        }
        if (state.preparingNotes > 0) Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            Text(
                stringResource(R.string.video_note_preparing), color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
        }
        state.sendError?.let {
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = colors.error)
        }
        val microphoneUnavailable = if (videoMode) video.microphoneUnavailable else voice.microphoneUnavailable
        if ((recorder.failed || microphoneUnavailable) && (!recordGesture.tracking || recordGesture.visible)) {
            Text(
                stringResource(when {
                    microphoneUnavailable -> R.string.voice_microphone_unavailable
                    videoMode -> R.string.video_record_error
                    else -> R.string.voice_record_error
                }),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = colors.error
            )
        }
        Box {
            Row(
                Modifier.fillMaxWidth()
                    .onGloballyPositioned { position.coordinates = it }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = if (centerControls) Alignment.CenterVertically else Alignment.Bottom
            ) {
                if (recording != null) {
                    if (!recording.cancelled) RecordingContent(
                        recording, recorder::cancel, Modifier.weight(1f),
                        onPause = when {
                            inCall || videoMode && video.reviewing -> null
                            videoMode -> video::togglePause
                            else -> voice::togglePause
                        },
                        pauseEnabled = !videoMode || video.canPause,
                        onFlip = if (videoMode && video.canFlip) video::flip else null,
                        microphone = when {
                            inCall || videoMode && video.reviewing -> null
                            videoMode -> video.selectedMicrophone
                            else -> voice.selectedMicrophone
                        },
                        onMicrophone = if (videoMode) video::selectMicrophone else voice::selectMicrophone
                    )
                    else Spacer(Modifier.weight(1f).height(56.dp))
                } else {
                    if ((state.attachmentsAllowed || state.pollsAllowed) && attachments == null) {
                        Box(controlPadding) {
                            AttachmentMenu(
                                state,
                                onPoll = { keyboard?.hide(); focus.clearFocus(); openPoll() },
                                onCapture = {
                                    captureError = null
                                    capture(it)
                                }
                            ) {
                                pickedAttachments = it
                            }
                        }
                    }
                    if (hasScheduled) Box(controlPadding) { ScheduledButton(openScheduled) }
                    val menuBot = commandGroups.privateBot?.takeIf { it.menu != null }
                    if (menuBot != null && state.edit == null && text.isEmpty()) {
                        val label = stringResource(R.string.web_app_menu_button, menuBot.menu?.text.orEmpty())
                        IconButton(onClick = { botActions.openMenu(menuBot) }, modifier = controlPadding) {
                            Icon(painterResource(R.drawable.ic_bot_grid), label)
                        }
                    }
                    if (showBotCommandButton && state.allowed && commandGroups.commands.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                if (showCommands) {
                                    commandMenu = false
                                    dismissSuggestions = true
                                } else commandMenu = true
                            },
                            modifier = controlPadding.semantics {
                                contentDescription = context.getString(R.string.bot_commands)
                            }
                        ) {
                            Text(stringResource(R.string.bot_command_menu_symbol), style = MaterialTheme.typography.titleLarge)
                        }
                    }
                    val enabled = state.allowed || text.isNotEmpty()
                    val style = MaterialTheme.typography.bodyLarge
                    BasicTextField(
                        value = input,
                        onValueChange = { value ->
                            input = value
                            if (value.text != text) {
                                val start = if (text.isEmpty() && value.text.isNotEmpty()) playback.timecodeSnapshot() else null
                                commandMenu = false
                                dismissSuggestions = false
                                session.type(value.text, start)
                                if (state.allowed) actions.edit(value.text)
                            }
                        },
                        enabled = enabled,
                        interactionSource = inputPause.interactions,
                        modifier = Modifier.weight(1f).focusRequester(focusRequester).onFocusChanged {
                            if (it.isFocused) {
                                if (stickerPanelOpen) setStickerPanel(false)
                                if (replyKeyboard.open && botKeyboard != null) session.setBotKeyboardOpen(botKeyboard.messageId, false)
                            }
                            inputPause.focusChanged(it.isFocused)
                        },
                        textStyle = style.copy(color = colors.onSurface),
                        cursorBrush = SolidColor(colors.primary),
                        maxLines = 6,
                        onTextLayout = { multiline = it.lineCount > 1 },
                        decorationBox = { input ->
                            Box(
                                Modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp)
                                    .padding(horizontal = 16.dp, vertical = 16.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                // The input keeps its single-line height even while the placeholder is visible.
                                input()
                                if (text.isEmpty()) {
                                    Text(
                                        (state.replyPlaceholder ?: botKeyboard?.placeholder?.takeIf(String::isNotBlank))
                                            ?.takeIf { state.allowed && state.messagePrice == 0L }
                                            ?: if (state.allowed && state.messagePrice > 0L) {
                                                stringResource(R.string.stars_message_hint, starsText(state.messagePrice))
                                            } else stringResource(when {
                                                state.allowed -> R.string.message_compose
                                                videoMode -> R.string.video_note
                                                else -> R.string.voice_note
                                            }),
                                        Modifier.matchParentSize().wrapContentHeight(Alignment.CenterVertically),
                                        color = colors.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f),
                                        style = style, maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    )
                }
                if (state.allowed && recording == null && botKeyboard != null && replyKeyboard.toggleVisible) {
                    IconButton(onClick = {
                        if (showBotKeyboard) {
                            session.setBotKeyboardOpen(botKeyboard.messageId, false)
                            focusRequester.requestFocus()
                            keyboard?.show()
                        } else {
                            setStickerPanel(false)
                            session.setBotKeyboardOpen(botKeyboard.messageId, true)
                        }
                    }, modifier = controlPadding) {
                        Icon(
                            painterResource(if (showBotKeyboard) R.drawable.ic_bot_keyboard else R.drawable.ic_bot_grid),
                            stringResource(if (showBotKeyboard) R.string.bot_show_ime else R.string.bot_show_keyboard)
                        )
                    }
                }
                if (stickerButton && !showBotKeyboard) {
                    IconButton(
                        onClick = {
                            if (!stickerPanelOpen) {
                                focus.clearFocus()
                                keyboard?.hide()
                            }
                            setStickerPanel(!stickerPanelOpen)
                        },
                        modifier = controlPadding
                    ) {
                        Icon(
                            painterResource(if (stickerPanelOpen) R.drawable.ic_close else R.drawable.ic_stickers),
                            stringResource(if (stickerPanelOpen) R.string.stickers_close else R.string.stickers_open)
                        )
                    }
                }
                val showRegularSend = text.isNotBlank() || attachments != null
                if (recording == null && (showRegularSend || state.canSendEmptyReply)) {
                    val enabled = !state.sending && (attachments?.canSend(state) ?: state.allowed)
                    val attached by session.timecode.collectAsStateWithLifecycle()
                    val send: (SendMode, TimecodeReply?, Boolean) -> Unit = { mode, shownTimecode, standalone ->
                        actions.stop()
                        submitted = text
                        val selection = attachments
                        if (selection == null) session.send(text, mode, position.bounds(), shownTimecode, standalone)
                        else session.sendAttachments(selection, text, mode, shownTimecode, standalone)
                    }
                    attached?.let { target ->
                        SendOptionsTarget(enabled, state.whenOnline, controlPadding, { send(it, target, false) }) {
                            TimecodeSendPill(target.seconds, enabled, it)
                        }
                        SendOptionsTarget(enabled, state.whenOnline, controlPadding, { send(it, null, false) }) {
                            Box(it.size(48.dp), contentAlignment = Alignment.Center) {
                                Icon(painterResource(R.drawable.ic_reply), stringResource(R.string.send_reply_plain),
                                    tint = if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.38f))
                            }
                        }
                    }
                    SendOptionsButton(
                        enabled = enabled && (attached == null || showRegularSend),
                        whenOnline = state.whenOnline,
                        modifier = controlPadding
                    ) { mode -> send(mode, null, attached != null) }
                }
                if (recording == null && !showRegularSend && !state.voiceAllowed && !state.videoNoteAllowed &&
                    state.notesRefusedBy != null
                ) {
                    RefusedNoteButton(state.notesRefusedBy, Modifier.padding(top = topPadding))
                }
                if ((recording != null || !showRegularSend) &&
                    (state.voiceAllowed || state.videoNoteAllowed || recording != null)
                ) {
                    Box(Modifier.padding(top = topPadding)) {
                        NoteRecordButton(
                            recorder, videoMode,
                            (if (videoMode) state.videoNoteAllowed else state.voiceAllowed) && !state.sending && !inCall,
                            recordGesture, preferences, state.whenOnline
                        ) {
                            if (state.voiceAllowed && state.videoNoteAllowed) preferences?.setVideoMode(!videoMode)
                        }
                    }
                }
            }
            RecordingChipExit(
                if (videoMode) video.cancelledChip else voice.cancelledChip,
                Modifier.align(Alignment.BottomStart).padding(start = 8.dp, end = 56.dp, bottom = 4.dp)
            ) {
                RecordingContent(it, {}, Modifier)
            }
        }
        if (showBotKeyboard && botKeyboard != null && imeHidden) {
            val height = if (lastImeHeight > 0) with(density) { lastImeHeight.toDp() } else 240.dp
            val panel = if (botKeyboard.resize) Modifier.heightIn(max = height) else Modifier.height(height)
            ReplyKeyboardPanel(botKeyboard, panel, botActions)
        }
        val sendGif: (GifItem, SendMode) -> Unit = { gif, mode ->
            actions.stop()
            session.sendGif(gif, mode)
        }
        if (stickerButton && searchGifs) GifSearchSheet(
            session.gifs, session.chatId, files, !state.sending, state.whenOnline, { searchGifs = false }
        ) { gif, mode ->
            searchGifs = false
            sendGif(gif, mode)
        }
        if (stickerButton && stickerPanelOpen && imeHidden) {
            AccessibleDivider(color = colors.outlineVariant)
            StickerPicker(
                session.stickers, files, !state.sending, state.whenOnline, session.gifs, session.chatId, gifTab,
                onSearchGifs = { searchGifs = true }, onSendGif = sendGif
            ) { sticker, mode ->
                actions.stop()
                session.sendSticker(sticker, mode)
            }
        }
    }
}

@Composable
private fun ComposerReplyBar(reply: ReplyPreview, session: MessageSession) {
    val timecode by session.timecode.collectAsStateWithLifecycle()
    val attached = timecode
    Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (attached == null) {
            ReplyHeader(reply, Modifier.weight(1f), quoteLines = 2)
        } else {
            val colors = MaterialTheme.colorScheme
            val kind = stringResource(when (attached.item.key.kind) {
                PlaybackKind.Voice -> R.string.timecode_reply_voice
                PlaybackKind.VideoNote -> R.string.timecode_reply_video_note
                PlaybackKind.Audio -> R.string.timecode_reply_audio
            })
            val sender = attached.item.sender
            val spoken = stringResource(
                R.string.timecode_reply_spoken, spokenMediaTime(attached.seconds), kind.lowercase(), sender
            )
            Row(
                Modifier.weight(1f).padding(vertical = 2.dp).clearAndSetSemantics { contentDescription = spoken },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(painterResource(R.drawable.ic_clock), null, Modifier.size(20.dp), tint = colors.primary)
                Column(Modifier.padding(start = 7.dp, end = 5.dp)) {
                    Text(
                        stringResource(R.string.timecode_reply_title, formatTimecode(attached.seconds)),
                        style = MaterialTheme.typography.labelLarge, color = colors.primary
                    )
                    Text(
                        stringResource(R.string.timecode_reply_detail, kind, sender),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        IconButton(onClick = { session.cancelReply() }) {
            Icon(
                painterResource(R.drawable.ic_close),
                stringResource(R.string.message_reply_cancel)
            )
        }
    }
}

@Composable
private fun ScheduledButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(painterResource(R.drawable.ic_clock), stringResource(R.string.scheduled_messages))
    }
}

/** The mic, dimmed, for a partner who refuses voice and video messages: a tap says so instead of recording. */
@Composable
private fun RefusedNoteButton(name: String, modifier: Modifier) {
    val context = LocalContext.current
    val message = stringResource(R.string.notes_refused_by_user, name)
    IconButton(
        onClick = { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
        modifier = modifier.padding(bottom = 4.dp).size(48.dp).semantics { contentDescription = message }
    ) {
        Icon(
            painterResource(R.drawable.ic_mic), null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        )
    }
}

/** In place of the composer when only Premium users may start a chat with the partner. */
@Composable
private fun PremiumOnlyNotice(name: String) {
    Text(
        stringResource(R.string.chat_premium_only, name),
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding().padding(horizontal = 16.dp, vertical = 14.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center
    )
}

@Composable
private fun ChannelMuteBar(profile: ProfileSession) {
    val state by profile.state.collectAsStateWithLifecycle()
    if (state.chat?.isChannel != true) return
    val scopes by profile.repository.notificationScopes.collectAsStateWithLifecycle()
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        if (state.muteError) Text(
            stringResource(R.string.profile_mute_error), color = MaterialTheme.colorScheme.error
        )
        ProfileMuteButton(profile, state.muted(scopes), state.muteBusy, Modifier.fillMaxWidth())
    }
}
