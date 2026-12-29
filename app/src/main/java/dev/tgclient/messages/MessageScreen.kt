package dev.tgclient.messages

import androidx.lifecycle.LifecycleOwner
import androidx.activity.compose.LocalActivity
import dev.tgclient.ui.rememberKeyboardDismissal
import dev.tgclient.stars.BuyMediaDialog
import dev.tgclient.stars.LocalBuyMedia
import dev.tgclient.stars.StarsOfferDialog
import dev.tgclient.calls.CallsFeature
import dev.tgclient.ui.rememberGuardedUriHandler
import dev.tgclient.settings.LocalSpokenFeedback
import dev.tgclient.settings.LocalReduceMotion
import androidx.compose.animation.EnterTransition
import android.content.ClipData
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import dev.tgclient.bots.BotActions
import dev.tgclient.bots.BotDialogs
import dev.tgclient.bots.BotStartButton
import dev.tgclient.bots.LocalBotActions
import dev.tgclient.profile.displayName
import dev.tgclient.R
import dev.tgclient.chats.ChatListState
import dev.tgclient.chats.ChatRow
import dev.tgclient.export.ChatExportDialog
import dev.tgclient.td.TdEnvironment
import dev.tgclient.webapps.LocalWebApps
import dev.tgclient.td.TdException
import dev.tgclient.files.FileRepository
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.MiniPlayer
import dev.tgclient.media.NoteRecordGesture
import dev.tgclient.media.NoteRecordGestureOverlay
import dev.tgclient.media.LocalCallAudioBusy
import dev.tgclient.media.VideoNoteCamera
import dev.tgclient.media.VideoNoteRecorder
import dev.tgclient.media.VideoRecordingPreview
import dev.tgclient.settings.SettingsPreferences
import dev.tgclient.sharing.ShareDraft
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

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
            session.outbox.sendVoice(recording, mode, composerPosition.bounds())
        }
    }
    val owner = LocalLifecycleOwner.current
    val video = remember(session, playback, context, owner, videoNoteCamera, settings) {
        VideoNoteRecorder(context, session.slot, owner, videoNoteCamera, settings, playback) { recording, mode, origin ->
            session.outbox.sendVideoNote(recording, mode, origin)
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
                playback.pauseForCall()
                voice.interrupt()
                video.interrupt()
            }
        }
    }
    val hideKeyboard = rememberKeyboardDismissal()
    val activity = LocalActivity.current as? LifecycleOwner
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        // Another screen opens while the app itself stays in front.
        if (activity?.lifecycle?.currentState == Lifecycle.State.RESUMED) hideKeyboard()
        session.deletions.flush()
        actions.stop()
        voice.interrupt()
        voice.clearWarmUp()
        video.interrupt()
    }
    val feed by session.feed.collectAsStateWithLifecycle()
    val composer by session.composer.collectAsStateWithLifecycle()
    val staging = rememberComposerStaging(session)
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
    var locationPicker by remember(session) { mutableStateOf(false) }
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
    val showMedia: (MediaTap) -> Unit = remember(session, hideKeyboard) { { hideKeyboard(); media = it } }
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
    var allMedia by remember(session) { mutableStateOf(false) }
    val openAllMedia = {
        session.sharedMedia.open()
        allMedia = true
    }
    var quoting by remember(session) { mutableStateOf<QuoteSource?>(null) }
    val showWho: (ReactionChip) -> Unit = remember(session) { { who = it } }
    val prepareForward: (List<Long>) -> Unit = { ids ->
        if (ids.isNotEmpty() && actionPreparation == null) {
            actionPreparation = screenScope.launch {
                try {
                    val request = session.forwarding.prepare(ids)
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
    BackHandler(enabled = allPinned || selection.active || selection.text.active || stickerPanelOpen) {
        when {
            selection.text.active && !allPinned -> selection.text.clear()
            allPinned -> allPinned = false
            selection.active -> clearSelection()
            else -> stickerPanel = false
        }
    }
    val snackbar = remember(session) { SnackbarHostState() }
    val mediaSave = remember(session) { SelectedMediaSave() }
    DisposableEffect(mediaSave) {
        onDispose { mediaSave.cancel() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { mediaSave.cancel() }
    val messageNotFound = stringResource(R.string.message_not_found)
    LaunchedEffect(session, snackbar, messageNotFound) {
        session.missingJumps.collectLatest {
            if (session.deletions.last.value == null) snackbar.showSnackbar(messageNotFound)
        }
    }
    val deletion by session.deletions.last.collectAsStateWithLifecycle()
    val deletedLabel = stringResource(R.string.message_deleted_snackbar)
    val undoLabel = stringResource(R.string.message_delete_undo)
    LaunchedEffect(session, snackbar, deletion, deletedLabel, undoLabel) {
        val pending = deletion ?: return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        if (snackbar.showSnackbar(deletedLabel, undoLabel, duration = SnackbarDuration.Indefinite) ==
            SnackbarResult.ActionPerformed
        ) session.deletions.undo(pending)
    }
    LaunchedEffect(session, swipeBackEnabled) {
        if (!swipeBackEnabled) {
            session.deletions.flush()
            mediaSave.cancel()
        }
    }
    var deletePrompt by remember(session) { mutableStateOf<Pair<MessageRow, MessageDeletionOptions>?>(null) }
    val replyToRow: (MessageRow) -> Unit = remember(session, screenScope, context) {
        { row ->
            screenScope.launch {
                try {
                    if (!row.actionable || session.messageActions(row.actionId).canReply) session.draft.reply(row.actionId)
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
                            val options = session.deletions.options(row.messageIds)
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
            { snackbar.showSnackbar(context.getString(it)) },
            openLocation = { session.composer.value.allowed.also { if (it) locationPicker = true } }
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
    val overlay = allPinned || allMedia || forward != null || media != null
    val covered = overlay || !swipeBackEnabled
    LaunchedEffect(covered) { if (covered) hideKeyboard() }
    val modalOpen = scheduledOpen || exportOpen || who != null || pinPrompt != null ||
        stickerSetRow != null || pollComposer || locationPicker || stopPoll != null ||
        addPollOption != null || pollVotes != null || deletePrompt != null || quoting != null || botActions.dialog != null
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
                        allMedia = false
                        actions.stop()
                        openProfile(ProfileDestination(profiles.session(target.chatId), target.title, searchTag, true) { chat ->
                            onOpenMessage(MessageRef(chat, 0L))
                        })
                    }
                    target.chatId != session.chatId -> {
                        media = null
                        allPinned = false
                        allMedia = false
                        onOpenMessage(MessageRef(target.chatId, 0L))
                    }
                }
            }
        }
    }
    val myId by profiles.actions.myId.collectAsStateWithLifecycle()
    val authorProfiles = remember(session, screenScope, myId) {
        AuthorProfiles(myId) { author ->
            screenScope.launch {
                val id = if (author.user) profiles.mentionChat(MessageMention.UserId(author.id)) else author.id
                if (id == null) {
                    snackbar.showSnackbar(context.getString(R.string.profile_mention_error))
                    return@launch
                }
                media = null
                allPinned = false
                allMedia = false
                actions.stop()
                val name = session.personName(author)
                openProfile(ProfileDestination(profiles.session(id), name, searchTag, outsideChat = true) { chat ->
                    onOpenMessage(MessageRef(chat, 0L))
                })
            }
        }
    }
    var buying by remember(session) { mutableStateOf<Long?>(null) }
    val buyMedia: (Long) -> Unit = remember(session) { { buying = it } }
    CompositionLocalProvider(
        LocalMentionOpen provides openMention, LocalAuthorProfiles provides authorProfiles, LocalBuyMedia provides buyMedia
    ) { ChatSwipeBack(
        enabled = swipeBackEnabled && !overlay && !selection.active && !selection.text.active && !modalOpen && !stickerPanelOpen && !headerMenu &&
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
                                openProfile(ProfileDestination(profile, feed.title, searchTag, onOpenMedia = openAllMedia) { target ->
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
                                DropdownMenuItem(text = { Text(stringResource(R.string.chat_media_title)) }, onClick = {
                                    headerMenu = false
                                    openAllMedia()
                                })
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
                    MiniPlayer(playback, onOpenMessage = openPlaybackMessage)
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
                                session.deletions.queue(ids, revoke)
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
                                    val source = session.draft.quoteSource(row.messageIds)
                                    if (source != null) quoting = source
                                    else Toast.makeText(context, R.string.message_reply_unavailable, Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    }
                    if (selection.text.settled) TextSelectionPanel(
                        settings, selection.text, feed.rows, session, canCompose && composer.edit == null,
                        onQuote = { id, quote -> session.draft.replyWithQuote(id, quote) },
                        onSelectMessage = toggleSelection
                    )
                    if (!selection.active && !selection.text.settled && composer.ready) {
                        if (startBot != null) {
                            BotStartButton(startBot, botActions)
                        } else if (canCompose || composer.edit != null) {
                            MessageComposer(
                                session, composer, voice, video, playback, actions, composerPosition, scheduledAvailable,
                                files, recordGesture, lifecycle == Lifecycle.State.RESUMED,
                                stickerPanelOpen, { stickerPanel = it }, {
                                    forcedPollQuiz = null
                                    pollComposer = true
                                }, { locationPicker = true }, shareDraft, staging, botActions, showBotCommandButton, inCall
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
                                showPollVotes, showAddPollOption, spokenActions, onOpenThread,
                                replyToRow.takeIf { canCompose && composer.edit == null && !selection.active && !selection.text.settled && !allPinned },
                                recordingVideo = videoRecording
                            )
                        }
                        else -> MessageError(error, { session.retry() }, { session.dismissError() })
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
        val showInChat: (Long) -> Unit = { id ->
            media = null
            allMedia = false
            session.jump(id)
        }
        if (allMedia) CompositionLocalProvider(LocalUriHandler provides linkHandler) {
            SharedMediaScreen(
                session, files, playback, showMedia, showInChat,
                onOpenPlayback = { targetChatId, messageId ->
                    if (targetChatId == session.chatId) allMedia = false
                    openPlaybackMessage(targetChatId, messageId)
                },
                onBack = { allMedia = false }
            )
        }
        media?.let { tap ->
            key(tap) {
                CompositionLocalProvider(LocalMediaTimestamp provides openTimestamp) {
                    ChatMediaViewer(tap, session, files, playback, showInChat) { media = null }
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
                        SelectionAction(options.selfLabel, destructive = true) {
                            session.deletions.queue(row.messageIds, false)
                            deletePrompt = null
                        }
                    }
                    if (options.forEveryone) {
                        SelectionAction(options.everyoneLabel, destructive = true) {
                            session.deletions.queue(row.messageIds, true)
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
    val starsOffer by session.payments.offer.collectAsStateWithLifecycle()
    starsOffer?.let { offer -> StarsOfferDialog(offer) { accept, remember -> session.payments.answer(offer, accept, remember) } }
    buying?.let { id -> key(id) { BuyMediaDialog({ session.payments.mediaPurchase(id) }, session.payments::pay) { buying = null } } }
    quoting?.let { source ->
        QuotePicker(source, onDismiss = { quoting = null }) { quote ->
            quoting = null
            clearSelection()
            session.draft.replyWithQuote(source.messageId, quote)
        }
    }
    who?.let { MessageReactorsSheet(it, session, files) { who = null } }
    pinPrompt?.let { PinMessageDialog(it, session) { pinPrompt = null } }
    BotDialogs(botActions)
    if (locationPicker) LocationPicker(session, composer) { locationPicker = false }
    if (pollComposer) PollComposerSheet(session, composer, forcedQuiz = forcedPollQuiz) { pollComposer = false }
    stopPoll?.let { id ->
        AlertDialog(
            onDismissRequest = { stopPoll = null },
            title = { Text(stringResource(R.string.poll_stop)) },
            text = { Text(stringResource(R.string.poll_stop_confirm)) },
            confirmButton = {
                TextButton(onClick = { session.polls.stop(id); stopPoll = null }) {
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
