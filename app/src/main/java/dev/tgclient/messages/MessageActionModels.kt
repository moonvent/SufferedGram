package dev.tgclient.messages

internal enum class PinOptions { Private, Group, Silent }

internal data class MessageActions(
    val reactions: List<ReactionChoice>,
    val canReply: Boolean,
    val canForward: Boolean,
    val pinOptions: PinOptions?,
    val edit: MessageEdit?,
    val deletion: MessageDeletionOptions,
    val canStopPoll: Boolean
)

internal data class Reactor(val key: SenderKey, val person: MessagePeople.Person)
internal data class ReactorsPage(val reactors: List<Reactor>, val next: String)

internal data class ForwardRequest(val ids: List<Long>, val canHideSender: Boolean)
internal data class ForwardResult(val sent: Int, val attempted: Int, val commented: Set<Long>)

internal data class MessageDeletionOptions(
    val forSelf: Boolean,
    val forEveryone: Boolean,
    val plainLabel: Boolean
) {
    companion object {
        fun forChat(self: Boolean, everyone: Boolean, kind: ChatKind, savedMessages: Boolean) =
            MessageDeletionOptions(
                forSelf = self && kind != ChatKind.Channel,
                forEveryone = everyone && !(savedMessages && self),
                plainLabel = savedMessages || kind == ChatKind.Channel
            )
    }
}

internal class PendingMessageDeletion(val ids: Set<Long>, val revoke: Boolean)
