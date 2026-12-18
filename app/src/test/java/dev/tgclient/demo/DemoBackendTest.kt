package dev.tgclient.demo

import dev.tgclient.messages.timecodeText
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdEnvironment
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
            assertEquals(5, startup.filterIsInstance<TdApi.UpdateUser>().size)
            assertEquals(8, startup.filterIsInstance<TdApi.UpdateNewChat>().size)
            assertTrue(startup.any { it is TdApi.UpdateChatPosition && it.position.list is TdApi.ChatListArchive })
            assertEquals(listOf("Private", "Groups", "Channels"),
                startup.filterIsInstance<TdApi.UpdateChatFolders>().single().chatFolders.map { it.name.text.text })
            val channels = startup.filterIsInstance<TdApi.UpdateUnreadMessageCount>().last()
            assertEquals(7, channels.unreadCount)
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
            val error = backend.send(TdApi.GetPasswordState()) as TdApi.Error
            assertEquals(400, error.code)
            assertEquals("DEMO_UNSUPPORTED", error.message)
        }
        assertEquals(listOf("Unsupported function: GetPasswordState"), logs)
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
        val resources = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values/strings_demo.xml"))
        val arrays = resources.getElementsByTagName("string-array")
        fun strings(name: String): List<String> {
            val element = (0 until arrays.length).map { arrays.item(it) as Element }
                .single { it.getAttribute("name") == name }
            val items = element.getElementsByTagName("item")
            return List(items.length) { items.item(it).textContent }
        }
        return DemoBackend(this, DemoFiles(directory), now = { 1_800_000_000 }, inBackground = inBackground, log = log) {
            DemoText(
                strings("demo_people"), strings("demo_chat_titles"), strings("demo_folder_names"),
                strings("demo_conversation"), strings("demo_posts"), strings("demo_details"), strings("demo_replies")
            )
        }.also { it.prepare() }
    }
}
