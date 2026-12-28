package dev.tgclient.profile

import android.content.Context
import android.util.LruCache
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.isSavedMessages
import dev.tgclient.chats.chatInitials
import dev.tgclient.chats.singleLine
import dev.tgclient.files.FileRepository
import dev.tgclient.newchat.PublicLinkState
import dev.tgclient.newchat.publicLinkState
import dev.tgclient.messages.MessageMention
import dev.tgclient.notifications.withMuteFor
import dev.tgclient.settings.SettingsPreferences
import dev.tgclient.sharing.ShareRequirements
import dev.tgclient.stars.messagePrice
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.TdException
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

internal data class ProfileChat(
    val title: String,
    val type: TdApi.ChatType,
    val photo: TdApi.ChatPhotoInfo?,
    val notifications: TdApi.ChatNotificationSettings,
    val blockList: TdApi.BlockList?,
    val canBeReported: Boolean,
    val actionBar: TdApi.ChatActionBar?
) {
    val userId: Long? get() = (type as? TdApi.ChatTypePrivate)?.userId
    val blocked: Boolean get() = blockList is TdApi.BlockListMain
    val canReportSpam: Boolean get() =
        actionBar is TdApi.ChatActionBarReportAddBlock || actionBar is TdApi.ChatActionBarReportSpam
    val canReportProfile: Boolean get() = canBeReported || canReportSpam
    val isChannel: Boolean get() = (type as? TdApi.ChatTypeSupergroup)?.isChannel == true
    val isGroup: Boolean get() = type is TdApi.ChatTypeBasicGroup || type is TdApi.ChatTypeSupergroup && !isChannel
    val notificationScope: TdApi.NotificationSettingsScope
        get() = when {
            isChannel -> TdApi.NotificationSettingsScopeChannelChats()
            isGroup -> TdApi.NotificationSettingsScopeGroupChats()
            else -> TdApi.NotificationSettingsScopePrivateChats()
        }
}

internal data class ProfileState(
    val chat: ProfileChat? = null,
    val user: TdApi.User? = null,
    val status: TdApi.UserStatus? = null,
    val userInfo: TdApi.UserFullInfo? = null,
    val basicGroup: TdApi.BasicGroup? = null,
    val basicInfo: TdApi.BasicGroupFullInfo? = null,
    val supergroup: TdApi.Supergroup? = null,
    val superInfo: TdApi.SupergroupFullInfo? = null,
    val onlineCount: Int = 0,
    val muteBusy: Boolean = false,
    val muteError: Boolean = false,
    val detailsError: Boolean = false
) {
    val memberCount: Int?
        get() = basicInfo?.members?.size ?: superInfo?.memberCount?.takeIf { it > 0 }
            ?: basicGroup?.memberCount ?: supergroup?.memberCount?.takeIf { it > 0 }
    val description: String? get() = basicInfo?.description ?: superInfo?.description
    val username: String? get() = supergroup?.usernames?.activeUsernames?.firstOrNull()
    val invite: String? get() = (basicInfo?.inviteLink ?: superInfo?.inviteLink)?.inviteLink
    val fullPhoto: TdApi.ChatPhoto?
        get() = userInfo?.let { it.personalPhoto ?: it.photo ?: it.publicPhoto } ?: basicInfo?.photo ?: superInfo?.photo

    fun muted(scopes: Map<Int, Boolean>): Boolean {
        val chat = chat ?: return false
        return if (chat.notifications.useDefaultMuteFor) scopes[chat.notificationScope.constructor] == true
        else chat.notifications.muteFor > 0
    }

    fun avatar(context: Context, id: Long, title: String, saved: Boolean): ChatAvatar = ChatAvatar(
        if (saved) null else chat?.photo?.small?.id ?: user?.profilePhoto?.small?.id,
        chatInitials(context, title), Math.floorMod(id.hashCode(), 8), saved
    )
}

internal class ProfileRepository(
    private val client: TdClient,
    private val files: FileRepository,
    private val scope: CoroutineScope,
    val actions: ChatActionTracker,
    private val settings: SettingsPreferences
) {
    private val descriptions = LruCache<String, TdApi.FormattedText>(64)
    private val mutableScopes = MutableStateFlow<Map<Int, Boolean>>(emptyMap())
    val notificationScopes = mutableScopes.asStateFlow()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                when (update) {
                    is TdApi.UpdateUser -> refreshOwnUser(update.user)
                    is TdApi.UpdateScopeNotificationSettings -> setScope(update.scope, update.notificationSettings)
                    is TdApi.UpdateAuthorizationState -> when (update.authorizationState) {
                        is TdApi.AuthorizationStateReady -> loadScopes()
                        is TdApi.AuthorizationStateLoggingOut, is TdApi.AuthorizationStateClosed -> {
                            mutableScopes.value = emptyMap()
                            groupScope = null
                            mutableOwnProfile.value = null
                            mutableMentionAlerts.value = null
                        }
                    }
                }
            }
        }
    }

    suspend fun parseDescription(text: String): TdApi.FormattedText? = withContext(Dispatchers.Default) {
        descriptions.get(text) ?: tdResult { client.send(TdApi.GetTextEntities(text)) }?.let {
            TdApi.FormattedText(text, it.entities).also { parsed -> descriptions.put(text, parsed) }
        }
    }

    suspend fun botChat(username: String): Long? = tdResult {
        val chat = client.send(TdApi.SearchPublicChat(username))
        val peer = chat.type as? TdApi.ChatTypePrivate ?: return@tdResult null
        val user = client.send(TdApi.GetUser(peer.userId))
        chat.id.takeIf { user.type is TdApi.UserTypeBot }
    }

    suspend fun mentionChat(mention: MessageMention): Long? = tdResult {
        when (mention) {
            is MessageMention.Username -> client.send(TdApi.SearchPublicChat(mention.value))
            is MessageMention.UserId -> client.send(TdApi.CreatePrivateChat(mention.value, false))
        }
    }?.id

    class MentionTarget(val chatId: Long, val title: String, val person: Boolean)

    /** The chat a mention leads to, and whether it is a person, whose profile says more than an empty chat. */
    suspend fun mentionTarget(mention: MessageMention): MentionTarget? = tdResult {
        val chat = client.send(TdApi.GetChat(mentionChat(mention) ?: return@tdResult null))
        val userId = (chat.type as? TdApi.ChatTypePrivate)?.userId
        val person = userId != null && client.send(TdApi.GetUser(userId)).type !is TdApi.UserTypeBot
        MentionTarget(chat.id, chat.title.orEmpty(), person)
    }

    /** The chat with oneself, which has the own profile. */
    suspend fun ownChat(): Long? = tdResult {
        client.send(TdApi.CreatePrivateChat(client.send(TdApi.GetMe()).id, false)).id
    }

    /** Without a username the link works only for some minutes. */
    suspend fun ownLink(): TdApi.UserLink? = tdResult { client.send(TdApi.GetUserLink(false, false, false)) }

    fun session(chatId: Long) = ProfileSession(chatId, client, files, this)

    private fun loadScopes() {
        for (kind in listOf(
            TdApi.NotificationSettingsScopePrivateChats(), TdApi.NotificationSettingsScopeGroupChats(),
            TdApi.NotificationSettingsScopeChannelChats()
        )) {
            scope.launch {
                val settings = tdResult { client.send(TdApi.GetScopeNotificationSettings(kind)) } ?: return@launch
                if (kind.constructor !in mutableScopes.value) setScope(kind, settings)
            }
        }
    }

    private val mutableOwnProfile = MutableStateFlow<OwnProfile?>(null)
    val ownProfile = mutableOwnProfile.asStateFlow()

    suspend fun loadOwnProfile(): Boolean = tdResult {
        val user = client.send(TdApi.GetMe())
        val info = client.send(TdApi.GetUserFullInfo(user.id))
        val limit = tdResult { client.send(TdApi.GetOption("bio_length_max")) } as? TdApi.OptionValueInteger
        user.profilePhoto?.small?.let(files::track)
        val channel = info.personalChatId.takeIf { it != 0L }?.let { chatRows(longArrayOf(it)).firstOrNull() }
        mutableOwnProfile.value = OwnProfile(
            user, info.bio?.text.orEmpty(), limit?.value?.toInt()?.takeIf { it > 0 } ?: 70, info.birthdate, channel
        )
        true
    } == true

    suspend fun setName(first: String, last: String) = changeOwn { client.send(TdApi.SetName(first, last)) }

    suspend fun setBio(bio: String) = changeOwn {
        client.send(TdApi.SetBio(bio))
        // The full profile can lag behind the accepted change.
        mutableOwnProfile.update { it?.copy(bio = bio) }
    }

    /** An empty [username] removes it. */
    suspend fun setUsername(username: String) = changeOwn { client.send(TdApi.SetUsername(username)) }

    suspend fun usernameState(username: String): PublicLinkState {
        val me = client.send(TdApi.GetMe()).id
        // The check wants to know that the name is for a person, and Saved Messages may not be loaded yet.
        client.send(TdApi.CreatePrivateChat(me, false))
        return client.publicLinkState(me, username)
    }

    suspend fun setBirthdate(birthdate: TdApi.Birthdate?) = changeOwn {
        client.send(TdApi.SetBirthdate(birthdate))
        mutableOwnProfile.update { it?.copy(birthdate = birthdate) }
    }

    /** The user's channels that can be shown in the profile. */
    suspend fun personalChannels(): List<ProfileChatRow> = chatRows(client.send(TdApi.GetSuitablePersonalChats()).chatIds)

    suspend fun setPersonalChannel(channel: ProfileChatRow?) = changeOwn {
        client.send(TdApi.SetPersonalChat(channel?.id ?: 0L))
        mutableOwnProfile.update { it?.copy(channel = channel) }
    }

    suspend fun requestPhoneChange(digits: String): TdApi.AuthenticationCodeInfo =
        client.send(TdApi.SendPhoneNumberCode("+$digits", null, TdApi.PhoneNumberCodeTypeChange()))

    suspend fun resendPhoneCode(): TdApi.AuthenticationCodeInfo =
        client.send(TdApi.ResendPhoneNumberCode(TdApi.ResendCodeReasonUserRequest()))

    suspend fun confirmPhoneChange(code: String) = changeOwn { client.send(TdApi.CheckPhoneNumberCode(code)) }

    /** Uploads the square JPEG as the main photo and deletes the file afterwards. */
    suspend fun setPhoto(file: File) = changeOwn {
        try {
            client.send(TdApi.SetProfilePhoto(TdApi.InputChatPhotoStatic(TdApi.InputFileLocal(file.absolutePath)), false))
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { file.delete() }
        }
    }

    suspend fun removePhoto() {
        val photo = client.send(TdApi.GetMe()).profilePhoto ?: return
        changeOwn { client.send(TdApi.DeleteProfilePhoto(photo.id)) }
    }

    // Leaving the screen must not interrupt an upload halfway: the change finishes in the account's scope.
    private suspend fun changeOwn(action: suspend () -> Unit) = scope.async {
        action()
        refreshOwnUser(client.send(TdApi.GetMe()))
    }.await()

    private fun refreshOwnUser(user: TdApi.User) {
        user.profilePhoto?.small?.let(files::track)
        mutableOwnProfile.update { if (it?.user?.id == user.id) it.copy(user = user) else it }
    }

    private var groupScope: TdApi.ScopeNotificationSettings? = null
    private val mutableMentionAlerts = MutableStateFlow<Boolean?>(null)

    /** Whether mentions and replies in groups notify on their own, also in muted groups; null until known. */
    val mentionAlerts = mutableMentionAlerts.asStateFlow()

    fun setMentionAlerts(enabled: Boolean) {
        scope.launch {
            val current = groupScope ?: return@launch
            val next = with(current) {
                TdApi.ScopeNotificationSettings(
                    muteFor, soundId, showPreview, useDefaultMuteStories, muteStories, storySoundId, showStoryPoster,
                    disablePinnedMessageNotifications, !enabled
                )
            }
            mutableMentionAlerts.value = enabled
            if (tdResult { client.send(TdApi.SetScopeNotificationSettings(TdApi.NotificationSettingsScopeGroupChats(), next)) } == null) {
                mutableMentionAlerts.value = groupScope?.disableMentionNotifications?.not()
            }
        }
    }

    private fun setScope(kind: TdApi.NotificationSettingsScope, settings: TdApi.ScopeNotificationSettings) {
        if (kind is TdApi.NotificationSettingsScopeGroupChats) {
            groupScope = settings
            mutableMentionAlerts.value = !settings.disableMentionNotifications
        }
        mutableScopes.update { it + (kind.constructor to (settings.muteFor > 0)) }
    }

    suspend fun commonGroups(userId: Long, offset: Long): LongArray =
        client.send(TdApi.GetGroupsInCommon(userId, offset, 40)).chatIds

    suspend fun chatRows(ids: LongArray): List<ProfileChatRow> = chatRows(ids, null)

    private suspend fun chatRows(ids: LongArray, forForwarding: Boolean?): List<ProfileChatRow> = coroutineScope {
        ids.map { id ->
            async {
                val chat = tdResult { client.send(TdApi.GetChat(id)) } ?: return@async null
                if (forForwarding != null && !canShareTo(chat, forForwarding)) return@async null
                shareRow(chat)
            }
        }.awaitAll().filterNotNull()
    }

    /** Rows for chats and for people one may have no chat with: a private chat has the ID of its user. */
    suspend fun anyRows(ids: Collection<Long>): List<ProfileChatRow> = coroutineScope {
        ids.filter { it > 0 }.map { async { tdResult { client.send(TdApi.CreatePrivateChat(it, false)) } } }.awaitAll()
        chatRows(ids.toLongArray())
    }

    /** People and, unless [peopleOnly], groups: those a privacy rule can name. */
    suspend fun peopleAndGroups(query: String, peopleOnly: Boolean = false): List<ProfileChatRow> =
        withContext(scope.coroutineContext.minusKey(Job)) {
            val me = client.send(TdApi.GetMe()).id
            val people = client.send(if (query.isBlank()) TdApi.GetContacts() else TdApi.SearchContacts(query, 100)).userIds.toList()
            people.map { async { tdResult { client.send(TdApi.CreatePrivateChat(it, false)) } } }.awaitAll()
            val public = if (query.length < 4) null
                else tdResult { client.send(TdApi.SearchPublicChats(query.removePrefix("@"), null)) }
            val ids = (anyChatIds(query).toList() + people + public?.chatIds?.toList().orEmpty()).distinct()
            val fitting = ids.filter { id ->
                when (val type = tdResult { client.send(TdApi.GetChat(id)) }?.type) {
                    is TdApi.ChatTypePrivate -> type.userId != me
                    is TdApi.ChatTypeBasicGroup -> !peopleOnly
                    is TdApi.ChatTypeSupergroup -> !peopleOnly && !type.isChannel
                    else -> false
                }
            }
            chatRows(fitting.toLongArray())
        }

    private suspend fun anyChatIds(query: String): LongArray =
        if (query.isNotBlank()) client.send(TdApi.SearchChats(query, null, 80)).chatIds
        else client.send(TdApi.GetChats(TdApi.ChatListMain(), 120)).chatIds +
            client.send(TdApi.GetChats(TdApi.ChatListArchive(), 60)).chatIds

    /** Chats of every kind, also those one can't write to. */
    suspend fun anyChats(query: String): List<ProfileChatRow> = withContext(scope.coroutineContext.minusKey(Job)) {
        chatRows(anyChatIds(query))
    }

    /** Chats one can send a text to, for sharing a contact. */
    suspend fun shareTargets(query: String, savedTitle: String): List<ProfileChatRow> =
        withContext(scope.coroutineContext.minusKey(Job)) {
            val ids = if (query.isBlank()) {
                val main = async { client.send(TdApi.GetChats(TdApi.ChatListMain(), 80)).chatIds }
                val archive = async { client.send(TdApi.GetChats(TdApi.ChatListArchive(), 30)).chatIds }
                main.await() + archive.await()
            } else client.send(TdApi.SearchChats(query, null, 80)).chatIds
            chatRows((savedChat(query, savedTitle) + ids.toList()).distinct().toLongArray(), forForwarding = false)
        }

    /** Lists of chats to send to start at the bottom of the screen. */
    val newestAtBottom get() = settings.newestAtBottom

    /** Chats to forward to: Saved Messages, then the latest active ones. Archived chats appear only if the setting says so. */
    suspend fun forwardTargets(query: String, savedTitle: String): List<ProfileChatRow> =
        withContext(scope.coroutineContext.minusKey(Job)) {
            val archived = settings.forwardToArchived.value == true
            val chats = if (query.isBlank()) {
                val main = async { client.send(TdApi.GetChats(TdApi.ChatListMain(), 80)).chatIds }
                val archive = if (archived) client.send(TdApi.GetChats(TdApi.ChatListArchive(), 30)).chatIds else longArrayOf()
                shareChats(main.await() + archive).forwardable(archived).latestFirst()
            } else {
                shareChats(client.send(TdApi.SearchChats(query, null, 80)).chatIds).forwardable(archived).ifEmpty {
                    val found = tdResult { client.send(TdApi.SearchChatsOnServer(query, null, 80)) }?.chatIds
                    shareChats(found ?: longArrayOf()).forwardable(archived)
                }
            }
            chatRows((savedChat(query, savedTitle) + chats.map { it.id }).distinct().toLongArray(), forForwarding = true)
        }

    /** Saved Messages, if the query is empty or fits its title. */
    private suspend fun savedChat(query: String, savedTitle: String): List<Long> {
        if (!savedTitle.startsWith(query, ignoreCase = true)) return emptyList()
        val self = actions.myId.value.takeIf { it != 0L } ?: client.send(TdApi.GetMe()).id
        return listOfNotNull(tdResult { client.send(TdApi.CreatePrivateChat(self, false)) }?.id)
    }

    suspend fun incomingShareTargets(query: String, savedTitle: String, requirements: ShareRequirements): List<ProfileChatRow> =
        withContext(scope.coroutineContext.minusKey(Job)) {
            val saved = if (query.isBlank() || savedTitle.contains(query, ignoreCase = true)) {
                val self = actions.myId.value.takeIf { it != 0L } ?: client.send(TdApi.GetMe()).id
                tdResult { client.send(TdApi.CreatePrivateChat(self, false)) }
            } else null
            val matches = if (query.isBlank()) {
                recentShareChats(80, 30)
            } else {
                val local = client.send(TdApi.SearchChats(query, null, 80)).chatIds
                val ids = local.takeIf { it.isNotEmpty() } ?:
                    tdResult { client.send(TdApi.SearchChatsOnServer(query, null, 80)) }?.chatIds ?: local
                shareChats(ids)
            }
            (listOfNotNull(saved) + matches).distinctBy { it.id }.mapNotNull { chat ->
                if (canReceiveShare(chat, requirements)) shareRow(chat) else null
            }
        }

    suspend fun incomingShareTarget(id: Long, requirements: ShareRequirements): ProfileChatRow? =
        withContext(scope.coroutineContext.minusKey(Job)) {
            val chat = tdResult { client.send(TdApi.GetChat(id)) } ?: return@withContext null
            if (canReceiveShare(chat, requirements)) shareRow(chat) else null
        }

    suspend fun recentShareTargets(limit: Int): List<ProfileChatRow> =
        withContext(scope.coroutineContext.minusKey(Job)) {
            buildList {
                for (chat in recentShareChats(32, 16)) {
                    if (size == limit) break
                    if (chat.lastMessage != null && canReceiveShare(chat, null)) add(shareRow(chat))
                }
            }
        }

    private suspend fun recentShareChats(mainLimit: Int, archiveLimit: Int): List<TdApi.Chat> = coroutineScope {
        val main = async { client.send(TdApi.GetChats(TdApi.ChatListMain(), mainLimit)).chatIds }
        val archive = async { client.send(TdApi.GetChats(TdApi.ChatListArchive(), archiveLimit)).chatIds }
        shareChats((main.await() + archive.await()).distinct().toLongArray())
            .latestFirst()
    }

    private suspend fun shareChats(ids: LongArray): List<TdApi.Chat> = coroutineScope {
        ids.map { id -> async { tdResult { client.send(TdApi.GetChat(id)) } } }.awaitAll().filterNotNull()
    }

    private fun shareRow(chat: TdApi.Chat): ProfileChatRow {
        val saved = chat.isSavedMessages(client.myUserId)
        val photo = chat.photo?.small.takeUnless { saved }
        photo?.let(files::track)
        return ProfileChatRow(chat.id, singleLine(chat.title), photo?.id, saved)
    }

    private suspend fun canReceiveShare(chat: TdApi.Chat, requirements: ShareRequirements?): Boolean {
        val type = chat.type
        if (type is TdApi.ChatTypeSecret) return false
        if (type is TdApi.ChatTypeSupergroup && type.isChannel) return canShareTo(chat, forForwarding = false)
        val rights = chat.permissions
        return requirements?.permits(
            rights.canSendBasicMessages, rights.canSendPhotos, rights.canSendVideos, rights.canSendDocuments
        ) ?: (rights.canSendBasicMessages || rights.canSendPhotos || rights.canSendVideos || rights.canSendDocuments)
    }

    suspend fun shareContact(user: TdApi.User, target: Long) {
        val content = if (!user.phoneNumber.isNullOrBlank()) {
            TdApi.InputMessageContact(TdApi.Contact(user.phoneNumber, user.firstName, user.lastName, "", user.id))
        } else {
            val username = checkNotNull(user.usernames?.activeUsernames?.firstOrNull())
            TdApi.InputMessageText(TdApi.FormattedText(profileLink(username), emptyArray()), null, false)
        }
        // Paying needs a question, which only an open chat asks.
        if (client.messagePrice(target) > 0L) throw TdException(400, "PAID_CHAT")
        client.send(TdApi.SendMessage(target, null, null, null, null, content))
    }

    private suspend fun canShareTo(chat: TdApi.Chat, forForwarding: Boolean): Boolean {
        val type = chat.type
        if (type is TdApi.ChatTypeSecret) return false
        if (type is TdApi.ChatTypeSupergroup && type.isChannel) {
            val group = tdResult { client.send(TdApi.GetSupergroup(type.supergroupId)) } ?: return false
            return when (val membership = group.status) {
                is TdApi.ChatMemberStatusCreator -> true
                is TdApi.ChatMemberStatusAdministrator -> membership.rights.canPostMessages
                else -> false
            }
        }
        val rights = chat.permissions
        return rights.canSendBasicMessages || forForwarding && (
            rights.canSendPhotos || rights.canSendVideos || rights.canSendDocuments || rights.canSendAudios ||
                rights.canSendVideoNotes || rights.canSendVoiceNotes || rights.canSendPolls || rights.canSendOtherMessages
            )
    }
}

internal fun List<TdApi.Chat>.forwardable(archived: Boolean) =
    filter { archived || it.chatLists.none { list -> list is TdApi.ChatListArchive } }

internal fun List<TdApi.Chat>.latestFirst() = sortedByDescending { it.lastMessage?.date ?: 0 }

internal data class ProfileChatRow(val id: Long, val title: String, val photoId: Int?, val saved: Boolean)

internal class ProfileSession(
    val chatId: Long,
    private val client: TdClient,
    private val files: FileRepository,
    val repository: ProfileRepository
) {
    val demo: Boolean get() = client.environment == TdEnvironment.Demo
    private val detailsLock = Mutex()
    private val mutableState = MutableStateFlow(ProfileState())
    val state = mutableState.asStateFlow()

    suspend fun watch() = coroutineScope {
        launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect(::onUpdate)
        }
        val chat = tdResult { client.send(TdApi.GetChat(chatId)) } ?: return@coroutineScope
        chat.photo?.small?.let(files::track)
        mutableState.update {
            it.copy(chat = ProfileChat(
                chat.title, chat.type, chat.photo, chat.notificationSettings,
                chat.blockList, chat.canBeReported, chat.actionBar
            ))
        }
        when (val type = chat.type) {
            is TdApi.ChatTypePrivate -> {
                val user = tdResult { client.send(TdApi.GetUser(type.userId)) }
                user?.profilePhoto?.small?.let(files::track)
                mutableState.update { it.copy(user = it.user ?: user) }
            }
            is TdApi.ChatTypeBasicGroup -> {
                launch {
                    val group = tdResult { client.send(TdApi.GetBasicGroup(type.basicGroupId)) }
                    mutableState.update { it.copy(basicGroup = it.basicGroup ?: group) }
                }
                loadDetails()
            }
            is TdApi.ChatTypeSupergroup -> {
                launch {
                    val group = tdResult { client.send(TdApi.GetSupergroup(type.supergroupId)) }
                    mutableState.update { it.copy(supergroup = it.supergroup ?: group) }
                }
                loadDetails()
            }
        }
        Unit
    }

    suspend fun loadDetails() = detailsLock.withLock {
        val type = state.value.chat?.type ?: return@withLock
        mutableState.update { it.copy(detailsError = false) }
        try {
            when (type) {
                is TdApi.ChatTypePrivate -> if (state.value.userInfo == null) {
                    val info = client.send(TdApi.GetUserFullInfo(type.userId))
                    mutableState.update { it.copy(userInfo = it.userInfo ?: info) }
                }
                is TdApi.ChatTypeBasicGroup -> if (state.value.basicInfo == null) {
                    val info = client.send(TdApi.GetBasicGroupFullInfo(type.basicGroupId))
                    mutableState.update { it.copy(basicInfo = it.basicInfo ?: info) }
                }
                is TdApi.ChatTypeSupergroup -> if (state.value.superInfo == null) {
                    val info = client.send(TdApi.GetSupergroupFullInfo(type.supergroupId))
                    mutableState.update { it.copy(superInfo = it.superInfo ?: info) }
                }
            }
        } catch (_: TdException) {
            mutableState.update {
                if (it.userInfo == null && it.basicInfo == null && it.superInfo == null) it.copy(detailsError = true) else it
            }
        }
    }

    private fun onUpdate(update: TdApi.Update) {
        if (update is TdApi.UpdateChatOnlineMemberCount && update.chatId == chatId) {
            mutableState.update { it.copy(onlineCount = update.onlineMemberCount) }
            return
        }
        val chat = state.value.chat ?: return
        val basicId = (chat.type as? TdApi.ChatTypeBasicGroup)?.basicGroupId
        val superId = (chat.type as? TdApi.ChatTypeSupergroup)?.supergroupId
        when (update) {
            is TdApi.UpdateChatTitle -> if (update.chatId == chatId) {
                mutableState.update { it.copy(chat = it.chat?.copy(title = update.title)) }
            }
            is TdApi.UpdateChatPhoto -> if (update.chatId == chatId) {
                update.photo?.small?.let(files::track)
                mutableState.update { it.copy(chat = it.chat?.copy(photo = update.photo)) }
            }
            is TdApi.UpdateChatNotificationSettings -> if (update.chatId == chatId) {
                mutableState.update { it.copy(chat = it.chat?.copy(notifications = update.notificationSettings)) }
            }
            is TdApi.UpdateChatBlockList -> if (update.chatId == chatId) {
                mutableState.update { it.copy(chat = it.chat?.copy(blockList = update.blockList)) }
            }
            is TdApi.UpdateChatActionBar -> if (update.chatId == chatId) {
                mutableState.update { it.copy(chat = it.chat?.copy(actionBar = update.actionBar)) }
            }
            is TdApi.UpdateUser -> if (update.user.id == chat.userId) {
                update.user.profilePhoto?.small?.let(files::track)
                mutableState.update { it.copy(user = update.user, status = update.user.status) }
            }
            is TdApi.UpdateUserStatus -> if (update.userId == chat.userId) {
                mutableState.update { it.copy(status = update.status) }
            }
            is TdApi.UpdateUserFullInfo -> if (update.userId == chat.userId) {
                mutableState.update { it.copy(userInfo = update.userFullInfo, detailsError = false) }
            }
            is TdApi.UpdateBasicGroup -> if (update.basicGroup.id == basicId) {
                mutableState.update { it.copy(basicGroup = update.basicGroup) }
            }
            is TdApi.UpdateBasicGroupFullInfo -> if (update.basicGroupId == basicId) {
                mutableState.update { it.copy(basicInfo = update.basicGroupFullInfo, detailsError = false) }
            }
            is TdApi.UpdateSupergroup -> if (update.supergroup.id == superId) {
                mutableState.update { it.copy(supergroup = update.supergroup) }
            }
            is TdApi.UpdateSupergroupFullInfo -> if (update.supergroupId == superId) {
                mutableState.update { it.copy(superInfo = update.supergroupFullInfo, detailsError = false) }
            }
        }
    }

    suspend fun setMute(seconds: Int) {
        val before = state.value
        val chat = before.chat ?: return
        if (before.muteBusy) return
        val existing = chat.notifications
        val next = existing.withMuteFor(seconds, repository.notificationScopes.value[chat.notificationScope.constructor])
        mutableState.update { it.copy(muteBusy = true, muteError = false) }
        try {
            client.send(TdApi.SetChatNotificationSettings(chatId, next))
            mutableState.update {
                if (it.chat?.notifications === existing) it.copy(chat = it.chat.copy(notifications = next)) else it
            }
        } catch (_: TdException) {
            mutableState.update { it.copy(muteError = true) }
        } finally {
            mutableState.update { it.copy(muteBusy = false) }
        }
    }

    suspend fun userPhotos(userId: Long, offset: Int): TdApi.ChatPhotos =
        client.send(TdApi.GetUserProfilePhotos(userId, offset, 24))

    suspend fun setBlocked(block: Boolean) {
        val chat = checkNotNull(state.value.chat)
        val userId = checkNotNull(chat.userId)
        check(userId != client.myUserId)
        val list = TdApi.BlockListMain().takeIf { block }
        client.send(TdApi.SetMessageSenderBlockList(TdApi.MessageSenderUser(userId), list))
        mutableState.update {
            val latest = it.chat
            if (latest != null && latest.blockList === chat.blockList) it.copy(chat = latest.copy(blockList = list)) else it
        }
    }

    suspend fun report(option: ByteArray, messages: LongArray, text: String): TdApi.ReportChatResult =
        client.send(TdApi.ReportChat(chatId, option, messages, text))

    suspend fun reportableMessages(): List<TdApi.Message> = coroutineScope {
        val userId = checkNotNull(state.value.chat?.userId)
        val candidates = mutableListOf<TdApi.Message>()
        var from = 0L
        for (page in 1..4) {
            val batch = client.send(TdApi.GetChatHistory(chatId, from, 0, 40, false)).messages
            val older = batch.filter { from == 0L || it.id < from }
            if (older.isEmpty()) break
            candidates += older.filter { !it.isOutgoing && (it.senderId as? TdApi.MessageSenderUser)?.userId == userId }
            if (candidates.size >= 40) break
            from = older.last().id
        }
        candidates.take(40).chunked(8).flatMap { batch ->
            batch.map { message ->
                async {
                    val properties = tdResult { client.send(TdApi.GetMessageProperties(chatId, message.id)) }
                    message.takeIf { properties?.canReportChat == true }
                }
            }.awaitAll().filterNotNull()
        }
    }

    suspend fun chatPhotos(fromMessage: Long): TdApi.FoundChatMessages =
        client.send(TdApi.SearchChatMessages(chatId, null, "", null, fromMessage, 0, 24, TdApi.SearchMessagesFilterChatPhoto()))
}

internal suspend fun <T> tdResult(block: suspend () -> T): T? = try {
    block()
} catch (_: TdException) {
    null
}

internal fun profileLink(username: String): String = "https://t.me/$username"
