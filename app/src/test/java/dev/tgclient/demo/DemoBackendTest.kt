package dev.tgclient.demo

import dev.tgclient.R
import dev.tgclient.account.AccountControls
import dev.tgclient.account.PrivacyAudience
import dev.tgclient.account.PrivacyRules
import dev.tgclient.account.PrivacySetting
import dev.tgclient.chats.ChatFolders
import dev.tgclient.chats.FolderDraft
import dev.tgclient.messages.SharedMediaKind
import dev.tgclient.messages.timecodeText
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.TdException
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element

class DemoBackendTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun startupPublishesRealRepositoryUpdatesWithoutLoadingTdLib() = runBlocking {
        val backend = backend()
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend)
        val ready = CompletableDeferred<List<TdApi.Update>>()
        val updates = mutableListOf<TdApi.Update>()
        val listener = launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                updates += update
                if (update is TdApi.UpdateUnreadMessageCount && update.chatList is TdApi.ChatListFolder &&
                    (update.chatList as TdApi.ChatListFolder).chatFolderId == 3
                ) ready.complete(updates.toList())
            }
        }
        try {
            client.start()
            val startup = withTimeout(2_000) { ready.await() }
            assertTrue((startup.first() as TdApi.UpdateAuthorizationState).authorizationState is TdApi.AuthorizationStateReady)
            assertEquals(DemoMe, client.myUserId)
            assertEquals(8, startup.filterIsInstance<TdApi.UpdateUser>().size)
            assertEquals(15, startup.filterIsInstance<TdApi.UpdateNewChat>().size)
            assertTrue(startup.any { it is TdApi.UpdateChatPosition && it.position.list is TdApi.ChatListArchive })
            assertEquals(listOf("Personal", "Work", "Channels"),
                startup.filterIsInstance<TdApi.UpdateChatFolders>().single().chatFolders.map { it.name.text.text })
            val channels = startup.filterIsInstance<TdApi.UpdateUnreadMessageCount>().last()
            assertEquals(5, channels.unreadCount)
            val avatar = client.send(TdApi.GetMe()).profilePhoto.small
            assertEquals(avatar.local.path, client.send(TdApi.DownloadFile(avatar.id, 1, 0, 0, true)).local.path)
            assertTrue(avatar.local.isDownloadingCompleted && File(avatar.local.path).isFile)
            val clip = client.send(TdApi.GetFile(15))
            val part = client.send(TdApi.ReadFilePart(clip.id, 4, 4))
            assertEquals("ftyp", part.data.decodeToString())
        } finally {
            listener.cancelAndJoin()
        }
    }

    @Test
    fun createdGroupsAndChannelsOpenLikeSeededOnes() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        client.start()
        val group = client.send(TdApi.CreateNewBasicGroupChat(longArrayOf(DemoAlex), "Hiking", 0))
        client.send(TdApi.SetChatDescription(group.chatId, "Every Sunday"))
        val alex = client.send(TdApi.GetUser(DemoAlex))
        val nobody = TdApi.SearchChatMembers(group.chatId, "zzz", 10, TdApi.ChatMembersFilterMention(null))
        assertEquals(0, client.send(nobody).totalCount)
        for (query in listOf(alex.firstName.take(3), alex.usernames!!.activeUsernames.first())) {
            val found = client.send(TdApi.SearchChatMembers(group.chatId, query, 10, TdApi.ChatMembersFilterMention(null)))
            assertEquals(DemoAlex, (found.members.single().memberId as TdApi.MessageSenderUser).userId)
        }
        val groupId = (client.send(TdApi.GetChat(group.chatId)).type as TdApi.ChatTypeBasicGroup).basicGroupId
        val info = client.send(TdApi.GetBasicGroupFullInfo(groupId))
        assertEquals("Every Sunday", info.description)
        assertEquals(2, info.members.size)

        val channel = client.send(TdApi.CreateNewSupergroupChat("Notes", false, true, "About", null, 0, false))
        val channelId = (channel.type as TdApi.ChatTypeSupergroup).supergroupId
        client.send(TdApi.SetSupergroupUsername(channelId, "demo_notes"))
        assertEquals(channel.id, client.send(TdApi.SearchPublicChat("demo_notes")).id)
        assertEquals("About", client.send(TdApi.GetSupergroupFullInfo(channelId)).description)
        assertTrue(client.send(TdApi.CheckChatUsername(0, "demo_notes")) is TdApi.CheckChatUsernameResultUsernameOccupied)
        assertTrue(client.send(TdApi.CheckChatUsername(0, "demo_other")) is TdApi.CheckChatUsernameResultOk)
        assertTrue(client.send(TdApi.GetChats(null, 100)).chatIds.toList().containsAll(listOf(group.chatId, channel.id)))
    }

    @Test
    fun foldersCanBeCreatedRenamedFilledAndDeleted() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        client.start()
        val folders = ChatFolders(client, this)
        suspend fun chats(id: Int) = client.send(TdApi.GetChats(TdApi.ChatListFolder(id), 100)).chatIds.toSet()
        folders.save(1, folders.load(1).named("Friends"))
        assertEquals("Friends", folders.load(1).name.text)
        folders.save(null, FolderDraft(included = listOf(DemoAlex)).named("New"))
        assertEquals(setOf(DemoAlex), chats(4))
        folders.move(setOf(DemoTrip, DemoNews), into = setOf(4), outOf = setOf(3))
        assertEquals(setOf(DemoAlex, DemoTrip, DemoNews), chats(4))
        assertFalse(DemoNews in chats(3))
        assertEquals(setOf(1, 4), folders.holding(setOf(DemoAlex), listOf(1, 2, 3, 4)))
        folders.delete(4)
        assertTrue(chats(4).isEmpty())
        assertTrue(DemoAlex in chats(1))
    }

    @Test
    fun accountSettingsAreKept() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        client.start()
        val account = AccountControls(client, this)
        val rules = PrivacyRules(PrivacyAudience.Contacts, allowed = listOf(DemoAlex))
        account.setPrivacy(PrivacySetting.PhoneNumber, rules)
        val privacy = account.privacy()
        assertEquals(PrivacySetting.entries.toSet(), privacy.rules.keys)
        assertEquals(rules, privacy.rules[PrivacySetting.PhoneNumber])
        assertEquals(PrivacyAudience.Everyone, privacy.rules[PrivacySetting.Calls]?.audience)

        assertNotNull(account.setPassword("", "secret", "", "me@example.com").recoveryEmailAddressCodeInfo)
        assertTrue(account.confirmRecoveryEmail("123456").hasRecoveryEmailAddress)
        val wrong = runCatching { account.setPassword("other", "", "", null) }.exceptionOrNull() as? TdException
        assertEquals("PASSWORD_HASH_INVALID", wrong?.message)
        assertFalse(account.setPassword("secret", "", "", null).hasPassword)

        account.setBlocked(DemoAlex, true)
        assertEquals(listOf(DemoAlex), account.blocked(0).ids)
        account.terminateOthers()
        assertTrue(account.sessions().sessions.single().isCurrent)
    }

    @Test
    fun profileModerationBlocksAndOnlyReportsIncomingMessages() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        client.start()
        val peer = TdApi.MessageSenderUser(DemoAlex)
        client.send(TdApi.SetMessageSenderBlockList(peer, TdApi.BlockListMain()))
        assertTrue(client.send(TdApi.GetChat(DemoAlex)).blockList is TdApi.BlockListMain)
        client.send(TdApi.SetMessageSenderBlockList(peer, null))
        assertNull(client.send(TdApi.GetChat(DemoAlex)).blockList)

        val messages = client.send(TdApi.GetChatHistory(DemoAlex, 0, 0, 20, false)).messages
        val incoming = messages.first { !it.isOutgoing }
        val outgoing = messages.first { it.isOutgoing }
        assertTrue(client.send(TdApi.GetMessageProperties(DemoAlex, incoming.id)).canReportChat)
        assertFalse(client.send(TdApi.GetMessageProperties(DemoAlex, outgoing.id)).canReportChat)
        assertTrue(client.send(TdApi.ReportChat(DemoAlex, byteArrayOf(), longArrayOf(), ""))
            is TdApi.ReportChatResultMessagesRequired)
        assertTrue(client.send(TdApi.ReportChat(DemoAlex, byteArrayOf(), longArrayOf(incoming.id), ""))
            is TdApi.ReportChatResultOk)
        val declined = runCatching { client.send(TdApi.ReportChat(DemoAlex, byteArrayOf(), longArrayOf(outgoing.id), "")) }
        assertEquals(400, (declined.exceptionOrNull() as? TdException)?.code)
    }

    @Test
    fun deletedAndLeftChatsGoFromTheLists() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        client.start()
        suspend fun listed() = client.send(TdApi.GetChats(null, 100)).chatIds.toSet()
        assertTrue(listed().containsAll(listOf(DemoAlex, DemoTrip, DemoNews)))
        client.send(TdApi.DeleteChatHistory(DemoAlex, true, false))
        client.send(TdApi.LeaveChat(DemoTrip))
        client.send(TdApi.DeleteChatHistory(DemoTrip, true, false))
        client.send(TdApi.LeaveChat(DemoNews))
        assertTrue(listed().intersect(setOf(DemoAlex, DemoTrip, DemoNews)).isEmpty())
        assertEquals(0, client.send(TdApi.GetChatHistory(DemoAlex, 0, 0, 20, false)).messages.size)
        assertTrue(runCatching { client.send(TdApi.LeaveChat(DemoAlex)) }.exceptionOrNull() is TdException)
        val hello = TdApi.InputMessageText(TdApi.FormattedText("Hello", emptyArray()), null, false)
        client.send(TdApi.SendMessage(DemoAlex, null, null, null, null, hello))
        assertTrue(DemoAlex in listed())
    }

    @Test
    fun mediaOfAChatIsSplitByKind() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        client.start()
        val kinds = SharedMediaKind.entries
        val counts = client.send(TdApi.GetChatMessageCounts(DemoAlex, null, kinds.map { it.filter() }.toTypedArray(), false)).counts
        for ((kind, count) in kinds.zip(counts.asList())) {
            val found = client.send(TdApi.SearchChatMessages(DemoAlex, null, "", null, 0, 0, 100, kind.filter()))
            assertEquals(kind.name, count, found.messages.size)
        }
        val byKind = kinds.zip(counts.asList()).toMap()
        for (kind in listOf(SharedMediaKind.Photos, SharedMediaKind.Voice, SharedMediaKind.Round, SharedMediaKind.Gifs)) {
            assertTrue(kind.name, byKind.getValue(kind) > 0)
        }
    }

    @Test
    fun demoBotServesCommandsKeyboardsAndReplies() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        val reply = CompletableDeferred<TdApi.Message>()
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                val message = (update as? TdApi.UpdateNewMessage)?.message ?: return@collect
                if (message.chatId == DemoBot && !message.isOutgoing) reply.complete(message)
            }
        }
        try {
            client.start()
            val bot = client.send(TdApi.GetUser(DemoBot))
            assertTrue(bot.type is TdApi.UserTypeBot)
            assertEquals("demo_bot", bot.usernames.activeUsernames.single())
            val commands = client.send(TdApi.GetUserFullInfo(DemoBot)).botInfo.commands
            assertEquals(listOf("start", "help", "menu"), commands.map { it.command })
            val chat = client.send(TdApi.GetChat(DemoBot))
            val keyboard = client.send(TdApi.GetMessage(DemoBot, chat.replyMarkupMessageId)).replyMarkup
                as TdApi.ReplyMarkupShowKeyboard
            assertEquals(listOf(2, 2), keyboard.rows.map { it.size })
            val inline = client.send(TdApi.GetChatHistory(DemoBot, 0, 0, 10, true)).messages
                .single { it.replyMarkup is TdApi.ReplyMarkupInlineKeyboard }
            val buttons = (inline.replyMarkup as TdApi.ReplyMarkupInlineKeyboard).rows.first()
            val first = buttons[0].type as TdApi.InlineKeyboardButtonTypeCallback
            val second = buttons[1].type as TdApi.InlineKeyboardButtonTypeCallback
            suspend fun callback(data: ByteArray) = client.send(
                TdApi.GetCallbackQueryAnswer(DemoBot, inline.id, TdApi.CallbackQueryPayloadData(data))
            )
            assertFalse(callback(first.data).showAlert)
            assertTrue(callback(second.data).showAlert)
            client.send(TdApi.SendMessage(DemoBot, null, null, null, null,
                TdApi.InputMessageText(TdApi.FormattedText("/menu", emptyArray()), null, false)))
            val answer = withTimeout(2_000) { reply.await() }
            assertTrue((answer.content as TdApi.MessageText).text.text.contains("/menu"))
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun demoFoldersResolveTheirChatsAndPreviewStates() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        client.start()
        val all = client.send(TdApi.GetChats(TdApi.ChatListMain(), 30)).chatIds.toList()
        assertEquals(14, all.size)
        assertEquals(listOf(5L), client.send(TdApi.GetChats(TdApi.ChatListArchive(), 30)).chatIds.toList())
        val folders = listOf(
            setOf(DemoMe, DemoAlex, DemoBot, 3L, 4L, 7L),
            setOf(DemoTrip, DemoStudio, DemoReading, DemoDiscussion, 6L),
            setOf(DemoNews, DemoUpdates, DemoPhotos)
        )
        folders.forEachIndexed { index, expected ->
            val id = index + 1
            val chatIds = client.send(TdApi.GetChats(TdApi.ChatListFolder(id), 30)).chatIds
            val folder = client.send(TdApi.GetChatFolder(id))
            assertEquals(expected, chatIds.toSet())
            assertEquals(expected, (folder.includedChatIds + folder.pinnedChatIds).toSet())
        }
        assertEquals(all.toSet(), folders.flatten().toSet())
        val alex = client.send(TdApi.GetChat(DemoAlex))
        assertTrue(alex.positions.first { it.list is TdApi.ChatListMain }.isPinned)
        assertEquals(1, alex.unreadReactionCount)
        assertEquals(2, alex.unreadCount)
        assertEquals(1, client.send(TdApi.GetChat(DemoTrip)).unreadMentionCount)
        assertTrue(client.send(TdApi.GetChat(4L)).notificationSettings.muteFor > 0)
        assertNotNull(client.send(TdApi.GetChat(7L)).draftMessage)
        assertTrue(client.send(TdApi.GetUser(DemoAlex)).status is TdApi.UserStatusOnline)
        assertTrue(client.send(TdApi.GetUser(4L)).status is TdApi.UserStatusOffline)
        assertTrue(File("src/main/assets/demo").walkTopDown().filter(File::isFile).sumOf(File::length) < 1_500_000L)
    }

    @Test
    fun seededPollAndQuizAcceptVotes() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        client.start()
        suspend fun poll(chatId: Long) = client.send(TdApi.GetChatHistory(chatId, 0, 0, 100, true))
            .messages.single { it.content is TdApi.MessagePoll }
        val trail = poll(DemoTrip)
        val quiz = poll(DemoReading)
        assertTrue((trail.content as TdApi.MessagePoll).poll.type is TdApi.PollTypeRegular)
        assertTrue((quiz.content as TdApi.MessagePoll).poll.type is TdApi.PollTypeQuiz)
        for (message in listOf(trail, quiz)) {
            client.send(TdApi.SetPollAnswer(message.chatId, message.id, intArrayOf(0)))
            val updated = client.send(TdApi.GetMessage(message.chatId, message.id)).content as TdApi.MessagePoll
            assertTrue(updated.poll.options.first().isChosen)
            if (updated.poll.type is TdApi.PollTypeQuiz) {
                val type = updated.poll.type as TdApi.PollTypeQuiz
                assertArrayEquals(intArrayOf(0), type.correctOptionIds)
                assertTrue(type.explanation.text.isNotBlank())
            }
        }
    }

    @Test
    fun channelCommentsResolveInDiscussionAndAcceptReplies() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        client.start()
        val post = client.send(TdApi.GetChat(DemoNews)).lastMessage
        assertTrue(client.send(TdApi.GetMessageProperties(DemoNews, post.id)).canGetMessageThread)
        assertEquals(3, post.interactionInfo.replyInfo.replyCount)
        val thread = client.send(TdApi.GetMessageThread(DemoNews, post.id))
        assertEquals(DemoDiscussion, thread.chatId)
        val root = thread.messages.single()
        assertEquals(thread.messageThreadId, root.id)
        assertEquals(post.id, (root.forwardInfo.origin as TdApi.MessageOriginChannel).messageId)

        suspend fun comments() = client.send(TdApi.GetMessageThreadHistory(DemoDiscussion, root.id, 0, 0, 20)).messages
        assertEquals(4, comments().size)
        assertTrue(comments().filter { it.id != root.id }.all {
            (it.topicId as TdApi.MessageTopicThread).messageThreadId == root.id &&
                (it.replyTo as TdApi.MessageReplyToMessage).messageId == root.id
        })
        val topic = TdApi.MessageTopicThread(root.id)
        val draft = TdApi.DraftMessage(null, 1_800_000_000, TdApi.DraftMessageContentText(formatted("A comment"), null), 0, null)
        client.send(TdApi.SetChatDraftMessage(DemoDiscussion, topic, draft))
        assertNull(client.send(TdApi.GetChat(DemoDiscussion)).draftMessage)
        assertEquals(draft, client.send(TdApi.GetMessageThread(DemoNews, post.id)).draftMessage)
        val comment = client.send(TdApi.SendMessage(DemoDiscussion, topic, null, null, null,
            TdApi.InputMessageText(formatted("I can bring thread and needles."), null, false)))
        assertEquals(root.id, (comment.topicId as TdApi.MessageTopicThread).messageThreadId)
        assertEquals(5, comments().size)
        assertEquals(4, client.send(TdApi.GetMessage(DemoNews, post.id)).interactionInfo.replyInfo.replyCount)
        assertNull(client.send(TdApi.GetMessageThread(DemoNews, post.id)).draftMessage)
        client.send(TdApi.AddMessageReaction(DemoNews, post.id, TdApi.ReactionTypeEmoji("👍"), false, false))
        val updated = client.send(TdApi.GetMessage(DemoNews, post.id)).interactionInfo
        assertEquals(4, updated.replyInfo.replyCount)
        assertTrue(updated.reactions.reactions.first().isChosen)
    }

    @Test
    fun seededTimecodeTargetsTheVoiceAtFourSeconds() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        client.start()
        val history = client.send(TdApi.GetChatHistory(DemoAlex, 0, 0, 100, true)).messages
        val reply = history.single { (it.content as? TdApi.MessageText)?.text?.text == "0:04 this part" }
        val (offset, length, timestamp) = (reply.content as TdApi.MessageText).text.entities.single().let {
            Triple(it.offset, it.length, it.type as TdApi.TextEntityTypeMediaTimestamp)
        }
        assertEquals(0, offset)
        assertEquals(4, length)
        assertEquals(4, timestamp.mediaTimestamp)
        val voice = client.send(TdApi.GetRepliedMessage(DemoAlex, reply.id))
        assertTrue((voice.content as TdApi.MessageVoiceNote).voiceNote.duration > timestamp.mediaTimestamp)
        assertEquals(1, reply.unreadReactions.size)
        client.send(TdApi.ReadAllChatReactions(DemoAlex))
        assertEquals(0, client.send(TdApi.GetChat(DemoAlex)).unreadReactionCount)
        assertTrue(client.send(TdApi.GetMessage(DemoAlex, reply.id)).unreadReactions.isEmpty())
    }

    @Test
    fun historyPagesOlderAndAroundTheAnchor() = runBlocking {
        val backend = backend()
        backend.start {}
        suspend fun history(from: Long = 0, offset: Int = 0, limit: Int = 100) =
            (backend.send(TdApi.GetChatHistory(DemoTrip, from, offset, limit, true)) as TdApi.Messages)
                .messages.map { it.id }
        val all = history()
        assertEquals(38, all.size)
        assertEquals(all.sortedDescending(), all)
        assertEquals(all.take(4), history(limit = 4))
        assertEquals(all.subList(4, 8), history(all[3], 0, 4))
        assertEquals(all.subList(6, 12), history(all[8], -3, 6))
        assertEquals(all.take(4), history(all[0], -3, 6))
        assertEquals(all.take(3), history(offset = -3, limit = 6))
        assertEquals(all.take(2), history(all[0], -3, 3))
        assertEquals(emptyList<Long>(), history(all.last(), 0, 4))
        assertEquals(400, (backend.send(TdApi.GetChatHistory(DemoTrip, all[0], 1, 10, true)) as TdApi.Error).code)
    }

    @Test
    fun sendPublishesPendingMessageAndConfirmation() = runBlocking {
        val sent = CompletableDeferred<TdApi.UpdateMessageSendSucceeded>()
        val pending = CompletableDeferred<TdApi.UpdateNewMessage>()
        val last = CompletableDeferred<TdApi.UpdateChatLastMessage>()
        val backend = backend()
        backend.start {
            when (it) {
                is TdApi.UpdateNewMessage -> pending.complete(it)
                is TdApi.UpdateChatLastMessage -> last.complete(it)
                is TdApi.UpdateMessageSendSucceeded -> sent.complete(it)
            }
        }
        val send = TdApi.SendMessage().apply {
            chatId = DemoTrip
            inputMessageContent = TdApi.InputMessageText(formatted("Demo test message"), null, false)
        }
        val message = backend.send(send) as TdApi.Message
        assertTrue(message.sendingState is TdApi.MessageSendingStatePending)
        assertEquals(message.id, pending.await().message.id)
        assertEquals(message.id, last.await().lastMessage.id)
        val confirmation = withTimeout(2_000) { sent.await() }
        assertEquals(message.id, confirmation.oldMessageId)
        assertNull(confirmation.message.sendingState)
        val stored = backend.send(TdApi.GetChatHistory(DemoTrip, 0, 0, 1, false)) as TdApi.Messages
        assertEquals(confirmation.message.id, stored.messages.single().id)
        assertEquals("Demo test message", (stored.messages.single().content as TdApi.MessageText).text.text)
    }

    @Test
    fun mediaTimecodeReplyIsSentInDemo() = runBlocking {
        val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), backend())
        client.start()
        val history = client.send(TdApi.GetChatHistory(DemoTrip, 0, 0, 100, true))
        val video = history.messages.first { it.content is TdApi.MessageVideo }
        assertTrue(client.send(TdApi.GetMessageProperties(DemoTrip, video.id)).canBeReplied)
        val reply = TdApi.InputMessageReplyToMessage(video.id, null, 0, "")
        val content = TdApi.InputMessageText(formatted(timecodeText("Nice point", 1L)), null, false)
        val message = client.send(TdApi.SendMessage(DemoTrip, null, reply, null, null, content))
        assertEquals(video.id, (message.replyTo as TdApi.MessageReplyToMessage).messageId)
        val text = (message.content as TdApi.MessageText).text
        assertEquals("0:01 Nice point", text.text)
        assertTrue(text.entities.isEmpty())
    }

    @Test
    fun unsupportedFunctionReturnsTdErrorAndLogsOnlyOnce() = runBlocking {
        val logs = mutableListOf<String>()
        val backend = backend(log = { logs += it })
        backend.start {}
        repeat(2) {
            val error = backend.send(TdApi.GetConnectedWebsites()) as TdApi.Error
            assertEquals(400, error.code)
            assertEquals("DEMO_UNSUPPORTED", error.message)
        }
        assertEquals(listOf("Unsupported function: GetConnectedWebsites"), logs)
    }

    @Test
    fun backgroundReplyPublishesTypingAndARegularMessageNotification() = runBlocking {
        val typing = CompletableDeferred<TdApi.UpdateChatAction>()
        val received = CompletableDeferred<TdApi.UpdateNotificationGroup>()
        val backend = backend(inBackground = { true })
        backend.start {
            when (it) {
                is TdApi.UpdateChatAction -> if (it.action is TdApi.ChatActionTyping) typing.complete(it)
                is TdApi.UpdateNotificationGroup -> if (it.addedNotifications.isNotEmpty()) received.complete(it)
            }
        }
        val chat = backend.send(TdApi.GetChat(DemoAlex)) as TdApi.Chat
        val send = TdApi.SendMessage().apply {
            chatId = DemoAlex
            replyTo = TdApi.InputMessageReplyToMessage(chat.lastMessage.id, null, 0, "")
            inputMessageContent = TdApi.InputMessageText(formatted("Thanks for the video"), null, false)
        }
        val outgoing = backend.send(send) as TdApi.Message
        assertEquals(chat.lastMessage.id, (outgoing.replyTo as TdApi.MessageReplyToMessage).messageId)
        withTimeout(6_000) {
            assertEquals(DemoAlex, typing.await().chatId)
            val group = received.await()
            val notification = group.addedNotifications.single().type as TdApi.NotificationTypeNewMessage
            assertEquals(DemoAlex, group.chatId)
            assertFalse(notification.message.isOutgoing)
            val marked = backend.send(TdApi.ViewMessages(
                DemoAlex, longArrayOf(notification.message.id), TdApi.MessageSourceNotification(), true
            ))
            assertTrue(marked is TdApi.Ok)
            assertEquals(0, (backend.send(TdApi.GetChat(DemoAlex)) as TdApi.Chat).unreadCount)
        }
    }

    private suspend fun CoroutineScope.backend(
        inBackground: () -> Boolean = { false },
        log: (String) -> Unit = {}
    ): DemoBackend {
        val assets = File("src/main/assets/demo")
        val directory = folder.newFolder()
        assets.copyRecursively(directory, overwrite = true)
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val values = listOf("strings_demo.xml", "strings_bots.xml").flatMap { name ->
            val arrays = builder.parse(File("src/main/res/values", name)).getElementsByTagName("string-array")
            (0 until arrays.length).map { index ->
                val element = arrays.item(index) as Element
                val id = R.array::class.java.getField(element.getAttribute("name")).getInt(null)
                val items = element.getElementsByTagName("item")
                id to List(items.length) { items.item(it).textContent.replace("\\@", "@") }
            }
        }.toMap()
        return DemoBackend(this, DemoFiles(directory), now = { 1_800_000_000 }, inBackground = inBackground, log = log) {
            DemoText(values::getValue)
        }.also { it.prepare() }
    }
}
