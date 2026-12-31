package dev.tgclient.messages

import dev.tgclient.stars.starsText
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import dev.tgclient.ui.AccessibleDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import dev.tgclient.bots.BotActions
import dev.tgclient.bots.BotChatType
import dev.tgclient.bots.BotCommandList
import dev.tgclient.bots.ReplyKeyboardPanel
import dev.tgclient.bots.filterBotCommands
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.rememberInputPlaybackPause
import dev.tgclient.media.PlaybackKind
import dev.tgclient.media.spokenMediaTime
import dev.tgclient.media.RecordingContent
import dev.tgclient.media.NoteRecordButton
import dev.tgclient.media.NoteRecordGesture
import dev.tgclient.media.RecordingChipExit
import dev.tgclient.media.NoteRecordingPreferences
import dev.tgclient.media.VideoNoteRecorder
import dev.tgclient.sharing.LocalShareRouting
import dev.tgclient.sharing.ShareDraft
import dev.tgclient.sharing.ShareRequirements
import dev.tgclient.stickers.GifItem
import dev.tgclient.stickers.GifSearchSheet
import dev.tgclient.stickers.StickerPicker
import dev.tgclient.stickers.StickerSuggestions
import dev.tgclient.media.VoiceRecorder
import dev.tgclient.profile.OutgoingChatActions
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

internal class ComposerPosition {
    var coordinates: LayoutCoordinates? = null

    fun bounds(): Rect? =
        coordinates?.takeIf { it.isAttached }?.unclippedBoundsInRoot()?.takeUnless { it.isEmpty }
}

@Composable
internal fun MessageComposer(
    session: MessageSession, state: ComposerState, voice: VoiceRecorder, video: VideoNoteRecorder,
    playback: MediaPlaybackController, actions: OutgoingChatActions, position: ComposerPosition, hasScheduled: Boolean,
    files: FileRepository, recordGesture: NoteRecordGesture, resumed: Boolean,
    stickerPanelOpen: Boolean, setStickerPanel: (Boolean) -> Unit,
    openPoll: () -> Unit, openLocation: () -> Unit, shareDraft: ShareDraft?, staging: ComposerStaging, botActions: BotActions,
    showBotCommandButton: Boolean, inCall: Boolean, openScheduled: () -> Unit
) {
    DisposableEffect(actions) { onDispose { actions.stop() } }
    var input by rememberSaveable(session, shareDraft, stateSaver = TextFieldValue.Saver) {
        val shared = shareDraft?.text.takeIf { staging.sharedText && !staging.sharedTextEdited }
        val initial = shared.orEmpty().ifBlank { session.draft.text }
        mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
    }
    val text = input.text
    val formattedText by session.draft.formattedText.collectAsStateWithLifecycle()
    val fieldTouched = remember { mutableStateOf(false) }
    val formattingPreview = rememberFormattingPreview(formattedText)
    var multiline by remember(session) { mutableStateOf(false) }
    val inputPause = rememberInputPlaybackPause(session.chatId, playback)
    var captureError by remember(session) { mutableStateOf<Int?>(null) }
    var cameraOpen by remember(session) { mutableStateOf(false) }
    var arranging by remember(session) { mutableStateOf(false) }
    val shared = remember(shareDraft) { shareDraft?.attachments() }?.takeIf { staging.includeShared }
    val attachments = staging.picked ?: shared?.let {
        it.copy(asMedia = staging.sharedAsMedia ?: (it.asMedia && (it.canSendAsMedia(state) || !state.documentsAllowed)))
    }
    fun stage(next: StagedAttachments?) {
        staging.picked?.let { it.deleteCaptures(it.sources - next?.sources.orEmpty().toSet()) }
        staging.picked = next?.takeIf { it.sources.isNotEmpty() }
        staging.includeShared = false
        if (staging.picked == null) arranging = false
    }
    val addAttachments: (StagedAttachments) -> Unit = {
        captureError = null
        stage(attachments?.plus(it) ?: it)
    }
    val capture = rememberAttachmentCamera(session.slot, onError = { captureError = it }) {
        video.closeCamera()
        cameraOpen = true
    }
    val shareRouting = LocalShareRouting.current
    fun typed(value: String) {
        staging.sharedTextEdited = true
        if (value.isBlank()) staging.sharedText = false
    }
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
        session.draft.type(value, null)
        typed(value)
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
        val submitted = staging.takeAccepted(state)
        if (submitted != null) {
            if (text == submitted) input = TextFieldValue()
            // The files of what was sent are the session's to remove.
            staging.picked = attachments?.takeIf { state.unsent > 0 }?.let { it.copy(sources = it.sources.takeLast(state.unsent)) }
            staging.finishSharing()
            if (shareDraft != null && staging.picked == null) shareRouting?.sent()
        }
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
                    session.draft.type("", null)
                    actions.stop()
                }
                botActions.command(it)
            },
            insert = ::insertBotDraft
        )
        if (state.allowed && recording == null) MentionSuggestions(input, session, files) {
            input = it.input
            session.draft.type(it.input.text, null, it.entity)
            typed(it.input.text)
            actions.edit(it.input.text)
        }
        if (state.allowed && recording == null) EmojiSuggestions(input, session) {
            input = it
            session.draft.type(it.text, null)
            typed(it.text)
            actions.edit(it.text)
        }
        state.reply?.let { ComposerReplyBar(it, session) }
        if (state.stickersAllowed && recording == null && attachments == null && !showCommands && !showBotKeyboard) {
            StickerSuggestions(text, session.chatId, session.stickers, files, !state.sending, state.whenOnline) { sticker, mode ->
                actions.stop()
                staging.submit(text, state)
                session.outbox.sendSticker(sticker, mode, text)
            }
        }
        captureError?.let {
            Text(stringResource(it), Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error)
        }
        val changeChat = shareRouting?.takeIf { recording == null }?.let { routing ->
            {
                routing.move(text, attachments) {
                    // The chat chosen by mistake keeps nothing of it.
                    if (shareDraft == null) {
                        stage(null)
                        input = TextFieldValue()
                        session.draft.type("", null)
                    }
                }
                // This screen closes while its photos are still being copied, so the daily cleanup removes them.
                if (shareDraft != null) staging.picked = null
            }
        }
        val addMore: @Composable () -> Unit = {
            AttachmentMenu(state, onPoll = {}, onLocation = {}, onCapture = { captureError = null; capture() }, more = true, onPick = addAttachments)
        }
        attachments?.let { selection ->
            StagedAttachmentsRow(
                selection, state,
                onModeChange = {
                    if (staging.picked == null) staging.sharedAsMedia = it
                    else staging.picked = selection.copy(asMedia = it)
                },
                onArrange = { arranging = true }, onChangeChat = changeChat, add = addMore
            ) { stage(null) }
            if (arranging && !state.sending) AttachmentArranger(selection, ::stage, addMore) { arranging = false }
        }
        if (cameraOpen) CaptureCameraDialog(
            LocalContext.current.attachmentCameraDirectory(session.slot), state.photosAllowed, state.videosAllowed,
            onRecording = { active ->
                if (!active) playback.endRecording()
                else if (playback.beginRecording()) playback.pauseForRecording()
            },
            onUnavailable = {
                cameraOpen = false
                captureError = R.string.camera_unavailable
            }
        ) { shots ->
            cameraOpen = false
            if (shots.isNotEmpty()) addAttachments(StagedAttachments(
                shots, fromMediaPicker = true, shareRequirements = ShareRequirements(
                    hasText = false, photos = shots.any { !it.isVideo }, videos = shots.any { it.isVideo }
                )
            ))
        }
        if (!shareDraft?.text.isNullOrBlank() && staging.sharedText && attachments == null && changeChat != null) Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.shared_text), Modifier.weight(1f), color = colors.onSurfaceVariant)
            TextButton(onClick = changeChat, enabled = !state.sending) { Text(stringResource(R.string.change_chat)) }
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
        UnsentRecordingsRow(session.outbox)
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
                    if ((state.attachmentsAllowed || state.pollsAllowed || state.allowed && state.edit == null) && attachments == null) {
                        Box(controlPadding) {
                            AttachmentMenu(
                                state,
                                onPoll = { keyboard?.hide(); focus.clearFocus(); openPoll() },
                                onLocation = { keyboard?.hide(); focus.clearFocus(); openLocation() },
                                onCapture = {
                                    captureError = null
                                    capture()
                                },
                                onPick = addAttachments
                            )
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
                                session.draft.type(value.text, start)
                                typed(value.text)
                                if (state.allowed) actions.edit(value.text)
                            }
                        },
                        enabled = enabled,
                        interactionSource = inputPause.interactions,
                        modifier = Modifier.weight(1f).trackTouch(fieldTouched).focusRequester(focusRequester).onFocusChanged {
                            if (it.isFocused) {
                                if (stickerPanelOpen) setStickerPanel(false)
                                if (replyKeyboard.open && botKeyboard != null) session.setBotKeyboardOpen(botKeyboard.messageId, false)
                            }
                            inputPause.focusChanged(it.isFocused)
                        },
                        textStyle = style.copy(color = colors.onSurface),
                        cursorBrush = SolidColor(colors.primary),
                        visualTransformation = formattingPreview,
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
                    val attached by session.draft.timecode.collectAsStateWithLifecycle()
                    val send: (SendMode, TimecodeReply?, Boolean) -> Unit = { mode, shownTimecode, standalone ->
                        actions.stop()
                        staging.submit(text, state)
                        val selection = attachments
                        if (selection == null) session.outbox.send(text, mode, position.bounds(), shownTimecode, standalone)
                        else session.outbox.sendAttachments(selection, text, mode, shownTimecode, standalone)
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
        FormattingRow(formattedText, input, enabled = state.allowed && recording == null && !state.sending, fieldTouched) { change ->
            session.draft.format(text, change)
            typed(text)
        }
        if (showBotKeyboard && botKeyboard != null && imeHidden) {
            val height = if (lastImeHeight > 0) with(density) { lastImeHeight.toDp() } else 240.dp
            val panel = if (botKeyboard.resize) Modifier.heightIn(max = height) else Modifier.height(height)
            ReplyKeyboardPanel(botKeyboard, panel, botActions)
        }
        val sendGif: (GifItem, SendMode) -> Unit = { gif, mode ->
            actions.stop()
            session.outbox.sendGif(gif, mode)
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
                session.outbox.sendSticker(sticker, mode)
            }
        }
    }
}

@Composable
private fun ComposerReplyBar(reply: ReplyPreview, session: MessageSession) {
    val timecode by session.draft.timecode.collectAsStateWithLifecycle()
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
        IconButton(onClick = { session.draft.cancelReply() }) {
            Icon(
                painterResource(R.drawable.ic_close),
                stringResource(R.string.message_reply_cancel)
            )
        }
    }
}

@Composable
internal fun ScheduledButton(onClick: () -> Unit) {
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
internal fun PremiumOnlyNotice(name: String) {
    Text(
        stringResource(R.string.chat_premium_only, name),
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding().padding(horizontal = 16.dp, vertical = 14.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center
    )
}
